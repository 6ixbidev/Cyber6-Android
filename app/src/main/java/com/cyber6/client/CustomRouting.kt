package com.cyber6.client

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigInteger
import java.net.IDN

/**
 * Cyber6 v1.7.0 — user-defined routing rules (ROADMAP item 7).
 *
 * One ordered rule list sits ON TOP of the Iran-mode preset:
 * rules are evaluated in list order, the first matching enabled
 * rule wins, and only then do the Iran direct rules and the
 * default proxy path apply. A rule carries domain suffixes
 * (example.com also matches www.example.com) and/or IP/CIDR
 * ranges, plus one action:
 *
 *  - DIRECT: leave through the physical network;
 *  - PROXY: force through the tunnel (even in Iran mode);
 *  - BLOCK: refuse the destination.
 *
 * Xray and sing-box (WireGuard/AWG/WARP + HY2/TUIC) honour all
 * three actions for both domains and IPs, including the DNS
 * side (direct names resolve direct, proxy names through the
 * tunnel resolver, blocked names are refused). MASQUE has no
 * routing-rule layer — its policy is the TUN route set — so on
 * that engine only DIRECT/PROXY IP ranges can be expressed, by
 * recomputing the route complement; domain rules and BLOCK
 * cannot be represented there and are documented as such in
 * the UI instead of being silently approximated.
 *
 * Everything here is pure Kotlin so the JVM suites can assert
 * normalisation, precedence and the MASQUE route mathematics.
 */
enum class RoutingAction { DIRECT, PROXY, BLOCK }

data class CustomRoutingRule(
    val id: Long,
    val enabled: Boolean = true,
    val action: RoutingAction = RoutingAction.DIRECT,
    val domains: List<String> = emptyList(),
    val ips: List<String> = emptyList()
) {
    val isEmpty: Boolean get() = domains.isEmpty() && ips.isEmpty()
}

data class CustomRoutingSettings(
    val enabled: Boolean = false,
    val rules: List<CustomRoutingRule> = emptyList()
) {
    /** Rules that actually apply at connect time, in order. */
    val activeRules: List<CustomRoutingRule>
        get() = if (!enabled) emptyList()
        else rules.filter { it.enabled && !it.isEmpty }

    val hasActiveRules: Boolean get() = activeRules.isNotEmpty()
}

object CustomRouting {
    const val MAX_RULES = 100
    const val MAX_ENTRIES_PER_RULE = 500
    const val MAX_TOTAL_ENTRIES = 2000

    /** Result of parsing one editor field. */
    data class ParsedEntries(
        val valid: List<String>,
        val invalid: List<String>
    )

    // ---------------- entry normalisation ----------------

    /**
     * Normalise one domain-suffix entry, or null when it is not
     * a usable domain. Accepts the shapes users paste: a bare
     * domain, `*.example.com`, `.example.com`, or a full URL
     * (only its host is kept). Unicode names are converted to
     * punycode, which is what TLS SNI / DNS actually carry.
     */
    fun normalizeDomain(input: String): String? {
        var s = input.trim().lowercase()
        if (s.isEmpty()) return null
        if (s.contains("://")) s = s.substringAfter("://")
        s = s.substringBefore('/').substringBefore('?').substringBefore('#')
        s = s.substringAfterLast('@')
        if (s.startsWith("*.")) s = s.substring(2)
        s = s.trim().trim('.')
        // A :port suffix is dropped; a bare colon means this was
        // an IPv6 literal, which belongs in the IP field.
        if (s.contains(':')) {
            val host = s.substringBefore(':')
            val port = s.substringAfter(':')
            if (port.isEmpty() || !port.all { it.isDigit() }) return null
            s = host
        }
        if (s.isEmpty() || s.length > 253) return null
        if (s.any { it.isWhitespace() }) return null
        // An all-numeric dotted value is an IP, not a domain.
        if (s.all { it.isDigit() || it == '.' }) return null
        val ascii = try {
            if (s.all { it.code < 128 }) s else IDN.toASCII(s)
        } catch (_: Exception) {
            return null
        }
        val labels = ascii.split('.')
        if (labels.any { it.isEmpty() || it.length > 63 }) return null
        val labelOk = Regex("^[a-z0-9_]([a-z0-9_-]*[a-z0-9_])?$")
        if (labels.any { !labelOk.matches(it) }) return null
        if (labels.none { label -> label.any { it.isLetter() } }) return null
        return ascii
    }

