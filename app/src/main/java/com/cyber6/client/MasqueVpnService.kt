package com.cyber6.client

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager.NameNotFoundException
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.net.IpPrefix
import android.net.Network
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.util.Log
import masque.masquelib.Masquelib
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Cyber6 v1.1 — the MASQUE engine's VPN service.
 *
 * Runs in the `:masque` process: masquelib embeds its own Go
 * runtime and the one-runtime-per-process rule (core/MASQUE.md
 * §5) keeps it apart from libbox (main process) and libXray
 * (`:xray`). Runtime loading follows the [EngineProcess] scheme.
 * State reaches the UI through [MasqueBridge] (state file +
 * broadcasts); this class references NO other core's classes.
 *
 * The TUN pattern mirrors the Xray service's: WE build the
 * tunnel (VpnService.Builder — the profile's ASSIGNED addresses,
 * full routes, the per-app include/exclude lists, MTU 1280) and
 * hand the fd to masquelib, which duplicates it and runs the
 * vendored usque tunnel supervisor on it.
 *
 * v1.1.3: there is NO socket-protect hook anymore. The Builder
 * ALWAYS excludes this app's own package from the TUN, so every
 * socket the :masque process opens (the MASQUE endpoint
 * connections included) bypasses the tunnel by Android UID
 * routing — masquelib needs no protect() callback, and the
 * gomobile Seq proxy bridge (the v1.1–v1.1.2 prime suspect) is
 * out of the MASQUE path entirely: only strings/ints cross into
 * Go now. DNS servers are Cloudflare's public resolvers, reached
 * through the tunnel itself (the MASQUE client has no built-in
 * DNS proxy, unlike sing-box's virtual DNS — packets to 1.1.1.1
 * simply flow through CONNECT-IP).
 *
 * v1.1.3: the start worker also writes a stage marker
 * (MasqueBridge STAGE_*) synchronously at each connect step, so
 * if this process dies natively mid-step the main process can
 * name the step from the surviving marker.
 *
 * Stats are honest: masquelib counts TUN-side bytes in its
 * pump; this service copies them into the bridge stats file
 * ~1/s and the hero renders them. There is no log feed, so the
 * hero's LOG column shows "—" for MASQUE sessions.
 */
class MasqueVpnService : VpnService() {

    companion object {
        private const val TAG = "MasqueVpnService"
        const val ACTION_START = "com.cyber6.client.action.MASQUE_START"
        const val ACTION_STOP = "com.cyber6.client.action.MASQUE_STOP"
        const val ACTION_PAUSE = "com.cyber6.client.action.MASQUE_PAUSE"
        const val ACTION_RESUME = "com.cyber6.client.action.MASQUE_RESUME"
        const val ACTION_LOCATION = "com.cyber6.client.action.MASQUE_LOCATION"
        const val ACTION_DISMISS_PAUSED =
            "com.cyber6.client.action.MASQUE_DISMISS_PAUSED"
        const val CONFIG_FILE = "active-config-masque.json"

        const val EXTRA_NAME = "profile_name"
        const val EXTRA_ID = "profile_id"
        const val EXTRA_INCLUDE = "include_packages"
        const val EXTRA_EXCLUDE = "exclude_packages"
        // v1.2: Iran mode for THIS start (set by MainActivity from
        // FeatureStore — this process never reads the setting
        // from its own SharedPreferences cache).
        const val EXTRA_IRAN_MODE = "iran_mode"
        // v1.7.0: custom routing settings JSON for THIS start
        // (same main-process rule as Iran mode). Only DIRECT /
        // PROXY IP rules can be expressed as TUN routes on this
        // engine — see CustomRouting.
        const val EXTRA_CUSTOM_ROUTING = "custom_routing"

        private const val CHANNEL_ID = "cyber6_vpn"
        private const val NOTIFICATION_ID = 1001

        /** Mirrors masquelib.TunMTU (the Go packet-pool size). */
        const val TUN_MTU = 1280

        /**
         * v1.1.2: hard cap on the INITIAL connect, enforced by
         * the service itself (armConnectDeadline). masquelib's
         * own first-handshake wait is 30 s; this envelope adds
         * room for the establish() in front of it. Supervisor
         * reconnects may retry forever only AFTER a first
         * successful connect — an initial attempt that never
         * comes up dies here.
         */
        const val CONNECT_DEADLINE_MS = 35_000L
    }

    @Volatile private var tunFd: ParcelFileDescriptor? = null
    @Volatile private var profileName: String = ""
    @Volatile private var profileId: Long = -1L
    // v1.2: Iran mode for the current start (intent extra; see
    // buildTunnel for how it becomes complement routes).
    @Volatile private var iranMode: Boolean = false
    @Volatile private var customRouting: CustomRoutingSettings =
        CustomRoutingSettings()
    @Volatile private var startedAt: Long = 0L
    // v1.9.3: notification Pause/Resume + location line.
    @Volatile private var paused = false
    // v3.0.5: once stopping/destroyed, never re-post the
    // notification (MIUI kept the re-posted one after close).
    @Volatile private var notifAlive = false
    @Volatile private var notifLocation: String? = null
    @Volatile private var notifText: String = "Connecting…"
    @Volatile private var notifSpeedLine: String? = null
    private var lastSpeedUp = -1L
    private var lastSpeedDown = -1L
    private var lastSpeedAt = 0L
    @Volatile private var lastInclude: List<String>? = null
    @Volatile private var lastExclude: List<String>? = null
    @Volatile private var loadError: String? = null
    // v1.1.3: the attempt's current stage marker (mirrored to the
    // bridge state file at each step; the deadline thread reads
    // it to name the step a torn-down attempt died at).
    @Volatile private var currentStage: String = MasqueBridge.STAGE_NONE
    // v1.1.2: true once the start worker has left its try/catch
    // (success is visible via startedAt; this covers the error
    // exits). The connect deadline reads it to tell a WEDGED
    // worker (stuck in a native call — process must be killed)
    // from a merely slow one.
    @Volatile private var startSettled = false
    private val starting = AtomicBoolean(false)
    private val stopping = AtomicBoolean(false)
    private val heartbeatArmed = AtomicBoolean(false)

