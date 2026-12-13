package com.cyber6.client

/**
 * Cyber6 v1.3.0 — JNI binding for the vendored hev-socks5-tunnel
 * (MIT, heiher/hev-socks5-tunnel — see core/tun2socks/ and
 * core/XRAY.md §11), the tun2socks layer of the rebuilt Xray leg.
 *
 * The native library is hev's own Android build (their Android.mk
 * shared-library target, `-DENABLE_LIBRARY`): its `hev-jni.c`
 * registers these four natives from JNI_OnLoad against a class
 * named by the PKGNAME/CLSNAME compile-time defines, which our
 * native build (core/tun2socks/build-android.sh) sets to
 * `com/cyber6/client` / `HevTunnel` — so the methods below must
 * keep these exact names and signatures:
 *
 *   TProxyStartService(String configPath, int fd) -> boolean
 *   TProxyStopService() -> boolean
 *   TProxyIsRunning() -> boolean
 *   TProxyGetStats() -> long[]
 *
 * Start runs hev's `hev_socks5_tunnel_main(configPath, tunFd)` on
 * its own native thread (the call here returns as soon as the
 * thread is spawned); Stop calls `hev_socks5_tunnel_quit()` and
 * JOINS that thread, so when Stop returns the tunnel is fully
 * down and the fd can be closed safely.
 *
 * The library is C (lwIP + hev-task-system) — no Go runtime — so
 * it may live in the `:xray` process next to libXray, whose own
 * Go runtime remains the process's only one.
 *
 * Loading is explicit ([load]) and its failure is kept by the
 * caller (XrayVpnService's loadError pattern): a missing or
 * unloadable libhev-socks5-tunnel.so must surface as the connect
 * error, never as a silent hang.
 */
object HevTunnel {

    const val LIB_NAME = "hev-socks5-tunnel"

    @Volatile private var loaded = false

    /**
     * Load libhev-socks5-tunnel.so once. Returns null on success,
     * or the failure's message (kept by the service and reported
     * as the connect error on start).
     */
    @Synchronized
    fun load(): String? {
        if (loaded) return null
        return try {
            System.loadLibrary(LIB_NAME)
            loaded = true
            null
        } catch (e: Throwable) {
            "tun2socks library failed to load: ${e.message}"
        }
    }

    fun isLoaded(): Boolean = loaded

    /** Spawn the tunnel thread: hev config file + the TUN fd. */
    external fun TProxyStartService(configPath: String, fd: Int): Boolean

    /** Quit the tunnel and join its thread. */
    external fun TProxyStopService(): Boolean

    /** True while the tunnel thread is inside its main loop. */
    external fun TProxyIsRunning(): Boolean

    /** [txPackets, txBytes, rxPackets, rxBytes] on the TUN. */
    external fun TProxyGetStats(): LongArray
}

/**
 * Cyber6 v1.3.6 — map one [HevTunnel.TProxyGetStats] array to
 * the hero's (upBytes, downBytes), or null when the array is
 * not the documented 4-slot shape. PURE (JVM-tested) — the
 * direction mapping is pinned here, from the vendored source
 * (core/tun2socks/hev/src/hev-socks5-tunnel.c), not guessed:
 *
 *  - hev's `stat_tx_bytes` increments in lwip_io_task_entry
 *    for every packet READ from the TUN fd — traffic the apps
 *    handed to the tunnel, i.e. the user's UPLOAD;
 *  - hev's `stat_rx_bytes` increments in netif_output_handler
 *    for every packet WRITTEN to the TUN fd — traffic the
 *    tunnel delivered back to the apps, i.e. the user's
 *    DOWNLOAD.
 *
 * The JNI array order is [txPackets, txBytes, rxPackets,
 * rxBytes] (hev-jni.c native_get_stats), so up = slot 1 and
 * down = slot 3.
 */
object HevStats {
    fun map(stats: LongArray?): Pair<Long, Long>? {
        if (stats == null || stats.size < 4) return null
        val up = stats[1]
        val down = stats[3]
        if (up < 0 || down < 0) return null
        return up to down
    }
}