    /**
     * Normalise one IP or CIDR entry to canonical CIDR form
     * (host bits masked off), or null when invalid. Both IPv4
     * and IPv6 are accepted; IPv6 is compressed canonically.
     */
    fun normalizeIp(input: String): String? {
        val s = input.trim().trim('[', ']')
        if (s.isEmpty()) return null
        val addr = s.substringBefore('/')
        val prefixText = if (s.contains('/')) s.substringAfter('/') else null
        if (prefixText != null &&
            (prefixText.isEmpty() || !prefixText.all { it.isDigit() })
        ) return null
        return if (addr.contains(':')) {
            val groups = parseIpv6(addr) ?: return null
            val prefix = prefixText?.toIntOrNull() ?: 128
            if (prefix !in 0..128) return null
            val masked = maskIpv6(groups, prefix)
            "${formatIpv6(masked)}/$prefix"
        } else {
            val value = parseIpv4(addr) ?: return null
            val prefix = prefixText?.toIntOrNull() ?: 32
            if (prefix !in 0..32) return null
            val size = if (prefix == 0) 4294967296L else 1L shl (32 - prefix)
            val network = value - (value % size)
            "${formatIpv4(network)}/$prefix"
        }
    }

    fun isIpv6(cidr: String): Boolean = cidr.contains(':')

    /** Split an editor field (lines/commas/semicolons/spaces). */
    fun parseDomains(text: String): ParsedEntries = parseEntries(text, ::normalizeDomain)
    fun parseIps(text: String): ParsedEntries = parseEntries(text, ::normalizeIp)

    private fun parseEntries(
        text: String,
        normalize: (String) -> String?
    ): ParsedEntries {
        val valid = LinkedHashSet<String>()
        val invalid = mutableListOf<String>()
        for (token in text.split(Regex("[\\s,;]+"))) {
            val t = token.trim()
            if (t.isEmpty()) continue
            val n = normalize(t)
            if (n == null) invalid.add(t) else valid.add(n)
        }
        return ParsedEntries(valid.toList(), invalid)
    }

    // ---------------- JSON codec ----------------

    fun encode(settings: CustomRoutingSettings): JSONObject {
        val rules = JSONArray()
        for (rule in settings.rules) {
            val domains = JSONArray()
            rule.domains.forEach { domains.put(it) }
            val ips = JSONArray()
            rule.ips.forEach { ips.put(it) }
            rules.put(
                JSONObject()
                    .put("id", rule.id)
                    .put("enabled", rule.enabled)
                    .put("action", rule.action.name)
                    .put("domains", domains)
                    .put("ips", ips)
            )
        }
        return JSONObject()
            .put("enabled", settings.enabled)
            .put("rules", rules)
    }

    fun encodeToString(settings: CustomRoutingSettings): String =
        encode(settings).toString()

    /**
     * Decode stored/backup JSON. Returns null on structural
     * damage; individual entries are re-normalised (a hand-edited
     * file cannot smuggle an invalid matcher into a generated
     * config) and unknown actions drop their rule.
     */
    fun decode(obj: JSONObject?): CustomRoutingSettings? {
        if (obj == null) return null
        val rulesArr = obj.optJSONArray("rules") ?: return null
        if (rulesArr.length() > MAX_RULES) return null
        val rules = mutableListOf<CustomRoutingRule>()
        var total = 0
        for (i in 0 until rulesArr.length()) {
            val o = rulesArr.optJSONObject(i) ?: return null
            val action = try {
                RoutingAction.valueOf(o.optString("action"))
            } catch (_: Exception) {
                return null
            }
            val domains = decodeEntries(o.optJSONArray("domains"), ::normalizeDomain)
                ?: return null
            val ips = decodeEntries(o.optJSONArray("ips"), ::normalizeIp)
                ?: return null
            if (domains.size + ips.size > MAX_ENTRIES_PER_RULE) return null
            total += domains.size + ips.size
            if (total > MAX_TOTAL_ENTRIES) return null
            rules.add(
                CustomRoutingRule(
                    id = o.optLong("id", i + 1L),
                    enabled = o.optBoolean("enabled", true),
                    action = action,
                    domains = domains,
                    ips = ips
                )
            )
        }
        return CustomRoutingSettings(
            enabled = obj.optBoolean("enabled", false),
            rules = rules
        )
    }

    fun decodeString(text: String?): CustomRoutingSettings {
        if (text.isNullOrBlank()) return CustomRoutingSettings()
        return try {
            decode(JSONObject(text)) ?: CustomRoutingSettings()
        } catch (_: Exception) {
            CustomRoutingSettings()
        }
    }

