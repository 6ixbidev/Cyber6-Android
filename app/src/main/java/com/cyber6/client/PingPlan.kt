package com.cyber6.client

import kotlin.math.max
import kotlin.math.min

/**
 * Pure scheduling/accounting helpers for the v1.5.1 ping fixes.
 *
 * These types deliberately have no Android or native-core
 * dependencies. They encode the parts of the batch designs that
 * decide wall-clock behaviour:
 *
 *  - [PingPool]: the sing-box standalone tester may use a worker
 *    per profile, bounded at 32 concurrent CommandClients.
 *  - [PingWaves]: libXray's `pingBatch` accepts at most five
 *    configs per call and holds the library-wide core mutex for
 *    the whole call, so Xray waves are necessarily five-wide and
 *    serial between calls. Inside a wave, all five probes run in
 *    parallel in the core.
 *  - [PingResultLedger]: progressive result files/broadcasts can
 *    overlap; every profile must nevertheless be reported once.
 *  - [PingTimingModel]: deterministic simulations of those two
 *    schedulers, used by the JVM timing fixture.
 */
object PingPool {
    const val MAX_WORKERS = 32

    /** Workers to start for [targetCount] profiles. */
    fun workerCount(targetCount: Int, cap: Int = MAX_WORKERS): Int {
        if (targetCount <= 0 || cap <= 0) return 0
        return min(targetCount, cap)
    }
}

/** Planning and watchdog arithmetic for libXray ping waves. */
object PingWaves {
    /** libXray `pingBatch` hard per-call limit (xray/ping_batch.go). */
    const val WAVE_SIZE = 5

    /** Per-wave allowance for core instance start/stop, beyond probes. */
    const val SPINUP_ALLOWANCE_MS = 4_000L

    /** Extra watchdog allowance for service scheduling and I/O. */
    const val WATCHDOG_TAIL_MS = 20_000L

    /** Wave sizes for [count] items, in call order. */
    fun plan(count: Int, waveSize: Int = WAVE_SIZE): List<Int> {
        if (count <= 0 || waveSize <= 0) return emptyList()
        val out = ArrayList<Int>((count + waveSize - 1) / waveSize)
        var remaining = count
        while (remaining > 0) {
            val n = min(remaining, waveSize)
            out.add(n)
            remaining -= n
        }
        return out
    }

    fun waveCount(count: Int, waveSize: Int = WAVE_SIZE): Int = plan(count, waveSize).size

    /**
     * Last-resort coordinator watchdog. Normal completion is the
     * service's DONE broadcast; this bound only prevents a lost
     * broadcast/service from leaving the UI running forever.
     */
    fun watchdogMs(
        count: Int,
        timeoutSec: Int,
        spinupAllowanceMs: Long = SPINUP_ALLOWANCE_MS,
        tailMs: Long = WATCHDOG_TAIL_MS
    ): Long {
        if (count <= 0) return tailMs
        val perWave = timeoutSec.coerceAtLeast(0).toLong() * 1_000L + spinupAllowanceMs
        return waveCount(count).toLong() * perWave + tailMs
    }
}

/**
 * Exactly-once result accounting for progressive ping delivery.
 *
 * A partial result file contains every result known so far, so
 * the same id arrives repeatedly. [drain] returns only ids not
 * previously drained/marked and records them as reported.
 */
class PingResultLedger {
    private val reported = LinkedHashSet<Long>()

    @Synchronized
    fun drain(ids: List<Long>): List<Long> {
        val out = ArrayList<Long>(ids.size)
        for (id in ids) {
            if (reported.add(id)) out.add(id)
        }
        return out
    }

    @Synchronized
    fun markReported(ids: List<Long>) {
        reported.addAll(ids)
    }

    @Synchronized
    fun remaining(allIds: List<Long>): List<Long> = allIds.filter { it !in reported }

    @Synchronized
    fun isReported(id: Long): Boolean = id in reported

