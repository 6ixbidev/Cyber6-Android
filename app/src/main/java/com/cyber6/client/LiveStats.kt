package com.cyber6.client

import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.util.Log
import io.nekohasekai.libbox.CommandClient
import io.nekohasekai.libbox.CommandClientHandler
import io.nekohasekai.libbox.CommandClientOptions
import io.nekohasekai.libbox.ConnectionEvents
import io.nekohasekai.libbox.DnsQuery
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.LogIterator
import io.nekohasekai.libbox.OutboundGroupItemIterator
import io.nekohasekai.libbox.OutboundGroupIterator
import io.nekohasekai.libbox.StatusMessage
import io.nekohasekai.libbox.StringIterator
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/**
 * Cyber6 v0.8 — live stats for the connect hero.
 *
 * [TrafficMonitor] subscribes to the running core through its own
 * libbox CommandClient (CommandStatus + CommandLog), exactly like
 * SFA's dashboard clients — it never touches the VPN service or the
 * ping tester's clients. From StatusMessage it takes the session
 * traffic totals; per-second speeds are computed from the totals'
 * deltas between two status pushes (robust to whatever interval
 * the core uses). It also counts the core's log lines (the hero's
 * third info column) and the core's in+out connection count.
 * If the core reports trafficAvailable=false the hero shows "—"
 * instead of inventing numbers.
 *
 * [ExitInfo] resolves the connected config's EXIT-IP country: once
 * a session is up it queries a free IP-geolocation endpoint. For
 * sing-box sessions the request is a plain HTTPS fetch from the
 * app process — while the VPN is up that request itself travels
 * through the tunnel (in the All-apps and Bypass-selected
 * per-app modes), so the answer describes the tunnel's exit,
 * never the profile's name. v1.3.3: XRAY sessions are
 * different — since v1.3.2 the Xray TUN excludes our own
 * package in EVERY per-app mode (the UID-routing protection),
 * so a plain fetch from the app would report the DIRECT
 * network's country, not the exit. For those sessions the
 * lookup is carried through the session's own loopback SOCKS
 * port ([Socks5Http]), which is the tunnel by construction.
 * The result is cached per connection session and reset on
 * disconnect. [DirectInfo] is the disconnected-state twin:
 * the device's direct public IP + country, shown by the hero
 * before any connection exists.
 *
 * v0.9.2 fix: the lookup originally used plain http://ip-api.com.
 * The manifest declares no usesCleartextTraffic opt-in, and with
 * targetSdk 34 Android blocks cleartext HTTP by default — every
 * lookup threw "Cleartext HTTP traffic to ip-api.com not
 * permitted", the catch swallowed it, and COUNTRY stayed "—"
 * forever on device. The endpoints are HTTPS now (ipwho.is with
 * an ipapi.co fallback), so no cleartext is involved at all.
 */

/**
 * v1.3.3 — parse one /debug/vars body from the Xray core's
 * metrics endpoint into the "proxy" outbound's (uplink,
 * downlink) totals, or null when the body carries neither
 * known shape. A standalone object (no Android state) so the
 * parser is JVM-testable; [TrafficMonitor.startXray] is the
 * only caller.
 *
 * The CURRENT shape (Xray 26.11.9, proven on the desktop rig
 * with the real core): the counters are NESTED —
 * `stats.outbound.proxy.{uplink,downlink}` — because
 * app/metrics' handler builds that dict from the stats
 * manager's VisitCounters. The v1.0-era FLAT expvar keys
 * (`outbound>>>proxy>>>traffic>>>uplink`) no longer exist in
 * the response at all (only cmdline / memstats / observatory /
 * stats remain), which is why v1.3.0–v1.3.2 showed "—" for
 * Xray traffic: optLong on the missing flat keys returned -1
 * forever and the snapshot never became available. The config
 * wiring (stats + policy + metrics) was always correct — the
 * rig proved the nested counters moving (a 3 MB SOCKS-fed
 * fetch through the tunnel took proxy downlink 2 → 3,000,209).
 * The flat keys are still accepted as a fallback for older
 * core builds.
 */
object XrayVars {
    fun parse(body: String): Pair<Long, Long>? {
        val vars = try {
            JSONObject(body)
        } catch (e: Exception) {
            return null
        }
        val proxy = vars.optJSONObject("stats")
            ?.optJSONObject("outbound")
            ?.optJSONObject("proxy")
        if (proxy != null && (proxy.has("uplink") || proxy.has("downlink"))) {
            return proxy.optLong("uplink", 0L) to proxy.optLong("downlink", 0L)
        }
        val up = vars.optLong("outbound>>>proxy>>>traffic>>>uplink", -1L)
        val down = vars.optLong("outbound>>>proxy>>>traffic>>>downlink", -1L)
        return if (up >= 0 && down >= 0) up to down else null
    }
}

/**
 * v1.3.5: the Xray traffic path as ONE pure unit — raw
 * `/debug/vars` body in, the exact [TrafficMonitor.Snapshot]
 * fields the hero binds out (totals + per-second rates from
 * deltas against the previous accepted body). Extracted from
 * the poll loop so the FULL path (core response → parser →
 * monitor math → hero fields) is regression-testable on the
 * JVM: a UI-layer change elsewhere can no longer silently
 * kill the hero values without this unit's test failing.
 * A body with no usable counters yields null (the caller
 * keeps the previous snapshot); [reset] re-baselines after a
 * retarget so two different cores' counters are never diffed.
 */
class XrayTrafficTicker {
    private var baseUp = -1L
    private var baseDown = -1L
    private var baseAt = 0L

    fun reset() {
        baseUp = -1L
        baseDown = -1L
        baseAt = 0L
    }

    fun feed(body: String, nowMillis: Long): TrafficMonitor.Snapshot? {
        val totals = XrayVars.parse(body) ?: return null
        val upTotal = totals.first
        val downTotal = totals.second
        var upRate = 0L
        var downRate = 0L
        if (baseAt > 0 && nowMillis > baseAt && baseUp >= 0 && baseDown >= 0) {
            val dtSec = (nowMillis - baseAt) / 1000.0
            if (dtSec > 0.2) {
                upRate = ((upTotal - baseUp) / dtSec).toLong().coerceAtLeast(0)
                downRate = ((downTotal - baseDown) / dtSec).toLong().coerceAtLeast(0)
            }
        }
        baseUp = upTotal
        baseDown = downTotal
        baseAt = nowMillis
        return TrafficMonitor.Snapshot(
            upRate = upRate,
            downRate = downRate,
            upTotal = upTotal,
            downTotal = downTotal,
            connections = 0,
            trafficAvailable = true,
            hasData = true
        )
    }
}