    /** v3.0.7: user removed the task -> stop (Pause exempt). */
    private fun armHeartbeat() {
        TaskGuardService.start(this)
        if (heartbeatArmed.compareAndSet(false, true)) {
            TaskHeartbeat.watch(this, heartbeatArmed, "masque") {
                onTaskGone()
            }
        }
    }

    private fun onTaskGone() {
        // v3.1.0: recents clear stops the tunnel only on
        // Xiaomi; Samsung/other OEMs keep the VPN up.
        if (!TaskRemovalPolicy.stopOnTaskRemoval()) {
            TaskDiag.log(this,
                "masque task gone: ignored on this OEM, VPN stays")
            return
        }
        if (paused) {
            TaskDiag.log(this, "masque task gone: paused, keeping")
            return
        }
        ExternalState.markIntentionalStop(this)
        disarmHeartbeat()
        notifAlive = false
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        VpnNotification.cancelAllStale(this)
        stopMasque()
    }

    private fun disarmHeartbeat() {
        heartbeatArmed.set(false)
        TaskGuardService.stop(this)
    }
    @Volatile private var statsRunning = false

    override fun onCreate() {
        super.onCreate()
        // Load the MASQUE runtime BEFORE any masquelib class is
        // touched (core/MASQUE.md §5). A linkage failure is kept
        // and reported as the connect error on start — loudly,
        // never as a hang.
        //
        // v1.1.1: onCreate does NOTHING ELSE (in v1.1 it also
        // installed the socket protector here — the first
        // gomobile Seq-PROXY-bridge call in this process — and
        // the attempt died exactly there, before any report:
        // core/MASQUE.md §8). v1.1.3 removes the protector from
        // the design entirely (UID self-exclusion in buildTunnel
        // instead), so onCreate is back to just the runtime load.
        try {
            EngineProcess.loadMasqueRuntime()
        } catch (e: Throwable) {
            loadError = "MASQUE engine failed to load: ${e.message}"
            Log.e(TAG, "runtime load failed", e)
        }
    }

