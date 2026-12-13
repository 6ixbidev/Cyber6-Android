package com.cyber6.client

import kotlin.random.Random

/** One endpoint candidate for the scanner: an IP (or host) + port. */
data class ScanCandidate(val ip: String, val port: Int) {
    override fun toString(): String = "$ip:$port"
}

/**
 * Candidate generation for the WireGuard endpoint scanner (v0.9.6).
 *
 * Pure Kotlin (no Android APIs) so it can be unit-tested on the JVM
 * (see build-core/ScanTestMain.kt) and shared by the scanner UI.
 *
 * Port rules:
 *  - WARP wave 1 uses [WARP_PORTS] (2408 and 500). If it finds too
 *    few responders, wave 2 adds 4500 and wave 3 adds the remaining
 *    known WARP fallback ports. Candidate generation round-robins
 *    across (range × port) combinations, with later waves biased
 *    toward combinations that answered in this scan or previously.
 *  - Generic mode: an endpoint typed with an explicit port
 *    ("203.0.113.7:51820" or "203.0.113.0/24:51820") keeps that
 *    port; bare IPs / CIDRs get [PORT] (2408) only.
 *
 * [MAX_CANDIDATES] caps one wave's first-pass size: since v0.9.6
 * every candidate is a REAL WireGuard connection test through the
 * core (handshake + traffic), not a fire-and-forget UDP probe, so
 * an unbounded candidate list would take unbounded time. Adaptive
 * scans may run bounded follow-up waves with fresh candidates.
 *
 * v0.9.7: the built-in WARP range set is exactly the twelve
 * ranges in [WARP_RANGES] (user directive, 2026-12-04): the /24s
 * of 26 verified-healthy WARP endpoints the user collected from
 * another scanner — eight 8.* ranges plus the 188.114.96–99
 * block. (The 162.159.* ranges are NOT included.) There are NO
 * hardcoded seed IPs: candidates come purely from round-robin
 * sampling across the ranges plus the user's optional custom
 * entries (see [warp]).
 */
object ScanCandidates {

    /** Default scan port; also Generic mode's port for bare IPs/CIDRs. */
    const val PORT = 2408

    /** WARP wave-1 ports. */
    val WARP_PORTS = listOf(2408, 500)

    /** WARP wave-2 ports: wave 1 plus the user-observed 4500. */
    val WARP_WAVE2_PORTS = listOf(2408, 500, 4500)

    /** WARP wave-3 fallback ports, used only if earlier waves are thin. */
    val WARP_WAVE3_PORTS = listOf(2408, 500, 4500, 1701, 4443, 8443, 8095)

    fun warpPortsForWave(wave: Int): List<Int> = when {
        wave <= 1 -> WARP_PORTS
        wave == 2 -> WARP_WAVE2_PORTS
        else -> WARP_WAVE3_PORTS
    }

    /**
     * Cap on the first WARP/MASQUE wave: 48. With 12 built-in WARP
     * ranges × 2 ports = 24 combinations, the unweighted round-robin
     * quota is exactly 2 candidates per combination, 4 per range.
     * Follow-up waves have their own bounded counts in
     * [AdaptiveScanPolicy].
     */
    const val MAX_CANDIDATES = 48

    /**
     * Cloudflare WARP IPv4 ranges sampled in WARP mode — the FULL
     * and ONLY built-in set (user directive, 2026-12-04): exactly
     * the twelve /24s that cover the 26 verified-healthy WARP
     * endpoints the user supplied — eight 8.* ranges and the
     * 188.114.96–99 block. No other ranges are built in (the
     * 162.159.* ranges are deliberately NOT here); users can add
     * their own via the custom-ranges field.
     */
    val WARP_RANGES = listOf(
        "8.35.211.0/24", "8.47.69.0/24", "8.39.204.0/24", "8.6.112.0/24",
        "8.34.146.0/24", "8.39.214.0/24", "8.39.125.0/24", "8.34.70.0/24",
        "188.114.96.0/24", "188.114.97.0/24", "188.114.98.0/24", "188.114.99.0/24"
    )

