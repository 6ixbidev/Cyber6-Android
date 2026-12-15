package com.cyber6.client

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager.NameNotFoundException
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.net.VpnService
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.util.Log
import libXray.LibXray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Cyber6 v1.0 — the Xray engine's VPN service.
 *
 * Runs in the `:xray` process (see the manifest): libXray embeds
 * its own Go runtime and its documentation forbids loading two
 * independently built Go runtimes into one process, so this
 * service never shares a process with the sing-box service
 * (which stays in the main process). State reaches the UI through
 * [XrayBridge] (state file + broadcast); this class deliberately
 * references NO libbox and NO main-process state classes.
 *
 * The TUN pattern is v2rayNG's (core/XRAY.md §11, v1.3.0):
 *  1. WE build the Android tunnel (VpnService.Builder — addresses,
 *     routes, DNS and the per-app include/exclude lists are ours,
 *     exactly as in the sing-box service) and establish() it.
 *  2. The fd is fed by an in-process TUN2SOCKS layer —
 *     [HevTunnel] (vendored hev-socks5-tunnel, C/lwIP, no Go
 *     runtime) — into the core's loopback SOCKS inbound. The core
 *     NEVER touches the TUN fd: the v1.0–v1.2.9 native `tun`
 *     inbound + `"env": {"xray.tun.fd": …}` leg is retired (it
 *     was never device-proven; every client that works with the
 *     user's profiles — v2rayNG, NPV Tunnel, v2Box — feeds its
 *     core through a tun2socks→SOCKS leg instead). Start order is
 *     core first (its SOCKS listener must exist before the first
 *     packet is forwarded), then the tunnel layer; stop reverses
 *     it (tunnel layer joined BEFORE the fd is closed).
 *  3. Outbound sockets are kept out of the tunnel WITHOUT any
 *     Java→Go callback: our own package is excluded from the
 *     TUN in [buildTunnel] (the MASQUE v1.1.3 pattern), so every
 *     socket this process opens — the core's outbound
 *     connections above all — is routed by Android's UID rules
 *     onto the physical network and can never loop into the
 *     tunnel. (v1.0–v1.3.1 instead registered libXray's
 *     DialerController → [VpnService.protect] and called
 *     `LibXray.setDNS` — the gomobile Seq-PROXY bridge — which
 *     is exactly what killed every on-device attempt; see the
 *     v1.3.2 note below. `resetDNS` is still called on stop
 *     paths as a no-op safeguard.) The core's own SOCKS listener
 *     is loopback, and the tun2socks layer's sockets to it never
 *     leave the device, so neither needs protect.
 *  4. The core is started/stopped through `LibXray.invoke`
 *     (runXray / stopXray). Free ports are picked with
 *     getFreePorts: one for the SOCKS inbound (the generated
 *     config's placeholder port is rewritten to it, and the
 *     tun2socks YAML points at the same port) and one for the
 *     metrics listener the main process polls over loopback HTTP.
 *
 * v1.2.9 — visibility + contract fixes after the v1.2.8 field
 * report (profiles connect on sing-box, never on Xray, and the
 * failure was invisible: LOG showed "—", no error anywhere). The
 * audit behind each change is recorded in core/XRAY.md §10:
 *  - the session log is real now: the generated config points
 *    Xray's `log.access`/`log.error` at files under filesDir
 *    (loglevel info), rotated at each start and read back by
 *    [XrayLog] for the hero LOG card;
 *  - stage markers (XrayBridge STAGE_*) are written synchronously
 *    at each connect step, ERROR reports land in the bridge's
 *    durable last-failure file, and the start worker catches
 *    Throwable — v1.0–v1.2.8 caught only Exception, so a linkage
 *    Error from a libXray call killed the worker silently and
 *    the hero hung at CONNECTING forever (the MASQUE v1.1.3
 *    lesson, learned twice);
 *  - the Android side is built BEFORE any libXray call (the
 *    MASQUE v1.1.2 order fix): config read → log rotation →
 *    establish() → only then stale-core stop / getFreePorts /
 *    runXray;
 *  - the protect controller is registered ONCE per process:
 *    xray-core's RegisterDialerController/RegisterListener-
 *    Controller APPEND to global slices (transport/internet
 *    system_dialer.go / system_listener.go) — they never replace
 *    — so v1.0–v1.2.8's register-per-start plus "noop on stop"
 *    only ever accumulated closures capturing dead service
 *    instances, any of which could fail every later dial in the
 *    process ("failed to apply external controller"). [v1.3.2:
 *    the registration itself turned out to be the fatal call —
 *    see below; the whole bridge is gone now, and with it this
 *    accumulation hazard.]
 *  - a service-side connect deadline (30 s) bounds the start:
 *    runXray is synchronous and normally returns in about a
 *    second, so an attempt still STARTING at the deadline is
 *    wedged — it is torn down with an ST_ERROR naming the stage,
 *    and the process is killed if the worker never settled.
 *
 * v1.3.2 — the core-start death, convicted by the v1.3.1 trail
 * (core/XRAY.md §13 has the full forensic record). The trail
 * ended at tun_established, inside the four libXray calls that
 * sat between establish() and runXray. Disassembly of the
 * shipped libgojni.so pins it down:
 *
 *  - libgojni.so exports NO JNI_OnLoad; its gomobile Seq
 *    support caches the Java `go.Seq` class + method IDs
 *    (incRef/getRef/…) in native globals that are populated
 *    ONLY by its own `Java_go_Seq_init`.
 *  - In this process the dex's single `go.Seq` (libbox's copy)
 *    runs its <clinit> FIRST — loadLibrary("box") + init() —
 *    so `go.Seq.init()` binds to LIBBOX's Java_go_Seq_init and
 *    libgojni's Seq globals stay NULL forever.
 *  - Plain `LibXray.invoke` (String in/out) never touches those
 *    globals — which is why pingBatch and every plain call
 *    always worked. But `registerDialerController` converts
 *    its argument through `go_seq_to_refnum`, which tail-calls
 *    CallStaticIntMethod(env, NULL, NULL, obj) → instant native
 *    crash, uncatchable, before any marker could be written.
 *    `setDNS` (same conversion) would have died identically.
 *    This is the MASQUE v1.1.1 setProtector failure class,
 *    root-caused this time to the symbol level.
 *
 * The fix is the MASQUE v1.1.3 fix, applied to this engine:
 * NO Java object is ever handed to the Go runtime again. The
 * controller registrations and setDNS are gone; socket
 * protection is done by UID routing (own package excluded
 * from the TUN — class doc point 3). The generated config's
 * own DNS module (DoH through the proxy, statically pinned
 * hosts, direct bootstrap) covers in-core name resolution.
 * Every remaining libXray call in the start path is a plain
 * invoke, and each now carries before/after stage markers
 * (core_start_called moved ahead of the first of them), so any
 * future death in this window names its exact call; the main
 * process also snapshots this UID's logcat when an attempt
 * ends abnormally (XrayBridge.captureLogcat) — the Seq abort
 * messages and native tombstones live only there.
 */
