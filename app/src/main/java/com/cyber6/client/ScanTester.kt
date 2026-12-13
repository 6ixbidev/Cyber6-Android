package com.cyber6.client

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.provider.Settings
import android.system.OsConstants
import android.util.Log
import io.nekohasekai.libbox.BridgeOptions
import io.nekohasekai.libbox.BridgeSession
import io.nekohasekai.libbox.CommandClient
import io.nekohasekai.libbox.CommandClientHandler
import io.nekohasekai.libbox.CommandClientOptions
import io.nekohasekai.libbox.CommandServer
import io.nekohasekai.libbox.CommandServerHandler
import io.nekohasekai.libbox.ConnectionEvents
import io.nekohasekai.libbox.ConnectionOwner
import io.nekohasekai.libbox.DnsQuery
import io.nekohasekai.libbox.InterfaceUpdateListener
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.LocalDNSTransport
import io.nekohasekai.libbox.LogIterator
import io.nekohasekai.libbox.NeighborUpdateListener
import io.nekohasekai.libbox.NetworkInterfaceIterator
import io.nekohasekai.libbox.OutboundGroupItemIterator
import io.nekohasekai.libbox.OutboundGroupIterator
import io.nekohasekai.libbox.OverrideOptions
import io.nekohasekai.libbox.PlatformInterface
import io.nekohasekai.libbox.PlatformUser
import io.nekohasekai.libbox.ShellSession
import io.nekohasekai.libbox.StatusMessage
import io.nekohasekai.libbox.StringIterator
import io.nekohasekai.libbox.SystemProxyStatus
import io.nekohasekai.libbox.TunOptions
import io.nekohasekai.libbox.WIFIState
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import io.nekohasekai.libbox.NetworkInterface as LibboxNetworkInterface
import io.nekohasekai.libbox.Notification as LibboxNotification

/** Outcome of one candidate's REAL scan test (v0.9.6). */
sealed interface ScanOutcome {
    /** Handshake completed AND traffic flowed; [ms] is the measured delay. */
    data class Delay(val ms: Int) : ScanOutcome
    /** The candidate did not work (no handshake / no traffic); [reason] is honest. */
    data class Failed(val reason: String) : ScanOutcome
    /** The candidate was never measured; [reason] explains why. */
    data class Skipped(val reason: String) : ScanOutcome
}

/**
 * Cyber6 v0.9.6 — the WireGuard endpoint scanner's test engine.
 *
 * This REPLACES the v0.1 UDP probe, which sent an arbitrary
 * 148-byte initiation-shaped packet and recorded any UDP reply.
 * That design could essentially never work: a real WireGuard
 * server is stealthy BY DESIGN and silently drops every packet
 * that fails its cryptographic checks, so it never replies to a
 * probe that isn't a genuine handshake from the profile's own
 * keys. The scanner therefore produced no results against real
 * endpoints (WARP or generic) — the user's "does not work at all".
 *
 * The new engine performs REAL tests, reusing the architecture
 * proven by the v0.9.2 batch ping ([PingTester]): ONE combined
 * TUN-less config holds every candidate as a WireGuard endpoint
 * built from the profile's OWN parameters (private key, peer
 * public key, preshared key, AmneziaWG fields) with only the
 * endpoint address changed ([ConfigBuilder.buildScanConfig]).
 * A throwaway core is started ONCE with that config, and each
 * candidate is measured with the core's own URL test
 * (`CommandClient.urlTestOutbound`, lx SPEC 014): the core dials
 * the generate_204 URL THROUGH the candidate endpoint, so a
 * candidate counts as working ONLY if the real WireGuard
 * handshake completes and real traffic flows through it — a
 * stronger guarantee than a handshake-only check.
 *
 * Concurrency/cancellation follow [PingTester] exactly: libbox
 * hosts one service per process, the URL test is stateless per
 * call and designed for a caller-side worker pool (SPEC 014/015),
 * each of the [POOL_SIZE] workers uses its own CommandClient, and
 * [cancel] disconnects the pool clients (the core's documented
 * mass-cancel lever).
 *
 * The scan NEVER disturbs a live VPN connection: if the core is
 * active (a tunnel is up, starting or stopping) the run is refused
 * up front — the test core cannot run alongside the service.
 */
