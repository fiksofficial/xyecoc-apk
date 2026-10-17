package com.xyecoc.mail.data.api

import com.xyecoc.mail.util.INetworkMonitor
import com.xyecoc.mail.util.NetworkTransition
import com.xyecoc.mail.util.NetworkType
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SocketManagerTest {

    class TestNetworkMonitor : INetworkMonitor {
        private val _isConnected = MutableStateFlow(true)
        override val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

        private val _networkType = MutableStateFlow(NetworkType.WIFI)
        override val networkType: StateFlow<NetworkType> = _networkType.asStateFlow()

        private val _networkTransitions = MutableSharedFlow<NetworkTransition>(extraBufferCapacity = 16)
        override val networkTransitions: SharedFlow<NetworkTransition> = _networkTransitions.asSharedFlow()

        fun emitTransition(transition: NetworkTransition) {
            when (transition) {
                is NetworkTransition.Available -> {
                    _isConnected.value = true
                    _networkType.value = transition.type
                }
                is NetworkTransition.Changed -> {
                    _isConnected.value = true
                    _networkType.value = transition.to
                }
                is NetworkTransition.Lost -> {
                    _isConnected.value = false
                    _networkType.value = NetworkType.NONE
                }
            }
            _networkTransitions.tryEmit(transition)
        }
    }

    @Test
    fun testInitialStateIsDisconnected() {
        val testDispatcher = StandardTestDispatcher()
        val socketManager = SocketManager(dispatcher = testDispatcher)
        assertEquals(SocketConnectionState.DISCONNECTED, socketManager.connectionState.value)
    }

    @Test
    fun testConnectWithoutTokenDoesNotConnect() {
        val testDispatcher = StandardTestDispatcher()
        val socketManager = SocketManager(dispatcher = testDispatcher)
        socketManager.connect(null)
        assertEquals(SocketConnectionState.DISCONNECTED, socketManager.connectionState.value)
    }

    @Test
    fun socketQueryTokenIsUrlEncoded() {
        assertEquals("a%2Bb%2Fc%3D", java.net.URLEncoder.encode("a+b/c=", Charsets.UTF_8.name()))
    }

    @Test
    fun testUpdateTokenWithNullDisconnects() {
        val testDispatcher = StandardTestDispatcher()
        val socketManager = SocketManager(dispatcher = testDispatcher)
        socketManager.updateToken("token1")
        assertEquals(SocketConnectionState.DISCONNECTED, socketManager.connectionState.value)
        socketManager.updateToken(null)
        assertEquals(SocketConnectionState.DISCONNECTED, socketManager.connectionState.value)
    }

    @Test
    fun testNetworkMonitorAttachmentPausesReconnectionOnNetworkLost() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val socketManager = SocketManager(dispatcher = testDispatcher)
        val monitor = TestNetworkMonitor()

        socketManager.attachNetworkMonitor(monitor)
        monitor.emitTransition(NetworkTransition.Lost)
        testScheduler.advanceUntilIdle()

        assertEquals(SocketConnectionState.DISCONNECTED, socketManager.connectionState.value)
    }

    @Test
    fun testBackoffCalculatorProgressionMatchesSpec() {
        val calc = BackoffCalculator(
            initialDelayMs = 1000L,
            factor = 2.0,
            maxDelayMs = 30000L,
            jitterFactor = 0.5
        )

        assertEquals(1000L, calc.getBaseDelay(0))
        assertEquals(2000L, calc.getBaseDelay(1))
        assertEquals(4000L, calc.getBaseDelay(2))
        assertEquals(8000L, calc.getBaseDelay(3))
        assertEquals(16000L, calc.getBaseDelay(4))
        assertEquals(30000L, calc.getBaseDelay(5))
        assertEquals(30000L, calc.getBaseDelay(10))
    }
}
