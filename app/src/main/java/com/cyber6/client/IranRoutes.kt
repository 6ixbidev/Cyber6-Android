package com.cyber6.client

/**
 * Cyber6 v1.2 — Iran-mode route mathematics (pure Kotlin, no
 * Android APIs; JVM-tested in build-core/TestMain.kt).
 *
 * The MASQUE engine builds its own TUN with VpnService.Builder,
 * so "Iranian traffic goes direct" cannot be a routing rule
 * there — it must be expressed as ROUTES: the tunnel captures
 * every IPv4 destination EXCEPT the bypass set (Iranian CIDRs
 * from [IranData] + the private/LAN ranges). This object
 * computes that complement:
 *
 *   1. merge the bypass set into disjoint intervals,
 *   2. take the gaps (the complement) and tile each gap exactly
 *      with CIDRs — 8,222 routes for the current data set.
 *
 * v1.4.0 — the v1.2 PRUNING IS GONE. v1.2 shipped the tiling
 * pruned to a 2,500-route budget by merging adjacent complement
 * blocks across small bypass gaps; the merges were gated so no
 * Iranian allocation of /23 or larger could be swallowed, but
 * ≈0.84M Iranian addresses (≈8% of the Iranian v4 space, all in
 * sub-/23 allocations) still rode the tunnel — on the other
 * engines those same addresses bypass. Iran mode's promise is
 * one destination set on every engine, so the shipped route
 * set is now the EXACT complement: no Iranian and no private
 * address is tunnelled, and together the routes + the bypass
 * set partition the whole IPv4 space (asserted in the suites:
 * per-CIDR boundary probes + an address-count identity). The
 * cost is a longer TUN establish in Iran mode (8,222 addRoute
 * calls instead of 2,500) — a one-time, per-connect cost,
 * accepted for exactness.
 *
 * IPv6 on MASQUE: NO v6 route is installed in Iran mode at
 * all (see MasqueVpnService.buildTunnel). The exact v6
 * complement is 4,597 routes on top of the 8,222 v4 ones, and
 * the v1.2 behaviour (keep ::/0 fully routed) silently
 * tunnelled Iranian v6 — the one outcome Iran mode exists to
 * prevent. So in Iran mode IPv6 stays on the physical network:
 * Iranian v6 goes direct (the promise holds) and foreign v6
 * also goes direct (a documented tradeoff of this engine in
 * this mode — never a silent tunnel). The sing-box and Xray
 * engines have no route-count constraint and DO split v6 by
 * rule (Iranian v6 direct, foreign v6 tunnelled).
 */
object IranRoutes {

    // v1.2's V4_ROUTE_BUDGET (2,500) was REMOVED in v1.4.0
    // together with the pruning it fed — see the class doc.

    /** Private / special ranges that always bypass (v4). */
    val PRIVATE_V4 = listOf(
        "0.0.0.0/8", "10.0.0.0/8", "100.64.0.0/10", "127.0.0.0/8",
        "169.254.0.0/16", "172.16.0.0/12", "192.0.0.0/24",
        "192.168.0.0/16", "198.18.0.0/15", "224.0.0.0/4", "240.0.0.0/4"
    )

    /** Private / special ranges (v6) — used by the Xray rule list. */
    val PRIVATE_V6 = listOf("::1/128", "fe80::/10", "fc00::/7", "ff00::/8")

    /**
     * The bypass list for engines that route by CIDR rules
     * (Xray): private ranges + the full Iranian set, both
     * families — the same destinations the sing-box rule-sets
     * match (geoip-ir + ip_is_private).
     */
    val CIDR_BYPASS_ALL: List<String> by lazy {
        PRIVATE_V4 + IranData.CIDRS_V4 + PRIVATE_V6 + IranData.CIDRS_V6
    }

    // ---------------- IPv4 interval engine ----------------

    /** [start, endInclusive] as unsigned IPv4 values in a Long. */
    private fun parseV4(cidr: String): LongArray {
        val ipPart = cidr.substringBefore('/')
        val prefix = cidr.substringAfter('/', "32").toInt()
        val parts = ipPart.split('.')
        require(parts.size == 4) { "bad ipv4 cidr: $cidr" }
        var v = 0L
        for (p in parts) v = (v shl 8) or (p.toInt() and 0xFF).toLong()
        val size = if (prefix == 0) 4294967296L else 1L shl (32 - prefix)
        val start = v and (4294967295L - size + 1)
        return longArrayOf(start, start + size - 1)
    }

    fun ipV4ToLong(ip: String): Long {
        val parts = ip.split('.')
        require(parts.size == 4) { "bad ipv4: $ip" }
        var v = 0L
        for (p in parts) v = (v shl 8) or (p.toInt() and 0xFF).toLong()
        return v
    }

    private fun longToIpV4(v: Long): String =
        "${(v shr 24) and 0xFF}.${(v shr 16) and 0xFF}.${(v shr 8) and 0xFF}.${v and 0xFF}"

    /** Merge [cidrs] into sorted disjoint [start, end] intervals. */
    fun mergedIntervalsV4(cidrs: List<String>): List<LongArray> {
        val ivs = cidrs.map { parseV4(it) }.sortedBy { it[0] }
        val out = mutableListOf<LongArray>()
        for (iv in ivs) {
            val last = out.lastOrNull()
            if (last != null && iv[0] <= last[1] + 1) {
                if (iv[1] > last[1]) last[1] = iv[1]
            } else {
                out.add(longArrayOf(iv[0], iv[1]))
            }
        }
        return out
    }

