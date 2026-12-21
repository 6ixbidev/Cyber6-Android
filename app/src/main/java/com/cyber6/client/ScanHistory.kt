package com.cyber6.client

import org.json.JSONArray
import org.json.JSONObject

/** One endpoint that has answered a real scan on this device. */
data class LearnedScanEndpoint(
    val candidate: ScanCandidate,
    val lastSuccessAt: Long,
    val lastDelayMs: Int,
    val successes: Int,
    val failStreak: Int = 0
)

/** Success/failure memory for one IPv4 /24 + port combination. */
data class ScanComboStat(
    val successes: Int = 0,
    val failures: Int = 0
) {
    /**
     * Smoothed success score. The prior keeps one lucky answer from
     * permanently dominating exploration, while repeated evidence
     * still moves later waves toward combinations that work on the
     * user's networks.
     */
    val score: Double
        get() = (successes + 1.0) / (successes + failures + 4.0)
}

/**
 * Local scanner memory (v1.8.0).
 *
 * This is deliberately NOT a built-in endpoint list: every learned
 * endpoint entered the state only after answering a real scan on
 * this device. Range/port statistics likewise come only from scan
 * outcomes. The state is stored per scanner family in the existing
 * scanner SharedPreferences file (see ScanPrefs).
 */
data class ScanHistoryState(
    val learned: List<LearnedScanEndpoint> = emptyList(),
    val stats: Map<String, ScanComboStat> = emptyMap()
) {
    /** Best locally learned endpoints to pin into the first wave. */
    fun pinned(limit: Int = 5): List<ScanCandidate> =
        learned
            .sortedWith(
                compareBy<LearnedScanEndpoint> { it.failStreak }
                    .thenByDescending { it.successes }
                    .thenByDescending { it.lastSuccessAt }
                    .thenBy { it.lastDelayMs }
            )
            .take(limit.coerceAtLeast(0))
            .map { it.candidate }

    fun statFor(candidate: ScanCandidate): ScanComboStat? =
        stats[comboKey(candidate)]

    companion object {
        fun comboKey(candidate: ScanCandidate): String? {
            val parts = candidate.ip.split('.')
            if (parts.size != 4 || parts.any { it.toIntOrNull() !in 0..255 }) return null
            return "${parts[0]}.${parts[1]}.${parts[2]}.0/24|${candidate.port}"
        }
    }
}

object ScanHistory {
    const val MAX_LEARNED = 12
    const val MAX_STATS = 192
    private const val MAX_FAIL_STREAK = 3

    /**
     * Records one wave. [outcomes] contains delay ms for responders
     * and null for measured failures; skipped candidates must not be
     * passed here. Retests should use [recordRetest] instead so one
     * endpoint does not inflate range statistics twice in one scan.
     */
    fun record(
        state: ScanHistoryState,
        outcomes: List<Pair<ScanCandidate, Int?>>,
        now: Long = System.currentTimeMillis()
    ): ScanHistoryState {
        if (outcomes.isEmpty()) return state
        val learned = state.learned.associateBy { it.candidate }.toMutableMap()
        val stats = state.stats.toMutableMap()

        for ((candidate, delay) in outcomes) {
            ScanHistoryState.comboKey(candidate)?.let { key ->
                val old = stats[key] ?: ScanComboStat()
                var successes = old.successes + if (delay != null) 1 else 0
                var failures = old.failures + if (delay == null) 1 else 0
                // Decay very old evidence instead of letting counts
                // grow forever and freeze the scanner's preferences.
                if (successes + failures > 200) {
                    successes = (successes + 1) / 2
                    failures = (failures + 1) / 2
                }
                stats[key] = ScanComboStat(successes, failures)
            }

            val old = learned[candidate]
            if (delay != null) {
                learned[candidate] = LearnedScanEndpoint(
                    candidate = candidate,
                    lastSuccessAt = now,
                    lastDelayMs = delay,
                    successes = ((old?.successes ?: 0) + 1).coerceAtMost(999),
                    failStreak = 0
                )
            } else if (old != null) {
                val streak = old.failStreak + 1
                if (streak >= MAX_FAIL_STREAK) learned.remove(candidate)
                else learned[candidate] = old.copy(failStreak = streak)
            }
        }

        val trimmedLearned = learned.values
            .sortedWith(
                compareBy<LearnedScanEndpoint> { it.failStreak }
                    .thenByDescending { it.lastSuccessAt }
                    .thenByDescending { it.successes }
                    .thenBy { it.lastDelayMs }
            )
            .take(MAX_LEARNED)
        val trimmedStats = stats.entries
            .sortedByDescending { it.value.successes + it.value.failures }
            .take(MAX_STATS)
            .associate { it.key to it.value }
        return ScanHistoryState(trimmedLearned, trimmedStats)
    }

    /** Refreshes learned delay/recency after a confirmation retest. */
    fun recordRetest(
        state: ScanHistoryState,
        outcomes: List<Pair<ScanCandidate, Int?>>,
        now: Long = System.currentTimeMillis()
    ): ScanHistoryState {
        if (outcomes.isEmpty()) return state
        val learned = state.learned.associateBy { it.candidate }.toMutableMap()
        for ((candidate, delay) in outcomes) {
            if (delay == null) continue
            val old = learned[candidate]
            learned[candidate] = LearnedScanEndpoint(
                candidate = candidate,
                lastSuccessAt = now,
                lastDelayMs = delay,
                successes = ((old?.successes ?: 0) + 1).coerceAtMost(999),
                failStreak = 0
            )
        }
        return state.copy(
            learned = learned.values
                .sortedByDescending { it.lastSuccessAt }
                .take(MAX_LEARNED)
        )
    }