object ScanTester {
    private const val TAG = "ScanTester"
    const val TEST_LINK = "https://www.gstatic.com/generate_204"
    const val TIMEOUT_MS = 5000
    private const val POOL_SIZE = 4

    private val running = AtomicBoolean(false)
    @Volatile private var cancelled = false

    /** Live pool clients, for mass-cancel. */
    private val poolClients = mutableListOf<CommandClient>()

    val isRunning: Boolean get() = running.get()

    fun cancel() {
        cancelled = true
        val clients = synchronized(poolClients) { poolClients.toList() }
        clients.forEach { runCatching { it.disconnect() } }
    }

    /**
     * True when a scan may not start because the core is busy with
     * a live VPN (the UI shows the matching refusal message).
     */
    val coreBusy: Boolean get() = CoreState.isActive

    /**
     * Scan [candidates] of the profile ([badge], [raw]) on a worker
     * thread. [onResult] fires per candidate as its test completes
     * (worker thread — post to the UI). [onDone] fires exactly once
     * with a non-null [startError] when the run could not start at
     * all (core busy, unconvertible profile, core start failure);
     * in that case unreported candidates receive no result.
     */
    fun scan(
        context: Context,
        badge: String,
        raw: String,
        candidates: List<ScanCandidate>,
        timeoutMs: Int = TIMEOUT_MS,
        poolSize: Int = POOL_SIZE,
        onResult: (ScanCandidate, ScanOutcome) -> Unit,
        onDone: (startError: String?) -> Unit
    ) {
        if (!running.compareAndSet(false, true)) {
            onDone("Another scan is already running")
            return
        }
        cancelled = false
        val appCtx = context.applicationContext
        Thread {
            var startError: String? = null
            try {
                startError = runScan(appCtx, badge, raw, candidates, timeoutMs, poolSize, onResult)
            } catch (e: Exception) {
                Log.e(TAG, "scan run failed", e)
                startError = "Scan failed: ${e.message}"
            } finally {
                running.set(false)
                onDone(startError)
            }
        }.start()
    }

    private fun runScan(
        ctx: Context,
        badge: String,
        raw: String,
        candidates: List<ScanCandidate>,
        timeoutMs: Int,
        poolSize: Int,
        onResult: (ScanCandidate, ScanOutcome) -> Unit
    ): String? {
        // Re-check inside the worker: if the user hit Connect while
        // the run was being set up, the VPN service owns the core
        // and a second server must not be started.
        if (CoreState.isActive) {
            return "The VPN is connected — disconnect it before scanning"
        }
        val cfg = ConfigBuilder.buildScanConfig(badge, raw, candidates)
        if (cfg.json == null) return cfg.error ?: "Could not build the scan config"
        Cyber6App.ensureSetup()
        DefaultNetworkMonitor.start()
        val server = CommandServer(ScanServerHandler(), ScanPlatform(ctx))
        val reported = Collections.synchronizedSet(mutableSetOf<Int>())
        fun report(index: Int, outcome: ScanOutcome) {
            if (reported.add(index)) onResult(candidates[index], outcome)
        }
        try {
            server.start()
            try {
                server.startOrReloadService(cfg.json, OverrideOptions())
            } catch (e: Exception) {
                Log.e(TAG, "scan config failed to start", e)
                return "The core could not start the scan config: ${e.message}"
            }
            runPool(cfg.tags, candidates.size, timeoutMs, poolSize, ::report)
            // Anything never measured (cancelled before its turn)
            // is a skip — the UI only lists responders anyway.
            for (i in candidates.indices) {
                if (i !in reported) report(i, ScanOutcome.Skipped("Scan stopped before this endpoint was tested"))
            }
            return null
        } finally {
            runCatching { server.closeService() }
            runCatching { server.close() }
            DefaultNetworkMonitor.stop()
        }
    }