/**
 * v1.3.6 — the Xray traffic path with TWO sources and one
 * pure selection rule. The v1.3.3–v1.3.5 design depended on a
 * single source — the core's /debug/vars metrics endpoint —
 * and on the phone that source was stone dead for a reason
 * the desktop rig could not see (Android's cleartext policy
 * refuses the loopback HTTP poll under targetSdk 34 with no
 * opt-in; core/XRAY.md §14). The metrics poll is fixed (a
 * loopback-only cleartext exemption), but the hero no longer
 * DEPENDS on it: the :xray service also publishes the
 * tun2socks layer's own TUN byte counters (hev, via
 * XrayBridge.State) — a source that exists whenever traffic
 * flows, with no HTTP, no port allocation and no core stats
 * policy in between.
 *
 * Selection ([chooseSource], pure and JVM-tested):
 *  - metrics fresh (a parseable body within [FRESH_MS]) AND
 *    its counters have demonstrably moved → METRICS (the
 *    core's own accounting wins when it provably works);
 *  - else hev has data AND its counters moved → HEV (metrics
 *    is dead, frozen, or answering without counting — the
 *    field failure's shape);
 *  - else metrics fresh → METRICS (an idle session: nothing
 *    has moved anywhere, metrics is alive, show its totals);
 *  - else hev has data → HEV;
 *  - else no source → no snapshot (the hero keeps "—").
 *
 * Each source keeps its OWN delta baseline, and a source
 * switch re-baselines the rate math (first snapshot from the
 * new source carries its totals with zero rates): the two
 * accountings (core proxy payload vs TUN wire bytes) are
 * never diffed against each other, never double-counted and
 * never go negative.
 */
class XrayDualTicker {

    enum class Source { METRICS, HEV }

    private class Feed {
        var lastUp = -1L
        var lastDown = -1L
        var lastFeedAt = 0L
        var moved = false
        // Rate baseline: the totals as of the previous
        // snapshot() that used THIS source.
        var baseUp = -1L
        var baseDown = -1L
        var baseAt = 0L

        fun accept(up: Long, down: Long, now: Long) {
            if (lastUp >= 0 && (up > lastUp || down > lastDown)) moved = true
            lastUp = up
            lastDown = down
            lastFeedAt = now
        }

        fun reset() {
            lastUp = -1L; lastDown = -1L; lastFeedAt = 0L
            moved = false
            baseUp = -1L; baseDown = -1L; baseAt = 0L
        }
    }

    private val metrics = Feed()
    private val hev = Feed()
    private var active: Source? = null

    /** Feed one /debug/vars body; false when it carried no usable counters. */
    fun feedMetrics(body: String, nowMillis: Long): Boolean {
        val totals = XrayVars.parse(body) ?: return false
        metrics.accept(totals.first, totals.second, nowMillis)
        return true
    }

    /** Feed one hev sample (already direction-mapped by [HevStats]). */
    fun feedHev(upBytes: Long, downBytes: Long, nowMillis: Long) {
        if (upBytes < 0 || downBytes < 0) return
        hev.accept(upBytes, downBytes, nowMillis)
    }

    /** The metrics port moved (retarget): the old core's counters are meaningless now. */
    fun resetMetrics() {
        metrics.reset()
        if (active == Source.METRICS) active = null
    }

    fun reset() {
        metrics.reset()
        hev.reset()
        active = null
    }

    fun snapshot(nowMillis: Long): TrafficMonitor.Snapshot? {
        val chosen = chooseSource(
            metricsFresh = metrics.lastFeedAt > 0 && nowMillis - metrics.lastFeedAt <= FRESH_MS,
            metricsMoved = metrics.moved,
            metricsHas = metrics.lastFeedAt > 0,
            hevMoved = hev.moved,
            hevHas = hev.lastFeedAt > 0
        ) ?: return null
        val f = if (chosen == Source.METRICS) metrics else hev
        if (active != chosen) {
            // Source switch: re-baseline the rate math on the
            // new source — its first snapshot reports totals
            // with zero rates, never a diff against the other
            // source's accounting.
            active = chosen
            f.baseUp = -1L; f.baseDown = -1L; f.baseAt = 0L
        }
        var upRate = 0L
        var downRate = 0L
        if (f.baseAt > 0 && nowMillis > f.baseAt && f.baseUp >= 0 && f.baseDown >= 0) {
            val dtSec = (nowMillis - f.baseAt) / 1000.0
            if (dtSec > 0.2) {
                upRate = ((f.lastUp - f.baseUp) / dtSec).toLong().coerceAtLeast(0)
                downRate = ((f.lastDown - f.baseDown) / dtSec).toLong().coerceAtLeast(0)
            }
        }
        f.baseUp = f.lastUp
        f.baseDown = f.lastDown
        f.baseAt = nowMillis
        return TrafficMonitor.Snapshot(
            upRate = upRate,
            downRate = downRate,
            upTotal = f.lastUp,
            downTotal = f.lastDown,
            connections = 0,
            trafficAvailable = true,
            hasData = true
        )
    }

    companion object {
        /** A metrics body counts as fresh for this long after its last parseable poll. */
        const val FRESH_MS = 4_000L

        /** The pure selection rule (see the class doc). JVM-tested as a matrix. */
        fun chooseSource(
            metricsFresh: Boolean,
            metricsMoved: Boolean,
            metricsHas: Boolean,
            hevMoved: Boolean,
            hevHas: Boolean
        ): Source? = when {
            metricsFresh && metricsMoved -> Source.METRICS
            hevHas && hevMoved -> Source.HEV
            metricsFresh -> Source.METRICS
            hevHas -> Source.HEV
            metricsHas -> Source.METRICS
            else -> null
        }
    }
}

/**
 * v1.3.6 — the hero info card's PING-column visibility rule
 * (user order): while a WireGuard or MASQUE session is
 * CONNECTED, the card has NO ping column at all (it reflows
 * to COUNTRY | LOG); V2Ray sessions keep the column exactly
 * as before, and the disconnected rendering is unchanged.
 * The rule follows the LIVE session — the live engine plus
 * the live profile's badge — never the selected tab: a user
 * browsing the V2Ray tab while a WireGuard tunnel is up
 * still sees the WireGuard-shaped card. "No ping concept"
 * reuses the standing family classifier
 * ([ConfigBuilder.isPingTestable]: WG/AWG/WARP/MASQUE are
 * not ping-testable); the MASQUE engine check covers the
 * case where the live profile cannot be resolved by id.
 * PURE (JVM-tested as a matrix).
 */
object InfoCardPolicy {
    fun pingColumnVisible(
        connected: Boolean,
        liveEngine: CoreEngine?,
        liveBadge: String?
    ): Boolean {
        if (!connected) return true
        if (liveEngine == CoreEngine.MASQUE) return false
        if (liveBadge != null && !ConfigBuilder.isPingTestable(liveBadge)) return false
        return true
    }
}

object TrafficMonitor {
    private const val TAG = "TrafficMonitor"

    data class Snapshot(
        val upRate: Long = 0,
        val downRate: Long = 0,
        val upTotal: Long = 0,
        val downTotal: Long = 0,
        val connections: Int = 0,
        val logLines: Int = 0,
        val trafficAvailable: Boolean = false,
        val hasData: Boolean = false,
        // v1.0: MASQUE sessions have no log-line feed — the LOG
        // column shows "—" for them instead of a fake 0. (Xray
        // sessions joined them until v1.2.9 gave the Xray core
        // file logs, counted by startXray via XrayLog.)
        val logAvailable: Boolean = true
    )

