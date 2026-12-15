package com.cyber6.client

/**
 * v3.0.4 — connected-session recovery policy (user rules
 * 2026-12-13). Pure/JVM-tested; MainActivity owns the timers
 * and the actual ping / switch / scan actions.
 *
 * V2Ray: 15 s without real download — right after connect or
 * mid-session — triggers a ping test of the live config; only
 * a failed ping switches config (Smart Connect, SMART on).
 * WireGuard/MASQUE: 10 s with neither download nor upload
 * movement triggers an endpoint (and MASQUE SNI) re-scan,
 * capped so an idle/dead network cannot loop scans forever.
 */
object RecoveryPolicy {
    const val V2RAY_STALL_MS = 15_000L
    const val WG_MASQUE_IDLE_MS = 10_000L
    /** v3.0.5: mid-session WG/MASQUE idle threshold. */
    const val WG_MASQUE_MID_IDLE_MS = 20_000L
    const val RETRY_COUNTDOWN_MS = 10_000L
    const val MIN_REAL_DOWNLOAD_BYTES = 10L * 1024L
    /**
     * v3.0.7: keepalive/leak bytes below this do NOT count as
     * card movement. Field report: WireGuard after a network
     * change showed 0 B/s and red Connection failed forever —
     * tiny counter increments kept resetting the both-cards
     * idle clock, so the rescan never became due.
     */
    const val MEANINGFUL_TRAFFIC_BYTES = 1024L
    /** v3.0.7: after a network/operator change, WG/MASQUE
     *  gets this long to move traffic before a rescan. */
    const val NETWORK_CHANGE_GRACE_MS = 10_000L

    /** At most this many recovery re-scans per profile… */
    const val MAX_RECOVERY_SCANS = 2
    /** …inside this window, and at least this far apart. */
    const val RECOVERY_SCAN_WINDOW_MS = 30 * 60_000L
    const val RECOVERY_SCAN_COOLDOWN_MS = 5 * 60_000L

    /**
     * v3.1.0 health pulse (user design): while a WG/MASQUE
     * tunnel is idle, one tiny in-tunnel HTTPS request proves
     * the config alive, so a healthy config with no user
     * download is never failed/rescanned for silence alone.
     * Only repeated pulse failure lets the existing
     * AUTO-SCAN / zero-traffic rules (10 s at connect,
     * 20 s mid-session) act. Low traffic/battery: at most
     * one small request per interval, only while idle.
     */
    const val PULSE_IDLE_TRIGGER_MS = 7_000L
    const val PULSE_INTERVAL_MS = 15_000L
    const val PULSE_RETRY_MS = 3_000L
    const val PULSE_OK_GRACE_MS = 25_000L
    const val PULSE_MAX_FAILURES = 2

    /**
     * True when an idle WG/MASQUE tunnel should pulse now:
     * no meaningful traffic for [PULSE_IDLE_TRIGGER_MS] (so
     * the first pulse lands before the 10 s connect verdict)
     * and the interval since the last attempt has passed
     * (shorter retry after a failure).
     */
    fun pulseDue(
        msSinceTrafficChange: Long,
        msSinceLastPulseAttempt: Long,
        consecutiveFailures: Int,
        pulseInFlight: Boolean
    ): Boolean {
        if (pulseInFlight) return false
        if (msSinceTrafficChange < PULSE_IDLE_TRIGGER_MS) return false
        val interval = if (consecutiveFailures in 1 until PULSE_MAX_FAILURES) {
            PULSE_RETRY_MS
        } else {
            PULSE_INTERVAL_MS
        }
        return msSinceLastPulseAttempt >= interval
    }

    /**
     * True when recovery (rescan / failed verdict) may act:
     * the pulse actually failed [PULSE_MAX_FAILURES] times in
     * a row. A pulse in flight or a single failure defers
     * the verdict; a recent successful pulse blocks it.
     */
    fun pulseAllowsRecovery(
        consecutiveFailures: Int,
        pulseInFlight: Boolean,
        pulseOkActive: Boolean
    ): Boolean = !pulseInFlight && !pulseOkActive &&
        consecutiveFailures >= PULSE_MAX_FAILURES

    /** A successful recovery ping keeps the session green this long. */
    const val PING_OK_GRACE_MS = 60_000L
    /** Minimum spacing between recovery config switches. */
    const val SWITCH_COOLDOWN_MS = 30_000L