    /**
     * Concurrent measurement over the already-started scan service:
     * [POOL_SIZE] workers, each with its OWN CommandClient, pull
     * candidate indices from a shared counter and URL-test each
     * candidate's tag. Blocks until the queue drains or the run is
     * cancelled ([cancel] disconnects the pool clients, aborting
     * in-flight tests, and the workers exit).
     */
    private fun runPool(
        tags: Map<Int, String>,
        count: Int,
        timeoutMs: Int,
        poolSize: Int,
        report: (Int, ScanOutcome) -> Unit
    ) {
        val next = AtomicInteger(0)
        val workers = (1..minOf(poolSize.coerceIn(1, 12), count)).map {
            Thread {
                val client = newClient()
                synchronized(poolClients) { poolClients.add(client) }
                try {
                    client.connect()
                    while (!cancelled) {
                        val i = next.getAndIncrement()
                        if (i >= count) break
                        val tag = tags[i] ?: continue
                        val outcome = urlTest(client, tag, timeoutMs)
                        // A cancel may have disconnected this client
                        // mid-test; whatever came back is not a
                        // measurement, so it is not reported.
                        if (cancelled) break
                        report(i, outcome)
                    }
                } catch (e: Exception) {
                    // Connect failure (or the cancel disconnect): the
                    // unmeasured remainder is swept up as Skipped by
                    // the caller; other workers are unaffected.
                    Log.w(TAG, "scan worker stopped: ${e.message}")
                } finally {
                    synchronized(poolClients) { poolClients.remove(client) }
                    runCatching { client.disconnect() }
                }
            }
        }
        workers.forEach { it.start() }
        workers.forEach { it.join() }
    }

    // ---------- shared ----------

    private fun newClient(): CommandClient =
        Libbox.newCommandClient(NoopClientHandler, CommandClientOptions())

    private fun urlTest(client: CommandClient, tag: String, timeoutMs: Int): ScanOutcome = try {
        val r = client.urlTestOutbound(tag, TEST_LINK, timeoutMs.coerceIn(500, 15_000))
        val err = r.error
        if (err.isNullOrEmpty()) ScanOutcome.Delay(r.delay)
        else ScanOutcome.Failed(err)
    } catch (e: Exception) {
        ScanOutcome.Failed(e.message ?: "url test failed")
    }

    /** CommandClientHandler with no subscriptions — all callbacks no-op. */
    private object NoopClientHandler : CommandClientHandler {
        override fun clearLogs() {}
        override fun connected() {}
        override fun disconnected(message: String?) {}
        override fun initializeClashMode(mode: StringIterator?, currentMode: String?) {}
        override fun setDefaultLogLevel(level: Int) {}
        override fun updateClashMode(mode: String?) {}
        override fun writeConnectionEvents(events: ConnectionEvents?) {}
        override fun writeDNSQuery(query: DnsQuery?) {}
        override fun writeGroups(groups: OutboundGroupIterator?) {}
        override fun writeLogs(logs: LogIterator?) {}
        override fun writeOutbounds(outbounds: OutboundGroupItemIterator?) {}
        override fun writeStatus(status: StatusMessage?) {}
    }

    /** Minimal CommandServerHandler for the throwaway scan server. */
    private class ScanServerHandler : CommandServerHandler {
        override fun serviceStop() {
            // The core asked to stop mid-scan: in-flight URL tests
            // will surface their own errors; nothing else to do.
            Log.w(TAG, "scan core requested stop")
        }

        override fun serviceReload() {}

        override fun getSystemProxyStatus(): SystemProxyStatus {
            val status = SystemProxyStatus()
            status.available = false
            status.enabled = false
            return status
        }

        override fun setSystemProxyEnabled(isEnabled: Boolean) {}