    @Volatile var snapshot: Snapshot = Snapshot()
        private set

    private val mainHandler = Handler(Looper.getMainLooper())
    private val listeners = mutableListOf<() -> Unit>()

    @Volatile private var client: CommandClient? = null
    @Volatile private var running = false

    private var lastUpTotal = -1L
    private var lastDownTotal = -1L
    private var lastStamp = 0L
    private var logCount = 0

    fun addListener(l: () -> Unit) { synchronized(listeners) { listeners.add(l) } }
    fun removeListener(l: () -> Unit) { synchronized(listeners) { listeners.remove(l) } }

    private fun notifyListeners() {
        val snap = synchronized(listeners) { listeners.toList() }
        mainHandler.post { snap.forEach { it() } }
    }

    val isRunning: Boolean get() = running

    // v1.3.5: the monitor knows WHICH engine's feed its loop is
    // polling. refresh() reconciles the loop against the live
    // session on every pass — a loop left running in the wrong
    // mode (or, for Xray, aimed at a stale metrics port) is
    // retargeted / restarted instead of polling a dead endpoint
    // for the whole session while the hero shows "—".
    enum class Mode { NONE, SINGBOX, XRAY, MASQUE }

    @Volatile private var mode = Mode.NONE
    @Volatile private var xrayPort = 0
    @Volatile private var xrayThread: Thread? = null

    val currentMode: Mode get() = mode

    /**
     * v1.3.5: point a RUNNING Xray poll loop at a (new) metrics
     * port. The loop reads the port fresh every pass and
     * re-baselines its delta math when the port changes, so a
     * service restart that moved the endpoint heals on the next
     * refresh() instead of never. Returns false when no Xray
     * loop is running (the caller then starts one).
     */
    fun retargetXray(port: Int): Boolean {
        if (!running || mode != Mode.XRAY) return false
        if (port > 0) xrayPort = port
        return true
    }

    fun start() {
        if (running) return
        running = true
        mode = Mode.SINGBOX
        snapshot = Snapshot()
        lastUpTotal = -1L; lastDownTotal = -1L; lastStamp = 0L; logCount = 0
        // v1.2.2: a new sing-box session starts with a fresh core-log
        // buffer (the previous session's lines stay readable until
        // this moment — see CoreLog).
        CoreLog.clear()
        Thread {
            try {
                val options = CommandClientOptions()
                options.addCommand(Libbox.CommandStatus)
                options.addCommand(Libbox.CommandLog)
                // Go time.Duration (nanoseconds): one status push / second.
                options.statusInterval = 1_000_000_000L
                val c = Libbox.newCommandClient(StatusHandler(), options)
                client = c
                c.connect()
            } catch (e: Exception) {
                Log.w(TAG, "status client failed: ${e.message}")
                running = false
            }
        }.start()
    }

    /**
     * v1.0 — Xray sessions: poll the core's metrics endpoint
     * (libXray's documented pattern: the config carries
     * `"metrics": {"listen": "127.0.0.1:<port>"}` + stats/policy,
     * and counters are read over plain HTTP from /debug/vars).
     * The metrics server lives in the `:xray` process; loopback
     * crosses the process boundary. Totals are the "proxy"
     * outbound's counters; rates are per-second deltas, computed
     * exactly like the sing-box path. Xray exposes no connection
     * count here.
     *
     * v1.3.6: the metrics feed is now only ONE of the loop's
     * two sources (see [XrayDualTicker]) — the tun2socks
     * layer's TUN counters arrive via the bridge state and
     * take over whenever the metrics side is dead or frozen,
     * so a port of 0 (no metrics allocation) no longer means
     * unavailable traffic, and neither does a dead endpoint.
     * (The poll itself also works again on-device: the
     * loopback cleartext exemption in
     * res/xml/network_security_config.xml — without it,
     * Android's policy refused every poll before v1.3.6.)
     *
     * v1.2.9: the same loop counts the session's FILE log lines
     * (XrayLog — the config points the core's access/error logs
     * at files under filesDir), so the hero LOG card shows a real
     * count for Xray sessions and the log view behind it reads
     * the same files. logAvailable is true from this monitor's
     * first pass; a zero count is honest (the core writes its
     * startup lines immediately at loglevel info).
     */
    fun startXray(metricsPort: Int) {
        if (running) {
            // v1.3.5: already polling — an Xray loop just
            // retargets to the live port; a loop in another
            // engine's mode is replaced.
            if (mode == Mode.XRAY) {
                retargetXray(metricsPort)
                return
            }
            stop()
        }
        running = true
        mode = Mode.XRAY
        xrayPort = metricsPort
        snapshot = Snapshot()
        lastUpTotal = -1L; lastDownTotal = -1L; lastStamp = 0L; logCount = 0
        if (metricsPort <= 0) {
            Log.w(TAG, "xray metrics port unavailable; traffic will show as unavailable")
        }
        // v1.3.5: the per-pass math lives in a pure ticker
        // (JVM-tested end-to-end). The loop reads the CURRENT
        // target port every pass (see retargetXray) and
        // re-baselines the metrics side when the port changes.
        // v1.3.6: the ticker is DUAL-source (XrayDualTicker) —
        // the core metrics above, plus the tun2socks layer's
        // own TUN counters, which the :xray service publishes
        // ~1/s into the bridge state (XrayBridge.reportStats).
        // The hev source is the device-truth fallback that
        // keeps the hero honest even if the metrics endpoint
        // is stone dead (the v1.3.3–v1.3.5 field failure: the
        // poll itself was refused by Android's cleartext
        // policy — the loopback exemption in
        // network_security_config.xml fixes the poll, and this
        // second source means a metrics-side death can never
        // again present as a dead hero).
        val ticker = XrayDualTicker()
        var polledPort = metricsPort
        var consecutiveFailures = 0
        val thread = Thread {
            try {
                while (running) {
                    val port = xrayPort
                    if (port != polledPort) {
                        polledPort = port
                        ticker.resetMetrics()
                    }
                    if (port > 0) {
                        try {
                            val conn = URL("http://127.0.0.1:$port/debug/vars")
                                .openConnection() as HttpURLConnection
                            conn.connectTimeout = 2000
                            conn.readTimeout = 2000
                            val body = conn.inputStream.bufferedReader().use { it.readText() }
                            // v1.3.3: the counters live in the
                            // NESTED stats dict on this core (see
                            // XrayVars) — the flat keys this loop
                            // read until now no longer exist.
                            if (ticker.feedMetrics(body, System.currentTimeMillis())) {
                                consecutiveFailures = 0
                            } else if (++consecutiveFailures == 5) {
                                // v1.3.5: five straight unusable
                                // bodies is no longer "lag" —
                                // say so at WARN instead of
                                // silently showing "—" forever.
                                Log.w(TAG, "xray metrics: no usable counters after 5 polls (port $port)")
                            }
                        } catch (t: Throwable) {
                            // v1.3.5: Throwable, not just
                            // Exception — an Error here used to
                            // kill the loop while `running`
                            // stayed true, so nothing ever
                            // re-armed the monitor.
                            if (++consecutiveFailures == 5) {
                                Log.w(TAG, "xray metrics poll failing: ${t.message}")
                            }
                        }
                    }
                    // v1.3.6: the hev feed — the bridge state
                    // carries the :xray service's ~1/s samples
                    // of the TUN counters for the STARTED
                    // session. Read every pass (the MASQUE
                    // stats-file pattern); a stale or absent
                    // feed simply never reaches the ticker.
                    try {
                        val st = XrayBridge.readState(Cyber6App.instance)
                        if (st != null && st.status == XrayBridge.ST_STARTED) {
                            ticker.feedHev(
                                st.hevUpBytes, st.hevDownBytes,
                                System.currentTimeMillis()
                            )
                        }
                    } catch (t: Throwable) {
                        Log.d(TAG, "xray hev stats read: ${t.message}")
                    }
                    val dualSnap = ticker.snapshot(System.currentTimeMillis())
                    if (dualSnap != null) {
                        snapshot = dualSnap.copy(
                            logLines = snapshot.logLines,
                            logAvailable = snapshot.logAvailable
                        )
                    }
                    // v1.2.9: file-log line count for the LOG card —
                    // applied AFTER the metrics block so a wholesale
                    // snapshot update can never clobber it back to
                    // "unavailable" within the same pass.
                    try {
                        val lines = XrayLog.countLines(Cyber6App.instance.filesDir)
                        snapshot = snapshot.copy(
                            logLines = lines,
                            logAvailable = true,
                            hasData = true
                        )
                        notifyListeners()
                    } catch (t: Throwable) {
                        Log.d(TAG, "xray log count: ${t.message}")
                    }
                    try {
                        Thread.sleep(1000)
                    } catch (e: InterruptedException) {
                        break
                    }
                }
            } finally {
                // v1.3.5: if this loop dies for ANY reason it
                // must not leave `running` stuck true — that
                // wedge is what made a dead monitor unrecoverable
                // until the next connect. Only clear the flags
                // when this thread is still the registered one,
                // so a replacement loop is never clobbered.
                if (xrayThread === Thread.currentThread()) {
                    running = false
                    if (mode == Mode.XRAY) mode = Mode.NONE
                }
            }
        }
        xrayThread = thread
        thread.start()
    }

