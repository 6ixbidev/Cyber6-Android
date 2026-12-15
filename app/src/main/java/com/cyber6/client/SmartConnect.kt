package com.cyber6.client

/**
 * Smart Connect policy (v3.1.0 user design):
 *
 *  - If no config in the selected group has a stored ping,
 *    the whole group is ping-tested once first.
 *  - Configs are then sorted by stored ping and re-tested in
 *    batches of [MAX_CANDIDATES] (20); the fastest responder
 *    of the first batch that answers is connected. A batch
 *    with no responder moves on to the next 20, and so on.
 *  - With stored pings already present the initial full test
 *    is skipped; batches start immediately.
 *  - Manual Switch (Smart on) goes to the next config in
 *    ping rank after the current one, skipping the current
 *    config and duplicates, wrapping at the end of the list.
 *
 * Pure/JVM-tested. The 2-second ping timeout is unchanged.
 */
object SmartConnectPolicy {
    const val MAX_CANDIDATES = 20
    const val MAX_ATTEMPTS = 3
    const val BUDGET_MS = 15_000L

    /** Identity ignoring the display name/fragment. */
    fun identityKey(p: Profile): String =
        p.raw.substringBefore('#').trim()

    /** True when nothing in [group] has ever been measured. */
    fun needsInitialFullTest(group: List<Profile>): Boolean =
        group.isNotEmpty() && group.all { it.lastPingMs == -1 }

    /**
     * Ping rank: measured responders ascending, then untested,
     * then failed. Stable for equal pings (list order kept).
     */
    fun sortedByStoredPing(group: List<Profile>): List<Profile> =
        group.sortedWith(
            compareBy<Profile> {
                when {
                    it.lastPingMs >= 0 -> 0
                    it.lastPingMs == -1 -> 1
                    else -> 2
                }
            }.thenBy { if (it.lastPingMs >= 0) it.lastPingMs else Int.MAX_VALUE }
        )

    /** Ranked configs in batches of [MAX_CANDIDATES]. */
    fun batches(group: List<Profile>): List<List<Profile>> =
        sortedByStoredPing(group).chunked(MAX_CANDIDATES)

    /**
     * Legacy candidate pick (selected first, then stored ping,
     * capped) — kept for callers/tests that need a short list.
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

    /**
     * Switch order starting after [current] in ping rank:
     * next rank first, wrapping to the top, with the current
     * config and duplicate configs removed. Empty when the
     * group holds nothing but the current config/duplicates.
     */
    fun switchOrder(current: Profile, group: List<Profile>): List<Profile> {
        val rankedAll = sortedByStoredPing(group)
        val idx = rankedAll.indexOfFirst { it.id == current.id }
        val rotated = if (idx < 0) rankedAll
            else rankedAll.drop(idx + 1) + rankedAll.take(idx + 1)
        val seen = mutableSetOf(identityKey(current))
        return rotated.filter {
            it.id != current.id && seen.add(identityKey(it))
        }
    }

    /** The single next-rank Switch target, or null. */
    fun nextSwitchTarget(current: Profile, group: List<Profile>): Profile? =
        switchOrder(current, group).firstOrNull()
}