class XrayVpnService : VpnService() {

    companion object {
        private const val TAG = "XrayVpnService"
        const val ACTION_START = "com.cyber6.client.action.XRAY_START"
        const val ACTION_STOP = "com.cyber6.client.action.XRAY_STOP"
        const val ACTION_PAUSE = "com.cyber6.client.action.XRAY_PAUSE"
        const val ACTION_RESUME = "com.cyber6.client.action.XRAY_RESUME"
        const val ACTION_LOCATION = "com.cyber6.client.action.XRAY_LOCATION"
        const val ACTION_DISMISS_PAUSED =
            "com.cyber6.client.action.XRAY_DISMISS_PAUSED"
        const val CONFIG_FILE = "active-config-xray.json"

        const val EXTRA_NAME = "profile_name"
        const val EXTRA_ID = "profile_id"
        const val EXTRA_INCLUDE = "include_packages"
        const val EXTRA_EXCLUDE = "exclude_packages"
        const val EXTRA_PROXY_ONLY = "proxy_only"

        /** v1.3.0: the tun2socks layer's YAML config + log, both
         *  regenerated under filesDir at every start. */
        const val HEV_CONFIG_FILE = "hev-tun2socks.yml"
        const val HEV_LOG_FILE = "hev-tun2socks.log"

        private const val CHANNEL_ID = "cyber6_vpn"
        private const val NOTIFICATION_ID = 1001

        /**
         * v1.2.9: hard cap on one start attempt, enforced by the
         * service itself (armConnectDeadline). runXray returns
         * once the instance has started — normally ~1 s; 30 s of
         * STARTING means the worker is wedged inside a native
         * call, where no try/catch on that thread can ever run.
         */
        const val CONNECT_DEADLINE_MS = 30_000L

        // v1.3.2: the v1.2.9 process-wide protect controller
        // (sharedProtectController / registerControllersOnce)
        // is GONE — registering it was the fatal call (see the
        // class doc). Nothing in this process hands a Java
        // object to the Go runtime anymore.
    }

