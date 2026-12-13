package com.cyber6.client

/** The tunnel engines Cyber6 ships (v1.0: sing-box + Xray, see
 *  core/XRAY.md; v1.1 adds MASQUE, see core/MASQUE.md). */
enum class CoreEngine { SINGBOX, XRAY, MASQUE }

/**
 * The ONE badge classification every surface shares (v1.6.0).
 * Before HY2/TUIC the sets were duplicated per file
 * (MainActivity, EngineRouter, ConfigBuilder) and could drift;
 * they now all delegate here, and the JVM suites assert the
 * delegations agree.
 *
 * Placement (user decision, v1.6.0): HY2/TUIC live in the
 * existing V2Ray SECTION — beside VLESS/VMess/Trojan/SS, inside
 * the same subscription groups, on the selected_id_v2ray
 * selection — but they are the section's narrow sing-box
 * exception. [XRAY_ONLY] stays exactly the four protocols the
 * v1.3.0 inversion made Xray-only; nothing about their routing
 * changes.
 */
object ProfileBadges {
    /** V2Ray-section protocols served ONLY by Xray (v1.3.0). */
    val XRAY_ONLY = setOf("VLESS", "VMESS", "TROJAN", "SS")

    /** V2Ray-section protocols served ONLY by sing-box (v1.6.0:
     *  Hysteria2 + TUIC — QUIC protocols the lx core speaks and
     *  the Xray leg does not serve in this app). */
    val SINGBOX_V2RAY = setOf("HY2", "TUIC")

    /** Everything shown on the V2Ray page / in its groups. */
    val V2RAY_SECTION = XRAY_ONLY + SINGBOX_V2RAY

    /** WireGuard family (its own section, sing-box endpoints). */
    val WG = setOf("WG", "AWG", "WARP")

    /** Badges with a real ping test: the whole V2Ray section.
     *  WG/AWG/WARP/MASQUE have none (v0.9.4 standing order). */
    val PING_TESTABLE = V2RAY_SECTION
}

/**
 * v1.2.8: the user's per-profile engine choice (Details page,
 * V2Ray family only). [AUTO] is the stored default — profiles
 * saved by older versions have no stored value and are AUTO.
 * The stored form on [Profile] is a plain string ("" = AUTO) so
 * the profile JSON stays human-diffable like the other fields.
 *
 * v1.3.0: the [SINGBOX] value is LEGACY for the Xray-only
 * protocols. sing-box no longer serves VLESS/VMess/Trojan/SS
 * at all (see [EngineRouter]), so such a profile stored by
 * v1.2.8/v1.2.9 with engine="singbox" is NOT honoured — it
 * routes to XRAY like everything else in that set. The value
 * stays in the enum (and [fromStored] keeps parsing it) so
 * stored profiles load unchanged and the field round-trips
 * harmlessly; the Details dialog no longer offers it for
 * those profiles. v1.6.0 HY2/TUIC profiles are sing-box by
 * protocol, not by override — the stored value is likewise
 * never consulted for them (a stored "xray" cannot move a
 * HY2/TUIC profile onto Xray).
 */
enum class EngineOverride {
    AUTO, SINGBOX, XRAY;

    /** The value persisted on the profile ("" for AUTO). */
    fun stored(): String = when (this) {
        AUTO -> ""
        SINGBOX -> "singbox"
        XRAY -> "xray"
    }

    companion object {
        fun fromStored(value: String?): EngineOverride =
            when (value?.trim()?.lowercase()) {
                "singbox" -> SINGBOX
                "xray" -> XRAY
                else -> AUTO
            }
    }
}

/**
 * Cyber6 engine routing.
 *
 * v1.3.0 — THE INVERSION (user-approved architecture change):
 * the V2Ray family is served ONLY by the Xray engine. There is
 * no sing-box fallback and no capability probe anymore:
 *
 *  - Xray-only protocols (VLESS/VMESS/TROJAN/SS) → XRAY, under
 *    every setting: Auto, a stored "xray", AND a stored legacy
 *    "singbox" from v1.2.8/v1.2.9 (ignored, not honoured — see
 *    [EngineOverride]). If the Xray converter cannot represent
 *    a profile (the removed h2/QUIC transports, an unsupported
 *    combination), [XrayConfigBuilder.buildConnect] /
 *    buildPingConfig return their honest Err and the connect /
 *    ping path surfaces THAT error for the profile — the
 *    profile simply does not run, instead of silently landing
 *    on an engine the user was told is gone from this section.
 *  - v1.6.0 narrow exception: HY2/TUIC → SINGBOX, under every
 *    setting (a stored "xray" is ignored for them, exactly as
 *    a stored "singbox" is ignored for the Xray-only set).
 *    They sit in the V2Ray section/groups/selection, but the
 *    lx core is the engine that speaks these QUIC protocols
 *    here. This does NOT reopen sing-box for the four
 *    Xray-only protocols — no fallback, no engine choice.
 *  - WireGuard family (WG/AWG/WARP) → SINGBOX, unchanged:
 *    AmneziaWG lives in the lx core and the endpoint scanner is
 *    built on it; their generated configs are byte-identical
 *    to every previous build.
 *  - MASQUE → its own engine, unchanged.
 *
 * Why (the short version; core/XRAY.md §11 has the record):
 * every client that works with the user's profiles (v2rayNG,
 * NPV Tunnel's V2Ray mode, v2Box) runs them on the Xray/v2ray
 * core fed by a tun2socks→SOCKS leg. Our two field failures
 * mapped exactly onto our two deviations from that recipe —
 * sing-box's WS client corrupting TLS against the user's
 * Cloudflare-Worker front (bad record MAC), and our Xray
 * native-fd TUN leg never connecting on a device. v1.3.0
 * removes both deviations: the Xray leg is rebuilt
 * tun2socks-style and Xray becomes the family's only engine.
 *
 * The engine is still DERIVED at every connect/ping attempt —
 * the stored override is retained for format compatibility
 * but no longer changes any outcome in the V2Ray section.
 */
object EngineRouter {

    fun engineFor(badge: String, raw: String): CoreEngine =
        engineFor(badge, raw, EngineOverride.AUTO)

    fun engineFor(badge: String, raw: String, override: EngineOverride): CoreEngine {
        // v1.1: MASQUE profiles run on the MASQUE engine only —
        // their raw is a masquelib registration JSON, not a link
        // or a .conf, and neither other core can read it.
        if (badge == MasqueProfile.BADGE) return CoreEngine.MASQUE
        if (badge in ProfileBadges.WG) return CoreEngine.SINGBOX
        // v1.6.0: HY2/TUIC are sing-box by protocol — explicit,
        // never an unknown-badge fall-through, and a stored
        // "xray" override cannot move them.
        if (badge in ProfileBadges.SINGBOX_V2RAY) return CoreEngine.SINGBOX
        if (badge !in ProfileBadges.XRAY_ONLY) return CoreEngine.SINGBOX
        // v1.3.0: the four Xray-only protocols stay Xray-only.
        // The override — including a stored legacy "singbox" —
        // is deliberately NOT consulted: there is no sing-box
        // outcome left to select for them. (The parameter stays
        // so call sites and the stored field keep their shape.)
        return CoreEngine.XRAY
    }

    fun isXrayOnly(badge: String, raw: String): Boolean =
        engineFor(badge, raw) == CoreEngine.XRAY
}