    /**
     * User-supplied WARP extras, parsed from the custom-ranges
     * field, normalised to CIDRs: a bare IP becomes a /32 "range"
     * so it joins the same (range × port) rotation as everything
     * else and is tested on both [WARP_PORTS] like any WARP range.
     */
    data class CustomWarp(
        /** Extra ranges (CIDRs; bare IPs appear as /32) for the rotation. */
        val ranges: List<String>
    )

    /**
     * Parses the WARP custom-ranges field (IPs / CIDRs, one per line
     * or comma/semicolon separated). An explicitly typed ":port" is
     * stripped — WARP candidates are always tested on [WARP_PORTS],
     * never on a typed port. Invalid tokens are skipped silently
     * (the field is free text).
     */
    fun parseCustomWarp(text: String): CustomWarp {
        val ranges = LinkedHashSet<String>()
        val tokens = text.split('\n', ',', ';').map { it.trim() }.filter { it.isNotEmpty() }
        for (tok in tokens) {
            val (host, _) = splitExplicitPort(tok)
            when {
                host.contains('/') -> if (isValidCidr(host)) ranges.add(host)
                isValidIpv4(host) -> ranges.add("$host/32")
                // anything else is junk in a free-text field: skip it
            }
        }
        return CustomWarp(ranges.toList())
    }

    /**
     * WARP mode: [count] unique endpoints, coerced into
     * 1..[MAX_CANDIDATES], sampled round-robin across every
     * (range × port) combination of [WARP_RANGES] + the user's
     * custom ranges ([customText]) × [WARP_PORTS]. With no custom
     * entries and count = 48 that is 24 combinations × exactly 2
     * candidates each (4 per range). Quotas differ by at most one
     * across combinations, so nothing can be starved by earlier
     * combinations filling the cap, and the scan order itself
     * rotates across combinations. There are no built-in seed
     * IPs — sampling + user entries only.
     */
    fun warp(count: Int, random: Random = Random, customText: String = ""): List<ScanCandidate> {
        val wanted = count.coerceIn(1, MAX_CANDIDATES)
        val ranges = WARP_RANGES + parseCustomWarp(customText).ranges
        return sampleCombos(ranges, WARP_PORTS, wanted, random)
    }

    /**
     * One adaptive WARP wave. [pinned] is used only by wave 1
     * (current + locally learned endpoints). [exclude] contains all
     * candidates already tested in this scan, so follow-up waves do
     * not waste time repeating the same ip:port. [responders] from
     * earlier waves focus most of a follow-up wave on ranges/ports
     * that proved reachable, while the rest keeps exploring.
     */
    fun warpWave(
        wave: Int,
        count: Int,
        random: Random = Random,
        customText: String = "",
        exclude: Set<ScanCandidate> = emptySet(),
        pinned: List<ScanCandidate> = emptyList(),
        responders: List<ScanCandidate> = emptyList(),
        history: ScanHistoryState = ScanHistoryState()
    ): List<ScanCandidate> {
        val wanted = count.coerceAtLeast(0)
        if (wanted == 0) return emptyList()
        val out = LinkedHashSet<ScanCandidate>()
        if (wave <= 1) {
            pinned.forEach { candidate ->
                if (out.size < wanted && candidate !in exclude) out.add(candidate)
            }
        }
        val ranges = (WARP_RANGES + parseCustomWarp(customText).ranges).distinct()
        val sampled = adaptiveSample(
            ranges = ranges,
            ports = warpPortsForWave(wave),
            wanted = wanted - out.size,
            random = random,
            exclude = exclude + out,
            responders = responders,
            history = history
        )
        out.addAll(sampled)
        return out.take(wanted)
    }

    // ---------------- MASQUE mode (v1.1.2) ----------------

