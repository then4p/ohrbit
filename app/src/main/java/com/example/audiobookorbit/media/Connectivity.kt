package com.example.audiobookorbit.media

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class NetState(val online: Boolean, val unmetered: Boolean)

/** Live view of the default network: whether we have one, and whether it's metered. */
class Connectivity(context: Context) {
    private val cm = context.getSystemService(ConnectivityManager::class.java)
    private val _state = MutableStateFlow(read(cm.activeNetwork?.let(cm::getNetworkCapabilities)))
    val state: StateFlow<NetState> = _state.asStateFlow()

    init {
        cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                _state.value = read(caps)
            }

            override fun onLost(network: Network) {
                _state.value = NetState(online = false, unmetered = false)
            }
        })
    }

    private fun read(caps: NetworkCapabilities?): NetState {
        if (caps == null) return NetState(false, false)
        val online = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) ||
            // Self-hosted LAN servers work on networks Android doesn't consider "validated".
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        val unmetered = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        return NetState(online, unmetered)
    }
}