    fun encode(state: ScanHistoryState): String {
        val learned = JSONArray()
        state.learned.forEach { item ->
            learned.put(
                JSONObject()
                    .put("ip", item.candidate.ip)
                    .put("port", item.candidate.port)
                    .put("at", item.lastSuccessAt)
                    .put("delay", item.lastDelayMs)
                    .put("ok", item.successes)
                    .put("failStreak", item.failStreak)
            )
        }
        val stats = JSONObject()
        state.stats.forEach { (key, stat) ->
            stats.put(
                key,
                JSONObject()
                    .put("ok", stat.successes)
                    .put("fail", stat.failures)
            )
        }
        return JSONObject()
            .put("version", 1)
            .put("learned", learned)
            .put("stats", stats)
            .toString()
    }

    fun decode(text: String?): ScanHistoryState {
        if (text.isNullOrBlank()) return ScanHistoryState()
        return try {
            val root = JSONObject(text)
            if (root.optInt("version", 0) != 1) return ScanHistoryState()
            val learnedJson = root.optJSONArray("learned") ?: JSONArray()
            val learned = ArrayList<LearnedScanEndpoint>()
            for (i in 0 until learnedJson.length()) {
                val item = learnedJson.optJSONObject(i) ?: continue
                val ip = item.optString("ip").trim()
                val port = item.optInt("port", 0)
                if (ip.isEmpty() || port !in 1..65535) continue
                learned.add(
                    LearnedScanEndpoint(
                        candidate = ScanCandidate(ip, port),
                        lastSuccessAt = item.optLong("at", 0L),
                        lastDelayMs = item.optInt("delay", 0).coerceAtLeast(0),
                        successes = item.optInt("ok", 1).coerceIn(1, 999),
                        failStreak = item.optInt("failStreak", 0).coerceIn(0, MAX_FAIL_STREAK - 1)
                    )
                )
            }
            val statsJson = root.optJSONObject("stats") ?: JSONObject()
            val stats = LinkedHashMap<String, ScanComboStat>()
            val keys = statsJson.keys()
            while (keys.hasNext() && stats.size < MAX_STATS) {
                val key = keys.next()
                val item = statsJson.optJSONObject(key) ?: continue
                stats[key] = ScanComboStat(
                    successes = item.optInt("ok", 0).coerceIn(0, 999),
                    failures = item.optInt("fail", 0).coerceIn(0, 999)
                )
            }
            ScanHistoryState(
                learned = learned.distinctBy { it.candidate }.take(MAX_LEARNED),
                stats = stats
            )
        } catch (_: Exception) {
            ScanHistoryState()
        }
    }
}

/** Shared wave policy for manual and connect-time adaptive scans. */
object AdaptiveScanPolicy {
    const val MANUAL_BUDGET_MS = 90_000L
    const val AUTO_BUDGET_MS = 60_000L
    const val TARGET_RESPONDERS = 3
    const val MANUAL_EARLY_STOP_RESPONDERS = 10
    const val AUTO_EARLY_STOP_RESPONDERS = 8
    const val MAX_WAVES = 3

    fun shouldRunNextWave(
        wave: Int,
        responders: Int,
        elapsedMs: Long,
        budgetMs: Long
    ): Boolean =
        wave in 1 until MAX_WAVES &&
            responders < TARGET_RESPONDERS &&
            budgetMs - elapsedMs >= 8_000L

    fun shouldRetest(
        responders: Int,
        elapsedMs: Long,
        budgetMs: Long
    ): Boolean = responders > 0 && budgetMs - elapsedMs >= 4_000L

    fun manualWaveCount(baseCount: Int, wave: Int): Int {
        val base = baseCount.coerceIn(1, ScanCandidates.MAX_CANDIDATES)
        return when (wave) {
            1 -> base
            2 -> (base * 2).coerceAtMost(96)
            else -> (base * 3).coerceAtMost(144)
        }
    }

    // v3.2.0: auto scan gets manual-sized waves; the old
    // 48/72 cap + 30 s budget made auto-scan miss endpoints
    // the manual scanner found (field report).
    fun autoWaveCount(wave: Int): Int = when (wave) {
        1 -> 48
        2 -> 96
        else -> 144
    }

    fun wireGuardTimeoutMs(wave: Int, auto: Boolean): Int = when {
        wave <= 1 -> 3_000
        wave == 2 -> 4_000
        else -> 5_000
    }

    fun masqueTimeoutSec(wave: Int, auto: Boolean): Int = when {
        wave <= 1 -> 4
        wave == 2 -> 5
        else -> 6
    }

    /** Confirmation score: average on success, penalised on failure. */
    fun retestScore(firstDelayMs: Int, retestDelayMs: Int?): Int =
        if (retestDelayMs == null) firstDelayMs + 750
        else (firstDelayMs + retestDelayMs) / 2
}

/**
 * v1.8.1 connect-time auto-scan cadence (user rule): a fresh
 * scan is due when this profile has never completed one or the
 * last completed scan is at least 24 hours old. Inside that
 * window the current endpoint connects directly and a scan runs
 * only after that direct attempt fails.
 */
object AutoScanPolicy {
    const val REFRESH_INTERVAL_MS = 24L * 60L * 60L * 1000L

    fun shouldScanBeforeConnect(lastScanAtMillis: Long, nowMillis: Long): Boolean =
        lastScanAtMillis <= 0L ||
            nowMillis < lastScanAtMillis ||
            nowMillis - lastScanAtMillis >= REFRESH_INTERVAL_MS
}