    /**
     * MASQUE built-in ranges — user evidence (2026-12-04): 42
     * reachable MASQUE/H2 endpoints collected from another app's
     * scan reduce to exactly these two /24s (observed hosts .88,
     * .104, .238, .246 in 198 and .87, .146, .170 in 199). The
     * v1.1/v1.1.1 fixed candidate list (the anycast pair + stored
     * fields + DNS answers) is replaced by range sampling, the
     * WireGuard scanner's model. No hardcoded seed IPs — the
     * samples only identified ranges.
     */
    val MASQUE_RANGES = listOf("162.159.198.0/24", "162.159.199.0/24")

    /**
     * MASQUE ports — every port observed answering in the user's
     * evidence set (real pings 113–189 ms on all seven).
     */
    val MASQUE_PORTS = listOf(443, 500, 1701, 4443, 4500, 8095, 8443)

    /** MASQUE runs test [MAX_CANDIDATES] (48) candidates, like WARP. */
    const val MASQUE_MAX_CANDIDATES = MAX_CANDIDATES

    /**
     * The MASQUE custom-ranges field, parsed: CIDRs and bare IPs
     * (→ /32) join the (range × [MASQUE_PORTS]) rotation as
     * [ranges]; an entry typed with an explicit ":port" becomes a
     * [pinned] candidate tested on exactly that port (the WG
     * Generic rule). Invalid tokens are skipped silently.
     */
    data class MasqueCustom(
        val ranges: List<String>,
        val pinned: List<ScanCandidate>
    ) {
        val isEmpty: Boolean get() = ranges.isEmpty() && pinned.isEmpty()
    }

    fun parseMasqueCustom(text: String): MasqueCustom {
        val ranges = LinkedHashSet<String>()
        val pinned = LinkedHashSet<ScanCandidate>()
        val tokens = text.split('\n', ',', ';').map { it.trim() }.filter { it.isNotEmpty() }
        for (tok in tokens) {
            val (host, port) = splitExplicitPort(tok)
            when {
                // An explicitly typed port is honoured as-is:
                // that one ip:port, not the whole 7-port rotation.
                port != PORT && isValidIpv4(host) -> pinned.add(ScanCandidate(host, port))
                host.contains('/') -> if (isValidCidr(host)) ranges.add(host)
                isValidIpv4(host) -> ranges.add("$host/32")
                // anything else is junk in a free-text field: skip it
            }
        }
        return MasqueCustom(ranges.toList(), pinned.toList())
    }

    /**
     * MASQUE mode: exactly [MASQUE_MAX_CANDIDATES] candidates
     * (48) unless the ranges cannot yield that many (e.g. a
     * single bare custom IP). The profile's CURRENT endpoint
     * ([current]) is pinned as the first candidate; sampling is
     * strict round-robin across every (range × port) combination
     * — 2 ranges × 7 ports = 14 combinations by default, so 3–4
     * candidates per combination with a random host part per
     * pick and no fixed seed IPs. When the custom field
     * ([customText]) has any valid entry, its ranges REPLACE the
     * built-ins (the WG scanner's custom-field contract); its
     * typed ip:port entries are pinned into the set as-is.
     */
    fun masque(
        current: ScanCandidate?,
        random: Random = Random,
        customText: String = ""
    ): List<ScanCandidate> {
        val out = LinkedHashSet<ScanCandidate>()
        if (current != null) out.add(current)
        val custom = parseMasqueCustom(customText)
        out.addAll(custom.pinned)
        val ranges = if (custom.isEmpty) MASQUE_RANGES else custom.ranges
        val remaining = MASQUE_MAX_CANDIDATES - out.size
        if (remaining > 0 && ranges.isNotEmpty()) {
            out.addAll(sampleCombos(ranges, MASQUE_PORTS, remaining, random, exclude = out))
        }
        return out.take(MASQUE_MAX_CANDIDATES)
    }

