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

/** Outcome of one profile's REAL ping test (v0.6). */
sealed interface PingOutcome {
    /** Measured delay in milliseconds (through the profile's own node). */
    data class Delay(val ms: Int) : PingOutcome
    /** The test ran (or was attempted) and failed; [reason] is honest. */
    data class Failed(val reason: String) : PingOutcome
    /** The test was not attempted; [reason] explains why. */
    data class Skipped(val reason: String) : PingOutcome
}

/**
 * Cyber6 v0.6 — REAL ping / delay test, v2rayNG-style.
 *
 * The measurement is the sing-box-lx core's own URL test, exposed by
 * libbox as `CommandClient.urlTestOutbound(tag, link, timeoutMs)`
 * (lx SPEC 014, Clash `/proxies/{name}/delay` semantics): the core
 * performs an HTTP request to [TEST_LINK] THROUGH the named outbound
 * and returns the delay, with the application-level error in the
 * result struct (`Delay` is valid iff `Error == ""`). It is NOT an
 * ICMP ping and NOT a bare TCP connect to the server: DNS, handshake,
 * transport and the HTTP round trip through the node are all included.
 *
 * v0.9.4: the ping test is a V2Ray-family feature ONLY — WireGuard /
 * AmneziaWG / WARP profiles are never tested (user directive). The
 * UI offers them no Ping / Test-all action, and
 * [ConfigBuilder.buildBatchTestConfig] excludes them from the batch
 * config entirely, so a WG profile passed here by mistake simply
 * ends up [PingOutcome.Skipped] in standalone mode, unmeasured.
 *
 * Two modes, chosen by the VPN state so a test never disturbs a live
 * connection:
 *  - **Disconnected** (the normal case): a throwaway CommandServer is
 *    started in-process with ONE combined TUN-less batch config
 *    holding every target at once ([ConfigBuilder.buildBatchTestConfig]
 *    — each node retagged, DNS detoured via the node itself), and a
 *    worker pool measures the nodes CONCURRENTLY through that
 *    single core instance (v0.9.2; the v0.6 design reloaded the
 *    whole core per profile, serially, and was slow). v1.5.1:
 *    the pool is sized to the list — one worker per profile,
 *    bounded at [PingPool.MAX_WORKERS] (32) — so a subscription
 *    list's probes are all in flight at once instead of four at
 *    a time, and each result is reported the moment it lands.
 *    If the batch config itself fails to start, the tester falls
 *    back to the original per-profile reload loop
 *    ([ConfigBuilder.buildTestConfig]).
 *  - **Connected**: the running config contains only the connected
 *    profile (tag "proxy"), so only that profile is measured —
 *    through the LIVE core via a CommandClient on the existing
 *    command socket. Other profiles are reported [PingOutcome.Skipped]
 *    with the reason, never by touching the running service.
 *
 * Why the pool is safe: libbox hosts exactly ONE service instance
 * per process — the batch config IS that instance, and no second
 * core is ever started. The core's URL test is built for this: it
 * measures one node synchronously and statelessly per call (lx
 * SPEC 014: "Mass-pinging N nodes is the caller's job (a worker
 * pool)"), each call parented to its own call context (SPEC 015),
 * so concurrent tests on distinct nodes neither share state nor
 * block each other. Each worker uses its OWN CommandClient
 * connection; [cancel] disconnects the pool's clients, which is the
 * core's documented mass-cancel lever (dropping the connection
 * aborts that client's in-flight test at its dial, nothing else).
 *
 * Cancellation: [cancel] stops the run; an in-flight test is also
 * bounded by [TIMEOUT_MS].
 */
object PingTester {
    private const val TAG = "PingTester"
    const val TEST_LINK = "https://www.gstatic.com/generate_204"

    /**
     * Per-probe timeout, milliseconds (the libbox URL-test
     * argument IS milliseconds — unlike libXray's, which is
     * seconds; see XrayPing). v1.5.1: 2 s — a node slower than
     * that is dead for practical purposes and is recorded as a
     * failed/timed-out probe, honestly, instead of holding the
     * whole list hostage.
     */
    const val TIMEOUT_MS = 2000
    private const val PROXY_TAG = "proxy"

