package com.cyber6.client

import org.json.JSONObject

/**
 * Cyber6 v1.1 — the MASQUE profile's raw form and its helpers.
 *
 * A MASQUE profile (badge "MASQUE") stores, as its `raw`, the
 * JSON the :masque process's Go library (masquelib) produced at
 * registration time: usque's config shape (private key, H3/H2
 * endpoints, endpoint public key, device id, access token,
 * assigned addresses) plus `"transport": "h3" | "h2"`. This
 * object is the pure-Kotlin reader/writer for that JSON — used
 * by the list (detail line), the Details page and the endpoint
 * scanner (which writes a winning IP back into the endpoint
 * field of the profile's own transport). JVM-tested in
 * build-core/MasqueTestMain.kt.
 */
object MasqueProfile {

    const val BADGE = "MASQUE"
    const val TRANSPORT_H3 = "h3"
    const val TRANSPORT_H2 = "h2"

    /** The Cloudflare H2 anycast default (usque's built-in). */
    const val DEFAULT_H2_ENDPOINT = "162.159.198.2"

    /** SNI host whose DNS answers seed the scanner's candidates. */
    const val ENDPOINT_HOST = "consumer-masque.cloudflareclient.com"
    const val DEFAULT_SNI = ENDPOINT_HOST
    val SNI_CANDIDATES = listOf(
        "chatgpt.com", "tgju.org", "grok.com", "hcaptcha.com",
        "github.com", "sciencedirect.com", "elsevier.com",
        "researchgate.net", "hyundai.com", "verizon.com",
        "scopus.com", "sourceforge.net", "speedtest.net",
        "npmjs.com", "tandfonline.com", "speedtest.org",
        "qaraati.ir", "iranva.ir", "yahoo.com"
    )

    /**
     * v1.1.1: the other Cloudflare client host the scanner also
     * resolves for candidates (see [candidates]).
     */
    const val ENGAGE_HOST = "engage.cloudflareclient.com"

    /** The well-known MASQUE anycast pair (enrollment assigns one). */
    val ANYCAST_V4 = listOf("162.159.198.1", "162.159.198.2")

    data class Info(
        val transport: String,
        val endpointV4: String,
        val endpointV6: String,
        val endpointH2V4: String,
        val endpointH2V6: String,
        val endpointPubKey: String,
        val deviceId: String,
        val accessToken: String,
        val privateKey: String,
        val ipv4: String,
        val ipv6: String,
        // v1.1.2: per-transport endpoint ports (0 = unset). The
        // endpoint is ip:port end-to-end now — the scanner tests
        // ip:port candidates and writes the winner's port here.
        val endpointPort: Int = 0,
        val endpointH2Port: Int = 0,
        val sni: String = ""
    ) {
        val effectiveSni: String get() = sni.ifBlank { DEFAULT_SNI }
        val isH2: Boolean get() = transport == TRANSPORT_H2

        /** The endpoint IP this profile's transport dials. */
        val activeEndpoint: String
            get() = if (isH2) endpointH2V4.ifBlank { DEFAULT_H2_ENDPOINT } else endpointV4

        /** The endpoint PORT this profile's transport dials (443 when unset). */
        val activePort: Int
            get() = (if (isH2) endpointH2Port else endpointPort)
                .takeIf { it in 1..65535 } ?: 443

        /** "ip:port" for the active endpoint (IPv6 bracketed). */
        val activeEndpointPort: String
            get() = formatEndpointPort(activeEndpoint, activePort)

        /** "MASQUE · H3" style label for names/cards. */
        val transportLabel: String get() = if (isH2) "MASQUE · H2" else "MASQUE · H3"
    }

    /** "ip:port" display/dial form (an IPv6 literal is bracketed). */
    fun formatEndpointPort(ip: String, port: Int): String =
        if (ip.contains(':')) "[$ip]:$port" else "$ip:$port"

    /** Parse a profile's raw JSON; null when it is not MASQUE JSON. */
    fun parse(raw: String): Info? {
        return try {
            val j = JSONObject(raw)
            // A usable MASQUE profile must carry the masque kind
            // marker, a valid transport and the enrolled private
            // key — anything else can never start a tunnel.
            if (j.optString("kind") != "masque") return null
            if (j.optString("private_key").isBlank()) return null
            val transport = j.optString("transport")
            if (transport != TRANSPORT_H3 && transport != TRANSPORT_H2) return null
            Info(
                transport = transport,
                endpointV4 = j.optString("endpoint_v4"),
                endpointV6 = j.optString("endpoint_v6"),
                endpointH2V4 = j.optString("endpoint_h2_v4"),
                endpointH2V6 = j.optString("endpoint_h2_v6"),
                endpointPubKey = j.optString("endpoint_pub_key"),
                deviceId = j.optString("id"),
                accessToken = j.optString("access_token"),
                privateKey = j.optString("private_key"),
                ipv4 = j.optString("ipv4"),
                ipv6 = j.optString("ipv6"),
                endpointPort = j.optInt("endpoint_port", 0),
                endpointH2Port = j.optInt("endpoint_h2_port", 0),
                sni = j.optString("sni")
            )
        } catch (e: Exception) {
            null
        }
    }