        override fun writeDebugMessage(message: String?) {
            Log.d("sing-box-scan", message ?: "")
        }

        override fun connectSSHAgent(): Int = -1

        override fun triggerNativeCrash() {
            Thread {
                Thread.sleep(200)
                throw RuntimeException("debug native crash")
            }.start()
        }
    }

    /**
     * PlatformInterface for the scan server: the same implementations
     * as [Cyber6VpnService] (they only touch Cyber6App statics and the
     * context), except the two VPN-only pieces:
     *  - [openTun] throws — scan configs have no tun inbound, so the
     *    core never calls it.
     *  - [autoDetectInterfaceControl] is a no-op: with no VPN tunnel
     *    up there is no routing loop to protect sockets from; the
     *    endpoints' sockets take the physical default route, guided
     *    by the default-interface monitor + auto_detect_interface.
     */
    private class ScanPlatform(private val ctx: Context) : PlatformInterface {

        override fun usePlatformAutoDetectInterfaceControl(): Boolean = true

        override fun autoDetectInterfaceControl(fd: Int) {
            // No-op by design (see class doc).
        }

        override fun openTun(options: TunOptions): Int =
            error("scan configs have no tun inbound")

        override fun startDefaultInterfaceMonitor(listener: InterfaceUpdateListener) {
            DefaultNetworkMonitor.setListener(listener)
        }

        override fun closeDefaultInterfaceMonitor(listener: InterfaceUpdateListener) {
            DefaultNetworkMonitor.setListener(null)
        }

