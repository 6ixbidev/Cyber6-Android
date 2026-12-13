package com.cyber6.client

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import io.nekohasekai.libbox.InterfaceUpdateListener
import java.net.NetworkInterface

/**
 * Tracks the underlying default network (NOT the VPN itself), following
 * SFA's DefaultNetworkListener approach: a NetworkRequest for
 * INTERNET + NOT_RESTRICTED matched via requestNetwork /
 * registerBestMatchingNetworkCallback, so the core always knows the
 * physical interface to dial out on. Plain threads, no coroutines.
 */
object DefaultNetworkMonitor {

    @Volatile var defaultNetwork: Network? = null
        private set

    @Volatile private var listener: InterfaceUpdateListener? = null
    @Volatile private var started = false

    private val callbackThread = HandlerThread("cyber6-network").apply { start() }
    private val callbackHandler = Handler(callbackThread.looper)

    private val request: NetworkRequest = NetworkRequest.Builder()
        .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED)
        .build()

    /**
     * v1.2.2: a VPN-transport network (our own TUN, once it is up)
     * must NEVER be taken as the "underlying" network. If it is,
     * LocalResolver binds its queries to the VPN interface, netd
     * routes them to the VPN's own DNS (our TUN), and resolution
     * loops into the core — the failure behind the v1.2.1 field
     * report (new V2Ray connections stalling while established
     * ones kept working). The best-matching callback CAN offer the
     * VPN once it becomes the default route, and
     * [ConnectivityManager.getActiveNetwork] returns it too, so
     * every intake point below filters it out.
     */
    private fun isVpnNetwork(network: Network): Boolean = try {
        Cyber6App.connectivity.getNetworkCapabilities(network)
            ?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
    } catch (e: Exception) {
        false
    }

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            if (isVpnNetwork(network)) return
            defaultNetwork = network
            pushUpdate()
        }

        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            if (defaultNetwork == network) pushUpdate()
        }

        override fun onLost(network: Network) {
            if (defaultNetwork == network) {
                defaultNetwork = null
                pushUpdate()
            }
        }
    }

    fun start() {
        if (started) return
        started = true
        val cm = Cyber6App.connectivity
        try {
            when {
                Build.VERSION.SDK_INT >= 31 ->
                    cm.registerBestMatchingNetworkCallback(request, callback, callbackHandler)
                Build.VERSION.SDK_INT >= 28 ->
                    cm.requestNetwork(request, callback, callbackHandler)
                Build.VERSION.SDK_INT >= 26 ->
                    cm.registerDefaultNetworkCallback(callback, callbackHandler)
                else ->
                    @Suppress("DEPRECATION")
                    cm.registerDefaultNetworkCallback(callback)
            }
        } catch (e: Exception) {
            // Fall back to a one-shot pick of the current default
            // network — never the VPN itself (v1.2.2, see above);
            // a service restart can race the previous session's TUN.
            defaultNetwork = runCatching { cm.activeNetwork }.getOrNull()
                ?.takeIf { !isVpnNetwork(it) }
        }
        if (defaultNetwork == null) {
            defaultNetwork = runCatching { cm.activeNetwork }.getOrNull()
                ?.takeIf { !isVpnNetwork(it) }
        }
        pushUpdate()
    }

    fun stop() {
        if (!started) return
        started = false
        runCatching { Cyber6App.connectivity.unregisterNetworkCallback(callback) }
        defaultNetwork = null
    }

    fun require(): Network {
        // v1.2.2: never hand back a VPN-transport network (see
        // isVpnNetwork). The old fallback returned
        // cm.activeNetwork unconditionally — while our TUN is up
        // that IS the VPN, which loops local DNS into the tunnel.
        // Failing the lookup is strictly better than looping it.
        defaultNetwork?.takeIf { !isVpnNetwork(it) }?.let { return it }
        val active = runCatching { Cyber6App.connectivity.activeNetwork }.getOrNull()
        if (active != null && !isVpnNetwork(active)) return active
        error("missing default network")
    }

    fun setListener(newListener: InterfaceUpdateListener?) {
        listener = newListener
        if (newListener != null) pushUpdate()
    }

    /** Resolves the interface name/index for the core, with SFA-style retries. */
    private fun pushUpdate() {
        val activeListener = listener ?: return
        val network = defaultNetwork
        Thread {
            if (network == null) {
                runCatching { activeListener.updateDefaultInterface("", -1, false, false) }
                return@Thread
            }
            for (attempt in 0 until 10) {
                val linkProperties = Cyber6App.connectivity.getLinkProperties(network)
                if (linkProperties == null) { Thread.sleep(100); continue }
                val index = try {
                    NetworkInterface.getByName(linkProperties.interfaceName)?.index ?: -1
                } catch (e: Exception) { -1 }
                if (index < 0) { Thread.sleep(100); continue }
                runCatching {
                    activeListener.updateDefaultInterface(linkProperties.interfaceName, index, false, false)
                }
                return@Thread
            }
        }.start()
    }
}
