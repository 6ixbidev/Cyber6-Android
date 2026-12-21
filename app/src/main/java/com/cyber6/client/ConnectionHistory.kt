package com.cyber6.client

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.exp
import kotlin.math.max

/**
 * v3.2.0 smart connection history — LOCAL ONLY.
 * Nothing here is ever sent anywhere: entries live in app
 * prefs (and the user's own backup file). The score only
 * nudges suggestion order; fixed rules (selected first,
 * pinned next, Smart batches of 20 by ping, Switch = next
 * ping rank) are untouched.
 */
data class HistoryEntry(
    val key: String,
    val network: String,
    val successes: Int = 0,
    val failures: Int = 0,
    val drops: Int = 0,
    val pingSum: Long = 0,
    val pingCount: Int = 0,
    val lastAt: Long = 0
) {
    fun avgPing(): Int? =
        if (pingCount > 0) (pingSum / pingCount).toInt() else null
}

object ConnectionHistory {
    private const val PREFS = "conn_history"
    private const val KEY = "entries"
    private const val MAX_ENTRIES = 400
    private const val HALF_LIFE_MS = 14L * 24 * 3600 * 1000

    /** Stable identity ignoring display name. */
    fun keyOf(p: Profile): String =
        p.badge + "|" + p.raw.substringBefore('#').trim().hashCode()

    fun score(e: HistoryEntry?, now: Long = System.currentTimeMillis()): Double {
        if (e == null) return 0.0
        val age = max(0L, now - e.lastAt)
        val decay = exp(-age.toDouble() / HALF_LIFE_MS)
        val total = e.successes + e.failures + e.drops
        if (total == 0) return 0.0
        val rate = (e.successes - e.failures * 1.5 - e.drops * 2.0) /
            (total + 2.0)
        val pingBonus = e.avgPing()?.let {
            when {
                it <= 300 -> 0.15
                it <= 600 -> 0.08
                it <= 1000 -> 0.0
                else -> -0.1
            }
        } ?: 0.0
        return (rate + pingBonus) * decay
    }

    /** Same-network score counts full, other networks half. */
    fun scoreFor(
        entries: List<HistoryEntry>, p: Profile, network: String,
        now: Long = System.currentTimeMillis()
    ): Double {
        val k = keyOf(p)
        var best = 0.0
        for (e in entries) {
            if (e.key != k) continue
            val s = score(e, now) *
                if (e.network == network || network.isBlank()) 1.0 else 0.5
            if (kotlin.math.abs(s) > kotlin.math.abs(best)) best = s
        }
        return best
    }

    /**
     * Suggestion order for the unselected/unpinned rest:
     * history score desc, stable otherwise. Selected/pinned
     * handling stays in ProfileOrdering.
     */
    fun suggestedOrder(
        items: List<Profile>, entries: List<HistoryEntry>,
        network: String, now: Long = System.currentTimeMillis()
    ): List<Profile> {
        if (entries.isEmpty()) return items
        return items.sortedByDescending { scoreFor(entries, it, network, now) }
    }

    fun record(
        entries: List<HistoryEntry>, p: Profile, network: String,
        success: Boolean, drop: Boolean = false,
        pingMs: Int = -1, now: Long = System.currentTimeMillis()
    ): List<HistoryEntry> {
        val k = keyOf(p)
        val net = network.ifBlank { "?" }
        val out = entries.toMutableList()
        val idx = out.indexOfFirst { it.key == k && it.network == net }
        val old = if (idx >= 0) out[idx] else HistoryEntry(k, net)
        val updated = old.copy(
            successes = old.successes + if (success) 1 else 0,
            failures = old.failures + if (!success && !drop) 1 else 0,
            drops = old.drops + if (drop) 1 else 0,
            pingSum = old.pingSum + if (pingMs >= 0) pingMs else 0,
            pingCount = old.pingCount + if (pingMs >= 0) 1 else 0,
            lastAt = now
        )
        if (idx >= 0) out[idx] = updated else out.add(updated)
        return out.sortedByDescending { it.lastAt }.take(MAX_ENTRIES)
    }

    fun encode(entries: List<HistoryEntry>): String {
        val arr = JSONArray()
        for (e in entries) arr.put(JSONObject()
            .put("k", e.key).put("n", e.network)
            .put("s", e.successes).put("f", e.failures)
            .put("d", e.drops).put("ps", e.pingSum)
            .put("pc", e.pingCount).put("t", e.lastAt))
        return arr.toString()
    }

    fun decode(text: String?): List<HistoryEntry> {
        if (text.isNullOrBlank()) return emptyList()
        return try {
            val arr = JSONArray(text)
            (0 until arr.length()).map {
                val o = arr.getJSONObject(it)
                HistoryEntry(
                    o.optString("k"), o.optString("n"),
                    o.optInt("s"), o.optInt("f"), o.optInt("d"),
                    o.optLong("ps"), o.optInt("pc"), o.optLong("t")
                )
            }.filter { it.key.isNotBlank() }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun load(ctx: Context): List<HistoryEntry> = decode(
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY, null)
    )

    fun save(ctx: Context, entries: List<HistoryEntry>) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY, encode(entries)).apply()
    }

    fun recordAndSave(
        ctx: Context, p: Profile, network: String,
        success: Boolean, drop: Boolean = false, pingMs: Int = -1
    ) {
        // Built-in configs: identity hash only, no raw link —
        // same local-only treatment, nothing leaves the phone.
        save(ctx, record(load(ctx), p, network, success, drop, pingMs))
    }
}