    /**
     * v1.1 — MASQUE sessions: the :masque process's service
     * copies masquelib's TUN byte counters into the bridge stats
     * file ~1/s; this polls the file and computes rates from
     * deltas exactly like the other paths. v1.9.7: the LOG
     * column counts the MASQUE session-log lines.
     */
    fun startMasque() {
        if (running) return
        running = true
        mode = Mode.MASQUE
        snapshot = Snapshot()
        lastUpTotal = -1L; lastDownTotal = -1L; lastStamp = 0L; logCount = 0
        Thread {
            while (running) {
                try {
                    val stats = MasqueBridge.readStats(Cyber6App.instance)
                    if (stats != null && stats.upTotal >= 0 && stats.downTotal >= 0) {
                        val now = System.currentTimeMillis()
                        var upRate = 0L
                        var downRate = 0L
                        if (lastStamp > 0 && now > lastStamp) {
                            val dtSec = (now - lastStamp) / 1000.0
                            if (dtSec > 0.2) {
                                upRate = ((stats.upTotal - lastUpTotal) / dtSec)
                                    .toLong().coerceAtLeast(0)
                                downRate = ((stats.downTotal - lastDownTotal) / dtSec)
                                    .toLong().coerceAtLeast(0)
                            }
                        }
                        lastUpTotal = stats.upTotal
                        lastDownTotal = stats.downTotal
                        lastStamp = now
                        snapshot = Snapshot(
                            upRate = upRate,
                            downRate = downRate,
                            upTotal = stats.upTotal,
                            downTotal = stats.downTotal,
                            connections = 0,
                            logLines = MasqueBridge
                                .readLogLines(Cyber6App.instance).size,
                            trafficAvailable = true,
                            hasData = true,
                            logAvailable = true
                        )
                        notifyListeners()
                    }
                } catch (e: Exception) {
                    Log.d(TAG, "masque stats poll: ${e.message}")
                }
                try {
                    Thread.sleep(1000)
                } catch (e: InterruptedException) {
                    break
                }
            }
        }.start()
    }

    fun stop() {
        running = false
        mode = Mode.NONE
        xrayPort = 0
        val c = client
        client = null
        if (c != null) {
            Thread { runCatching { c.disconnect() } }.start()
        }
        snapshot = Snapshot()
    }

    private class StatusHandler : CommandClientHandler {
        override fun clearLogs() {}
        override fun connected() {}
        override fun disconnected(message: String?) {}
        override fun initializeClashMode(mode: StringIterator?, currentMode: String?) {}
        override fun setDefaultLogLevel(level: Int) {}
        override fun updateClashMode(mode: String?) {}
        override fun writeConnectionEvents(events: ConnectionEvents?) {}
        override fun writeDNSQuery(query: DnsQuery?) {}
        override fun writeGroups(groups: OutboundGroupIterator?) {}
        override fun writeOutbounds(outbounds: OutboundGroupItemIterator?) {}

        override fun writeLogs(logs: LogIterator?) {
            if (logs == null) return
            var n = 0
            try {
                while (logs.hasNext()) {
                    val entry = logs.next()
                    // v1.2.2: keep the actual lines (CoreLog ring
                    // buffer, shown by the hero LOG card's log view)
                    // instead of only counting them.
                    try {
                        CoreLog.add(entry.message)
                    } catch (_: Exception) {
                    }
                    n++
                }
            } catch (_: Exception) {
            }
            if (n > 0) {
                logCount += n
                snapshot = snapshot.copy(logLines = logCount, hasData = true)
                notifyListeners()
            }
        }

        override fun writeStatus(status: StatusMessage?) {
            if (status == null) return
            val now = System.currentTimeMillis()
            val upTotal = status.uplinkTotal
            val downTotal = status.downlinkTotal
            var upRate = 0L
            var downRate = 0L
            if (lastStamp > 0 && now > lastStamp) {
                val dtSec = (now - lastStamp) / 1000.0
                if (dtSec > 0.2) {
                    upRate = ((upTotal - lastUpTotal) / dtSec).toLong().coerceAtLeast(0)
                    downRate = ((downTotal - lastDownTotal) / dtSec).toLong().coerceAtLeast(0)
                }
            }
            lastUpTotal = upTotal
            lastDownTotal = downTotal
            lastStamp = now
            snapshot = snapshot.copy(
                upRate = upRate,
                downRate = downRate,
                upTotal = upTotal,
                downTotal = downTotal,
                connections = status.connectionsIn + status.connectionsOut,
                trafficAvailable = status.trafficAvailable,
                hasData = true
            )
            notifyListeners()
        }
    }
}

/**
 * v1.3.3 — a minimal SOCKS5 client for the session's loopback
 * SOCKS port, just enough to carry one HTTPS request through
 * the RUNNING tunnel. Needed because the app process itself is
 * UID-excluded from the Xray TUN (v1.3.2), so only traffic that
 * enters through the core's SOCKS inbound describes the
 * tunnel. Pure java.net — no new libraries. All functions are
 * blocking; call them from a worker thread.
 */
