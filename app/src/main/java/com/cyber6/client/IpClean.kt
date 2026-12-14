package com.cyber6.client

import org.json.JSONObject

/**
 * v3.0.5 — exit-IP cleanliness score (user request, like
 * cleanip.io): 0..100 where 100 is cleanest, shown inside the
 * hero COUNTRY/IP card.
 *
 * cleanip.io (user's reference) HAS an API
 * (api.cleanip.io/api/v2/{ip}) but its score needs an
 * account API key (X-API-Key; free plan 20 IPs/day) — there
 * is no keyless score endpoint, and embedding a personal
 * key in a public APK would leak it. So no free keyless
 * API gives a full fraud score, and this
 * combines two free keyless public checks and says so:
 *  - proxycheck.io (no key): proxy/VPN flag, type
 *    (Business/Hosting/Residential…), risk 0..100.
 *  - ipapi.is (no key): is_bogon, company/ASN type hints.
 * The score is an honest estimate from those signals, not a
 * paid fraud database verdict.
 */
object IpClean {
    data class Result(
        val score: Int,
        val isProxyOrVpn: Boolean?,
        val type: String?,
        val risk: Int?
    ) {
        val labelEn: String get() = when {
            score >= 80 -> "Clean"
            score >= 55 -> "Mostly clean"
            score >= 35 -> "Suspicious"
            else -> "Dirty"
        }
        val labelFa: String get() = when {
            score >= 80 -> "تمیز"
            score >= 55 -> "نسبتاً تمیز"
            score >= 35 -> "مشکوک"
            else -> "کثیف"
        }
    }

    /**
     * v3.0.7: colour band for the "IP Point: N" line
     * (user rule): green/yellow/orange/red by score.
     * Pure (JVM-tested).
     */
    fun pointBand(score: Int): String = when {
        score >= 80 -> "green"
        score >= 55 -> "yellow"
        score >= 35 -> "orange"
        else -> "red"
    }

    /**
     * v3.0.8: shorten a long IP for the COUNTRY card so the
     * "IP Point: N" line under it is never clipped (field
     * report: a full IPv6 wrapped and pushed the point out).
     * IPv6 keeps the first two and last two groups with an
     * ellipsis between; short addresses pass through.
     * Pure (JVM-tested).
     */
    fun shortenIp(ip: String): String {
        val s = ip.trim()
        if (s.length <= 18) return s
        val parts = s.split(":").filter { it.isNotEmpty() }
        if (parts.size > 4) {
            val candidate = parts.take(2).joinToString(":") + ":…:" +
                parts.takeLast(2).joinToString(":")
            // Full 4-char groups can still overflow the card:
            // drop to one trailing group so it always fits.
            return if (candidate.length <= 18) candidate
            else parts.take(2).joinToString(":") + ":…:" + parts.last()
        }
        return s.take(9) + "…" + s.takeLast(6)
    }

    /** Pure scoring (JVM-tested). */
    fun score(
        proxyOrVpn: Boolean?,
        type: String?,
        risk: Int?,
        bogon: Boolean?
    ): Result {
        var s = 100
        if (proxyOrVpn == true) s -= 35
        when (type?.lowercase()) {
            "hosting", "datacenter", "data center" -> s -= 25
            "business" -> s -= 10
            "residential", "isp", "mobile" -> s -= 0
            null, "" -> s -= 5
            else -> s -= 8
        }
        if (risk != null) s -= (risk.coerceIn(0, 100) * 40 / 100)
        if (bogon == true) s -= 40
        return Result(s.coerceIn(0, 100), proxyOrVpn, type, risk)
    }

    /** Parse proxycheck.io body for [ip]. Pure (JVM-tested). */
    fun parseProxyCheck(body: String, ip: String): Triple<Boolean?, String?, Int?>? {
        val json = runCatching { JSONObject(body) }.getOrNull() ?: return null
        if (json.optString("status") != "ok") return null
        val node = json.optJSONObject(ip) ?: return null
        val proxy = when (node.optString("proxy").lowercase()) {
            "yes" -> true
            "no" -> false
            else -> null
        }
        val type = node.optString("type").trim().ifBlank { null }
        val risk = if (node.has("risk")) node.optInt("risk") else null
        return Triple(proxy, type, risk)
    }

    /** Parse ipapi.is body: bogon flag + company hint. Pure. */
    fun parseIpApiIs(body: String): Pair<Boolean?, String?>? {
        val json = runCatching { JSONObject(body) }.getOrNull() ?: return null
        val bogon = if (json.has("is_bogon")) json.optBoolean("is_bogon") else null
        val company = json.optString("company").trim().ifBlank { null }
        return bogon to company
    }

    /**
     * Parse a cleanip.io API response (score.value 0..100,
     * risk.proxy/vpn). Pure (JVM-tested); only usable if a
     * user-supplied key ever exists — never called keyless.
     */
    fun parseCleanIp(body: String): Result? {
        val json = runCatching { JSONObject(body) }.getOrNull() ?: return null
        val scoreNode = json.optJSONObject("score") ?: return null
        if (!scoreNode.has("value")) return null
        val value = scoreNode.optInt("value", -1)
        if (value !in 0..100) return null
        val risk = json.optJSONObject("risk")
        val proxy = when {
            risk == null -> null
            risk.optBoolean("proxy") || risk.optBoolean("vpn") ||
                risk.optBoolean("tor") -> true
            risk.has("proxy") || risk.has("vpn") -> false
            else -> null
        }
        return Result(value, proxy, null, null)
    }

    /**
     * Fetch both checks for [ip] through [fetch] (direct or
     * tunnel SOCKS, injected by the caller so the checked IP
     * is the exit). Worker thread only. Null when neither
     * source answered — the UI then shows nothing rather than
     * a fake score.
     */
    fun query(ip: String, fetch: (String) -> Pair<Int, String>?): Result? {
        var proxy: Boolean? = null
        var type: String? = null
        var risk: Int? = null
        var bogon: Boolean? = null
        var answered = false
        fetch("https://proxycheck.io/v2/$ip?vpn=1&risk=1")?.let { (code, body) ->
            if (code == 200) parseProxyCheck(body, ip)?.let {
                proxy = it.first; type = it.second; risk = it.third
                answered = true
            }
        }
        fetch("https://api.ipapi.is/?q=$ip")?.let { (code, body) ->
            if (code == 200) parseIpApiIs(body)?.let {
                bogon = it.first
                answered = true
            }
        }
        if (!answered) return null
        return score(proxy, type, risk, bogon)
    }
}