    override fun onBind(intent: Intent): IBinder? = super.onBind(intent)

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                ExternalState.markIntentionalStop(this)
                disarmHeartbeat()
                if (paused) dismissPaused(startId) else stopMasque()
                return START_NOT_STICKY
            }
            ACTION_PAUSE -> {
                ExternalState.markIntentionalStop(this)
                if (!paused) stopMasque(pause = true)
                return START_NOT_STICKY
            }
            ACTION_RESUME -> {
                if (paused) {
                    paused = false
                    ExternalState.setPaused(this, false)
                    notifLocation = null
                    armHeartbeat()
                    startForegroundWithNotification("Connecting to $profileName…")
                    startMasque(lastInclude, lastExclude)
                }
                return START_NOT_STICKY
            }
            ACTION_LOCATION -> {
                notifLocation = intent.getStringExtra(
                    VpnNotification.EXTRA_LOCATION
                )
                if (!paused) updateNotification(notifText)
                return START_NOT_STICKY
            }
            ACTION_DISMISS_PAUSED -> {
                if (paused) dismissPaused(startId)
                return START_NOT_STICKY
            }
        }
        armHeartbeat()
        paused = false
        ExternalState.setPaused(this, false)
        notifLocation = null
        profileName = intent?.getStringExtra(EXTRA_NAME) ?: ""
        profileId = intent?.getLongExtra(EXTRA_ID, -1L) ?: -1L
        iranMode = intent?.getBooleanExtra(EXTRA_IRAN_MODE, false) ?: false
        customRouting = CustomRouting.decodeString(
            intent?.getStringExtra(EXTRA_CUSTOM_ROUTING)
        )
        val include = intent?.getStringArrayExtra(EXTRA_INCLUDE)?.toList()
        val exclude = intent?.getStringArrayExtra(EXTRA_EXCLUDE)?.toList()
        lastInclude = include
        lastExclude = exclude
        startForegroundWithNotification("Connecting to $profileName…")
        startMasque(include, exclude)
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        TaskDiag.log(this, "masque onTaskRemoved paused=$paused")
        onTaskGone()
        super.onTaskRemoved(rootIntent)
    }

    override fun onRevoke() {
        stopMasque()
        super.onRevoke()
    }

    override fun onDestroy() {
        statsRunning = false
        if (!paused) {
            notifAlive = false
            ExternalState.markDisconnected(this)
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            runCatching { notificationManager().cancel(NOTIFICATION_ID) }
            VpnNotification.cancelAllStale(this)
        }
        runCatching { Masquelib.stop() }
        runCatching { tunFd?.close() }
        tunFd = null
        super.onDestroy()
    }

    // ---------- lifecycle ----------

    /** Advance the attempt's stage marker (bridge file + local). */
    private fun markStage(stage: String) {
        currentStage = stage
        runCatching { MasqueBridge.markStage(this, stage) }
    }

    private fun startMasque(include: List<String>?, exclude: List<String>?) {
        if (!starting.compareAndSet(false, true)) return
        // v1.1.3 stage marker 1/5: the service process is alive
        // and the attempt has begun. Every report/marker from
        // here is written synchronously (MasqueBridge writeSync),
        // so if this process dies natively at a later step, the
        // main process reads the LAST marker and names the step.
        currentStage = MasqueBridge.STAGE_SERVICE_STARTED
        MasqueBridge.clearLog(this)
        MasqueBridge.appendLog(this, "start: profile=$profileName iranMode=$iranMode")
        report(MasqueBridge.ST_STARTING)
        startSettled = false
        // v1.1.2: the connect deadline is armed FIRST, before any
        // Go call — it is the service's own guarantee that an
        // initial connect can never spin forever (see
        // runConnectDeadline + core/MASQUE.md §9).
        armConnectDeadline()
        Thread {
            try {
                loadError?.let { throw IllegalStateException(it) }

                val content = File(filesDir, CONFIG_FILE).readText()
                if (content.isBlank()) throw IllegalStateException("Empty MASQUE configuration")
                val info = MasqueProfile.parse(content)
                    ?: throw IllegalStateException("MASQUE profile is not valid registration JSON")

                // 1) v1.1.2 ORDER FIX: establish OUR tunnel FIRST
                // — before ANY masquelib call. In v1.1.1 the
                // worker called Masquelib.setProtector (the first
                // gomobile Seq-PROXY-bridge call in this process)
                // BEFORE buildTunnel; on the user's device that
                // call never returned, so establish() was never
                // reached: no VPN key icon, no error, an endless
                // CONNECTING (core/MASQUE.md §9). v1.1.3 deletes
                // the protector entirely — buildTunnel excludes
                // our own package from the TUN, so masquelib's
                // sockets bypass it by UID routing and no Java
                // object ever crosses into Go. Parsing above is
                // pure Kotlin; from here the Android side of the
                // VPN is fully up before Go is touched.
                val pfd = buildTunnel(info, include, exclude)
                    ?: throw IllegalStateException("Could not establish the VPN tunnel")
                tunFd = pfd
                MasqueBridge.appendLog(
                    this,
                    "tun established: fd=${pfd.fd} ipv4=${info.ipv4} " +
                        "ipv6=${info.ipv6} include=${include?.size} " +
                        "exclude=${exclude?.size}"
                )
                // v1.1.3 stage marker 2/5.
                markStage(MasqueBridge.STAGE_TUN_ESTABLISHED)

                // 2) Only now touch the core: clear any stale
                // tunnel, then hand over the fd. start() blocks
                // on THIS worker thread until the first
                // CONNECT-IP handshake completes (masquelib caps
                // that wait at 30 s and throws the core's real
                // error — and the deadline below bounds even a
                // native wedge).
                if (Masquelib.isRunning()) Masquelib.stop()
                // v1.1.3 stage marker 3/5: the last thing written
                // before the blocking Go call — if the process
                // dies inside start(), this is the marker that
                // survives.
                markStage(MasqueBridge.STAGE_GO_START_CALLED)
                Masquelib.start(content, pfd.fd.toLong())
                // v1.1.3 stage marker 4/5: start() returned
                // without throwing (its error slot is checked by
                // the deadline path when it does throw).
                markStage(MasqueBridge.STAGE_GO_START_RETURNED)
                MasqueBridge.appendLog(this, "handshake ok")
                // v1.9.7: a Connected report must mean the SYSTEM
                // VPN is actually up (user: connected but no VPN
                // key icon, COUNTRY still Iran). Verify a
                // TRANSPORT_VPN network exists; if not, fail
                // honestly instead of showing a fake Connected.
                // v2.0.7 user rule: no Connected until the VPN
                // key icon is up. The icon tracks the VPN
                // becoming the DEFAULT network, which lags the
                // handshake by ~2 s in Iran mode — so wait for
                // activeNetwork to be the VPN (cap 10 s).
                // ONLY_SELECTED per-app mode is exempt: there
                // the system default stays physical by design.
                val cm = Cyber6App.connectivity
                val waitStart = System.currentTimeMillis()
                var vpnUp = false
                var vpnDefault = include != null
                repeat(50) {
                    vpnUp = cm.allNetworks.any { network ->
                        cm.getNetworkCapabilities(network)
                            ?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
                    }
                    if (!vpnDefault) {
                        val active = runCatching { cm.activeNetwork }
                            .getOrNull()
                        vpnDefault = active != null &&
                            cm.getNetworkCapabilities(active)
                                ?.hasTransport(
                                    NetworkCapabilities.TRANSPORT_VPN
                                ) == true
                    }
                    if (vpnUp && vpnDefault) return@repeat
                    Thread.sleep(200)
                }
                MasqueBridge.appendLog(
                    this,
                    "system vpn present=$vpnUp default=$vpnDefault " +
                        "waitedMs=${System.currentTimeMillis() - waitStart}"
                )
                // v2.0.9: repeated revalidation nudges + a
                // validated-status log line, so a stale failed
                // probe does not leave an exclamation mark.
                if (vpnUp && vpnDefault && include == null) {
                    Thread {
                        // v2.2.1 diagnostic: run the same kind of
                        // probe Android validation runs, bound to
                        // the VPN network, and log where it breaks.
                        runCatching {
                            val net = cm.activeNetwork
                            if (net != null) {
                                val caps = cm.getNetworkCapabilities(net)
                                val lp = cm.getLinkProperties(net)
                                MasqueBridge.appendLog(
                                    this@MasqueVpnService,
                                    "probe caps internet=" +
                                        (caps?.hasCapability(
                                            NetworkCapabilities.NET_CAPABILITY_INTERNET
                                        ) == true) +
                                        " validated=" +
                                        (caps?.hasCapability(
                                            NetworkCapabilities.NET_CAPABILITY_VALIDATED
                                        ) == true) +
                                        " privateDns=" +
                                        (lp?.isPrivateDnsActive == true) +
                                        " dns=" + (lp?.dnsServers?.joinToString(",") {
                                            it.hostAddress ?: "?"
                                        } ?: "-") +
                                        " routes=" + (lp?.routes?.size ?: -1)
                                )
                                for (host in listOf(
                                    "www.google.com",
                                    "connectivitycheck.samsung.com",
                                    "clients3.google.com"
                                )) {
                                    runCatching {
                                        val a = net.getAllByName(host)
                                        MasqueBridge.appendLog(
                                            this@MasqueVpnService,
                                            "probe host " + host + "=" +
                                                a.joinToString(",") {
                                                    it.hostAddress ?: "?"
                                                }
                                        )
                                    }.onFailure {
                                        MasqueBridge.appendLog(
                                            this@MasqueVpnService,
                                            "probe host " + host + " fail " +
                                                it.javaClass.simpleName
                                        )
                                    }
                                }
                                val addrs = net.getAllByName(
                                    "connectivitycheck.gstatic.com"
                                )
                                MasqueBridge.appendLog(
                                    this@MasqueVpnService,
                                    "probe dns=" + addrs.joinToString(",") {
                                        it.hostAddress ?: "?"
                                    }
                                )
                                for (addr in addrs) {
                                    val t0 = System.currentTimeMillis()
                                    runCatching {
                                        val sock = net.socketFactory.createSocket()
                                        sock.connect(
                                            java.net.InetSocketAddress(addr, 80),
                                            5000
                                        )
                                        sock.soTimeout = 5000
                                        sock.getOutputStream().write(
                                            ("GET /generate_204 HTTP/1.1\r\n" +
                                                "Host: connectivitycheck.gstatic.com\r\n" +
                                                "Connection: close\r\n\r\n")
                                                .toByteArray()
                                        )
                                        val status = sock.getInputStream()
                                            .bufferedReader().readLine() ?: "none"
                                        sock.close()
                                        MasqueBridge.appendLog(
                                            this@MasqueVpnService,
                                            "probe http " + addr.hostAddress +
                                                " " + status
                                        )
                                        MasqueBridge.appendLog(
                                            this@MasqueVpnService,
                                            "probe tcp " + addr.hostAddress +
                                                " ok " +
                                                (System.currentTimeMillis() - t0) + "ms"
                                        )
                                    }.onFailure {
                                        MasqueBridge.appendLog(
                                            this@MasqueVpnService,
                                            "probe tcp " + addr.hostAddress +
                                                " fail " +
                                                it.javaClass.simpleName +
                                                ": " + it.message
                                        )
                                    }
                                }
                            }
                        }.onFailure {
                            MasqueBridge.appendLog(
                                this@MasqueVpnService,
                                "probe error=" + it.javaClass.simpleName +
                                    ": " + it.message
                            )
                        }
                        for (delayMs in longArrayOf(0, 2000, 3000, 5000, 10000, 15000)) {
                            if (delayMs > 0) Thread.sleep(delayMs)
                            runCatching {
                                val active = cm.activeNetwork
                                if (active != null) {
                                    if (delayMs == 0L) {
                                        runCatching {
                                            setUnderlyingNetworks(null)
                                            Thread.sleep(500)
                                            physicalNetwork()?.let {
                                                setUnderlyingNetworks(
                                                    arrayOf(it.first)
                                                )
                                            }
                                        }
                                    }
                                    cm.reportNetworkConnectivity(active, false)
                                    val validated = cm
                                        .getNetworkCapabilities(active)
                                        ?.hasCapability(
                                            NetworkCapabilities
                                                .NET_CAPABILITY_VALIDATED
                                        ) == true
                                    MasqueBridge.appendLog(
                                        this@MasqueVpnService,
                                        "vpn validated=$validated"
                                    )
                                }
                            }
                        }
                    }.start()
                }
                if (!vpnUp || !vpnDefault) {
                    throw IllegalStateException(
                        "System VPN did not come up (present=$vpnUp " +
                            "default=$vpnDefault) — tunnel not active"
                    )
                }

                startedAt = System.currentTimeMillis()
                // v1.1.3 stage marker 5/5 rides the STARTED report.
                currentStage = MasqueBridge.STAGE_TUNNEL_UP
                report(MasqueBridge.ST_STARTED)
                updateNotification("Connected — $profileName")
                startStatsLoop()
            } catch (e: Throwable) {
                // v1.1.3: Throwable, not Exception — a linkage
                // Error from a masquelib call must become an
                // ST_ERROR report (with the stage it died at),
                // not a silently dead worker thread.
                Log.e(TAG, "start failed at stage $currentStage", e)
                cleanupAfterFailedStart()
                report(MasqueBridge.ST_ERROR, e.message)
                stopSelf()
            } finally {
                startSettled = true
                starting.set(false)
            }
        }.start()
    }

    /**
     * v1.1.2 — the service-side connect deadline: if the tunnel
     * is not STARTED within [CONNECT_DEADLINE_MS] of the attempt's
     * start, the attempt is torn down HERE — Go stopped, TUN
     * closed, ST_ERROR reported with the core's last concrete
     * error ([Masquelib.lastError]) or, when the core never got
     * far enough to have one, the stage that timed out — and the
     * service stops itself. This thread is deliberately
     * independent of the start worker: the v1.1.1 failure was a
     * worker wedged inside a native call, where no Kotlin
     * try/catch on that thread can ever run. When the worker IS
     * wedged (not settled by the deadline), the :masque process
     * is killed after the report so the next attempt starts
     * against a clean runtime instead of a deadlocked one.
     */
    private fun armConnectDeadline() {
        Thread {
            try {
                Thread.sleep(CONNECT_DEADLINE_MS)
            } catch (e: InterruptedException) {
                return@Thread
            }
            if (startedAt > 0L || startSettled || stopping.get()) return@Thread
            Log.e(TAG, "connect deadline fired — tearing the attempt down")
            // Ask the core for its last error on a scratch thread
            // with a short latch: if the runtime is wedged, this
            // read may never return, and the deadline must not
            // hang with it.
            val errRef = java.util.concurrent.atomic.AtomicReference<String?>(null)
            val latch = java.util.concurrent.CountDownLatch(1)
            Thread {
                errRef.set(runCatching { Masquelib.lastError() }.getOrNull())
                runCatching { Masquelib.stop() }
                latch.countDown()
            }.start()
            runCatching { latch.await(2, java.util.concurrent.TimeUnit.SECONDS) }
            val coreErr = errRef.get()?.ifBlank { null }
            runCatching { tunFd?.close() }
            tunFd = null
            MasqueBridge.clearStats(this)
            // v1.1.3: the report carries the stage the attempt
            // reached, so the hero can say "died at stage: X"
            // with the core's error next to it.
            report(
                MasqueBridge.ST_ERROR,
                coreErr ?: "MASQUE handshake timed out (${CONNECT_DEADLINE_MS / 1000} s)"
            )
            stopSelf()
            if (!startSettled) {
                // The start worker never came back — it is stuck
                // inside the Go runtime. Give the report a moment
                // to flush, then kill this process; Android will
                // recreate it clean for the next attempt.
                Thread {
                    runCatching { Thread.sleep(500) }
                    android.os.Process.killProcess(android.os.Process.myPid())
                }.start()
            }
        }.start()
    }

    private fun stopMasque(pause: Boolean = false) {
        if (!stopping.compareAndSet(false, true)) return
        report(MasqueBridge.ST_STOPPING)
        Thread {
            try {
                statsRunning = false
                runCatching { Masquelib.stop() }
                runCatching { tunFd?.close() }
                tunFd = null
                startedAt = 0L
                MasqueBridge.clearStats(this)
                report(MasqueBridge.ST_STOPPED)
                if (pause) {
                    paused = true
                    ExternalState.setPaused(this, true)
                    updateNotification("Paused — $profileName")
                }
            } finally {
                stopping.set(false)
                if (!pause) {
                    notifAlive = false
                    ExternalState.markDisconnected(this)
                    runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
                    VpnNotification.cancel(this)
                    stopSelf()
                }
            }
        }.start()
    }

    private fun dismissPaused(startId: Int) {
        notifAlive = false
        paused = false
        ExternalState.setPaused(this, false)
        ExternalState.markDisconnected(this)
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        VpnNotification.cancel(this)
        stopSelf(startId)
    }

    private fun cleanupAfterFailedStart() {
        runCatching { Masquelib.stop() }
        runCatching { tunFd?.close() }
        tunFd = null
        MasqueBridge.clearStats(this)
    }

    /** Copy the core's TUN byte counters into the bridge ~1/s. */
    private fun startStatsLoop() {
        statsRunning = true
        Thread {
            while (statsRunning) {
                try {
                    val j = JSONObject(Masquelib.stats())
                    val up = j.optLong("up", -1)
                    val down = j.optLong("down", -1)
                    if (up >= 0 && down >= 0) {
                        MasqueBridge.writeStats(this, up, down)
                        updateSpeedTotals(up, down)
                    }
                } catch (e: Exception) {
                    Log.d(TAG, "stats: ${e.message}")
                }
                try {
                    Thread.sleep(1000)
                } catch (e: InterruptedException) {
                    break
                }
            }
        }.start()
    }

    // ---------- tunnel ----------

    /**
     * The VpnService side of the TUN: the profile's assigned
     * addresses (v4 /32, v6 /128 — the addresses Cloudflare routes
     * to this device), full routes, Cloudflare DNS (reached
     * through the tunnel), and the per-app lists handed over in
     * the start intent (computed by MainActivity from PerAppStore;
     * SharedPreferences are not reliable across processes).
     */
    /** v1.9.9: excludeRoute each CIDR, skipping (and logging)
     * any the platform rejects instead of failing establish. */
    private fun parseIpLiteral(ip: String): ByteArray {
        if (ip.contains(':')) {
            // IPv6 literal via the platform parser (no DNS for
            // a literal with colons, but keep it simple/safe).
            return java.net.InetAddress.getByName(ip).address
        }
        val parts = ip.split('.')
        require(parts.size == 4) { "bad ipv4: $ip" }
        return ByteArray(4) { parts[it].toInt().toByte() }
    }

    // v2.1.1: the TUN IPv4 (172.16.0.2) sits inside the
    // excluded private range 172.16.0.0/12; system
    // validation never passes in Iran mode. Carve the TUN
    // address itself out of the exclusion set.
    private fun routesExceptHost(
        routes: List<String>,
        host: String
    ): List<String> {
        fun toLong(ip: String): Long =
            ip.split('.').fold(0L) { acc, part ->
                (acc shl 8) or part.toLong()
            }
        fun toIp(v: Long): String =
            "${(v shr 24) and 255}.${(v shr 16) and 255}." +
                "${(v shr 8) and 255}.${v and 255}"
        val hostV = runCatching { toLong(host) }.getOrNull()
            ?: return routes
        val out = ArrayList<String>()
        for (route in routes) {
            val ip = route.substringBefore('/')
            val prefix = route.substringAfter('/').toIntOrNull()
            if (prefix == null || ip.contains(':')) {
                out.add(route); continue
            }
            val size = 1L shl (32 - prefix)
            val start = toLong(ip) and (0xFFFFFFFFL - size + 1)
            val end = start + size - 1
            if (hostV !in start..end) {
                out.add(route); continue
            }
            // Tile [start, host) and (host, end] as CIDRs.
            for ((a, b) in listOf(start to hostV - 1, hostV + 1 to end)) {
                var cur = a
                while (cur <= b) {
                    var block = if (cur == 0L) 1L shl 32
                        else cur and -cur
                    while (block > b - cur + 1) block = block shr 1
                    val pfx = 32 - java.lang.Long.numberOfTrailingZeros(block)
                    out.add("${toIp(cur)}/$pfx")
                    cur += block
                }
            }
        }
        return out
    }

    private fun excludeRoutes(builder: Builder, routesIn: List<String>, label: String) {
        val routes = if (label.startsWith("iran")) {
            routesIn.map { route ->
                val addr = route.substringBefore('/')
                if (':' in addr) {
                    val parts = addr.split(':')
                    val head = parts.take(2).joinToString(":")
                    "$head::/32"
                } else {
                    val o = addr.split('.')
                    if (o.size == 4) "${o[0]}.${o[1]}.0.0/16" else route
                }
            }.distinct()
        } else routesIn
        var ok = 0
        var skipped = 0
        for (route in routes) {
            val done = runCatching {
                builder.excludeRoute(
                    IpPrefix(
                        // v2.0.1: literal parse, no resolver call
                        // per route (2,368 routes delayed the
                        // VPN key icon by seconds).
                        java.net.InetAddress.getByAddress(
                            parseIpLiteral(route.substringBefore('/'))
                        ),
                        route.substringAfter('/').toInt()
                    )
                )
            }.isSuccess
            if (done) ok++ else {
                skipped++
                MasqueBridge.appendLog(this, "exclude $label skipped route: $route")
            }
        }
        MasqueBridge.appendLog(this, "exclude $label: ok=$ok skipped=$skipped")
    }

    // v2.0.5: pick the physical network BEFORE establish().
    // v2.0.4 read activeNetwork after establish(), which can
    // already be the VPN network itself; naming that as its
    // own underlying network helps nothing. Prefer the active
    // network when it is physical, then a validated one.
    private fun physicalNetwork(): Pair<Network, String>? {
        val cm = Cyber6App.connectivity
        val active = runCatching { cm.activeNetwork }.getOrNull()
        var best: Triple<Network, String, Int>? = null
        for (network in cm.allNetworks) {
            val caps = cm.getNetworkCapabilities(network) ?: continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
            if (!caps.hasCapability(
                    NetworkCapabilities.NET_CAPABILITY_INTERNET
                )
            ) continue
            val label = when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ->
                    "Wi-Fi"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ->
                    "Cellular"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ->
                    "Ethernet"
                else -> continue
            }
            var score = 0
            if (network == active) score += 8
            if (caps.hasCapability(
                    NetworkCapabilities.NET_CAPABILITY_VALIDATED
                )
            ) score += 4
            if (caps.hasCapability(
                    NetworkCapabilities.NET_CAPABILITY_NOT_METERED
                )
            ) score += 1
            if (best == null || score > best.third) {
                best = Triple(network, label, score)
            }
        }
        return best?.let { it.first to it.second }
    }

    private fun buildTunnel(
        info: MasqueProfile.Info,
        include: List<String>?,
        exclude: List<String>?
    ): ParcelFileDescriptor? {
        if (prepare(this) != null) throw IllegalStateException("android: missing vpn permission")
        // v2.0.5: capture + name the physical underlying
        // network on the Builder, before establish() — the
        // Iran-mode key icon still lagged ~3 s on v2.0.4.
        val underlying = runCatching { physicalNetwork() }.getOrNull()
        MasqueBridge.appendLog(
            this,
            "underlying=${underlying?.second ?: "none"} set=builder" +
                " underlyingValidated=" + (underlying?.first?.let { n ->
                    getSystemService(android.net.ConnectivityManager::class.java)
                        ?.getNetworkCapabilities(n)
                        ?.hasCapability(
                            android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED
                        ) == true
                } ?: false)
        )
        val builder = Builder()
            .setSession("Cyber6")
            .setMtu(TUN_MTU)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
        }
        if (underlying != null) {
            builder.setUnderlyingNetworks(arrayOf(underlying.first))
        }
        if (info.ipv4.isNotBlank()) builder.addAddress(info.ipv4, 32)
        if (info.ipv6.isNotBlank()) builder.addAddress(info.ipv6, 128)
        // v1.7.0 custom routing: when DIRECT/PROXY IPv4 rules
        // are active, the route set is recomputed with them
        // applied over the Iran-mode base policy (ordered,
        // first match wins). Null = no such rule, and the
        // pre-v1.7.0 branches below run untouched.
        val customV4Routes = CustomRouting.masqueIpv4Routes(
            customRouting, iranMode
        )
        if (customV4Routes != null) {
            // v1.9.8: default route + exclusions (API 33+) so
            // the VPN becomes the default network (key icon);
            // older Android keeps the explicit route set.
            if (Build.VERSION.SDK_INT >= 33) {
                builder.addRoute("0.0.0.0", 0)
                excludeRoutes(
                    builder,
                    IranRoutes.complementRoutesV4(customV4Routes),
                    "custom-v4"
                )
            } else {
                for (route in customV4Routes) {
                    builder.addRoute(
                        route.substringBefore('/'),
                        route.substringAfter('/').toInt()
                    )
                }
            }
        } else if (iranMode && Build.VERSION.SDK_INT >= 33) {
            // v1.9.8 (user-confirmed root cause): complement-only
            // routes = no default route = no VPN key icon and
            // direct exit lookup. Default + bypass exclusions
            // keeps the exact same split with a real default.
            builder.addRoute("0.0.0.0", 0)
            excludeRoutes(
                builder,
                routesExceptHost(IranRoutes.bypassRoutesV4, info.ipv4),
                "iran-v4"
            )
        } else if (iranMode) {
            // Iran mode: there is no routing-rule layer on this
            // engine — the Builder's route set IS the policy.
            // Capture the COMPLEMENT of the bypass set (Iranian
            // CIDRs + private ranges): everything in
            // IranRoutes.tunnelRoutesV4 enters the tunnel, while
            // the bypass set simply has no route and goes direct.
            // v1.4.0: the set is the EXACT complement (8,222
            // routes — v1.2's 2,500-route pruning left ≈0.84M
            // Iranian addresses tunnelled; see IranRoutes).
            for (route in IranRoutes.tunnelRoutesV4) {
                builder.addRoute(
                    route.substringBefore('/'),
                    route.substringAfter('/').toInt()
                )
            }
        } else {
            builder.addRoute("0.0.0.0", 0)
        }
        // v1.4.0: in Iran mode NO IPv6 route is installed, so
        // IPv6 stays on the physical network entirely. v1.2 kept
        // ::/0 routed in this mode, which silently tunnelled
        // Iranian v6 — the one outcome Iran mode exists to
        // prevent. The exact v6 complement would add 4,597
        // routes on top of the 8,222 v4 ones; leaving v6 direct
        // is the documented tradeoff instead (Iranian v6 direct
        // as promised; foreign v6 also direct in this mode on
        // this engine — never silently tunnelled). Outside Iran
        // mode ::/0 routes as before. The v6 DNS server below is
        // likewise skipped in Iran mode: it would be unreachable
        // policy-wise (a v6 resolver with no v6 route into the
        // tunnel) and the v4 resolvers serve the session.
        // v2.0.7: full IPv6 capability restored in Iran mode
        // (user rule: never remove a capability to shave
        // connect time; v2.0.6 still showed ~2 s anyway).
        // API 33+: ::/0 + Iranian/private exclusions, as
        // v1.9.8. Below API 33 v6 stays direct (no
        // excludeRoute there).
        if (iranMode && Build.VERSION.SDK_INT >= 33) {
            builder.addRoute("::", 0)
            excludeRoutes(
                builder,
                IranData.CIDRS_V6 + listOf("::1/128", "fc00::/7"),
                "iran-v6"
            )
        } else if (!iranMode) {
            // v1.7.0: DIRECT/PROXY IPv6 rules recompute the v6
            // route set the same way; otherwise ::/0 as before.
            val customV6Routes = CustomRouting.masqueIpv6Routes(customRouting)
            if (customV6Routes != null) {
                for (route in customV6Routes) {
                    builder.addRoute(
                        route.substringBefore('/'),
                        route.substringAfter('/').toInt()
                    )
                }
            } else {
                builder.addRoute("::", 0)
            }
        }
        MasqueBridge.appendLog(
            this,
            "routes: iranMode=$iranMode customV4=${customV4Routes?.size} " +
                "sdk=${Build.VERSION.SDK_INT}"
        )
        // v2.1.0: validation still fails in Iran mode with
        // Cloudflare DNS (validated=false in the log; Iran
        // off is fine). Use Google DNS in Iran mode — the
        // system probe targets Google hosts.
        if (iranMode) {
            // v2.2.0: Google + Cloudflare together so the
            // system validation probe always has a resolver
            // that answers through the tunnel.
            builder.addDnsServer("1.1.1.1")
            builder.addDnsServer("8.8.8.8")
        } else {
            builder.addDnsServer("1.1.1.1")
            builder.addDnsServer("1.0.0.1")
        }
        // v2.0.0: v6 DNS whenever a v6 route is installed
        // (Iran mode API 33+ now routes ::/0 with exclusions;
        // without a v6 resolver Android validation fails and
        // the VPN key icon carries an exclamation mark).
        if (info.ipv6.isNotBlank() &&
            (!iranMode || Build.VERSION.SDK_INT >= 33)
        ) {
            if (iranMode) {
                // no v6 DNS in Iran mode: v6 resolver queries
                // stall validation on Wi-Fi (probe dns ~4s)
            } else {
                builder.addDnsServer("2606:4700:4700::1111")
                builder.addDnsServer("2606:4700:4700::1001")
            }
        }
        // v1.1.3: SELF-EXCLUSION in every per-app mode — this is
        // what replaces the removed socket protector. Android
        // routes by UID: with our own package outside the TUN,
        // EVERY socket the :masque process opens (the MASQUE
        // endpoint connections above all) takes the physical
        // network and can never loop into the tunnel it carries,
        // so masquelib needs no protect() callback at all.
        //   - ONLY_SELECTED (include != null): an allowed list is
        //     exclusive by construction — our package is simply
        //     never added to it (PerAppSelection already filters
        //     it out of the user's picks), so we are outside.
        //   - ALL (both null) and EXCEPT_SELECTED: the disallowed
        //     list is the user's picks PLUS our own package,
        //     always.
        // (addAllowedApplication and addDisallowedApplication
        // are mutually exclusive on one Builder — hence the
        // branch, exactly as the modes intend.)
        // v2.0.2: on API 33+ the endpoint IP itself is
        // route-excluded, so the core's sockets bypass by
        // destination and Cyber6's own package can stay IN
        // the TUN — app-side exit lookup then transits the
        // tunnel (binding an excluded package to the VPN
        // network failed on device: COUNTRY never resolved).
        // Below API 33 keep the v1.1.3 self-exclusion.
        val endpointExcluded = if (Build.VERSION.SDK_INT >= 33) {
            val ep = info.activeEndpoint
            val prefix = if (ep.contains(':')) 128 else 32
            runCatching {
                builder.excludeRoute(
                    IpPrefix(
                        java.net.InetAddress.getByAddress(parseIpLiteral(ep)),
                        prefix
                    )
                )
            }.isSuccess.also {
                MasqueBridge.appendLog(this, "endpoint excluded=$it")
            }
        } else false
        if (include != null) {
            val allowed = LinkedHashSet(include)
            if (endpointExcluded) allowed.add(packageName)
            allowed.forEach { pkg ->
                try {
                    builder.addAllowedApplication(pkg)
                } catch (e: NameNotFoundException) {
                    Log.e(TAG, "addAllowedApplication failed", e)
                }
            }
        } else {
            val disallowed = LinkedHashSet<String>()
            exclude?.let { disallowed.addAll(it) }
            if (!endpointExcluded) disallowed.add(packageName)
            disallowed.forEach { pkg ->
                try {
                    builder.addDisallowedApplication(pkg)
                } catch (e: NameNotFoundException) {
                    Log.e(TAG, "addDisallowedApplication failed", e)
                }
            }
        }
        return builder.establish()
    }

    // ---------- state reporting ----------

    private fun report(status: String, error: String? = null) {
        MasqueBridge.report(
            this,
            MasqueBridge.State(
                status = status,
                profileName = profileName,
                profileId = profileId,
                error = error,
                startedAtMillis = if (status == MasqueBridge.ST_STARTED) startedAt else 0L,
                // v1.1.3: every report carries the attempt's stage
                // marker, so an ERROR report names the step it
                // died at (and the bridge's last-failure record
                // keeps it after later transitions).
                stage = currentStage
            )
        )
    }

    // ---------- foreground notification ----------

    private fun notificationManager(): NotificationManager =
        getSystemService(NotificationManager::class.java)

    private fun ensureChannel() {
        runCatching {
            notificationManager().cancel(1002)
            notificationManager().cancel(1003)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = notificationManager()
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "Cyber6 VPN", NotificationManager.IMPORTANCE_LOW)
                )
            }
        }
    }

    private fun buildNotification(text: String): Notification {
        ensureChannel()
        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java)
                .setFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this, 1,
            Intent(this, MasqueVpnService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val pauseResumeIntent = PendingIntent.getService(
            this, 2,
            Intent(this, MasqueVpnService::class.java).setAction(
                if (paused) ACTION_RESUME else ACTION_PAUSE
            ),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return VpnNotification.build(
            this, CHANNEL_ID, text, notifLocation, startedAt,
            paused, openIntent, pauseResumeIntent, stopIntent, null, notifSpeedLine
        )
    }

    private fun startForegroundWithNotification(text: String) {
        notifAlive = true
        val notification = buildNotification(text)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIFICATION_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: Exception) {
            Log.w(TAG, "typed startForeground failed (${e.message}), retrying untyped")
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(text: String) {
        if (!notifAlive && !paused) return
        notifText = text
        if (!text.startsWith("Connected")) {
            notifSpeedLine = null
            lastSpeedUp = -1L; lastSpeedDown = -1L; lastSpeedAt = 0L
        }
        runCatching { notificationManager().notify(NOTIFICATION_ID, buildNotification(text)) }
    }
    private fun updateSpeedTotals(upTotal: Long, downTotal: Long) {
        val now = System.currentTimeMillis()
        if (lastSpeedAt > 0L && now > lastSpeedAt &&
            upTotal >= lastSpeedUp && downTotal >= lastSpeedDown
        ) {
            val dt = (now - lastSpeedAt) / 1000.0
            val downRate = ((downTotal - lastSpeedDown) / dt).toLong()
            val upRate = ((upTotal - lastSpeedUp) / dt).toLong()
            notifSpeedLine = VpnNotification.speedLine(downRate, upRate)
            ExternalState.saveLive(this, downRate, upRate, downTotal, upTotal)
            if (notifAlive && !paused && notifText.startsWith("Connected")) {
                runCatching {
                    if (FeatureStore.shouldRefreshNotification(this)) notificationManager().notify(NOTIFICATION_ID, buildNotification(notifText))
                }
            }
        }
        lastSpeedUp = upTotal
        lastSpeedDown = downTotal
        lastSpeedAt = now
    }

}