    /**
     * One adaptive MASQUE wave, mirroring [warpWave]. Custom typed
     * ip:port entries and [pinned] current/learned endpoints belong
     * to wave 1; later waves sample fresh candidates from the same
     * built-in or custom ranges and focus on earlier responders.
     */
    fun masqueWave(
        wave: Int,
        count: Int,
        random: Random = Random,
        customText: String = "",
        exclude: Set<ScanCandidate> = emptySet(),
        pinned: List<ScanCandidate> = emptyList(),
        responders: List<ScanCandidate> = emptyList(),
        history: ScanHistoryState = ScanHistoryState()
    ): List<ScanCandidate> {
        val wanted = count.coerceAtLeast(0)
        if (wanted == 0) return emptyList()
        val custom = parseMasqueCustom(customText)
        val out = LinkedHashSet<ScanCandidate>()
        if (wave <= 1) {
            (pinned + custom.pinned).forEach { candidate ->
                if (out.size < wanted && candidate !in exclude) out.add(candidate)
            }
        }
        val ranges = if (custom.isEmpty) MASQUE_RANGES else custom.ranges
        if (ranges.isNotEmpty() && out.size < wanted) {
            out.addAll(
                adaptiveSample(
                    ranges = ranges,
                    ports = MASQUE_PORTS,
                    wanted = wanted - out.size,
                    random = random,
                    exclude = exclude + out,
                    responders = responders,
                    history = history
                )
            )
        }
        return out.take(wanted)
    }

    /** One (range, port) sampling bucket. */
    private data class Combo(val range: String, val port: Int)

    /**
     * Adaptive sampling for follow-up waves. With no responders yet,
     * history weights order the broad search. Once something has
     * answered, about 60% of the wave explores the successful
     * ranges and ports more deeply and 40% continues broad
     * exploration, so one lucky range cannot trap the scan.
     */
    private fun adaptiveSample(
        ranges: List<String>,
        ports: List<Int>,
        wanted: Int,
        random: Random,
        exclude: Set<ScanCandidate>,
        responders: List<ScanCandidate>,
        history: ScanHistoryState
    ): List<ScanCandidate> {
        if (ranges.isEmpty() || ports.isEmpty() || wanted <= 0) return emptyList()
        val weights = comboWeights(ranges, ports, history)
        val focusRanges = ranges.filter { range ->
            responders.any { candidateInRange(it, range) }
        }
        val focusPorts = ports.filter { port -> responders.any { it.port == port } }
        if (focusRanges.isEmpty() && focusPorts.isEmpty()) {
            return sampleCombos(ranges, ports, wanted, random, exclude, weights)
        }

        val out = LinkedHashSet<ScanCandidate>()
        val focusedWanted = ((wanted * 3) + 4) / 5 // ceil(60%)
        val rangeFocusedWanted = if (focusRanges.isEmpty()) 0 else focusedWanted / 2
        val portFocusedWanted = if (focusPorts.isEmpty()) 0 else focusedWanted - rangeFocusedWanted

        if (rangeFocusedWanted > 0) {
            out.addAll(
                sampleCombos(
                    focusRanges, ports, rangeFocusedWanted, random,
                    exclude + out, weights
                )
            )
        }
        if (portFocusedWanted > 0) {
            out.addAll(
                sampleCombos(
                    ranges, focusPorts, portFocusedWanted, random,
                    exclude + out, weights
                )
            )
        }
        if (out.size < wanted) {
            out.addAll(
                sampleCombos(
                    ranges, ports, wanted - out.size, random,
                    exclude + out, weights
                )
            )
        }
        // Small custom ranges can make a focused bucket run dry;
        // top up from whichever side can still yield fresh hosts.
        if (out.size < wanted && focusRanges.isNotEmpty()) {
            out.addAll(
                sampleCombos(
                    focusRanges, ports, wanted - out.size, random,
                    exclude + out, weights
                )
            )
        }
        if (out.size < wanted) {
            out.addAll(
                sampleCombos(
                    ranges, ports, wanted - out.size, random,
                    exclude + out, weights
                )
            )
        }
        return out.take(wanted)
    }