    private val running = AtomicBoolean(false)
    @Volatile private var cancelled = false

    /** Live pool clients (standalone batch only), for mass-cancel. */
    private val poolClients = mutableListOf<CommandClient>()

    val isRunning: Boolean get() = running.get()

    fun cancel() {
        cancelled = true
        val clients = synchronized(poolClients) { poolClients.toList() }
        clients.forEach { runCatching { it.disconnect() } }
    }

    /**
     * Test [targets] on a worker thread (concurrently in standalone
     * mode — see class doc). [liveProfileId] is the id of the
     * profile the running tunnel was started with (only meaningful
     * when the core is STARTED; -1 = unknown). Callbacks fire on
     * worker threads — post to the UI as needed.
     */
    fun testAll(
        context: Context,
        targets: List<Profile>,
        liveProfileId: Long,
        onResult: (Profile, PingOutcome) -> Unit,
        onDone: () -> Unit
    ) {
        if (!running.compareAndSet(false, true)) {
            targets.forEach {
                onResult(it, PingOutcome.Skipped("Another ping test is already running"))
            }
            onDone()
            return
        }
        cancelled = false
        val appCtx = context.applicationContext
        Thread {
            try {
                when (CoreState.status) {
                    CoreState.Status.STARTED ->
                        // v1.6.0: never measure through a wrong
                        // engine. A live Xray/MASQUE tunnel has no
                        // sing-box command socket to measure
                        // through — HY2/TUIC targets are honestly
                        // skipped, not failed against a dead socket.
                        if (CoreState.engine != CoreEngine.SINGBOX) {
                            targets.forEach {
                                onResult(
                                    it, PingOutcome.Skipped(
                                        PingPartition.SINGBOX_WRONG_ENGINE_REASON
                                    )
                                )
                            }
                        } else {
                            testLive(appCtx, targets, liveProfileId, onResult)
                        }
                    CoreState.Status.STARTING, CoreState.Status.STOPPING ->
                        targets.forEach {
                            onResult(it, PingOutcome.Skipped("Core is busy — try again in a moment"))
                        }
                    else -> testStandalone(appCtx, targets, onResult)
                }
            } catch (e: Exception) {
                Log.e(TAG, "ping run failed", e)
                targets.forEach {
                    onResult(it, PingOutcome.Failed("Ping test failed: ${e.message}"))
                }
            } finally {
                running.set(false)
                onDone()
            }
        }.start()
    }

    // ---------- live mode (VPN connected) ----------