    fun isMasqueRaw(raw: String): Boolean = parse(raw) != null

    /** Card detail line: "<endpoint>:<port> · H3" style. */
    fun detailLine(info: Info): String =
        "${info.activeEndpointPort} · ${if (info.isH2) "H2" else "H3"}"

    /**
     * Return the raw JSON with the ACTIVE transport's endpoint
     * replaced (the scanner's apply). H3 writes endpoint_v4, H2
     * writes endpoint_h2_v4; the other transport's fields are
     * untouched. Returns the input unchanged when unparseable.
     *
     * v1.1.1: the winner may be an IPv6 literal — the slot is
     * family-agnostic by design: masquelib `ParseIP`s this field
     * for BOTH Start and Probe, so whatever the probe proved is
     * exactly what connect will dial.
     */
    fun withEndpoint(raw: String, ip: String): String = withEndpoint(raw, ip, null)

    /**
     * v1.1.2: the endpoint is ip:port end-to-end — applying a
     * scan result writes BOTH the IP and the PORT (into the
     * active transport's endpoint_port / endpoint_h2_port field;
     * masquelib dials exactly that pair, defaulting an unset
     * port to 443). A null [port] keeps the stored port.
     */
    fun withEndpoint(raw: String, ip: String, port: Int?): String {
        return try {
            val j = JSONObject(raw)
            val info = parse(raw) ?: return raw
            if (info.isH2) {
                j.put("endpoint_h2_v4", ip)
                if (port != null) j.put("endpoint_h2_port", port)
            } else {
                j.put("endpoint_v4", ip)
                if (port != null) j.put("endpoint_port", port)
            }
            j.toString()
        } catch (e: Exception) {
            raw
        }
    }

    /** Raw JSON with SNI set (blank removes it -> default). */
    fun withSni(raw: String, sni: String): String {
        return try {
            val j = JSONObject(raw)
            if (parse(raw) == null) return raw
            if (sni.isBlank()) j.remove("sni") else j.put("sni", sni.trim())
            j.toString()
        } catch (e: Exception) { raw }
    }

    /**
     * The v6 sibling of an assigned anycast v6 address: the MASQUE
     * anycast pair mirrors the v4 pair (.1/.2) as ::1/::2 in the
     * same block (the enrollment response itself pairs them — see
     * core/MASQUE.md §8). Returns null when [v6] is not one of the
     * pair, so nothing is invented for unrelated addresses.
     */
    fun siblingV6(v6: String): String? {
        val idx = v6.lastIndexOf(':')
        if (idx < 0) return null
        return when (v6.substring(idx + 1)) {
            "1" -> v6.substring(0, idx + 1) + "2"
            "2" -> v6.substring(0, idx + 1) + "1"
            else -> null
        }
    }

    /** Light IP-literal check (v4 or v6) for DNS answer strings. */
    private fun isIpLiteral(s: String): Boolean =
        s.isNotBlank() && s.all { it.isDigit() || it in ".:abcdefABCDEF" } &&
            (s.contains('.') || s.contains(':'))

    /**
     * Scanner candidates for a profile (v1.1.1 — broadened; the
     * v1.1 set collapsed to exactly 2 on real devices, see
     * core/MASQUE.md §8):
     *
     *  1. the profile's ACTIVE endpoint (what connect dials today),
     *  2. ALL FOUR stored endpoint fields — both transports, both
     *     families (so the other transport's endpoint IP and the
     *     assigned v6 are always in the set),
     *  3. the well-known anycast pair 162.159.198.1 / .2,
     *  4. the v6 sibling of the assigned v6 (the ::1/::2 pair),
     *  5. [resolved] — the caller's DNS answers (v4 AND v6) for
     *     BOTH [ENDPOINT_HOST] and [ENGAGE_HOST].
     *
     * Deduped, current first, capped at 12. Every candidate is
     * tested with a REAL MASQUE handshake (see MasqueFetchService),
     * so an address that cannot answer simply never appears in the
     * results — the set is a test list, not a promise.
     */
    fun candidates(info: Info, resolved: List<String>): List<String> {
        val out = LinkedHashSet<String>()
        if (isIpLiteral(info.activeEndpoint)) out.add(info.activeEndpoint)
        for (ep in listOf(info.endpointV4, info.endpointV6, info.endpointH2V4, info.endpointH2V6)) {
            if (isIpLiteral(ep)) out.add(ep)
        }
        out.addAll(ANYCAST_V4)
        siblingV6(info.endpointV6)?.let { out.add(it) }
        siblingV6(info.endpointH2V6)?.let { out.add(it) }
        for (ip in resolved) {
            if (isIpLiteral(ip)) out.add(ip)
        }
        return out.take(12)
    }
}