    @Synchronized
    fun reportedCount(): Int = reported.size
}

/**
 * Deterministic wall-clock models for the two batch schedulers.
 * Latencies are already capped by the caller at the relevant
 * per-probe timeout; this object models scheduling only.
 */
object PingTimingModel {
    data class Summary(
        val wallMs: Long,
        val firstResultMs: Long?,
        val completionMs: List<Long>
    )

    /**
     * Serial waves, parallel inside each wave, but the UI in the
     * old Xray design received results only after all waves. The
     * returned [Summary.firstResultMs] therefore models the old
     * all-at-end delivery as [Summary.wallMs]. [waveSerialProgressive]
     * is the v1.5.1 delivery model.
     */
    fun waveSerialAllAtEnd(latenciesMs: List<Long>, waveSize: Int = PingWaves.WAVE_SIZE): Summary {
        val p = waveSerialProgressive(latenciesMs, waveSize)
        return p.copy(firstResultMs = if (p.completionMs.isEmpty()) null else p.wallMs)
    }

    /** Serial waves, parallel inside each wave, delivered per wave. */
    fun waveSerialProgressive(latenciesMs: List<Long>, waveSize: Int = PingWaves.WAVE_SIZE): Summary {
        if (latenciesMs.isEmpty() || waveSize <= 0) return Summary(0L, null, emptyList())
        val completions = ArrayList<Long>(latenciesMs.size)
        var elapsed = 0L
        for (wave in latenciesMs.chunked(waveSize)) {
            val waveWall = wave.maxOrNull() ?: 0L
            // Every probe in a pingBatch call is released when the
            // call returns, so the app-visible completion time for
            // the whole wave is the wave wall time.
            repeat(wave.size) { completions.add(elapsed + waveWall) }
            elapsed += waveWall
        }
        return Summary(
            wallMs = elapsed,
            firstResultMs = completions.minOrNull(),
            completionMs = completions
        )
    }

    /** Work-conserving worker pool: each free worker takes the next item. */
    fun workerPool(latenciesMs: List<Long>, workers: Int): Summary {
        if (latenciesMs.isEmpty() || workers <= 0) return Summary(0L, null, emptyList())
        val available = LongArray(workers)
        val completions = ArrayList<Long>(latenciesMs.size)
        for (latency in latenciesMs) {
            var idx = 0
            for (i in 1 until workers) {
                if (available[i] < available[idx]) idx = i
            }
            val done = available[idx] + max(0L, latency)
            available[idx] = done
            completions.add(done)
        }
        return Summary(
            wallMs = completions.maxOrNull() ?: 0L,
            firstResultMs = completions.minOrNull(),
            completionMs = completions
        )
    }
}

/**
 * v1.6.0 — the mixed-engine ping partition, pure so the whole
 * matrix is JVM-tested. Targets arrive already filtered to
 * ping-testable badges; each carries the engine [EngineRouter]
 * derived for it.
 *
 *  - Disconnected: sing-box targets (HY2/TUIC) go to the
 *    sing-box batch, Xray targets to libXray pingBatch; both
 *    stream results as they land.
 *  - Connected: NEVER a wrong-engine/wrong-tunnel measurement.
 *    Xray targets are always skipped (pingBatch cannot run
 *    beside a managed Xray instance, and beside another
 *    engine its sockets would ride the wrong tunnel).
 *    Sing-box targets are measured ONLY when the live session
 *    is sing-box AND the target IS the live profile (through
 *    the live core); every other sing-box target is honestly
 *    skipped — including while an Xray/WG/MASQUE tunnel is up,
 *    where there is no sing-box core to measure through.
 */
object PingPartition {
    data class Target(val id: Long, val engine: CoreEngine)
    data class Skipped(val id: Long, val reason: String)
    data class Plan(
        val singboxIds: List<Long>,
        val xrayIds: List<Long>,
        val skipped: List<Skipped>
    )