object Socks5Http {
    private const val TAG = "Socks5Http"
    private const val MAX_BODY_BYTES = 256 * 1024

    /** SOCKS5 greeting: VER 5, one method, NO-AUTH. PURE (JVM-tested). */
    fun greeting(): ByteArray = byteArrayOf(5, 1, 0)

    /**
     * SOCKS5 CONNECT request for a DOMAIN target (ATYP 0x03) —
     * the core resolves the name with its own DNS module, so
     * the lookup name never leaks to the direct resolver.
     * PURE (JVM-tested).
     */
    fun connectRequest(host: String, port: Int): ByteArray {
        val h = host.toByteArray(Charsets.UTF_8)
        require(h.isNotEmpty() && h.size <= 255) { "bad host" }
        val out = java.io.ByteArrayOutputStream(h.size + 7)
        out.write(byteArrayOf(5, 1, 0, 3, h.size.toByte()))
        out.write(h)
        out.write(byteArrayOf((port shr 8).toByte(), port.toByte()))
        return out.toByteArray()
    }

    /**
     * Open a TLS-over-SOCKS stream to [host]:443 via
     * 127.0.0.1:[socksPort] and hand it to [block]; returns the
     * block's result, or null on any failure (logged, never
     * thrown). The TLS handshake uses the platform roots with
     * SNI + hostname verification against [host] (the platform
     * default verifier applies to the SSLSocket once
     * endpoint identification is enabled below).
     */
    private fun <T> withTunnelStream(
        socksPort: Int,
        host: String,
        timeoutMs: Int,
        socketHook: ((java.net.Socket) -> Unit)? = null,
        block: (java.io.InputStream, java.io.OutputStream) -> T
    ): T? {
        var raw: java.net.Socket? = null
        var tls: javax.net.ssl.SSLSocket? = null
        try {
            val sock = java.net.Socket()
            raw = sock
            // v1.5.1: let a caller (the speed test) keep the raw
            // socket so it can ABORT a blocked transfer by closing
            // it — soTimeout bounds reads only, never writes.
            socketHook?.invoke(sock)
            sock.connect(java.net.InetSocketAddress("127.0.0.1", socksPort), timeoutMs)
            sock.soTimeout = timeoutMs
            val rin = sock.getInputStream()
            val rout = sock.getOutputStream()
            rout.write(greeting())
            rout.flush()
            val g = ByteArray(2)
            readFully(rin, g)
            if (g[0] != 5.toByte() || g[1] != 0.toByte()) {
                Log.w(TAG, "socks greeting rejected: ${g[0]},${g[1]}")
                return null
            }
            rout.write(connectRequest(host, 443))
            rout.flush()
            val head = ByteArray(4)
            readFully(rin, head)
            if (head[0] != 5.toByte() || head[1] != 0.toByte()) {
                Log.w(TAG, "socks connect refused: rep=${head[1]}")
                return null
            }
            // Skip the bound address per ATYP, plus its port.
            when (head[3].toInt()) {
                1 -> readFully(rin, ByteArray(4 + 2))
                3 -> {
                    val len = ByteArray(1)
                    readFully(rin, len)
                    readFully(rin, ByteArray((len[0].toInt() and 0xFF) + 2))
                }
                4 -> readFully(rin, ByteArray(16 + 2))
                else -> return null
            }
            val factory = javax.net.ssl.SSLSocketFactory.getDefault()
                as javax.net.ssl.SSLSocketFactory
            val secure = factory.createSocket(sock, host, 443, true)
                as javax.net.ssl.SSLSocket
            tls = secure
            val params = secure.sslParameters
            params.endpointIdentificationAlgorithm = "HTTPS"
            params.serverNames =
                listOf<javax.net.ssl.SNIServerName>(javax.net.ssl.SNIHostName(host))
            secure.sslParameters = params
            secure.startHandshake()
            return block(secure.getInputStream(), secure.getOutputStream())
        } catch (e: Exception) {
            Log.w(TAG, "socks https to $host failed: ${e.message}")
            return null
        } finally {
            runCatching { tls?.close() }
            runCatching { raw?.close() }
        }
    }

    private fun readFully(input: java.io.InputStream, buf: ByteArray) {
        var off = 0
        while (off < buf.size) {
            val n = input.read(buf, off, buf.size - off)
            if (n < 0) throw java.io.EOFException("stream closed")
            off += n
        }
    }

    private fun requestHead(url: URL, userAgent: String): String {
        val path = url.path.ifBlank { "/" } +
            if (url.query.isNullOrBlank()) "" else "?${url.query}"
        return "GET $path HTTP/1.1\r\n" +
            "Host: ${url.host}\r\n" +
            "User-Agent: $userAgent\r\n" +
            "Accept: */*\r\n" +
            "Connection: close\r\n\r\n"
    }

    /**
     * v1.5.0 — hand a caller the raw TLS-over-SOCKS streams to
     * [host]:443 (the same tunnel stream [getHttps] uses), for
     * the speed test, which needs to stream large bodies both
     * ways and time them itself. Returns the block's result,
     * or null on any failure.
     */
    fun <T> openHttpsStream(
        socksPort: Int,
        host: String,
        timeoutMs: Int,
        socketHook: ((java.net.Socket) -> Unit)? = null,
        block: (java.io.InputStream, java.io.OutputStream) -> T
    ): T? = withTunnelStream(socksPort, host, timeoutMs, socketHook, block)

    /**
     * HTTPS GET of [url] through the tunnel; returns
     * (status, body) or null. Redirects are NOT followed (the
     * geolocation endpoints answer 200 directly; the caller
     * treats any non-200 as a failure and moves on).
     */
    fun getHttps(socksPort: Int, url: String, timeoutMs: Int = 8000): Pair<Int, String>? {
        val u = try {
            URL(url)
        } catch (e: Exception) {
            return null
        }
        if (u.protocol != "https") return null
        return withTunnelStream(socksPort, u.host, timeoutMs) { input, output ->
            output.write(requestHead(u, "Cyber6/1.3.3 Android").toByteArray(Charsets.UTF_8))
            output.flush()
            val raw = readCapped(input)
            parseResponse(raw)
        }
    }

    /**
     * Time one HTTPS fetch of [url] through the tunnel: ms from
     * just before the SOCKS connect until the response status
     * line has been read, or -1 on failure. This is the live
     * session's real latency for the profile's own path — the
     * post-connect ping measurement ([LivePing]).
     */
    fun timedFetchMs(socksPort: Int, url: String, timeoutMs: Int = 5000): Long {
        val u = try {
            URL(url)
        } catch (e: Exception) {
            return -1L
        }
        if (u.protocol != "https") return -1L
        val started = System.nanoTime()
        val status = withTunnelStream(socksPort, u.host, timeoutMs) { input, output ->
            output.write(requestHead(u, "Cyber6/1.3.3 Android").toByteArray(Charsets.UTF_8))
            output.flush()
            val line = readLine(input)
            parseStatusLine(line)
        } ?: return -1L
        val ms = (System.nanoTime() - started) / 1_000_000L
        // Any well-formed HTTP status counts as an answer (the
        // generate_204 target answers 204); a non-answer is a
        // failed measurement, not a 0 ms one.
        return if (status in 100..599) ms else -1L
    }