        override fun getInterfaces(): NetworkInterfaceIterator {
            val networks = Cyber6App.connectivity.allNetworks
            val javaInterfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            val interfaces = mutableListOf<LibboxNetworkInterface>()
            for (network in networks) {
                val linkProperties = Cyber6App.connectivity.getLinkProperties(network) ?: continue
                val capabilities = Cyber6App.connectivity.getNetworkCapabilities(network) ?: continue
                val javaInterface = javaInterfaces.find { it.name == linkProperties.interfaceName } ?: continue
                val boxInterface = LibboxNetworkInterface()
                boxInterface.name = linkProperties.interfaceName
                boxInterface.dnsServer = StringArray(
                    linkProperties.dnsServers.mapNotNull { it.hostAddress }.iterator()
                )
                boxInterface.type = when {
                    capabilities.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) ->
                        Libbox.InterfaceTypeWIFI
                    capabilities.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) ->
                        Libbox.InterfaceTypeCellular
                    capabilities.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET) ->
                        Libbox.InterfaceTypeEthernet
                    else -> Libbox.InterfaceTypeOther
                }
                boxInterface.index = javaInterface.index
                runCatching { boxInterface.mtu = javaInterface.mtu }
                boxInterface.addresses = StringArray(
                    javaInterface.interfaceAddresses.map { scanPrefixOf(it) }.iterator()
                )
                var flags = 0
                if (capabilities.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                    flags = flags or OsConstants.IFF_UP or OsConstants.IFF_RUNNING
                }
                if (javaInterface.isLoopback) flags = flags or OsConstants.IFF_LOOPBACK
                if (javaInterface.isPointToPoint) flags = flags or OsConstants.IFF_POINTOPOINT
                if (javaInterface.supportsMulticast()) flags = flags or OsConstants.IFF_MULTICAST
                boxInterface.flags = flags
                boxInterface.metered =
                    !capabilities.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                interfaces.add(boxInterface)
            }
            return InterfaceArray(interfaces.iterator())
        }

        override fun findConnectionOwner(
            ipProtocol: Int,
            sourceAddress: String,
            sourcePort: Int,
            destinationAddress: String,
            destinationPort: Int
        ): ConnectionOwner {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                error("android: findConnectionOwner requires Android 10+")
            }
            val uid = Cyber6App.connectivity.getConnectionOwnerUid(
                ipProtocol,
                InetSocketAddress(sourceAddress, sourcePort),
                InetSocketAddress(destinationAddress, destinationPort)
            )
            if (uid == android.os.Process.INVALID_UID) error("android: connection owner not found")
            val owner = ConnectionOwner()
            owner.userId = uid
            val packages = ctx.packageManager.getPackagesForUid(uid)
            owner.userName = packages?.firstOrNull() ?: ""
            owner.setAndroidPackageNames(
                StringArray(packages?.toList()?.iterator() ?: emptyList<String>().iterator())
            )
            return owner
        }

        override fun localDNSTransport(): LocalDNSTransport = LocalResolver

        override fun readWIFIState(): WIFIState? {
            return try {
                @Suppress("DEPRECATION")
                val wifiInfo = Cyber6App.wifiManager.connectionInfo ?: return null
                var ssid = wifiInfo.ssid ?: return null
                if (ssid == "<unknown ssid>") return WIFIState("", "")
                if (ssid.startsWith("\"") && ssid.endsWith("\"")) {
                    ssid = ssid.substring(1, ssid.length - 1)
                }
                WIFIState(ssid, wifiInfo.bssid ?: "")
            } catch (e: Exception) {
                null
            }
        }

        override fun sendNotification(notification: LibboxNotification) {
            runCatching {
                val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                    nm.getNotificationChannel(ALERT_CHANNEL_ID) == null
                ) {
                    nm.createNotificationChannel(
                        NotificationChannel(ALERT_CHANNEL_ID, "Cyber6 alerts", NotificationManager.IMPORTANCE_HIGH)
                    )
                }
                val builder = Notification.Builder(ctx, ALERT_CHANNEL_ID)
                    .setContentTitle(notification.title)
                    .setContentText(notification.body)
                    .setSmallIcon(R.drawable.ic_stat_cyber6)
                    .setAutoCancel(true)
                nm.notify(notification.identifier, notification.typeID, builder.build())
            }
        }

        override fun cancelNotification(identifier: String, typeID: Int) {
            runCatching {
                (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                    .cancel(identifier, typeID)
            }
        }

        override fun includeAllNetworks(): Boolean = false

        override fun underNetworkExtension(): Boolean = false

        override fun clearDNSCache() {}

        override fun usePlatformShell(): Boolean = false

        override fun checkPlatformShell() {
            error("platform shell is not available in Cyber6")
        }

        override fun openShellSession(
            user: PlatformUser?,
            command: String?,
            environ: StringIterator?,
            term: String?,
            rows: Int,
            cols: Int
        ): ShellSession {
            error("platform shell is not supported in Cyber6")
        }

        override fun readSystemSSHHostKey(): String {
            error("not supported")
        }

        override fun lookupSFTPServer(): String {
            error("not supported")
        }

        override fun lookupUser(username: String?): PlatformUser {
            error("not supported")
        }

        override fun tailscaleHostname(): String =
            Settings.Global.getString(ctx.contentResolver, Settings.Global.DEVICE_NAME)
                ?.takeIf { it.isNotBlank() }
                ?: "${Build.MANUFACTURER} ${Build.MODEL}"

        override fun usePlatformBridge(): Boolean = false

        override fun createBridge(options: BridgeOptions?): BridgeSession {
            error("platform bridge is not supported in Cyber6")
        }

        override fun registerMyInterface(name: String?) {}

        override fun startNeighborMonitor(listener: NeighborUpdateListener?) {}

        override fun closeNeighborMonitor(listener: NeighborUpdateListener?) {}

        companion object {
            private const val ALERT_CHANNEL_ID = "cyber6_alerts"
        }
    }
}

private fun scanPrefixOf(addr: java.net.InterfaceAddress): String =
    if (addr.address is java.net.Inet6Address) {
        "${java.net.Inet6Address.getByAddress(addr.address.address).hostAddress}/${addr.networkPrefixLength}"
    } else {
        "${addr.address.hostAddress}/${addr.networkPrefixLength}"
    }
