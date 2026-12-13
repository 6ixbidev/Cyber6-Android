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
    const val MIN_REAL_DOWNLOAD_BYTES = 10L * 1024L

    /** At most this many recovery re-scans per profile… */
    const val MAX_RECOVERY_SCANS = 2
    /** …inside this window, and at least this far apart. */
    const val RECOVERY_SCAN_WINDOW_MS = 30 * 60_000L
    const val RECOVERY_SCAN_COOLDOWN_MS = 5 * 60_000L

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