    @Volatile private var tunFd: ParcelFileDescriptor? = null
    @Volatile private var profileName: String = ""
    @Volatile private var profileId: Long = -1L
    @Volatile private var metricsPort: Int = 0
    // v1.3.3: the session's loopback SOCKS port, reported with
    // ST_STARTED like metricsPort — the main process talks
    // THROUGH the tunnel via this port (exit-IP lookup,
    // post-connect ping) because the app is UID-excluded from
    // the TUN and cannot reach the exit by plain routing.
    @Volatile private var socksPort: Int = 0
    // v1.3.6: the live session's latest tun2socks counters
    // (direction-mapped; -1 until the stats loop's first
    // sample). Carried in every report() so a transition never
    // regresses the state file's published values.
    @Volatile private var proxyOnly = false
    @Volatile private var hevUpBytes: Long = -1L
    @Volatile private var hevDownBytes: Long = -1L
    // v1.3.0: the tun2socks library's load failure, kept exactly
    // like loadError (a missing libhev-socks5-tunnel.so must
    // become the connect error, not a hang).
    @Volatile private var tunnelLoadError: String? = null
    // v1.3.0: true between a successful TProxyStartService and
    // its stop — cleanup paths stop the tunnel layer only when
    // it was actually started.
    @Volatile private var tunnelRunning = false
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
    // v1.2.9: the attempt's current stage marker (mirrored to the
    // bridge state file at each step; the deadline thread reads
    // it to name the step a torn-down attempt died at).
    @Volatile private var currentStage: String = XrayBridge.STAGE_NONE
    // v1.2.9: true once the start worker has left its try/catch —
    // the deadline reads it to tell a WEDGED worker (stuck in a
    // native call; the process must be killed) from a slow one.
    @Volatile private var startSettled = false
    // v1.2.9: increments per start attempt; the deadline only
    // fires for the attempt that armed it.
    @Volatile private var attemptSeq = 0
    private val starting = AtomicBoolean(false)
    private val stopping = AtomicBoolean(false)
    private val heartbeatArmed = AtomicBoolean(false)

    /** v3.0.7: user removed the task -> stop (Pause exempt). */
    private fun armHeartbeat() {
        TaskGuardService.start(this)
        if (heartbeatArmed.compareAndSet(false, true)) {
            TaskHeartbeat.watch(this, heartbeatArmed, "xray") {
                onTaskGone()
            }
        }
    }

    private fun onTaskGone() {
        // v3.1.0: recents clear stops the tunnel only on
        // Xiaomi; Samsung/other OEMs keep the VPN up.
        if (!TaskRemovalPolicy.stopOnTaskRemoval()) {
            TaskDiag.log(this,
                "xray task gone: ignored on this OEM, VPN stays")
            return
        }
        if (paused) {
            TaskDiag.log(this, "xray task gone: paused, keeping")
            return
        }
        ExternalState.markIntentionalStop(this)
        disarmHeartbeat()
        notifAlive = false
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        VpnNotification.cancelAllStale(this)
        stopXray()
    }

    private fun disarmHeartbeat() {
        heartbeatArmed.set(false)
        TaskGuardService.stop(this)
    }

    override fun onCreate() {
        super.onCreate()
        // v1.1: load the Xray runtime in the EngineProcess order
        // BEFORE any libXray class is touched (core/MASQUE.md §5 —
        // the shared go.Seq in the dex is libbox's and loads
        // "box"; without the explicit libgojni load + Seq rebind,
        // the first libXray call in this process would hit
        // UnsatisfiedLinkError, because nothing else ever loads
        // libgojni.so here).
        // v1.2.9: a load failure is KEPT and reported as the
        // connect error on start (MASQUE's loadError pattern) —
        // v1.0–v1.2.8 only logged it, after which the first
        // libXray call threw an Error the old Exception-only
        // catch never saw: a silent dead attempt.
        try {
            EngineProcess.loadXrayRuntime()
        } catch (e: Throwable) {
            loadError = "Xray engine failed to load: ${e.message}"
            Log.e(TAG, "runtime load failed", e)
        }
        // v1.3.0: the tun2socks layer is plain C (no Go runtime),
        // so loading it in this process is safe next to libXray.
        // Its failure is kept and reported at start, same
        // discipline as the runtime load above.
        tunnelLoadError = HevTunnel.load()
        if (tunnelLoadError != null) {
            Log.e(TAG, tunnelLoadError!!)
        }
    }