    private fun decodeEntries(
        arr: JSONArray?,
        normalize: (String) -> String?
    ): List<String>? {
        if (arr == null) return emptyList()
        val out = LinkedHashSet<String>()
        for (i in 0 until arr.length()) {
            val raw = arr.optString(i)
            val n = normalize(raw) ?: return null
            out.add(n)
        }
        return out.toList()
    }

    // ---------------- MASQUE route mathematics ----------------

    /**
     * The MASQUE IPv4 TUN route set for [settings] over the
     * Iran-mode base policy. Ordered DIRECT/PROXY IP rules are
     * applied over the base tunnel coverage (everything, or the
     * exact Iran complement); BLOCK and domain rules cannot be
     * expressed as routes and do not participate (see class doc).
     * Returns null when no DIRECT/PROXY IPv4 rule is active, so
     * the caller keeps the pre-v1.7.0 route behaviour untouched.
     */
    fun masqueIpv4Routes(
        settings: CustomRoutingSettings,
        iranMode: Boolean
    ): List<String>? {
        val ipRules = settings.activeRules.filter { rule ->
            rule.action != RoutingAction.BLOCK &&
                rule.ips.any { !isIpv6(it) }
        }
        if (ipRules.isEmpty()) return null
        var tunnel: List<LongArray> = if (iranMode) {
            complementV4(IranRoutes.bypassIntervalsV4)
        } else {
            listOf(longArrayOf(0L, 4294967295L))
        }
        // Reverse order: earlier rules are applied last, so the
        // first matching rule wins — the same precedence the
        // rule-based engines get from list order.
        for (rule in ipRules.asReversed()) {
            val ranges = rule.ips.filter { !isIpv6(it) }
                .map { ipv4Interval(it) }
            tunnel = if (rule.action == RoutingAction.DIRECT) {
                subtractV4(tunnel, ranges)
            } else {
                addV4(tunnel, ranges)
            }
        }
        return tileV4(tunnel)
    }

    /**
     * The MASQUE IPv6 TUN route set when Iran mode is OFF (in
     * Iran mode MASQUE installs no v6 route at all — see
     * IranRoutes — so custom v6 rules cannot apply there).
     * Returns null when no DIRECT/PROXY IPv6 rule is active.
     */
    fun masqueIpv6Routes(settings: CustomRoutingSettings): List<String>? {
        val ipRules = settings.activeRules.filter { rule ->
            rule.action != RoutingAction.BLOCK &&
                rule.ips.any { isIpv6(it) }
        }
        if (ipRules.isEmpty()) return null
        val max = BigInteger.ONE.shiftLeft(128).subtract(BigInteger.ONE)
        var tunnel: List<Array<BigInteger>> =
            listOf(arrayOf(BigInteger.ZERO, max))
        for (rule in ipRules.asReversed()) {
            val ranges = rule.ips.filter { isIpv6(it) }
                .map { ipv6Interval(it) }
            tunnel = if (rule.action == RoutingAction.DIRECT) {
                subtractBig(tunnel, ranges)
            } else {
                addBig(tunnel, ranges)
            }
        }
        return tileV6(tunnel)
    }

    // ---- IPv4 intervals ----

    private fun ipv4Interval(cidr: String): LongArray {
        val addr = parseIpv4(cidr.substringBefore('/')) ?: return longArrayOf(0, -1)
        val prefix = cidr.substringAfter('/', "32").toIntOrNull() ?: 32
        val size = if (prefix == 0) 4294967296L else 1L shl (32 - prefix)
        val start = addr - (addr % size)
        return longArrayOf(start, start + size - 1)
    }

    private fun mergeV4(intervals: List<LongArray>): List<LongArray> {
        val sorted = intervals.filter { it[1] >= it[0] }.sortedBy { it[0] }
        val out = mutableListOf<LongArray>()
        for (iv in sorted) {
            val last = out.lastOrNull()
            if (last != null && iv[0] <= last[1] + 1) {
                if (iv[1] > last[1]) last[1] = iv[1]
            } else {
                out.add(longArrayOf(iv[0], iv[1]))
            }
        }
        return out
    }

    private fun complementV4(bypass: List<LongArray>): List<LongArray> {
        val merged = mergeV4(bypass)
        val out = mutableListOf<LongArray>()
        var prev = 0L
        for (iv in merged) {
            if (iv[0] > prev) out.add(longArrayOf(prev, iv[0] - 1))
            if (iv[1] + 1 > prev) prev = iv[1] + 1
        }
        if (prev <= 4294967295L) out.add(longArrayOf(prev, 4294967295L))
        return out
    }