    const val XRAY_CONNECTED_REASON =
        "VPN is connected — Xray profiles can only be tested while disconnected"
    const val SINGBOX_OTHER_PROFILE_REASON =
        "VPN is connected to another profile — only the connected profile can be tested right now"
    const val SINGBOX_WRONG_ENGINE_REASON =
        "VPN is connected via another engine — this profile can only be tested while disconnected"

    fun plan(
        targets: List<Target>,
        connected: Boolean,
        liveEngine: CoreEngine?,
        liveProfileId: Long
    ): Plan {
        val singbox = mutableListOf<Long>()
        val xray = mutableListOf<Long>()
        val skipped = mutableListOf<Skipped>()
        for (t in targets) {
            when (t.engine) {
                CoreEngine.XRAY ->
                    if (connected) skipped.add(Skipped(t.id, XRAY_CONNECTED_REASON))
                    else xray.add(t.id)
                CoreEngine.SINGBOX -> when {
                    !connected -> singbox.add(t.id)
                    liveEngine != CoreEngine.SINGBOX ->
                        skipped.add(Skipped(t.id, SINGBOX_WRONG_ENGINE_REASON))
                    t.id == liveProfileId -> singbox.add(t.id)
                    else -> skipped.add(Skipped(t.id, SINGBOX_OTHER_PROFILE_REASON))
                }
                CoreEngine.MASQUE ->
                    skipped.add(Skipped(t.id, SINGBOX_WRONG_ENGINE_REASON))
            }
        }
        return Plan(singbox, xray, skipped)
    }
}

/**
 * The connect-versus-ping decision used by the hero button.
 *
 * A ping run no longer makes Connect a dead end. The one unsafe
 * combination is a sing-box target while [PingTester] owns the
 * main process's single libbox service slot: that narrow case
 * still refuses honestly. Xray ping work lives in `:xray`; it is
 * cancelled and the current wave is bounded by the 2-second
 * probe timeout. A sing-box ping run does not own either the
 * Xray or MASQUE process, so those targets preempt it.
 */
object ConnectPingGate {
    enum class Action { PROCEED, PREEMPT_AND_PROCEED, REFUSE_SINGBOX_BUSY }

    fun decide(
        pingTesterRunning: Boolean,
        xrayPingRunning: Boolean,
        targetEngine: CoreEngine?
    ): Action {
        if (!pingTesterRunning && !xrayPingRunning) return Action.PROCEED
        if (pingTesterRunning && targetEngine == CoreEngine.SINGBOX) {
            return Action.REFUSE_SINGBOX_BUSY
        }
        return Action.PREEMPT_AND_PROCEED
    }
}

/**
 * v3.1.1: what a tap on the hero button means (user report
 * 2026-12-15: tapping CONNECTING during Smart testing showed
 * "A ping test is already running" instead of cancelling).
 *
 * While a connect flow is still being PREPARED — Smart ping
 * testing, endpoint/SNI scanning — or dialling (STARTING, or a
 * flow's CONNECTING stage between attempts), a tap CANCELS the
 * flow and lands on blue Disconnected. Only a tunnel that is
 * actually up (STARTED) treats the tap as Disconnect, and a
 * teardown already in flight (STOPPING) ignores extra taps.
 */
object ConnectCancelPolicy {
    enum class Action { CONNECT, CANCEL_CONNECTING, DISCONNECT, IGNORE }

    fun decide(
        started: Boolean,
        starting: Boolean,
        stopping: Boolean,
        flowTestingOrScanning: Boolean,
        flowConnecting: Boolean
    ): Action = when {
        // Recovery rescan runs over a live tunnel: the button
        // reads DISCONNECT there, so the tap disconnects.
        started -> Action.DISCONNECT
        flowTestingOrScanning -> Action.CANCEL_CONNECTING
        flowConnecting -> Action.CANCEL_CONNECTING
        starting -> Action.CANCEL_CONNECTING
        stopping -> Action.IGNORE
        else -> Action.CONNECT
    }
}
