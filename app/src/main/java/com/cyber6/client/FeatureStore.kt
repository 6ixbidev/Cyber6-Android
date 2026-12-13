package com.cyber6.client

import android.content.Context

/**
 * Cyber6 v1.2 — persistence for the two v1.2 feature toggles,
 * in their own SharedPreferences file ("features"), following
 * the PerAppStore pattern (global settings, not per profile):
 *
 *  - IRAN MODE («حالت ایران»): when ON, Iranian destinations
 *    bypass the tunnel and go direct; everything else uses the
 *    tunnel. Consumed at CONNECT time by all three engines
 *    (sing-box route rules, Xray routing rules, MASQUE
 *    complement routes — see IranRoutes), so a change takes
 *    effect on the NEXT connect, never mid-session.
 *  - AUTO-SCAN ENDPOINT: when ON, connecting a scanner-bearing
 *    profile (WARP WireGuard or MASQUE) first runs that
 *    family's endpoint scan, applies the best responder, and —
 *    if the connect then fails — retries with the next-best
 *    scanned endpoints (up to 3 endpoints per Connect tap).
 *
 * Both default OFF: with both off, v1.2 behaves exactly like
 * v1.1.3.
 *
 * v1.7.0 adds CUSTOM ROUTING (ROADMAP item 7): the ordered
 * direct/proxy/block rule list ([CustomRoutingSettings]),
 * stored as one JSON string in the same prefs file and likewise
 * consumed only at connect time. Disabled/empty rules leave
 * every generated config exactly as before.
 */
object FeatureStore {
    private const val PREFS = "features"
    private const val KEY_IRAN_MODE = "iran_mode"
    private const val KEY_PROXY_MODE = "proxy_mode"
    private const val KEY_AUTO_SCAN = "auto_scan"
    private const val KEY_SMART_CONNECT = "smart_connect"
    private const val KEY_CUSTOM_ROUTING = "custom_routing"
    private const val KEY_AUTO_CONNECT_BOOT = "auto_connect_boot"
    private const val KEY_KILL_SWITCH = "kill_switch"
    private const val KEY_POWER_MODE = "power_mode"
    private const val KEY_BG_STATS = "battery_bg_stats"
    private const val KEY_LIGHT_NOTIF = "battery_light_notif"
    private const val KEY_STILL_EFFECTS = "battery_still_effects"
    const val POWER_BALANCED = 0
    const val POWER_SAVER = 1
    const val POWER_MAX = 2
    @Volatile private var lastNotifRefreshAt = 0L
    private const val KEY_BLOCK_QUIC = "block_quic"
    private const val KEY_SHARE_LAN = "share_lan"
    private const val KEY_SHARE_HTTP = "share_http"
    private const val KEY_BLOCK_ADS = "block_ads"
    private const val KEY_PREVENT_WEBRTC = "prevent_webrtc"
    private const val KEY_PREVENT_IPV6 = "prevent_ipv6"
    private const val KEY_GPS_SPOOF = "gps_spoof"

    fun iranMode(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_IRAN_MODE, false)