    private fun addV4(
        base: List<LongArray>,
        ranges: List<LongArray>
    ): List<LongArray> = mergeV4(base + ranges)

    private fun subtractV4(
        base: List<LongArray>,
        ranges: List<LongArray>
    ): List<LongArray> {
        val cuts = mergeV4(ranges)
        val out = mutableListOf<LongArray>()
        for (iv in mergeV4(base)) {
            var segments = listOf(iv)
            for (cut in cuts) {
                val next = mutableListOf<LongArray>()
                for (seg in segments) {
                    when {
                        cut[1] < seg[0] || cut[0] > seg[1] -> next.add(seg)
                        else -> {
                            if (cut[0] > seg[0]) {
                                next.add(longArrayOf(seg[0], cut[0] - 1))
                            }
                            if (cut[1] < seg[1]) {
                                next.add(longArrayOf(cut[1] + 1, seg[1]))
                            }
                        }
                    }
                }
                segments = next
                if (segments.isEmpty()) break
            }
            out.addAll(segments)
        }
        return mergeV4(out)
    }

    private fun tileV4(intervals: List<LongArray>): List<String> {
        val out = mutableListOf<String>()
        for (iv in mergeV4(intervals)) {
            var s = iv[0]
            val e = iv[1]
            while (s <= e) {
                val align = if (s == 0L) 4294967296L else s and -s
                var size = align
                val remaining = e - s + 1
                while (size > remaining) size = size shr 1
                val prefix = 32 - (63 - java.lang.Long.numberOfLeadingZeros(size))
                out.add("${formatIpv4(s)}/$prefix")
                s += size
            }
        }
        return out
    }

    // ---- IPv6 intervals (BigInteger) ----

    private fun ipv6Interval(cidr: String): Array<BigInteger> {
        val groups = parseIpv6(cidr.substringBefore('/'))
            ?: return arrayOf(BigInteger.ZERO, BigInteger.valueOf(-1))
        val prefix = cidr.substringAfter('/', "128").toIntOrNull() ?: 128
        var value = BigInteger.ZERO
        for (g in groups) {
            value = value.shiftLeft(16).or(BigInteger.valueOf(g.toLong()))
        }
        val hostBits = 128 - prefix
        val start = if (hostBits == 0) value
        else value.shiftRight(hostBits).shiftLeft(hostBits)
        val end = start.add(
            BigInteger.ONE.shiftLeft(hostBits).subtract(BigInteger.ONE)
        )
        return arrayOf(start, end)
    }

    private fun mergeBig(
        intervals: List<Array<BigInteger>>
    ): List<Array<BigInteger>> {
        val sorted = intervals.filter { it[1] >= it[0] }
            .sortedBy { it[0] }
        val out = mutableListOf<Array<BigInteger>>()
        for (iv in sorted) {
            val last = out.lastOrNull()
            if (last != null && iv[0] <= last[1].add(BigInteger.ONE)) {
                if (iv[1] > last[1]) last[1] = iv[1]
            } else {
                out.add(arrayOf(iv[0], iv[1]))
            }
        }
        return out
    }

    private fun addBig(
        base: List<Array<BigInteger>>,
        ranges: List<Array<BigInteger>>
    ): List<Array<BigInteger>> = mergeBig(base + ranges)

    private fun subtractBig(
        base: List<Array<BigInteger>>,
        ranges: List<Array<BigInteger>>
    ): List<Array<BigInteger>> {
        val cuts = mergeBig(ranges)
        val out = mutableListOf<Array<BigInteger>>()
        for (iv in mergeBig(base)) {
            var segments = listOf(iv)
            for (cut in cuts) {
                val next = mutableListOf<Array<BigInteger>>()
                for (seg in segments) {
                    when {
                        cut[1] < seg[0] || cut[0] > seg[1] -> next.add(seg)
                        else -> {
                            if (cut[0] > seg[0]) {
                                next.add(
                                    arrayOf(
                                        seg[0],
                                        cut[0].subtract(BigInteger.ONE)
                                    )
                                )
                            }
                            if (cut[1] < seg[1]) {
                                next.add(
                                    arrayOf(
                                        cut[1].add(BigInteger.ONE),
                                        seg[1]
                                    )
                                )
                            }
                        }
                    }
                }
                segments = next
                if (segments.isEmpty()) break
            }
            out.addAll(segments)
        }
        return mergeBig(out)
    }

