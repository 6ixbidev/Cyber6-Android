package com.cyber6.client

/**
 * v1.9.0 — Smart Connect policy (roadmap item 8, user-called
 * 2026-12-07): when the hero SMART toggle is on, pressing the
 * main Connect button first ping-tests the selected profile's
 * group, then connects to the lowest-ping responder.
 *
 * Bounds keep the connect tap honest: at most
 * [MAX_CANDIDATES] profiles are tested (the selected profile
 * always included, the rest prioritised by their last stored
 * ping), the test phase is capped by [BUDGET_MS] in
 * MainActivity, and a failed connect falls back through at
 * most [MAX_ATTEMPTS] ranked candidates. Pure/JVM-tested.
 */
object SmartConnectPolicy {
    const val MAX_CANDIDATES = 20
    const val MAX_ATTEMPTS = 3
    const val BUDGET_MS = 15_000L

    /**
     * Candidates from [groupProfiles] (already filtered to the
     * selected profile's group): the selected profile first,
     * then stored-ping ascending, untested, failed last —
     * capped at [MAX_CANDIDATES].
     */
    fun candidates(selected: Profile, groupProfiles: List<Profile>): List<Profile> {
        val others = groupProfiles
            .filter { it.id != selected.id }
            .sortedWith(
                compareBy<Profile> {
                    when {
                        it.lastPingMs >= 0 -> 0
                        it.lastPingMs == -1 -> 1
                        else -> 2
                    }
                }.thenBy { if (it.lastPingMs >= 0) it.lastPingMs else Int.MAX_VALUE }
            )
        return (listOf(selected) + others).take(MAX_CANDIDATES)
    }

    /** Responders ranked by measured delay, fastest first. */
    fun ranked(
        candidates: List<Profile>,
        outcomes: Map<Long, PingOutcome>
    ): List<Profile> =
        candidates
            .mapNotNull { p ->
                (outcomes[p.id] as? PingOutcome.Delay)?.let { p to it.ms }
            }
            .sortedBy { it.second }
            .map { it.first }
}
