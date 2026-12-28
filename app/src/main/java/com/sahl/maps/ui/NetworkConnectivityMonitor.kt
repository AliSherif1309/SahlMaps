package com.sahl.maps.ui

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest

/**
 * Owns the phone UI's INTERNET-capability network callback.
 *
 * The monitor reports whether the active network advertises internet capability; callers remain
 * responsible for presenting that state and for deciding whether an online request can succeed.
 */
internal class NetworkConnectivityMonitor(
    context: Context,
    private val onConnectivityChanged: (Boolean) -> Unit
) {
    private val connectivityManager =
        context.getSystemService(ConnectivityManager::class.java)

    @Volatile
    var isOnline: Boolean = true
        private set

    private var callback: ConnectivityManager.NetworkCallback? = null

    @Synchronized
    fun start() {
        val manager = connectivityManager ?: return
        refresh(manager)
        if (callback != null) return

        val networkCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = refresh(manager)
            override fun onLost(network: Network) = refresh(manager)
            override fun onCapabilitiesChanged(
                network: Network,
                capabilities: NetworkCapabilities
            ) = refresh(manager)
        }
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        val registered = runCatching {
            manager.registerNetworkCallback(request, networkCallback)
            true
        }.getOrDefault(false)
        if (registered) callback = networkCallback
    }

    @Synchronized
    fun stop() {
        val active = callback ?: return
        runCatching { connectivityManager?.unregisterNetworkCallback(active) }
        callback = null
    }

    private fun refresh(manager: ConnectivityManager) {
        val capabilities = runCatching {
            manager.getNetworkCapabilities(manager.activeNetwork)
        }.getOrNull()
        val online = capabilities?.hasCapability(
            NetworkCapabilities.NET_CAPABILITY_INTERNET
        ) == true
        if (online == isOnline) return
        isOnline = online
        onConnectivityChanged(online)
    }
}