    private fun tileV6(intervals: List<Array<BigInteger>>): List<String> {
        val out = mutableListOf<String>()
        for (iv in mergeBig(intervals)) {
            var s = iv[0]
            val e = iv[1]
            while (s <= e) {
                val remaining = e.subtract(s).add(BigInteger.ONE)
                // Largest power of two dividing s (alignment),
                // capped by the remaining length.
                var size = if (s.signum() == 0) {
                    BigInteger.ONE.shiftLeft(128)
                } else {
                    BigInteger.ONE.shiftLeft(s.lowestSetBit)
                }
                while (size > remaining) size = size.shiftRight(1)
                val hostBits = size.bitLength() - 1
                out.add("${formatIpv6Value(s)}/${128 - hostBits}")
                s = s.add(size)
            }
        }
        return out
    }

    // ---- address parsing/formatting ----

    private fun parseIpv4(addr: String): Long? {
        val parts = addr.split('.')
        if (parts.size != 4) return null
        var value = 0L
        for (part in parts) {
            if (part.isEmpty() || part.length > 3 ||
                !part.all { it.isDigit() }
            ) return null
            val n = part.toInt()
            if (n > 255) return null
            value = (value shl 8) or n.toLong()
        }
        return value
    }

    private fun formatIpv4(value: Long): String =
        "${(value shr 24) and 0xFF}.${(value shr 16) and 0xFF}." +
            "${(value shr 8) and 0xFF}.${value and 0xFF}"

    /** Eight 16-bit groups, or null. Handles `::` and embedded v4. */
    private fun parseIpv6(addr: String): IntArray? {
        var s = addr.trim().lowercase()
        if (s.isEmpty()) return null
        // Embedded IPv4 tail, e.g. ::ffff:192.0.2.1
        if (s.contains('.')) {
            val idx = s.lastIndexOf(':')
            if (idx < 0) return null
            val v4 = parseIpv4(s.substring(idx + 1)) ?: return null
            val hi = ((v4 shr 16) and 0xFFFF).toString(16)
            val lo = (v4 and 0xFFFF).toString(16)
            s = s.substring(0, idx + 1) + hi + ":" + lo
        }
        val halves = s.split("::")
        if (halves.size > 2) return null
        fun groups(part: String): List<Int>? {
            if (part.isEmpty()) return emptyList()
            val out = mutableListOf<Int>()
            for (g in part.split(':')) {
                if (g.isEmpty() || g.length > 4) return null
                val n = g.toIntOrNull(16) ?: return null
                out.add(n)
            }
            return out
        }
        val left = groups(halves[0]) ?: return null
        val result = IntArray(8)
        if (halves.size == 1) {
            if (left.size != 8) return null
            left.forEachIndexed { i, g -> result[i] = g }
        } else {
            val right = groups(halves[1]) ?: return null
            if (left.size + right.size > 7) return null
            left.forEachIndexed { i, g -> result[i] = g }
            right.forEachIndexed { i, g ->
                result[8 - right.size + i] = g
            }
        }
        return result
    }

    private fun maskIpv6(groups: IntArray, prefix: Int): IntArray {
        val out = IntArray(8)
        for (i in 0 until 8) {
            val bitsHere = prefix - i * 16
            out[i] = when {
                bitsHere >= 16 -> groups[i]
                bitsHere <= 0 -> 0
                else -> groups[i] and (0xFFFF shl (16 - bitsHere)) and 0xFFFF
            }
        }
        return out
    }

    private fun formatIpv6(groups: IntArray): String {
        // Longest run of zero groups (length >= 2) becomes "::".
        var bestStart = -1
        var bestLen = 0
        var i = 0
        while (i < 8) {
            if (groups[i] == 0) {
                var j = i
                while (j < 8 && groups[j] == 0) j++
                if (j - i > bestLen) {
                    bestLen = j - i
                    bestStart = i
                }
                i = j
            } else {
                i++
            }
        }
        if (bestLen < 2) bestStart = -1
        val sb = StringBuilder()
        i = 0
        while (i < 8) {
            if (i == bestStart) {
                if (sb.isEmpty() || sb.last() != ':') sb.append(':')
                sb.append(':')
                i += bestLen
                if (i >= 8) break
                continue
            }
            if (sb.isNotEmpty() && sb.last() != ':') sb.append(':')
            sb.append(groups[i].toString(16))
            i++
        }
        if (sb.isEmpty()) return "::"
        return sb.toString()
    }

    private fun formatIpv6Value(value: BigInteger): String {
        val groups = IntArray(8)
        for (i in 0 until 8) {
            groups[i] = value.shiftRight((7 - i) * 16)
                .and(BigInteger.valueOf(0xFFFF)).toInt()
        }
        return formatIpv6(groups)
    }
}