    private fun testLive(
        ctx: Context,
        targets: List<Profile>,
        liveProfileId: Long,
        onResult: (Profile, PingOutcome) -> Unit
    ) {
        val client = newClient()
        // Registered for cancel(): disconnecting the client is
        // the lever that bounds a hung connect/url-test (the
        // v1.6.0 live-measurement watchdog relies on it).
        synchronized(poolClients) { poolClients.add(client) }
        try {
            client.connect()
            for (p in targets) {
                if (cancelled) break
                // Only the live, ping-testable profile is ever
                // measured through the live core (HY2/TUIC since
                // v1.6.0; a live WG profile has no ping concept).
                if (p.id == liveProfileId && ConfigBuilder.isPingTestable(p.badge)) {
                    onResult(p, urlTest(client, PROXY_TAG))
                } else {
                    onResult(
                        p, PingOutcome.Skipped(
                            PingPartition.SINGBOX_OTHER_PROFILE_REASON
                        )
                    )
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "live ping connect failed", e)
            targets.forEach {
                onResult(it, PingOutcome.Failed("Could not reach the running core: ${e.message}"))
            }
        } finally {
            synchronized(poolClients) { poolClients.remove(client) }
            runCatching { client.disconnect() }
        }
    }

    // ---------- standalone mode (VPN disconnected) ----------

    private fun testStandalone(
        ctx: Context,
        targets: List<Profile>,
        onResult: (Profile, PingOutcome) -> Unit
    ) {
        // Re-check inside the worker: if the user hit Connect while the
        // run was being set up, the VPN service now owns the command
        // socket and a second server must not be started.
        if (CoreState.isActive) {
            targets.forEach {
                onResult(it, PingOutcome.Skipped("Core is busy — try again in a moment"))
            }
            return
        }
        Cyber6App.ensureSetup()
        DefaultNetworkMonitor.start()
        val server = CommandServer(TestServerHandler(), TestPlatform(ctx))
        val reported = Collections.synchronizedSet(mutableSetOf<Long>())
        fun report(p: Profile, outcome: PingOutcome) {
            if (reported.add(p.id)) onResult(p, outcome)
        }
        try {
            server.start()
            // v0.9.2 fast path: ONE combined config with every target
            // as its own node, started ONCE, measured concurrently.
            val batch = ConfigBuilder.buildBatchTestConfig(
                targets.map { ConfigBuilder.BatchNode(it.id, it.badge, it.raw) }
            )
            // Conversion failures are per-profile facts, reported at
            // once — they are not batch failures.
            for (p in targets) {
                batch.errors[p.id]?.let { report(p, PingOutcome.Failed(it)) }
            }
            val valid = targets.filter { it.id in batch.tags }
            if (valid.isNotEmpty() && !cancelled) {
                val batchStarted = try {
                    server.startOrReloadService(batch.json!!, OverrideOptions())
                    true
                } catch (e: Exception) {
                    Log.w(
                        TAG,
                        "batch test config failed to start (${e.message}); " +
                            "falling back to per-profile reloads"
                    )
                    false
                }
                if (batchStarted) {
                    runPool(valid, batch.tags, ::report)
                } else if (!cancelled) {
                    // One bad node (e.g. a duplicate listen port) can
                    // sink the combined start; the v0.6 loop isolates
                    // failures per profile, so it is the safe fallback.
                    testSequential(server, valid, ::report)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "standalone ping setup failed", e)
            targets.filter { it.id !in reported }.forEach {
                report(it, PingOutcome.Failed("Ping test failed: ${e.message}"))
            }
        } finally {
            // Anything never measured (cancelled before its turn, or a
            // worker died early) is a skip, not a failure — the UI
            // keeps whatever result the profile already had.
            targets.filter { it.id !in reported }.forEach {
                report(it, PingOutcome.Skipped("Ping test did not run for this profile"))
            }
            runCatching { server.closeService() }
            runCatching { server.close() }
            DefaultNetworkMonitor.stop()
        }
    }

    /**
     * Concurrent batch measurement over the already-started batch
     * service: [PingPool.workerCount] workers (one per profile,
     * bounded at [PingPool.MAX_WORKERS]), each with its OWN
     * CommandClient, pull profiles from a shared queue and
     * URL-test each node's tag; every result is reported as soon
     * as its probe returns. Blocks until every worker has
     * drained the queue (or the run is cancelled — [cancel]
     * disconnects the pool clients, aborting in-flight tests,
     * and the workers exit).
     */
    private fun runPool(
        valid: List<Profile>,
        tags: Map<Long, String>,
        report: (Profile, PingOutcome) -> Unit
    ) {
        val next = AtomicInteger(0)
        val workers = (1..PingPool.workerCount(valid.size)).map {
            Thread {
                val client = newClient()
                synchronized(poolClients) { poolClients.add(client) }
                try {
                    client.connect()
                    while (!cancelled) {
                        val i = next.getAndIncrement()
                        if (i >= valid.size) break
                        val p = valid[i]
                        val tag = tags[p.id] ?: continue
                        val outcome = urlTest(client, tag)
                        // A cancel may have disconnected this client
                        // mid-test; whatever came back is not a
                        // measurement, so it is not reported.
                        if (cancelled) break
                        report(p, outcome)
                    }
                } catch (e: Exception) {
                    // Connect failure (or the cancel disconnect): the
                    // unmeasured remainder is swept up as Skipped by
                    // the caller; other workers are unaffected.
                    Log.w(TAG, "ping worker stopped: ${e.message}")
                } finally {
                    synchronized(poolClients) { poolClients.remove(client) }
                    runCatching { client.disconnect() }
                }
            }
        }
        workers.forEach { it.start() }
        workers.forEach { it.join() }
    }

    /**
     * v0.6 fallback path: one throwaway config per profile, reloaded
     * into the same test server one at a time, sequentially. Slow
     * (a full core start per profile) but isolates a profile whose
     * config would sink the combined batch start.
     */
    private fun testSequential(
        server: CommandServer,
        targets: List<Profile>,
        report: (Profile, PingOutcome) -> Unit
    ) {
        var client: CommandClient? = null
        try {
            val c = newClient()
            client = c
            c.connect()
            for (p in targets) {
                if (cancelled) break
                when (val cfg = ConfigBuilder.buildTestConfig(p.badge, p.raw)) {
                    is ConfigBuilder.BuildResult.Err -> report(p, PingOutcome.Failed(cfg.message))
                    is ConfigBuilder.BuildResult.Ok -> {
                        try {
                            server.startOrReloadService(cfg.json, OverrideOptions())
                            report(p, urlTest(c, PROXY_TAG))
                        } catch (e: Exception) {
                            report(p, PingOutcome.Failed(e.message ?: "core failed to start for this profile"))
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "sequential ping failed", e)
            targets.forEach {
                report(it, PingOutcome.Failed("Ping test failed: ${e.message}"))
            }
        } finally {
            runCatching { client?.disconnect() }
        }
    }

    // ---------- shared ----------

    private fun newClient(): CommandClient =
        Libbox.newCommandClient(NoopClientHandler, CommandClientOptions())

    private fun urlTest(client: CommandClient, tag: String): PingOutcome = try {
        val r = client.urlTestOutbound(tag, TEST_LINK, TIMEOUT_MS)
        val err = r.error
        if (err.isNullOrEmpty()) PingOutcome.Delay(r.delay)
        else PingOutcome.Failed(err)
    } catch (e: Exception) {
        PingOutcome.Failed(e.message ?: "url test failed")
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

    /** Minimal CommandServerHandler for the throwaway test server. */
    private class TestServerHandler : CommandServerHandler {
        override fun serviceStop() {
            // The core asked to stop mid-test: the in-flight URL test
            // will surface its own error; nothing else to do.
            Log.w(TAG, "test core requested stop")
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
            Log.d("sing-box-test", message ?: "")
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
     * PlatformInterface for the test server: the same implementations
     * as [Cyber6VpnService] (they only touch Cyber6App statics and the
     * context), except the two VPN-only pieces:
     *  - [openTun] throws — test configs have no tun inbound, so the
     *    core never calls it.
     *  - [autoDetectInterfaceControl] is a no-op: with no VPN tunnel
     *    up there is no routing loop to protect sockets from; outbound
     *    sockets take the physical default route, guided by the
     *    default-interface monitor + auto_detect_interface.
     */
    private class TestPlatform(private val ctx: Context) : PlatformInterface {

        override fun usePlatformAutoDetectInterfaceControl(): Boolean = true

        override fun autoDetectInterfaceControl(fd: Int) {
            // No-op by design (see class doc).
        }

        override fun openTun(options: TunOptions): Int =
            error("ping test configs have no tun inbound")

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
                    javaInterface.interfaceAddresses.map { prefixOf(it) }.iterator()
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

private fun prefixOf(addr: java.net.InterfaceAddress): String =
    if (addr.address is java.net.Inet6Address) {
        "${java.net.Inet6Address.getByAddress(addr.address.address).hostAddress}/${addr.networkPrefixLength}"
    } else {
        "${addr.address.hostAddress}/${addr.networkPrefixLength}"
    }