    /**
     * True when no real download has happened for
     * [V2RAY_STALL_MS]: either the session is that old and the
     * total is still under the real-download floor (leaked
     * bytes from a broken config do not count), or a session
     * that did download has been frozen that long.
     */
    fun v2rayDownloadStalled(
        sessionAgeMs: Long,
        downTotal: Long,
        msSinceDownloadChange: Long
    ): Boolean =
        if (downTotal >= MIN_REAL_DOWNLOAD_BYTES) {
            msSinceDownloadChange >= V2RAY_STALL_MS
        } else {
            sessionAgeMs >= V2RAY_STALL_MS
        }

    /** True when neither direction moved for [WG_MASQUE_IDLE_MS]. */
    fun wgMasqueTrafficIdle(
        sessionAgeMs: Long,
        msSinceTrafficChange: Long
    ): Boolean =
        sessionAgeMs >= WG_MASQUE_IDLE_MS &&
            msSinceTrafficChange >= WG_MASQUE_IDLE_MS

    /**
     * v3.0.5 user rule: WG/MASQUE re-scan only while BOTH
     * download and upload stay at zero/unmoved — 10 s right
     * after connect (no real traffic yet this session),
     * 20 s mid-session (traffic moved before, then froze).
     */
    fun wgMasqueRescanDue(
        sessionAgeMs: Long,
        msSinceTrafficChange: Long,
        hadRealTraffic: Boolean
    ): Boolean = if (hadRealTraffic) {
        msSinceTrafficChange >= WG_MASQUE_MID_IDLE_MS
    } else {
        sessionAgeMs >= WG_MASQUE_IDLE_MS &&
            msSinceTrafficChange >= WG_MASQUE_IDLE_MS
    }

    /**
     * v3.0.8 state order (user rule): WG/MASQUE with AUTO-SCAN
     * on a scanner profile shows orange Scanning first and red
     * Connection failed only when the scan finds nothing —
     * never a red flash before the scan (the 15 s download
     * verdict used to beat the 20 s mid-session rescan).
     * True = suppress the download-rule red; the scan verdict
     * (or an honest health reason: no internet / anti-loop
     * cap / generic profile) decides instead.
     */
    fun suppressWgMasqueRed(
        autoScanOn: Boolean,
        scannerProfile: Boolean,
        healthFailReason: String
    ): Boolean = autoScanOn && scannerProfile &&
        healthFailReason.isEmpty()

    /** True when a counter delta is real movement, not leak. */
    fun trafficMovedMeaningfully(deltaBytes: Long): Boolean =
        deltaBytes >= MEANINGFUL_TRAFFIC_BYTES

    /**
     * v3.0.7: network/operator changed under a live WG/MASQUE
     * tunnel and neither card moved meaningfully since —
     * rescan (orange) instead of sitting red. A working
     * tunnel that moves traffic inside the grace window is
     * never touched.
     */
    fun networkChangeRescanDue(
        msSinceNetworkChange: Long,
        msSinceTrafficChange: Long
    ): Boolean =
        msSinceNetworkChange >= NETWORK_CHANGE_GRACE_MS &&
            msSinceTrafficChange >= NETWORK_CHANGE_GRACE_MS

    /** Next time a recovery re-scan is allowed (for countdown UI). */
    fun recoveryScanRetryAt(previousScanAts: List<Long>, nowMs: Long): Long {
        if (recoveryScanAllowed(previousScanAts, nowMs)) return nowMs
        val recent = previousScanAts.filter {
            nowMs - it in 0 until RECOVERY_SCAN_WINDOW_MS
        }.sorted()
        var at = nowMs
        if (recent.isNotEmpty()) {
            at = maxOf(at, recent.last() + RECOVERY_SCAN_COOLDOWN_MS)
        }
        if (recent.size >= MAX_RECOVERY_SCANS) {
            at = maxOf(at, recent.first() + RECOVERY_SCAN_WINDOW_MS)
        }
        return at
    }

    /**
     * Recovery re-scan budget: [previousScanAts] are the times
     * of earlier recovery scans for this profile. Allowed when
     * fewer than [MAX_RECOVERY_SCANS] fall inside the window
     * and the last one is at least a cooldown old.
     */
    fun recoveryScanAllowed(
        previousScanAts: List<Long>,
        nowMs: Long
    ): Boolean {
        val recent = previousScanAts.filter {
            nowMs - it in 0 until RECOVERY_SCAN_WINDOW_MS
        }
        if (recent.size >= MAX_RECOVERY_SCANS) return false
        val last = recent.maxOrNull() ?: return true
        return nowMs - last >= RECOVERY_SCAN_COOLDOWN_MS
    }
}