    private fun comboWeights(
        ranges: List<String>,
        ports: List<Int>,
        history: ScanHistoryState
    ): Map<Combo, Double> {
        if (history.stats.isEmpty()) return emptyMap()
        return ranges.flatMap { range ->
            ports.map { port ->
                val combo = Combo(range, port)
                val key = comboHistoryKey(range, port)
                val score = key?.let { history.stats[it]?.score } ?: 0.25
                combo to (0.35 + score * 1.65)
            }
        }.toMap()
    }

    private fun comboHistoryKey(range: String, port: Int): String? {
        val prefix = range.substringAfter('/', "24").toIntOrNull() ?: return null
        if (prefix < 24) return null
        val base = ipToString(rangeBase(range))
        val parts = base.split('.')
        if (parts.size != 4) return null
        return "${parts[0]}.${parts[1]}.${parts[2]}.0/24|$port"
    }

    private fun candidateInRange(candidate: ScanCandidate, range: String): Boolean {
        if (!isValidIpv4(candidate.ip) || !isValidCidr(range)) return false
        val ip = ipv4ToLong(candidate.ip)
        val base = rangeBase(range)
        val prefix = range.substringAfter('/', "24").toIntOrNull() ?: return false
        val size = if (prefix == 0) 1L shl 32 else 1L shl (32 - prefix)
        return ip in base until base + size
    }

    private fun ipv4ToLong(ip: String): Long {
        var value = 0L
        ip.split('.').forEach { part -> value = (value shl 8) or (part.toLongOrNull() ?: 0L) }
        return value
    }

    /**
     * Samples [wanted] unique endpoints spread over the
     * (range × [ports]) combinations of [ranges]. Unweighted calls
     * keep the strict round-robin quota. Weighted calls preserve a
     * small exploration quota for every combination, allocate the
     * remainder by historical success, and order buckets so likely
     * combinations are tested earlier. A /32 combination can only
     * yield its single address per port, so totals may fall short
     * when many bare custom IPs are present. Candidates in
     * [exclude] are never re-emitted.
     */
    private fun sampleCombos(
        ranges: List<String>,
        ports: List<Int>,
        wanted: Int,
        random: Random,
        exclude: Set<ScanCandidate> = emptySet(),
        weights: Map<Combo, Double> = emptyMap()
    ): List<ScanCandidate> {
        if (ranges.isEmpty() || ports.isEmpty() || wanted <= 0) return emptyList()
        val combos = ranges.flatMap { r -> ports.map { p -> Combo(r, p) } }
        val n = combos.size
        val quotas = IntArray(n)
        val orderedIndices: List<Int>
        if (weights.isEmpty()) {
            val start = random.nextInt(n)
            val base = wanted / n
            val extra = wanted % n
            orderedIndices = List(n) { b -> (start + b) % n }
            orderedIndices.forEachIndexed { position, index ->
                quotas[index] = base + if (position < extra) 1 else 0
            }
        } else {
            val explorationQuota = when {
                wanted >= n * 2 -> 2
                wanted >= n -> 1
                else -> 0
            }
            quotas.fill(explorationQuota)
            var remaining = wanted - explorationQuota * n
            val comboWeights = combos.map { (weights[it] ?: 0.75).coerceAtLeast(0.05) }
            val totalWeight = comboWeights.sum()
            val remainders = ArrayList<Pair<Int, Double>>(n)
            combos.indices.forEach { index ->
                val exact = remaining * comboWeights[index] / totalWeight
                val whole = exact.toInt()
                quotas[index] += whole
                remainders.add(index to exact - whole)
            }
            remaining = wanted - quotas.sum()
            remainders
                .sortedWith(
                    compareByDescending<Pair<Int, Double>> { it.second }
                        .thenByDescending { comboWeights[it.first] }
                )
                .take(remaining.coerceAtLeast(0))
                .forEach { quotas[it.first]++ }
            orderedIndices = combos.indices.sortedWith(
                compareByDescending<Int> { comboWeights[it] }
                    .thenBy { it }
            )
        }

        val buckets = orderedIndices.map { index ->
            val combo = combos[index]
            val quota = quotas[index]
            val set = LinkedHashSet<ScanCandidate>()
            var guard = 0
            while (set.size < quota && guard++ < quota * 60 + 60) {
                val ip = rangeBase(combo.range) + random.nextInt(rangeSize(combo.range))
                val cand = ScanCandidate(ipToString(ip), combo.port)
                if (cand !in exclude) set.add(cand)
            }
            set.toList()
        }
        val out = ArrayList<ScanCandidate>(wanted)
        var round = 0
        while (out.size < wanted) {
            var progressed = false
            for (bucket in buckets) {
                if (round < bucket.size) {
                    out.add(bucket[round])
                    progressed = true
                    if (out.size >= wanted) break
                }
            }
            if (!progressed) break
            round++
        }
        return out
    }

