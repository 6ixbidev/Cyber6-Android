package com.cyber6.client

/**
 * Cyber6 v1.7.0 — optional TLS ClientHello fragmentation
 * (ROADMAP item 6).
 *
 * This is a per-profile rescue option, default OFF. It applies
 * only to Xray profiles whose outer connection is TCP-based and
 * protected by TLS or REALITY: the pinned Xray core's
 * `streamSettings.finalmask.tcp` fragment mask splits the TLS
 * ClientHello (`packets: "tlshello"`) so a middlebox that only
 * inspects the first packet/segment cannot trivially read the
 * SNI. It does not hide the destination IP, strengthen the
 * encryption, or help when the IP itself is blocked.
 *
 * HY2/TUIC (QUIC), WireGuard/AWG/WARP and MASQUE have no outer
 * TCP TLS ClientHello for this mask to split, and plain
 * security=none / Shadowsocks profiles have no TLS handshake at
 * all — those profiles never show the option and the converter
 * ignores a stale stored value for them.
 */
enum class TlsFragmentMode(val stored: String) {
    OFF(""),
    MILD("mild"),
    STRONG("strong");

    companion object {
        fun fromStored(value: String?): TlsFragmentMode =
            values().firstOrNull { it.stored == value?.trim()?.lowercase() } ?: OFF
    }
}

object TlsFragment {
    /** One finalmask fragment preset, in Xray's own field shapes. */
    data class Preset(
        val lengths: List<String>,
        val delays: List<String>,
        val maxSplit: String
    )

    fun preset(mode: TlsFragmentMode): Preset? = when (mode) {
        TlsFragmentMode.OFF -> null
        // Enough splits to cut through the SNI region of a normal
        // ClientHello with only a small timing cost.
        TlsFragmentMode.MILD -> Preset(
            lengths = listOf("40-80"),
            delays = listOf("5-10"),
            maxSplit = "12-16"
        )
        // Smaller early pieces and more of them, for networks
        // where the mild preset still gets recognised. The extra
        // delay is exactly why this is not the default.
        TlsFragmentMode.STRONG -> Preset(
            lengths = listOf("3-8", "8-16", "16-32"),
            delays = listOf("8-15"),
            maxSplit = "24-32"
        )
    }

    private val TCP_TRANSPORTS = setOf(
        "tcp", "raw", "ws", "websocket", "grpc",
        "httpupgrade", "xhttp", "splithttp"
    )

    /**
     * True when [badge]/[raw] has an outer TCP TLS/REALITY
     * handshake the fragment mask can act on. Parsing is
     * best-effort: an unparseable profile simply does not offer
     * the option (its converter error still surfaces at connect).
     */
    fun supports(badge: String, raw: String): Boolean {
        return try {
        when (badge) {
            "VLESS", "TROJAN" -> {
                val p = ConfigBuilder.parseUri(raw).params
                val type = listOf(p["type"], p["net"])
                    .firstOrNull { !it.isNullOrBlank() }
                    ?.trim()?.lowercase() ?: "tcp"
                var security = p["security"]?.trim()?.lowercase().orEmpty()
                if (badge == "TROJAN" && security.isBlank()) security = "tls"
                type in TCP_TRANSPORTS && security in setOf("tls", "reality")
            }
            "VMESS" -> {
                val body = raw.substringAfter("://")
                    .substringBefore('#').substringBefore('?').trim()
                val decoded = ConfigBuilder.b64Decode(body) ?: return false
                val j = ConfigBuilder.FlatJson.parseObject(
                    String(decoded, Charsets.UTF_8)
                )
                val net = j["net"]?.toString()?.trim()?.lowercase()
                    ?.ifBlank { "tcp" } ?: "tcp"
                val tls = j["tls"]?.toString()?.trim()?.lowercase().orEmpty()
                net in TCP_TRANSPORTS && tls == "tls"
            }
            else -> false
        }
        } catch (_: Exception) {
            false
        }
    }
}
