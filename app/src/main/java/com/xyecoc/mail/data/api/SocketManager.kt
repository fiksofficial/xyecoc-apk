package com.xyecoc.mail.data.api

import android.util.Log
import com.xyecoc.mail.data.model.ApiResponse
import com.xyecoc.mail.data.model.RequestPayload
import com.xyecoc.mail.util.INetworkMonitor
import com.xyecoc.mail.util.NetworkTransition
import io.socket.client.IO
import io.socket.client.Socket
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject

enum class SocketConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    RECONNECTING
}

class SocketManager(
    private val socketUrl: String = "wss://api.xyecoc.com",
    private val backoffCalculator: BackoffCalculator = BackoffCalculator(
        initialDelayMs = 1000L,
        factor = 2.0,
        maxDelayMs = 30000L,
        jitterFactor = 0.5
    ),
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    private val scope = CoroutineScope(dispatcher + SupervisorJob())
    private val socketLock = Any()
    @Volatile private var socket: Socket? = null
    private val gson = ApiService.sharedGson

    @Volatile private var currentToken: String? = null
    @Volatile private var reconnectAttempts = 0
    @Volatile private var reconnectJob: Job? = null
    private var networkMonitorJob: Job? = null
    private var networkMonitor: INetworkMonitor? = null

    private val _connectionState = MutableStateFlow(SocketConnectionState.DISCONNECTED)
    val connectionState: StateFlow<SocketConnectionState> = _connectionState.asStateFlow()

    private val _mailUpdatesFlow = MutableSharedFlow<ApiResponse<Any>>(extraBufferCapacity = 64)
    val mailUpdatesFlow: SharedFlow<ApiResponse<Any>> = _mailUpdatesFlow.asSharedFlow()

    fun attachNetworkMonitor(monitor: INetworkMonitor) {
        this.networkMonitor = monitor
        networkMonitorJob?.cancel()
        networkMonitorJob = scope.launch {
            monitor.networkTransitions.collect { transition ->
                when (transition) {
                    is NetworkTransition.Available -> {
                        Log.d("SocketManager", "Network available (${transition.type}), triggering immediate reconnect")
                        if (currentToken != null && _connectionState.value != SocketConnectionState.CONNECTED) {
                            reconnect(immediate = true)
                        }
                    }
                    is NetworkTransition.Changed -> {
                        Log.d("SocketManager", "Network handover from ${transition.from} to ${transition.to}, triggering immediate reconnect")
                        if (currentToken != null) {
                            reconnect(immediate = true)
                        }
                    }
                    is NetworkTransition.Lost -> {
                        Log.d("SocketManager", "Network lost, pausing socket reconnection")
                        pauseReconnection()
                    }
                }
            }
        }
    }

    fun connect(token: String?) {
        if (!token.isNullOrBlank()) {
            currentToken = token
        }
        val effectiveToken = currentToken
        if (effectiveToken.isNullOrBlank()) {
            Log.w("SocketManager", "Cannot connect: No valid token available")
            return
        }
        reconnectJob?.cancel()
        reconnectAttempts = 0
        connectInternal(effectiveToken)
    }

    fun ensureConnected(token: String?) {
        if (!token.isNullOrBlank()) {
            currentToken = token
        }
        if (_connectionState.value == SocketConnectionState.DISCONNECTED) {
            connect(currentToken)
        }
    }

    fun updateToken(newToken: String?) {
        if (newToken.isNullOrBlank()) {
            currentToken = null
            disconnect()
            return
        }
        val tokenChanged = currentToken != newToken
        currentToken = newToken
        if (tokenChanged) {
            Log.d("SocketManager", "JWT token updated. Reconnecting socket with refreshed credentials.")
            if (_connectionState.value != SocketConnectionState.DISCONNECTED) {
                reconnect(immediate = true)
            }
        }
    }

    fun reconnect(immediate: Boolean = false) {
        val effectiveToken = currentToken
        if (effectiveToken.isNullOrBlank()) {
            Log.w("SocketManager", "Cannot reconnect: No token available")
            return
        }

        reconnectJob?.cancel()

        if (immediate) {
            reconnectAttempts = 0
            connectInternal(effectiveToken)
            return
        }

        val isOnline = networkMonitor?.isConnected?.value ?: true
        if (!isOnline) {
            Log.d("SocketManager", "Offline: Reconnect deferred until network becomes available")
            _connectionState.value = SocketConnectionState.DISCONNECTED
            return
        }

        _connectionState.value = SocketConnectionState.RECONNECTING
        val delayMs = backoffCalculator.getDelayWithJitter(reconnectAttempts)
        Log.d("SocketManager", "Scheduling reconnect attempt $reconnectAttempts after ${delayMs}ms")

        reconnectJob = scope.launch {
            delay(delayMs)
            reconnectAttempts++
            connectInternal(effectiveToken)
        }
    }

    private fun pauseReconnection() {
        synchronized(socketLock) {
            reconnectJob?.cancel()
            reconnectJob = null
            try {
                socket?.disconnect()
                socket?.off()
            } catch (_: Exception) {}
            socket = null
            _connectionState.value = SocketConnectionState.DISCONNECTED
        }
    }

    private fun connectInternal(token: String) {
        synchronized(socketLock) {
            if (currentToken != token) return
            try {
                socket?.disconnect()
                socket?.off()
                socket = null

                _connectionState.value = SocketConnectionState.CONNECTING

                val opts = IO.Options().apply {
                    query = "token=${java.net.URLEncoder.encode(token, Charsets.UTF_8.name())}"
                    auth = mapOf("token" to token)
                    transports = arrayOf("websocket", "polling")
                    reconnection = false // Handled by SocketManager with exponential backoff & jitter
                    timeout = 20000L
                }

                val newSocket = IO.socket(socketUrl, opts)
                socket = newSocket
                newSocket.apply {
                    on(Socket.EVENT_CONNECT) {
                        if (socket !== newSocket || currentToken != token) return@on
                        Log.d("SocketManager", "Connected to WebSocket successfully")
                        _connectionState.value = SocketConnectionState.CONNECTED
                        reconnectAttempts = 0
                    }
                    on(Socket.EVENT_DISCONNECT) { args ->
                        if (socket !== newSocket) return@on
                        val reason = args.getOrNull(0)?.toString() ?: "unknown"
                        Log.d("SocketManager", "Disconnected from WebSocket (reason: $reason)")
                        _connectionState.value = SocketConnectionState.DISCONNECTED
                        if (reason != "io client disconnect") {
                            reconnect(immediate = false)
                        }
                    }
                    on(Socket.EVENT_CONNECT_ERROR) { args ->
                        if (socket !== newSocket || currentToken != token) return@on
                        val error = args.getOrNull(0)?.toString() ?: "unknown"
                        Log.w("SocketManager", "Socket connection error: $error")
                        _connectionState.value = SocketConnectionState.DISCONNECTED
                        reconnect(immediate = false)
                    }

                    val handleIncoming: (Array<Any>) -> Unit = { args ->
                        handleIncomingPayload(args.getOrNull(0))
                    }
                    on("response") { handleIncoming(it) }
                    on("mail") { handleIncoming(it) }
                    on("new_mail") { handleIncoming(it) }
                    on("mails") { handleIncoming(it) }
                    on("notification") { handleIncoming(it) }

                    connect()
                }
            } catch (e: Exception) {
                Log.e("SocketManager", "Socket initialization error", e)
                _connectionState.value = SocketConnectionState.DISCONNECTED
                reconnect(immediate = false)
            }
        }
    }

    internal fun parseAndCleanSocketUpdate(jsonStr: String): ApiResponse<Any>? {
        if (jsonStr.isBlank()) return null
        return try {
            val rawResponse: ApiResponse<Any> = gson.fromJson(jsonStr, ApiService.ANY_RESPONSE_TYPE.type) ?: return null
            val cleanedMails = rawResponse.mails?.map { mail ->
                val defaultFolder = (mail.folder as String?)?.ifBlank { "inbox" } ?: "inbox"
                com.xyecoc.mail.util.CloudflareUtils.cleanMailItem(mail, defaultFolder = defaultFolder)
            }
            val cleanedMailDetails = rawResponse.mail?.let {
                com.xyecoc.mail.util.CloudflareUtils.cleanMailDetails(it)
            }
            if (cleanedMails != null || cleanedMailDetails != null) {
                rawResponse.copy(
                    mails = cleanedMails ?: rawResponse.mails,
                    mail = cleanedMailDetails ?: rawResponse.mail
                )
            } else {
                rawResponse
            }
        } catch (e: Exception) {
            Log.e("SocketManager", "Failed to parse socket response: ${ApiLogSanitizer.sanitize(jsonStr.take(200))}", e)
            null
        }
    }

    internal fun handleIncomingPayload(data: Any?): Boolean {
        if (data == null) return false
        val response = parseAndCleanSocketUpdate(data.toString()) ?: return false
        return _mailUpdatesFlow.tryEmit(response)
    }

    fun emitRequest(payload: RequestPayload) {
        try {
            val jsonStr = gson.toJson(payload)
            val jsonObject = JSONObject(jsonStr)
            socket?.emit("request", jsonObject)
        } catch (e: Exception) {
            Log.e("SocketManager", "Failed to emit request", e)
        }
    }

    fun disconnect() {
        synchronized(socketLock) {
            reconnectJob?.cancel()
            reconnectJob = null
            reconnectAttempts = 0
            try {
                socket?.disconnect()
                socket?.off()
            } catch (e: Exception) {
                Log.w("SocketManager", "Error during disconnect", e)
            }
            socket = null
            _connectionState.value = SocketConnectionState.DISCONNECTED
        }
    }

    companion object {
        val shared = SocketManager()
    }
}
