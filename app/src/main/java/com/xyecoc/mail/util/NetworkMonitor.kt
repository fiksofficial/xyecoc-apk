package com.xyecoc.mail.util

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Log
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

enum class NetworkType {
    NONE,
    WIFI,
    CELLULAR,
    ETHERNET,
    OTHER
}

sealed class NetworkTransition {
    data object Lost : NetworkTransition()
    data class Available(val type: NetworkType) : NetworkTransition()
    data class Changed(val from: NetworkType, val to: NetworkType) : NetworkTransition()
}

interface INetworkMonitor {
    val isConnected: StateFlow<Boolean>
    val networkType: StateFlow<NetworkType>
    val networkTransitions: SharedFlow<NetworkTransition>
}

class NetworkMonitor(
    context: Context,
    private val connectivityManager: ConnectivityManager? =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
) : INetworkMonitor {

    private val _isConnected = MutableStateFlow(checkInitialConnection())
    override val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    private val _networkType = MutableStateFlow(checkInitialNetworkType())
    override val networkType: StateFlow<NetworkType> = _networkType.asStateFlow()

    private val _networkTransitions = MutableSharedFlow<NetworkTransition>(extraBufferCapacity = 16)
    override val networkTransitions: SharedFlow<NetworkTransition> = _networkTransitions.asSharedFlow()

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            val caps = connectivityManager?.getNetworkCapabilities(network)
            val type = extractNetworkType(caps)
            val wasConnected = _isConnected.value
            val oldType = _networkType.value

            _isConnected.value = true
            _networkType.value = type

            if (!wasConnected) {
                _networkTransitions.tryEmit(NetworkTransition.Available(type))
            } else if (oldType != NetworkType.NONE && type != NetworkType.NONE && oldType != type) {
                _networkTransitions.tryEmit(NetworkTransition.Changed(oldType, type))
            }
        }

        override fun onLost(network: Network) {
            val oldType = _networkType.value
            _isConnected.value = false
            _networkType.value = NetworkType.NONE
            _networkTransitions.tryEmit(NetworkTransition.Lost)
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            val hasInternet = networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            val type = extractNetworkType(networkCapabilities)
            val wasConnected = _isConnected.value
            val oldType = _networkType.value

            _isConnected.value = hasInternet
            _networkType.value = type

            if (!wasConnected && hasInternet) {
                _networkTransitions.tryEmit(NetworkTransition.Available(type))
            } else if (wasConnected && !hasInternet) {
                _networkTransitions.tryEmit(NetworkTransition.Lost)
            } else if (hasInternet && oldType != NetworkType.NONE && type != NetworkType.NONE && oldType != type) {
                _networkTransitions.tryEmit(NetworkTransition.Changed(oldType, type))
            }
        }
    }

    init {
        try {
            connectivityManager?.registerDefaultNetworkCallback(networkCallback)
        } catch (e: Exception) {
            Log.e("NetworkMonitor", "Failed to register default network callback", e)
        }
    }

    fun unregister() {
        try {
            connectivityManager?.unregisterNetworkCallback(networkCallback)
        } catch (e: Exception) {
            Log.w("NetworkMonitor", "Failed to unregister network callback", e)
        }
    }

    private fun checkInitialConnection(): Boolean {
        val cm = connectivityManager ?: return false
        val activeNetwork = cm.activeNetwork ?: return false
        val capabilities = cm.getNetworkCapabilities(activeNetwork) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun checkInitialNetworkType(): NetworkType {
        val cm = connectivityManager ?: return NetworkType.NONE
        val activeNetwork = cm.activeNetwork ?: return NetworkType.NONE
        val capabilities = cm.getNetworkCapabilities(activeNetwork) ?: return NetworkType.NONE
        return extractNetworkType(capabilities)
    }

    private fun extractNetworkType(capabilities: NetworkCapabilities?): NetworkType {
        if (capabilities == null) return NetworkType.NONE
        if (!capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return NetworkType.NONE
        return when {
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetworkType.WIFI
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> NetworkType.CELLULAR
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> NetworkType.ETHERNET
            else -> NetworkType.OTHER
        }
    }
}