    override fun onBind(intent: Intent): IBinder? = super.onBind(intent)

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                ExternalState.markIntentionalStop(this)
                disarmHeartbeat()
                if (paused) dismissPaused(startId) else stopXray()
                return START_NOT_STICKY
            }
            ACTION_PAUSE -> {
                ExternalState.markIntentionalStop(this)
                if (!paused) stopXray(pause = true)
                return START_NOT_STICKY
            }
            ACTION_RESUME -> {
                if (paused) {
                    paused = false
                    ExternalState.setPaused(this, false)
                    notifLocation = null
                    armHeartbeat()
                    startForegroundWithNotification("Connecting to $profileName…")
                    startXray(lastInclude, lastExclude)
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
        val include = intent?.getStringArrayExtra(EXTRA_INCLUDE)?.toList()
        val exclude = intent?.getStringArrayExtra(EXTRA_EXCLUDE)?.toList()
        lastInclude = include
        lastExclude = exclude
        proxyOnly = intent?.getBooleanExtra(EXTRA_PROXY_ONLY, false) ?: false
        startForegroundWithNotification("Connecting to $profileName…")
        startXray(include, exclude)
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        TaskDiag.log(this, "xray onTaskRemoved paused=$paused")
        onTaskGone()
        super.onTaskRemoved(rootIntent)
    }

    override fun onRevoke() {
        stopXray()
        super.onRevoke()
    }

    override fun onDestroy() {
        if (!paused) {
            notifAlive = false
            ExternalState.markDisconnected(this)
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            runCatching { notificationManager().cancel(NOTIFICATION_ID) }
            VpnNotification.cancelAllStale(this)
        }
        // Last-resort cleanup if the process is torn down.
        stopTunnelLayer()
        runCatching { invoke("stopXray", null) }
        runCatching { LibXray.resetDNS() }
        runCatching { tunFd?.close() }
        tunFd = null
        super.onDestroy()
    }

    // ---------- lifecycle ----------

    /** Advance the attempt's stage marker (bridge file + local). */
    private fun markStage(stage: String) {
        currentStage = stage
        runCatching { XrayBridge.markStage(this, stage) }
    }

    private fun startXray(include: List<String>?, exclude: List<String>?) {
        if (!starting.compareAndSet(false, true)) return
        // v1.2.9 stage marker 1: the service process is alive and
        // the attempt has begun. Every report/marker from here is
        // written synchronously (XrayBridge writeSync), so if this
        // process dies natively at a later step, the main process
        // reads the LAST marker and names the step.
        currentStage = XrayBridge.STAGE_SERVICE_STARTED
        report(XrayBridge.ST_STARTING)
        startSettled = false
        // A fresh attempt invalidates the previous session's
        // stamp, so the deadline below judges THIS attempt only.
        startedAt = 0L
        // v1.3.6: a fresh attempt also invalidates the previous
        // session's tun2socks counters.
        hevUpBytes = -1L
        hevDownBytes = -1L
        val myAttempt = ++attemptSeq
        // The connect deadline is armed FIRST, before any core
        // call — it is the service's own guarantee that an initial
        // connect can never spin forever (see armConnectDeadline).
        armConnectDeadline(myAttempt)
        Thread {
            try {
                loadError?.let { throw IllegalStateException(it) }
                tunnelLoadError?.let { throw IllegalStateException(it) }

                val content = File(filesDir, CONFIG_FILE).readText()
                if (content.isBlank()) throw IllegalStateException("Empty Xray configuration")

                // v1.2.9: fresh session logs (the core appends;
                // the config's log block points at these files).
                XrayLog.rotateSessionLogs(filesDir)

                // 1) Build OUR tunnel and take the fd — BEFORE
                // any libXray call (the MASQUE v1.1.2 order fix:
                // in v1.0–v1.2.8 the worker's first steps were
                // getXrayState/getFreePorts invokes, so a wedged
                // or failing first bridge call meant establish()
                // was never reached and no marker could say so).
                val pfd = if (proxyOnly) null else buildTunnel(include, exclude)
                    ?: throw IllegalStateException("Could not establish the VPN tunnel")
                tunFd = pfd
                markStage(XrayBridge.STAGE_TUN_ESTABLISHED)

                // v1.3.2: core_start_called is written HERE —
                // before the FIRST libXray call of the session.
                // In v1.3.0/v1.3.1 it sat immediately before
                // runXray (old step 5), behind four other libXray
                // calls, so the field trail ended at
                // tun_established and could not separate them.
                // Every native call below now also carries its
                // own before/after stage markers.
                markStage(XrayBridge.STAGE_CORE_START_CALLED)

                // 2) Only now touch the core: one managed instance
                // only — a stale core (e.g. the service was
                // restarted inside a surviving process) is stopped
                // first. A stale tun2socks layer (same scenario)
                // is stopped too, before its fd disappears.
                stopTunnelLayer()
                markStage(XrayBridge.STAGE_PRE_STALE_CHECK)
                if (isCoreRunning()) invoke("stopXray", null)
                markStage(XrayBridge.STAGE_POST_STALE_CHECK)

                // 3) Inject the runtime values into the config:
                // the SOCKS inbound's real port + a free metrics
                // port. (The log block was emitted by
                // XrayConfigBuilder — MainActivity passed the
                // filesDir as logDir. The v1.0–v1.2.9 `env` block
                // carrying the TUN fd is GONE — the core never
                // sees the fd anymore.)
                markStage(XrayBridge.STAGE_PRE_FREE_PORTS)
                val ports = freePorts(2)
                markStage(XrayBridge.STAGE_POST_FREE_PORTS)
                socksPort = if (proxyOnly) 10808
                    else ports.getOrNull(0) ?: XrayConfigBuilder.SOCKS_PORT
                metricsPort = ports.getOrNull(1) ?: 0
                // v1.3.6: the rewrite lives in ONE pure unit
                // (XrayRuntimeConfig) so the test suite asserts
                // on the exact artifact runXray receives — the
                // v1.3.6 audit compared this rewritten string
                // against the test-generated config and found
                // the stats/policy/metrics wiring identical
                // (core/XRAY.md §14).
                val runtimeJson = XrayRuntimeConfig.rewrite(content, socksPort, metricsPort)

                // 4) v1.3.2: NOTHING here anymore — deliberately.
                // This step used to register the DialerController
                // (dialer + listener) and call LibXray.setDNS,
                // handing our Java controller object to the Go
                // runtime: a gomobile Seq-PROXY conversion
                // (go_seq_to_refnum) whose cached go.Seq method
                // IDs are NULL in this process (libbox's Seq
                // <clinit> consumed go.Seq.init() first — see the
                // class doc), so the FIRST registration crashed
                // the process natively, before any marker. The
                // bridge is removed entirely (the MASQUE v1.1.3
                // fix): protection is by UID routing — our own
                // package is excluded from the TUN in
                // buildTunnel — and in-core name resolution is
                // the generated config's own DNS module (DoH via
                // the proxy outbound, statically pinned hosts,
                // direct bootstrap), which never needed the
                // process-resolver override.

                // 5) Start the core FIRST: its SOCKS listener
                // must exist before the tun2socks layer forwards
                // the first packet into it. runXray returns the
                // core's own error verbatim on failure (invoke
                // throws it) — captured into the ST_ERROR report
                // and the bridge's last-failure record, never
                // swallowed.
                markStage(XrayBridge.STAGE_PRE_RUN_XRAY)
                invoke("runXray", JSONObject().put("xrayJson", runtimeJson))
                markStage(XrayBridge.STAGE_CORE_STARTED)

                // 6) Start the tun2socks layer against the fd.
                // TProxyStartService spawns hev's thread and
                // returns at once; a tunnel that died on its
                // config exits within milliseconds, so probe
                // isRunning after a short settle — a dead layer
                // must fail THIS attempt loudly (ST_ERROR with
                // this stage), not present as a connected VPN
                // that forwards nothing.
                if (proxyOnly) {
                    startedAt = System.currentTimeMillis()
                    currentStage = XrayBridge.STAGE_TUN_READY
                    report(XrayBridge.ST_STARTED)
                    updateNotification("Connected — $profileName")
                    return@Thread
                }
                val hevConfig = writeHevConfig(socksPort)
                markStage(XrayBridge.STAGE_PRE_TUN2SOCKS)
                if (!HevTunnel.TProxyStartService(hevConfig.absolutePath, pfd!!.fd)) {
                    throw IllegalStateException("tun2socks layer refused to start")
                }
                tunnelRunning = true
                Thread.sleep(300)
                if (!HevTunnel.TProxyIsRunning()) {
                    throw IllegalStateException(
                        "tun2socks layer exited immediately (see $HEV_LOG_FILE)"
                    )
                }
                markStage(XrayBridge.STAGE_TUN2SOCKS_STARTED)

                startedAt = System.currentTimeMillis()
                currentStage = XrayBridge.STAGE_TUN_READY
                report(XrayBridge.ST_STARTED)
                updateNotification("Connected — $profileName")
                // v1.3.6: publish the tun2socks layer's TUN
                // counters for the whole session (the hero's
                // device-truth traffic source — see the loop's
                // own doc below).
                startHevStatsLoop(myAttempt)
            } catch (e: Throwable) {
                // v1.2.9: Throwable, not Exception — a linkage
                // Error from a libXray call must become an
                // ST_ERROR report (with the stage it died at),
                // not a silently dead worker thread.
                Log.e(TAG, "start failed at stage $currentStage", e)
                cleanupAfterFailedStart()
                report(XrayBridge.ST_ERROR, e.message)
                stopSelf()
            } finally {
                startSettled = true
                starting.set(false)
            }
        }.start()
    }

    /**
     * v1.2.9 — the service-side connect deadline: if the attempt
     * that armed it is not STARTED within [CONNECT_DEADLINE_MS],
     * the attempt is torn down HERE — TUN closed, ST_ERROR
     * reported with the surviving stage marker (the bridge's
     * last-failure record keeps it for the Details page) — and
     * the service stops itself. This thread is deliberately
     * independent of the start worker: a wedged worker is stuck
     * inside a native call, where no Kotlin try/catch on that
     * thread can ever run. When the worker never settled, the
     * :xray process is killed after the report so the next
     * attempt starts against a clean runtime.
     */
    private fun armConnectDeadline(myAttempt: Int) {
        Thread {
            try {
                Thread.sleep(CONNECT_DEADLINE_MS)
            } catch (e: InterruptedException) {
                return@Thread
            }
            if (myAttempt != attemptSeq) return@Thread
            if (startedAt > 0L || startSettled || stopping.get()) return@Thread
            Log.e(TAG, "connect deadline fired at stage $currentStage — tearing the attempt down")
            // v1.3.0: quit the tun2socks layer (on a side thread —
            // its join must not delay this report; the process
            // kill below bounds a wedged layer anyway).
            Thread { stopTunnelLayer() }.start()
            runCatching { tunFd?.close() }
            tunFd = null
            report(
                XrayBridge.ST_ERROR,
                "Xray core start timed out (${CONNECT_DEADLINE_MS / 1000} s)"
            )
            stopSelf()
            if (!startSettled) {
                // The start worker never came back — it is stuck
                // inside the Go runtime. Give the report a moment
                // to flush, then kill this process; Android will
                // recreate it clean for the next attempt.
                Thread {
                    runCatching { Thread.sleep(500) }
                    if (!startSettled) {
                        android.os.Process.killProcess(android.os.Process.myPid())
                    }
                }.start()
            }
        }.start()
    }

    private fun stopXray(pause: Boolean = false) {
        if (!stopping.compareAndSet(false, true)) return
        report(XrayBridge.ST_STOPPING)
        Thread {
            try {
                // v1.3.0: the tun2socks layer stops FIRST and is
                // JOINED (TProxyStopService) — only then may the
                // fd be closed and the core stopped.
                stopTunnelLayer()
                runCatching { invoke("stopXray", null) }
                    .onFailure { Log.w(TAG, "stopXray failed: ${it.message}") }
                runCatching { LibXray.resetDNS() }
                runCatching { tunFd?.close() }
                tunFd = null
                metricsPort = 0
                socksPort = 0
                hevUpBytes = -1L
                hevDownBytes = -1L
                startedAt = 0L
                report(XrayBridge.ST_STOPPED)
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
        // v1.3.0: tunnel layer first (joined), then the core —
        // the same order as a clean stop.
        stopTunnelLayer()
        runCatching { invoke("stopXray", null) }
        runCatching { LibXray.resetDNS() }
        runCatching { tunFd?.close() }
        tunFd = null
        metricsPort = 0
        socksPort = 0
        hevUpBytes = -1L
        hevDownBytes = -1L
    }

    /**
     * v1.3.0: stop the tun2socks layer if it was started.
     * TProxyStopService calls hev's quit and JOINS the tunnel
     * thread, so when this returns nothing reads or writes the
     * TUN fd anymore and closing it is safe. Best-effort: a
     * library that never loaded has nothing to stop.
     */
    private fun stopTunnelLayer() {
        if (!tunnelRunning) return
        tunnelRunning = false
        runCatching { HevTunnel.TProxyStopService() }
            .onFailure { Log.w(TAG, "TProxyStopService failed: ${it.message}") }
    }

    /**
     * v1.3.0: write the tun2socks layer's YAML config (hev's
     * documented shape) and return the file. The netif addresses
     * mirror the Android tunnel the Builder configured (the
     * TUN's own addresses from XrayConfigBuilder's constants);
     * the SOCKS endpoint is the core's loopback inbound on the
     * port chosen for this session. hev's own log goes to its
     * file (fresh per session) so a tunnel-layer failure leaves
     * evidence next to the core's file logs.
     */
    private fun writeHevConfig(socksPort: Int): File {
        runCatching { File(filesDir, HEV_LOG_FILE).delete() }
        val ipv4 = XrayConfigBuilder.TUN_ADDRESS_V4.substringBefore('/')
        val ipv6 = XrayConfigBuilder.TUN_ADDRESS_V6.substringBefore('/')
        val yaml = """
            tunnel:
              name: cyber6-tun
              mtu: ${XrayConfigBuilder.TUN_MTU}
              multi-queue: false
              ipv4: $ipv4
              ipv6: '$ipv6'
              icmp: 'off'
            socks5:
              port: $socksPort
              address: 127.0.0.1
              udp: 'udp'
            misc:
              log-file: ${File(filesDir, HEV_LOG_FILE).absolutePath}
              log-level: warn
        """.trimIndent() + "\n"
        val file = File(filesDir, HEV_CONFIG_FILE)
        file.writeText(yaml)
        return file
    }

    // v1.3.6: rewriteSocksPort is GONE from here — the whole
    // runtime rewrite (SOCKS port + metrics listen) moved into
    // the pure XrayRuntimeConfig.rewrite, so the test suite
    // asserts on the exact artifact runXray receives.

    /**
     * v1.3.6 — the hev stats loop: while this session's
     * tun2socks layer runs, sample its TUN byte counters ~1/s
     * and publish them through the bridge state
     * ([XrayBridge.reportStats]). This is the hero's
     * device-truth traffic source: the counters live in the
     * tunnel layer itself (hev counts every packet it reads
     * from / writes to the TUN fd), so they exist whenever
     * traffic flows — independent of the core's metrics
     * endpoint, its port allocation and the app-side HTTP poll
     * that Android's cleartext policy silently refused for
     * three releases (core/XRAY.md §14). Direction mapping is
     * [HevStats.map]'s (pinned from the vendored source).
     * The loop is bound to THIS attempt ([attempt] vs the
     * live attemptSeq) and to the layer's own running flag, so
     * a stopped or superseded session's loop exits on its own.
     */
    private fun startHevStatsLoop(attempt: Int) {
        Thread {
            while (tunnelRunning && attempt == attemptSeq) {
                try {
                    val mapped = HevStats.map(
                        runCatching { HevTunnel.TProxyGetStats() }.getOrNull()
                    )
                    if (mapped != null) {
                        hevUpBytes = mapped.first
                        hevDownBytes = mapped.second
                        XrayBridge.reportStats(this, mapped.first, mapped.second)
                        updateSpeedTotals(mapped.first, mapped.second)
                    }
                } catch (t: Throwable) {
                    Log.d(TAG, "hev stats: ${t.message}")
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
     * The VpnService side of the TUN: same addressing as the
     * sing-box template (XrayConfigBuilder's gateway constants),
     * full routes, the virtual DNS server, and the per-app lists
     * handed over in the start intent (SharedPreferences are not
     * reliable across processes, so MainActivity passes the lists
     * explicitly — they are computed there from PerAppStore).
     */
    private fun buildTunnel(include: List<String>?, exclude: List<String>?): ParcelFileDescriptor? {
        if (prepare(this) != null) throw IllegalStateException("android: missing vpn permission")
        val builder = Builder()
            .setSession("Cyber6")
            .setMtu(XrayConfigBuilder.TUN_MTU)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
        }
        for (cidr in listOf(XrayConfigBuilder.TUN_ADDRESS_V4, XrayConfigBuilder.TUN_ADDRESS_V6)) {
            val address = cidr.substringBefore('/')
            val prefix = cidr.substringAfter('/', "32").toIntOrNull() ?: 32
            builder.addAddress(address, prefix)
        }
        builder.addRoute("0.0.0.0", 0)
        builder.addRoute("::", 0)
        builder.addDnsServer(XrayConfigBuilder.TUN_DNS)
        // v1.3.2: SELF-EXCLUSION in every per-app mode — this is
        // what replaces the removed DialerController protect
        // bridge (see the class doc). Android routes by UID:
        // with our own package outside the TUN, EVERY socket the
        // :xray process opens (the core's outbound connections
        // above all) takes the physical network and can never
        // loop into the tunnel it carries, so libXray needs no
        // protect() callback at all. Mirrors MasqueVpnService
        // v1.1.3 exactly (addAllowedApplication and
        // addDisallowedApplication are mutually exclusive on one
        // Builder — hence the branch):
        //   - ONLY_SELECTED (include != null): an allowed list
        //     is exclusive by construction — our package is
        //     filtered out of it if it ever appears.
        //   - ALL (both null) and EXCEPT_SELECTED: the
        //     disallowed list is the user's picks PLUS our own
        //     package, always.
        if (include != null) {
            include.filter { it != packageName }.forEach { pkg ->
                try {
                    builder.addAllowedApplication(pkg)
                } catch (e: NameNotFoundException) {
                    Log.e(TAG, "addAllowedApplication failed", e)
                }
            }
        } else {
            val disallowed = LinkedHashSet<String>()
            exclude?.let { disallowed.addAll(it) }
            disallowed.add(packageName)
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

    // ---------- libXray invoke ----------

    private fun isCoreRunning(): Boolean = try {
        invoke("getXrayState", null).optBoolean("running", false)
    } catch (e: Throwable) {
        // v1.3.2: Throwable, not Exception (the v1.2.9 discipline)
        // — a linkage Error from the bridge must read as "not
        // running", never kill the caller before its marker.
        false
    }

    /** Up to [count] free loopback ports from the core (v1.3.0:
     *  the session needs two — SOCKS + metrics). */
    private fun freePorts(count: Int): List<Int> = try {
        val data = invoke("getFreePorts", JSONObject().put("count", count))
        val ports = data.optJSONArray("ports")
        if (ports == null) emptyList()
        else (0 until ports.length()).map { ports.getInt(it) }
    } catch (e: Throwable) {
        Log.w(TAG, "getFreePorts failed: ${e.message}")
        emptyList()
    }

    /**
     * One libXray invoke round trip. Returns the response `data`
     * object (empty when the method has none); throws with the
     * core's own error text on failure.
     */
    private fun invoke(method: String, payload: JSONObject?): JSONObject {
        val request = JSONObject()
            .put("apiVersion", 3)
            .put("method", method)
        if (payload != null) request.put("payload", payload)
        val raw = LibXray.invoke(request.toString())
        val response = try {
            JSONObject(raw)
        } catch (e: Exception) {
            throw IllegalStateException("libXray returned an unreadable response for $method")
        }
        if (!response.optBoolean("success", false)) {
            throw IllegalStateException(
                response.optString("error").ifBlank { "libXray $method failed" }
            )
        }
        return response.optJSONObject("data") ?: JSONObject()
    }

    // ---------- state reporting ----------

    private fun report(status: String, error: String? = null) {
        XrayBridge.report(
            this,
            XrayBridge.State(
                status = status,
                profileName = profileName,
                profileId = profileId,
                error = error,
                metricsPort = if (status == XrayBridge.ST_STARTED) metricsPort else 0,
                socksPort = if (status == XrayBridge.ST_STARTED) socksPort else 0,
                hevUpBytes = if (status == XrayBridge.ST_STARTED) hevUpBytes else -1L,
                hevDownBytes = if (status == XrayBridge.ST_STARTED) hevDownBytes else -1L,
                startedAtMillis = if (status == XrayBridge.ST_STARTED) startedAt else 0L,
                // v1.2.9: every report carries the attempt's stage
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
            Intent(this, XrayVpnService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val pauseResumeIntent = PendingIntent.getService(
            this, 2,
            Intent(this, XrayVpnService::class.java).setAction(
                if (paused) ACTION_RESUME else ACTION_PAUSE
            ),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val switchIntent = PendingIntent.getActivity(
            this, 3,
            Intent(this, SwitchActivity::class.java)
                .setFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                ),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return VpnNotification.build(
            this, CHANNEL_ID, text, notifLocation, startedAt,
            paused, openIntent, pauseResumeIntent, stopIntent, switchIntent, notifSpeedLine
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