    /** The full bypass set (Iran + private) as merged intervals. */
    val bypassIntervalsV4: List<LongArray> by lazy {
        mergedIntervalsV4(IranData.CIDRS_V4 + PRIVATE_V4)
    }

    /** True when [ip] is Iranian or private (Iran-mode direct). */
    fun isBypassedV4(ip: String): Boolean {
        val v = ipV4ToLong(ip)
        val ivs = bypassIntervalsV4
        var lo = 0
        var hi = ivs.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val iv = ivs[mid]
            when {
                v < iv[0] -> hi = mid - 1
                v > iv[1] -> lo = mid + 1
                else -> return true
            }
        }
        return false
    }

    /** Tile the gap [s, e] exactly with CIDR blocks [start, end]. */
    private fun tileGap(s0: Long, e0: Long, out: MutableList<LongArray>) {
        var s = s0
        while (s <= e0) {
            // Largest block aligned at s that fits the remainder.
            val align = if (s == 0L) 4294967296L else s and -s
            var size = align
            val remaining = e0 - s + 1
            while (size > remaining) size = size shr 1
            out.add(longArrayOf(s, s + size - 1))
            s += size
        }
    }

    private fun blockToCidr(start: Long, end: Long): String {
        val size = end - start + 1
        val prefix = 32 - (63 - java.lang.Long.numberOfLeadingZeros(size))
        return "${longToIpV4(start)}/$prefix"
    }

    /** Complement blocks (the exact tiling of the gaps). */
    private val exactBlocksV4: List<LongArray> by lazy {
        val blocks = mutableListOf<LongArray>()
        var prev = 0L
        for (iv in bypassIntervalsV4) {
            if (iv[0] > prev) tileGap(prev, iv[0] - 1, blocks)
            if (iv[1] + 1 > prev) prev = iv[1] + 1
        }
        if (prev < 4294967296L) tileGap(prev, 4294967295L, blocks)
        blocks
    }

    /**
     * Route count of the complement tiling. Since v1.4.0 this
     * IS the shipped route count (no pruning) — the property
     * keeps its v1.2 name for the docs/tests that cite it.
     */
    val tunnelRoutesV4ExactCount: Int by lazy { exactBlocksV4.size }

    /**
     * The MASQUE Iran-mode v4 route set: the EXACT complement
     * of the bypass set (v1.4.0 — v1.2's budget pruning, which
     * left ≈0.84M Iranian addresses tunnelled, is removed; see
     * the class doc). Sorted, disjoint, and together with the
     * bypass set they partition the whole IPv4 space.
     */
    val tunnelRoutesV4: List<String> by lazy {
        exactBlocksV4.map { blockToCidr(it[0], it[1]) }
    }

    /**
     * v1.9.8: the bypass set tiled as CIDRs, for
     * VpnService.Builder.excludeRoute (API 33+). MASQUE Iran
     * mode now installs 0.0.0.0/0 + these exclusions instead
     * of the complement route set: without a default route
     * the system VPN never became the default network on the
     * user's phone — no VPN key icon, exit lookup direct.
     */
    val bypassRoutesV4: List<String> by lazy {
        val blocks = mutableListOf<LongArray>()
        for (iv in bypassIntervalsV4) tileGap(iv[0], iv[1], blocks)
        blocks.map { blockToCidr(it[0], it[1]) }
    }

    /** Complement of [cidrs] tiled as CIDRs (excludeRoute set). */
    fun complementRoutesV4(cidrs: List<String>): List<String> {
        val blocks = mutableListOf<LongArray>()
        var prev = 0L
        for (iv in mergedIntervalsV4(cidrs)) {
            if (iv[0] > prev) tileGap(prev, iv[0] - 1, blocks)
            if (iv[1] + 1 > prev) prev = iv[1] + 1
        }
        if (prev < 4294967296L) tileGap(prev, 4294967295L, blocks)
        return blocks.map { blockToCidr(it[0], it[1]) }
    }

    /** Total addresses in the bypass set (Iran + private, v4). */
    val bypassAddressCountV4: Long by lazy {
        bypassIntervalsV4.sumOf { it[1] - it[0] + 1 }
    }

    /** Total addresses covered by the tunnel routes (v4). */
    val tunnelAddressCountV4: Long by lazy {
        tunnelRouteIntervalsV4.sumOf { it[1] - it[0] + 1 }
    }

    /** True when [ip] is covered by the tunnel routes. */
    fun isTunnelledV4(ip: String): Boolean {
        val v = ipV4ToLong(ip)
        // Routes are the exact complement of the bypass set —
        // an address is tunnelled iff some route block contains
        // it. Blocks are sorted/disjoint: binary search over
        // the parsed route intervals.
        val ivs = tunnelRouteIntervalsV4
        var lo = 0
        var hi = ivs.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val iv = ivs[mid]
            when {
                v < iv[0] -> hi = mid - 1
                v > iv[1] -> lo = mid + 1
                else -> return true
            }
        }
        return false
    }

    private val tunnelRouteIntervalsV4: List<LongArray> by lazy {
        tunnelRoutesV4.map { parseV4(it) }
    }
}