    private fun readCapped(input: java.io.InputStream): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (total < MAX_BODY_BYTES) {
            val n = input.read(buf, 0, minOf(buf.size, MAX_BODY_BYTES - total))
            if (n < 0) break
            out.write(buf, 0, n)
            total += n
        }
        return out.toByteArray()
    }

    private fun readLine(input: java.io.InputStream): String {
        val out = java.io.ByteArrayOutputStream()
        var prev = -1
        while (out.size() < 8192) {
            val b = input.read()
            if (b < 0) break
            if (prev == '\r'.code && b == '\n'.code) {
                val bytes = out.toByteArray()
                return String(bytes, 0, bytes.size - 1, Charsets.UTF_8)
            }
            out.write(b)
            prev = b
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }

    /** Status code from an HTTP status line, -1 if unreadable. PURE (JVM-tested). */
    fun parseStatusLine(line: String): Int {
        if (!line.startsWith("HTTP/")) return -1
        val parts = line.split(' ')
        if (parts.size < 2) return -1
        return parts[1].toIntOrNull() ?: -1
    }

    /** Split a raw HTTP response into (status, body). PURE (JVM-tested). */
    fun parseResponse(raw: ByteArray): Pair<Int, String> {
        val text = String(raw, Charsets.UTF_8)
        val status = parseStatusLine(text.lineSequence().firstOrNull() ?: "")
        val split = text.indexOf("\r\n\r\n")
        val body = if (split >= 0) text.substring(split + 4) else ""
        return status to body
    }
}

/**
 * v1.8.3 — disconnected hero NETWORK column: classify the
 * active network's transports into a stable code the UI maps
 * to a localized label. Wi-Fi wins over cellular when both
 * are present (Android may keep mobile data up beside Wi-Fi);
 * a foreign VPN transport is reported honestly as VPN.
 * PURE (JVM-tested).
 */
object HeroNetworkLabel {
    fun fromTransports(
        wifi: Boolean,
        cellular: Boolean,
        ethernet: Boolean,
        vpn: Boolean
    ): String = when {
        wifi -> "WIFI"
        ethernet -> "ETHERNET"
        cellular -> "MOBILE"
        vpn -> "VPN"
        else -> "OFFLINE"
    }
}

/**
 * v1.3.3 — the shared geolocation query behind [ExitInfo] and
 * [DirectInfo]: the same endpoints and payload checks the
 * v0.9.2 lookup established, with the TRANSPORT injected
 * (direct HTTPS vs through-the-tunnel SOCKS), because which
 * network the query rides is exactly what distinguishes an
 * exit answer from a direct answer.
 */
object GeoIp {
    private const val TAG = "GeoIp"
    @Volatile var lastIsp: String? = null
        private set

    // v0.9.2: HTTPS only. The v0.8 endpoint was plain
    // http://ip-api.com — with targetSdk 34 and no cleartext opt-in
    // in the manifest, Android refused every request, so the country
    // never resolved on device. v1.8.2 adds Cloudflare trace and
    // ipinfo as independent fallbacks: on the user's WireGuard
    // session the two original JSON endpoints could both fail
    // right after connect, leaving COUNTRY at "—" for the whole
    // session even though tunnel traffic worked.
    private val LOOKUP_URLS = listOf(
        "https://ipwho.is/",
        "https://www.cloudflare.com/cdn-cgi/trace",
        "https://ipapi.co/json/",
        "https://ipinfo.io/json"
    )

    /** Plain HTTPS fetch on the device's own routing (v0.9.2 behaviour). */
    fun fetchDirect(url: String): Pair<Int, String>? {
        return try {
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 4000
            conn.readTimeout = 4000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", "Cyber6/1.3.3 Android")
            val code = conn.responseCode
            if (code != 200) {
                Log.w(TAG, "direct fetch: $url answered HTTP $code")
                null
            } else {
                code to conn.inputStream.bufferedReader().use { it.readText() }
            }
        } catch (e: Exception) {
            Log.w(TAG, "direct fetch: $url failed: ${e.message}")
            null
        }
    }

    /**
     * v1.9.6: fetch explicitly bound to the VPN network.
     * MASQUE (like Xray) excludes Cyber6's own package from
     * its TUN, so a plain fetch describes the DIRECT network
     * (the user's screenshot: MASQUE connected, COUNTRY =
     * Iran). Binding the connection to the TRANSPORT_VPN
     * network routes it into the tunnel instead.
     */
    fun fetchViaVpnNetwork(url: String): Pair<Int, String>? {
        return try {
            val cm = Cyber6App.connectivity
            val vpn = cm.allNetworks.firstOrNull { network ->
                cm.getNetworkCapabilities(network)
                    ?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
            } ?: return null
            val conn = vpn.openConnection(URL(url)) as HttpURLConnection
            conn.connectTimeout = 4000
            conn.readTimeout = 4000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", "Cyber6/1.9.6 Android")
            val code = conn.responseCode
            if (code != 200) {
                Log.w(TAG, "vpn fetch: $url answered HTTP $code")
                null
            } else {
                code to conn.inputStream.bufferedReader().use { it.readText() }
            }
        } catch (e: Exception) {
            Log.w(TAG, "vpn fetch: $url failed: ${e.message}")
            null
        }
    }

    /**
     * Try each endpoint in turn through [fetch]; returns
     * (country, countryCode, ip) or null when every endpoint
     * failed. Runs on the caller's worker thread.
     */
    fun query(fetch: (String) -> Pair<Int, String>?): Triple<String, String?, String?>? {
        for (url in LOOKUP_URLS) {
            val (code, body) = fetch(url) ?: continue
            if (code != 200) {
                Log.w(TAG, "geo query: $url answered HTTP $code")
                continue
            }
            val parsed = parse(body)
            if (parsed != null) return parsed
            Log.w(TAG, "geo query: $url returned an unusable payload")
        }
        return null
    }

    /** Parse one endpoint payload. PURE (JVM-tested). */
    /**
     * v2.0.1: MASQUE exit lookup. Hostname endpoints need DNS
     * resolution on the VPN network from an excluded package,
     * which fails on device (COUNTRY never resolves). IP-literal
     * Cloudflare trace endpoints need no DNS and return loc+ip.
     */
    fun queryViaVpnNetwork(): Triple<String, String?, String?>? {
        val urls = listOf(
            "https://1.1.1.1/cdn-cgi/trace",
            "https://1.0.0.1/cdn-cgi/trace"
        ) + LOOKUP_URLS
        for (url in urls) {
            val (code, body) = fetchViaVpnNetwork(url) ?: continue
            if (code != 200) continue
            val parsed = parse(body)
            if (parsed != null) return parsed
        }
        MasqueBridge.appendLog(
            Cyber6App.instance, "exit lookup failed on all endpoints"
        )
        return null
    }

