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

    private val initialCaps = activeCapabilities()

    private val _isConnected = MutableStateFlow(
        initialCaps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    )
    override val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    private val _networkType = MutableStateFlow(extractNetworkType(initialCaps))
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
            // Avoid spurious Lost transitions during Wi-Fi <-> Cellular handover when another active network exists.
            val currentActive = connectivityManager?.activeNetwork
            if (currentActive != null && currentActive != network) {
                val activeCaps = connectivityManager.getNetworkCapabilities(currentActive)
                if (activeCaps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true) {
                    val newType = extractNetworkType(activeCaps)
                    val oldType = _networkType.value
                    _isConnected.value = true
                    _networkType.value = newType
                    if (oldType != NetworkType.NONE && newType != NetworkType.NONE && oldType != newType) {
                        _networkTransitions.tryEmit(NetworkTransition.Changed(oldType, newType))
                    }
                    return
                }
            }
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

    private fun activeCapabilities(): NetworkCapabilities? {
        val cm = connectivityManager ?: return null
        val activeNetwork = cm.activeNetwork ?: return null
        return cm.getNetworkCapabilities(activeNetwork)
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