    private fun isValidIpv4(host: String): Boolean {
        val parts = host.split('.')
        return parts.size == 4 && parts.all { p ->
            p.isNotEmpty() && p.length <= 3 && p.all { it.isDigit() } && (p.toIntOrNull() ?: -1) in 0..255
        }
    }

    private fun isValidCidr(cidr: String): Boolean {
        val ip = cidr.substringBefore('/')
        val prefix = cidr.substringAfter('/', "").toIntOrNull() ?: return false
        return prefix in 0..32 && isValidIpv4(ip)
    }

    /**
     * Generic mode: parse user text (IPs / CIDRs, one per line or
     * comma/semicolon separated) into candidates. A token may carry
     * an explicit ":port" suffix, which is honoured; otherwise the
     * port is [PORT]. CIDRs expand to every host in the range
     * (prefixes wider than /22 are clamped to 1024 hosts). Stops at
     * [MAX_CANDIDATES] total.
     */
    fun generic(text: String): List<ScanCandidate> {
        val out = LinkedHashSet<ScanCandidate>()
        val tokens = text.split('\n', ',', ';').map { it.trim() }.filter { it.isNotEmpty() }
        for (tok in tokens) {
            if (out.size >= MAX_CANDIDATES) break
            val (host, port) = splitExplicitPort(tok)
            if (host.contains('/')) {
                val base = rangeBase(host)
                val size = rangeSize(host).coerceAtMost(1024)
                for (i in 0 until size) {
                    if (out.size >= MAX_CANDIDATES) break
                    out.add(ScanCandidate(ipToString(base + i), port))
                }
            } else if (host.isNotEmpty()) {
                out.add(ScanCandidate(host, port))
            }
        }
        return out.toList()
    }

    /**
     * Splits an optional trailing ":port" off a token. Only a plain
     * decimal suffix counts ("10.0.0.1:51820"); anything else (bare
     * IPv6, junk) is treated as part of the host and gets [PORT].
     */
    private fun splitExplicitPort(token: String): Pair<String, Int> {
        val colon = token.lastIndexOf(':')
        if (colon > 0) {
            val head = token.substring(0, colon)
            val tail = token.substring(colon + 1)
            val port = tail.toIntOrNull()
            if (port != null && port in 1..65535 && !head.contains(':')) {
                return head to port
            }
        }
        return token to PORT
    }

    private fun rangeBase(cidr: String): Long {
        val ip = cidr.substringBefore('/')
        val parts = ip.split('.').map { it.toIntOrNull() ?: 0 }
        var v = 0L
        for (part in parts) v = (v shl 8) or part.toLong()
        val prefix = cidr.substringAfter('/', "24").toIntOrNull() ?: 24
        val mask = if (prefix == 0) 0L else (0xFFFFFFFFL shl (32 - prefix)) and 0xFFFFFFFFL
        return v and mask
    }

    private fun rangeSize(cidr: String): Int {
        val prefix = cidr.substringAfter('/', "24").toIntOrNull() ?: 24
        return 1 shl (32 - prefix).coerceIn(0, 24)
    }

    private fun ipToString(v: Long): String =
        "${(v shr 24) and 0xFF}.${(v shr 16) and 0xFF}.${(v shr 8) and 0xFF}.${v and 0xFF}"
}