    fun parse(body: String): Triple<String, String?, String?>? {
        val text = body.trim()
        // Cloudflare trace is key=value lines: ip=... / loc=DE.
        if (!text.startsWith("{")) {
            val fields = text.lineSequence()
                .mapNotNull { line ->
                    val idx = line.indexOf('=')
                    if (idx <= 0) null
                    else line.substring(0, idx).trim() to
                        line.substring(idx + 1).trim()
                }
                .toMap()
            val code = fields["loc"]?.uppercase()
                ?.takeIf { it.length == 2 && it.all { c -> c in 'A'..'Z' } }
                ?: return null
            return Triple(countryName(code), code, fields["ip"]?.ifBlank { null })
        }
        val json = try {
            JSONObject(text)
        } catch (e: Exception) {
            return null
        }
        // ipwho.is signals failure with success=false;
        // ipapi.co with error=true (e.g. rate-limited).
        if (json.has("success") && !json.optBoolean("success", false)) return null
        if (json.optBoolean("error", false)) return null
        val countryField = json.optString("country").trim()
        val code = json.optString("country_code")
            .ifBlank { json.optString("countryCode") }
            .ifBlank { if (countryField.length == 2) countryField else "" }
            .uppercase()
            .takeIf { it.length == 2 && it.all { c -> c in 'A'..'Z' } }
        val name = (if (countryField.length > 2) countryField else "")
            .ifBlank { json.optString("country_name").trim() }
            .ifBlank { code?.let { countryName(it) } ?: "" }
        val ip = json.optString("ip").ifBlank { json.optString("query") }
        val isp = json.optJSONObject("connection")?.optString("isp")?.trim()
            .orEmpty()
            .ifBlank { json.optString("org").trim() }
            .replace(Regex("^AS\\d+\\s+"), "")
        if (isp.isNotBlank()) lastIsp = isp
        if (name.isBlank()) return null
        return Triple(name, code, ip.ifBlank { null })
    }

    private fun countryName(code: String): String =
        Locale("", code).getDisplayCountry(Locale.ENGLISH)
            .ifBlank { code }
}

/** Exit-IP geolocation for the connected session (see [TrafficMonitor] docs). */
object ExitInfo {
    private const val TAG = "ExitInfo"

    @Volatile var country: String? = null
        private set
    @Volatile var countryCode: String? = null
        private set
    @Volatile var exitIp: String? = null
        private set
    @Volatile var loading: Boolean = false
        private set
    /** v3.0.5: exit-IP cleanliness (IpClean), null until checked. */
    @Volatile var clean: IpClean.Result? = null
        private set
    /** v3.0.6: cleanliness UI state — never silent. */
    enum class CleanState { NONE, CHECKING, DONE, FAILED }
    @Volatile var cleanState: CleanState = CleanState.NONE
        private set

    @Volatile private var sessionKey: String = ""
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile var listener: (() -> Unit)? = null

    private fun notifyListener() {
        val l = listener ?: return
        mainHandler.post { l() }
    }

    /**
     * Called while connected with a per-session key (profile +
     * start time). The result is cached until [onDisconnected].
     * v1.8.2: a failed lookup retries inside the same session
     * (2.5 s, then 7.5 s later) instead of leaving COUNTRY at
     * "—" until some unrelated UI refresh happens to re-call
     * this — WireGuard reports STARTED before its handshake /
     * DNS path is necessarily ready for the first lookup.
     *
     * v1.3.3: [socksPort] > 0 (an Xray session — CoreState's
     * session SOCKS port) routes the lookup THROUGH the tunnel
     * via [Socks5Http]: since v1.3.2 our own package is
     * UID-excluded from the Xray TUN in every per-app mode, so
     * the plain fetch this used to make would have described
     * the DIRECT network (on the user's device: Iran), not
     * the exit — the "country is wrong after connect" bug.
     * Port 0 (sing-box / MASQUE sessions) keeps the plain
     * fetch, whose routing through those TUNs already
     * describes the exit in the modes it did before.
     */
    fun onConnected(key: String, socksPort: Int = 0, viaVpnNetwork: Boolean = false) {
        if (key == sessionKey && (country != null || loading)) return
        sessionKey = key
        country = null
        countryCode = null
        exitIp = null
        clean = null
        cleanState = CleanState.NONE
        loading = true
        notifyListener()
        Thread {
            try {
                val retryDelaysMs = listOf(0L, 2_500L, 7_500L)
                for ((attempt, delayMs) in retryDelaysMs.withIndex()) {
                    if (delayMs > 0L) Thread.sleep(delayMs)
                    if (key != sessionKey) break
                    val result = if (viaVpnNetwork) {
                        GeoIp.queryViaVpnNetwork()
                    } else {
                        GeoIp.query { url ->
                            if (socksPort > 0) {
                                Socks5Http.getHttps(socksPort, url, timeoutMs = 4_000)
                            } else {
                                GeoIp.fetchDirect(url)
                            }
                        }
                    }
                    if (result != null) {
                        if (key == sessionKey) {
                            country = result.first
                            countryCode = result.second
                            exitIp = result.third
                            runCatching {
                                ExternalState.saveLocation(
                                    Cyber6App.instance, exitIp,
                                    listOf(flagEmoji(countryCode),
                                        country.orEmpty())
                                        .filter { it.isNotEmpty() }
                                        .joinToString(" ").ifEmpty { null }
                                )
                            }
                        }
                        // v3.0.5/6: cleanliness of the exit IP.
                        // v3.0.6: visible CHECKING/FAILED states
                        // (never silent), up to 3 attempts, and
                        // the fetch rides the tunnel transport
                        // (direct fetches to the check sources
                        // can be filtered on the direct network).
                        val ip = exitIp
                        if (ip != null && key == sessionKey) {
                            cleanState = CleanState.CHECKING
                            notifyListener()
                            var found: IpClean.Result? = null
                            for (attempt in 0..2) {
                                if (key != sessionKey) break
                                if (attempt > 0) Thread.sleep(2_500L)
                                found = runCatching {
                                    IpClean.query(ip) { url ->
                                        when {
                                            viaVpnNetwork ->
                                                GeoIp.fetchViaVpnNetwork(url)
                                            socksPort > 0 ->
                                                Socks5Http.getHttps(
                                                    socksPort, url,
                                                    timeoutMs = 8_000)
                                            else -> GeoIp.fetchDirect(url)
                                        }
                                    }
                                }.getOrNull()
                                if (found != null) break
                            }
                            if (key == sessionKey) {
                                clean = found
                                cleanState = if (found != null)
                                    CleanState.DONE else CleanState.FAILED
                                if (found == null) Log.w(
                                    TAG, "ip cleanliness check failed")
                                notifyListener()
                            }
                        }
                        break
                    }
                    if (attempt < retryDelaysMs.lastIndex) {
                        Log.w(
                            TAG,
                            "exit lookup attempt ${attempt + 1} failed; retrying"
                        )
                    } else {
                        // Honest failure: the hero keeps showing
                        // "—", but the reason is in Logcat.
                        Log.w(TAG, "exit lookup: all geolocation endpoints failed")
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "exit lookup failed: ${e.message}")
            } finally {
                if (key == sessionKey) {
                    loading = false
                    notifyListener()
                }
            }
        }.start()
    }

    fun onDisconnected() {
        sessionKey = ""
        country = null
        countryCode = null
        exitIp = null
        clean = null
        cleanState = CleanState.NONE
        loading = false
        notifyListener()
    }

    /** Flag emoji for an ISO country code ("DE" -> 🇩🇪), "" if unusable. */
    fun flagEmoji(code: String?): String {
        if (code.isNullOrBlank() || code.length != 2) return ""
        val sb = StringBuilder()
        for (ch in code.uppercase()) {
            if (ch !in 'A'..'Z') return ""
            sb.appendCodePoint(0x1F1E6 + (ch - 'A'))
        }
        return sb.toString()
    }
}

/**
 * v1.3.3 — the DIRECT network's public IP + country, the
 * hero's disconnected-state location. Same endpoints as
 * [ExitInfo] (via [GeoIp]) but always the plain fetch: while
 * disconnected there is no tunnel, so the plain fetch IS the
 * direct network by construction. Cached for a few minutes;
 * [refreshIfStale] is called when the hero shows and after a
 * session ends ([invalidate] drops the timestamp then, so the
 * post-disconnect read is fresh — the network may have
 * changed under the session).
 */
object DirectInfo {
    private const val TAG = "DirectInfo"
    private const val FRESH_MS = 300_000L
    private const val RETRY_MS = 30_000L