    fun setIranMode(ctx: Context, value: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_IRAN_MODE, value).apply()
    }

    fun proxyMode(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_PROXY_MODE, false)

    fun setProxyMode(ctx: Context, value: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_PROXY_MODE, value).apply()
    }

    fun autoScan(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUTO_SCAN, false)

    fun setAutoScan(ctx: Context, value: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_AUTO_SCAN, value).apply()
    }

    /** v1.9.0 Smart Connect (V2Ray hero toggle; default OFF). */
    fun smartConnect(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_SMART_CONNECT, false)

    fun setSmartConnect(ctx: Context, value: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_SMART_CONNECT, value).apply()
    }

    /** v2.7.0: auto-connect after boot (default OFF). */
    fun autoConnectBoot(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUTO_CONNECT_BOOT, false)

    fun setAutoConnectBoot(ctx: Context, value: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_AUTO_CONNECT_BOOT, value).apply()
    }

    /** v2.7.0: kill switch (default OFF). */
    fun killSwitch(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_KILL_SWITCH, false)

    fun setKillSwitch(ctx: Context, value: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_KILL_SWITCH, value).apply()
    }

    fun powerMode(ctx: Context): Int =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getInt(KEY_POWER_MODE, POWER_BALANCED)

    fun setPowerMode(ctx: Context, mode: Int) {
        val e = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        e.putInt(KEY_POWER_MODE, mode)
        e.putBoolean(KEY_BG_STATS, mode >= POWER_SAVER)
        e.putBoolean(KEY_LIGHT_NOTIF, mode >= POWER_SAVER)
        e.putBoolean(KEY_STILL_EFFECTS, mode >= POWER_MAX)
        e.apply()
    }

    fun batteryBgStats(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_BG_STATS, false)

    fun setBatteryBgStats(ctx: Context, value: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_BG_STATS, value).apply()
    }

    fun batteryLightNotif(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_LIGHT_NOTIF, false)

    fun setBatteryLightNotif(ctx: Context, value: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_LIGHT_NOTIF, value).apply()
    }

    fun batteryStillEffects(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_STILL_EFFECTS, false)

    fun setBatteryStillEffects(ctx: Context, value: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_STILL_EFFECTS, value).apply()
    }

    /** Lighter notification: speed refresh at most every 5 s. */
    fun shouldRefreshNotification(ctx: Context): Boolean {
        if (!batteryLightNotif(ctx)) return true
        val now = System.currentTimeMillis()
        if (now - lastNotifRefreshAt < 5_000L) return false
        lastNotifRefreshAt = now
        return true
    }

    private fun bool(ctx: Context, key: String, def: Boolean) =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(key, def)
    private fun putBool(ctx: Context, key: String, v: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(key, v).apply()
    }
    fun blockQuic(ctx: Context) = bool(ctx, KEY_BLOCK_QUIC, true)
    fun setBlockQuic(ctx: Context, v: Boolean) = putBool(ctx, KEY_BLOCK_QUIC, v)
    fun shareLan(ctx: Context) = bool(ctx, KEY_SHARE_LAN, false)
    fun setShareLan(ctx: Context, v: Boolean) = putBool(ctx, KEY_SHARE_LAN, v)
    fun shareHttp(ctx: Context) = bool(ctx, KEY_SHARE_HTTP, false)
    fun setShareHttp(ctx: Context, v: Boolean) =
        putBool(ctx, KEY_SHARE_HTTP, v)
    fun blockAds(ctx: Context) = bool(ctx, KEY_BLOCK_ADS, false)
    fun setBlockAds(ctx: Context, v: Boolean) = putBool(ctx, KEY_BLOCK_ADS, v)
    fun preventWebRtc(ctx: Context) = bool(ctx, KEY_PREVENT_WEBRTC, false)
    fun setPreventWebRtc(ctx: Context, v: Boolean) =
        putBool(ctx, KEY_PREVENT_WEBRTC, v)
    fun preventIpv6(ctx: Context) = bool(ctx, KEY_PREVENT_IPV6, false)
    fun setPreventIpv6(ctx: Context, v: Boolean) =
        putBool(ctx, KEY_PREVENT_IPV6, v)
    fun gpsSpoof(ctx: Context) = bool(ctx, KEY_GPS_SPOOF, false)
    fun setGpsSpoof(ctx: Context, v: Boolean) = putBool(ctx, KEY_GPS_SPOOF, v)

    fun customRouting(ctx: Context): CustomRoutingSettings =
        CustomRouting.decodeString(
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_CUSTOM_ROUTING, null)
        )

    fun setCustomRouting(ctx: Context, settings: CustomRoutingSettings) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_CUSTOM_ROUTING, CustomRouting.encodeToString(settings))
            .apply()
    }
}