    @Volatile var ip: String? = null
        private set
    @Volatile var country: String? = null
        private set
    @Volatile var countryCode: String? = null
        private set
    @Volatile var isp: String? = null
        private set
    @Volatile var loading: Boolean = false
        private set

    @Volatile private var fetchedAt = 0L
    @Volatile private var failedAt = 0L
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile var listener: (() -> Unit)? = null

    private fun notifyListener() {
        val l = listener ?: return
        mainHandler.post { l() }
    }

    /** Drop the freshness stamp (values stay until refreshed). */
    fun invalidate() {
        fetchedAt = 0L
    }

    fun refreshIfStale() {
        if (loading) return
        val now = System.currentTimeMillis()
        if (country != null && now - fetchedAt < FRESH_MS) return
        if (country == null && failedAt > 0 && now - failedAt < RETRY_MS) return
        loading = true
        notifyListener()
        Thread {
            try {
                val result = GeoIp.query { url -> GeoIp.fetchDirect(url) }
                if (result != null) {
                    country = result.first
                    countryCode = result.second
                    ip = result.third
                    isp = GeoIp.lastIsp
                    runCatching {
                        ExternalState.saveLocation(
                            Cyber6App.instance, ip,
                            listOf(ExitInfo.flagEmoji(countryCode),
                                country.orEmpty())
                                .filter { it.isNotEmpty() }
                                .joinToString(" ").ifEmpty { null }
                        )
                    }
                    fetchedAt = System.currentTimeMillis()
                    failedAt = 0L
                } else {
                    failedAt = System.currentTimeMillis()
                    Log.w(TAG, "direct lookup: all geolocation endpoints failed")
                }
            } catch (e: Exception) {
                failedAt = System.currentTimeMillis()
                Log.w(TAG, "direct lookup failed: ${e.message}")
            } finally {
                loading = false
                notifyListener()
            }
        }.start()
    }
}

/**
 * v1.3.3 — the once-per-connect gate for the post-connect ping
 * refresh. PURE (JVM-tested): fires exactly on the transition
 * INTO Started, for an eligible session, once per session key.
 * Eligible (v1.6.0): an Xray session (measured through its
 * SOCKS port) or a sing-box HY2/TUIC session (measured through
 * the live core) — never WG/MASQUE, which have no ping concept.
 */
object LivePingGate {
    fun sessionKey(profileId: Long, startedAtMillis: Long): String =
        "$profileId@$startedAtMillis"

    fun shouldFire(
        wasStarted: Boolean,
        isStarted: Boolean,
        eligible: Boolean,
        key: String,
        lastFiredKey: String
    ): Boolean = !wasStarted && isStarted && eligible &&
        key.isNotEmpty() && key != lastFiredKey
}

/**
 * v1.3.5: the hero PING card is tappable — the decision table
 * for a tap, kept pure so the state machine (including the
 * in-flight dedupe) is JVM-testable:
 *
 *  - a measurement already in flight (a tap run, or ANY batch
 *    ping) → [Action.IGNORE]: repeated taps never stack runs;
 *  - connected to an Xray session → [Action.LIVE]: re-measure
 *    through the live tunnel ([LivePing]);
 *  - connected to a sing-box HY2/TUIC session (the live
 *    profile is ping-testable) → [Action.LIVE_SINGBOX]:
 *    re-measure through the live sing-box core (v1.6.0);
 *  - connected to anything else (WireGuard / MASQUE session)
 *    → [Action.INERT]: those families have no ping concept
 *    (v0.9.4 standing order) — subtle feedback only;
 *  - disconnected with a ping-testable selected profile (the
 *    V2Ray section) → [Action.BATCH]: the existing batch
 *    machinery run for that single profile;
 *  - disconnected on the WireGuard / MASQUE sections →
 *    [Action.INERT]: no ping UI for those families; MASQUE's
 *    delay check is its endpoint scanner (a connect-time,
 *    per-endpoint probe), not a profile ping, so there is no
 *    honest single-profile measurement to run here.
 */
object PingTapGate {
    enum class Action { IGNORE, LIVE, LIVE_SINGBOX, BATCH, INERT }

    fun decide(
        inFlight: Boolean,
        connected: Boolean,
        liveEngine: CoreEngine?,
        targetPingable: Boolean
    ): Action = when {
        inFlight -> Action.IGNORE
        connected -> when {
            liveEngine == CoreEngine.XRAY -> Action.LIVE
            // v1.6.0: HY2/TUIC live session — the target is the
            // live profile and it has a ping concept.
            liveEngine == CoreEngine.SINGBOX && targetPingable -> Action.LIVE_SINGBOX
            else -> Action.INERT
        }
        targetPingable -> Action.BATCH
        else -> Action.INERT
    }
}

/**
 * v1.3.3 — post-connect ping for the live Xray session: the
 * batch ping testers cannot run while a tunnel is up (they
 * would need a second core instance in the :xray process —
 * the ping partition skips Xray profiles while connected for
 * exactly that reason), so the refresh times a real
 * generate_204 fetch through the RUNNING session's own SOCKS
 * port instead: the same path user traffic takes, measured
 * end to end. Blocking; call from a worker thread. Returns
 * the delay in ms, or -1 when the fetch failed.
 */
object LivePing {
    fun measure(socksPort: Int, timeoutMs: Int = 5000): Int {
        if (socksPort <= 0) return -1
        val ms = Socks5Http.timedFetchMs(socksPort, XrayPing.TEST_LINK, timeoutMs)
        return if (ms >= 0) ms.toInt() else -1
    }
}
