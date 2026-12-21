package com.cyber6.client

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Cyber6 v1.5.0 — full backup & restore (ROADMAP item 2).
 *
 * ONE JSON file carries the whole app state:
 *  - every profile of all three families (V2Ray / WireGuard /
 *    MASQUE), with the exact [ProfileJson] element shape the
 *    profile store itself uses;
 *  - every subscription, including its v1.5.0 auto-update flag
 *    (the exact [SubscriptionJson] shape);
 *  - the key app settings: theme + language (AppSettings),
 *    Iran mode + auto-scan + custom routing (FeatureStore),
 *    the per-app tunnel
 *    selection (PerAppStore), and the three per-family profile
 *    selections (the "ui" prefs).
 *
 * RESTORE SEMANTICS — REPLACE, chosen deliberately and stated
 * here so there is no ambiguity: importing a backup replaces
 * ALL current profiles, subscriptions and the settings above
 * with the file's contents. Nothing is merged. Merge was
 * rejected because profile/subscription ids and group links
 * are load-bearing (a profile's group IS its subscription's
 * id; selections point at profile ids) — a merge would need
 * id remapping and would silently duplicate subscriptions on
 * a re-import. Replace is deterministic, round-trips exactly,
 * and the UI asks for an explicit confirmation (naming the
 * profile/subscription counts) before anything is overwritten.
 *
 * The (de)serialisation ([BackupJson]) is pure — no Context —
 * and the JVM suites assert the round trip is lossless:
 * decode(encode(data)) == data for store-shaped data, and a
 * backup decodes to exactly what the stores would load from
 * the same content (including the WireGuard ping clearing).
 */

/** The settings slice of a backup. Defaults mirror a fresh install. */
data class BackupSettings(
    val theme: String = AppSettings.THEME_DARK,
    val lang: String = AppSettings.LANG_EN,
    val iranMode: Boolean = false,
    val blockAds: Boolean = false,
    val autoScan: Boolean = false,
    val smartConnect: Boolean = false,
    val autoConnectBoot: Boolean = false,
    val killSwitch: Boolean = false,
    val perAppMode: String = PerAppMode.ALL.name,
    val perAppPackages: List<String> = emptyList(),
    val selectedV2ray: Long = -1L,
    val selectedWg: Long = -1L,
    val selectedMasque: Long = -1L,
    // v1.7.0: custom routing rules. Backups written before
    // v1.7.0 have no such key and restore as disabled/empty.
    val customRouting: CustomRoutingSettings = CustomRoutingSettings(),
    // v3.2.0 local connection history (encoded entries).
    val connHistory: String = ""
)

/** One whole backup payload. */
data class BackupData(
    val profiles: List<Profile>,
    val subscriptions: List<Subscription>,
    val settings: BackupSettings,
    val createdAt: Long = 0L
)

/** Pure JSON codec for [BackupData]. */
object BackupJson {
    const val FORMAT_APP = "Cyber6"
    const val FORMAT_KIND = "cyber6-backup"
    const val FORMAT_VERSION = 1

    fun encode(data: BackupData): String {
        // Built-in Cyber6 configs never enter a backup; after a
        // restore they are re-fetched from the subscription
        // itself (its lastUpdated/profileCount reset below makes
        // the first-launch fetch run again).
        val profiles = JSONArray()
        for (p in data.profiles) {
            if (!BuiltInSubscription.isBuiltInProfile(p)) {
                profiles.put(ProfileJson.toJson(p))
            }
        }
        val subs = JSONArray()
        for (s in data.subscriptions) {
            val out = if (BuiltInSubscription.isBuiltIn(s)) {
                s.copy(lastUpdated = 0L, profileCount = 0)
            } else s
            subs.put(SubscriptionJson.toJson(out))
        }
        val pkgs = JSONArray()
        for (pkg in data.settings.perAppPackages) pkgs.put(pkg)
        val settings = JSONObject()
            .put("theme", data.settings.theme)
            .put("lang", data.settings.lang)
            .put("iranMode", data.settings.iranMode)
            .put("blockAds", data.settings.blockAds)
            .put("autoScan", data.settings.autoScan)
            .put("smartConnect", data.settings.smartConnect)
            .put("autoConnectBoot", data.settings.autoConnectBoot)
            .put("killSwitch", data.settings.killSwitch)
            .put("perAppMode", data.settings.perAppMode)
            .put("perAppPackages", pkgs)
            .put("selectedV2ray", data.settings.selectedV2ray)
            .put("selectedWg", data.settings.selectedWg)
            .put("selectedMasque", data.settings.selectedMasque)
            .put("customRouting", CustomRouting.encode(data.settings.customRouting))
            .put("connHistory", data.settings.connHistory)
        return JSONObject()
            .put("app", FORMAT_APP)
            .put("kind", FORMAT_KIND)
            .put("version", FORMAT_VERSION)
            .put("createdAt", data.createdAt)
            .put("profiles", profiles)
            .put("subscriptions", subs)
            .put("settings", settings)
            .toString()
    }

    /**
     * Parse a backup file's text. STRICT: any structural
     * problem (not JSON, wrong app/kind/version, a malformed
     * profile or subscription element) yields null — a restore
     * must never half-apply. Individual settings values are
     * clamped to the known sets (an unknown theme/language/
     * per-app mode falls back to that setting's default).
     */
    fun decode(text: String): BackupData? {
        val root = try {
            JSONObject(text)
        } catch (_: Exception) {
            return null
        }
        if (root.optString("app") != FORMAT_APP) return null
        if (root.optString("kind") != FORMAT_KIND) return null
        if (root.optInt("version", -1) != FORMAT_VERSION) return null
        val profilesArr = root.optJSONArray("profiles") ?: return null
        val subsArr = root.optJSONArray("subscriptions") ?: return null
        val settingsObj = root.optJSONObject("settings") ?: return null
        val profiles = ArrayList<Profile>(profilesArr.length())
        try {
            for (i in 0 until profilesArr.length()) {
                profiles.add(ProfileJson.fromJson(profilesArr.getJSONObject(i)))
            }
        } catch (_: Exception) {
            return null
        }
        val subs = ArrayList<Subscription>(subsArr.length())
        try {
            for (i in 0 until subsArr.length()) {
                subs.add(SubscriptionJson.fromJson(subsArr.getJSONObject(i)))
            }
        } catch (_: Exception) {
            return null
        }
        val pkgs = mutableListOf<String>()
        val pkgsArr = settingsObj.optJSONArray("perAppPackages")
        if (pkgsArr != null) {
            for (i in 0 until pkgsArr.length()) {
                pkgsArr.optString(i).takeIf { it.isNotEmpty() }?.let { pkgs.add(it) }
            }
        }
        val theme = settingsObj.optString("theme", AppSettings.THEME_DARK)
            .takeIf { it == AppSettings.THEME_DARK || it == AppSettings.THEME_LIGHT || it == AppSettings.THEME_SYSTEM }
            ?: AppSettings.THEME_DARK
        val lang = settingsObj.optString("lang", AppSettings.LANG_EN)
            .takeIf { it == AppSettings.LANG_EN || it == AppSettings.LANG_FA }
            ?: AppSettings.LANG_EN
        // v1.7.0: absent in older backups (disabled/empty);
        // present-but-malformed rejects the whole restore,
        // like every other structural problem.
        val customRouting = if (settingsObj.has("customRouting")) {
            CustomRouting.decode(settingsObj.optJSONObject("customRouting"))
                ?: return null
        } else {
            CustomRoutingSettings()
        }
        val mode = settingsObj.optString("perAppMode", PerAppMode.ALL.name)
        val settings = BackupSettings(
            theme = theme,
            lang = lang,
            iranMode = settingsObj.optBoolean("iranMode", false),
            blockAds = settingsObj.optBoolean("blockAds", false),
            autoScan = settingsObj.optBoolean("autoScan", false),
            smartConnect = settingsObj.optBoolean("smartConnect", false),
            autoConnectBoot = settingsObj.optBoolean("autoConnectBoot", false),
            killSwitch = settingsObj.optBoolean("killSwitch", false),
            perAppMode = try {
                PerAppMode.valueOf(mode).name
            } catch (_: Exception) {
                PerAppMode.ALL.name
            },
            perAppPackages = pkgs,
            selectedV2ray = settingsObj.optLong("selectedV2ray", -1L),
            selectedWg = settingsObj.optLong("selectedWg", -1L),
            selectedMasque = settingsObj.optLong("selectedMasque", -1L),
            customRouting = customRouting,
            connHistory = settingsObj.optString("connHistory", "")
        )
        // Older backups may carry built-in configs; drop them on
        // restore too — they are re-fetched from the built-in
        // subscription (reset so the first-launch fetch runs).
        val keptProfiles = profiles.filterNot {
            BuiltInSubscription.isBuiltInProfile(it)
        }
        val keptSubs = subs.map {
            if (BuiltInSubscription.isBuiltIn(it) &&
                keptProfiles.none { p -> p.group == it.id }
            ) it.copy(lastUpdated = 0L, profileCount = 0) else it
        }
        return BackupData(keptProfiles, keptSubs, settings, root.optLong("createdAt", 0L))
    }
}

/** Context glue: snapshot the live stores / write a restore back. */
object BackupManager {
    private const val UI_PREFS = "ui"

    /** Snapshot everything a backup carries, from the live stores. */
    fun build(ctx: Context): BackupData {
        val perApp = PerAppStore.selection(ctx)
        val ui = ctx.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE)
        return BackupData(
            profiles = ProfileStore.load(ctx),
            subscriptions = SubscriptionStore.load(ctx),
            settings = BackupSettings(
                theme = AppSettings.theme(ctx),
                lang = AppSettings.lang(ctx),
                iranMode = FeatureStore.iranMode(ctx),
                blockAds = FeatureStore.blockAds(ctx),
                autoScan = FeatureStore.autoScan(ctx),
                smartConnect = FeatureStore.smartConnect(ctx),
                autoConnectBoot = FeatureStore.autoConnectBoot(ctx),
                killSwitch = FeatureStore.killSwitch(ctx),
                perAppMode = perApp.mode.name,
                perAppPackages = perApp.packages,
                selectedV2ray = ui.getLong(MainActivity.SEL_KEY_V2RAY, -1L),
                selectedWg = ui.getLong(MainActivity.SEL_KEY_WG, -1L),
                selectedMasque = ui.getLong(MainActivity.SEL_KEY_MASQUE, -1L),
                customRouting = FeatureStore.customRouting(ctx),
                connHistory = ConnectionHistory.encode(ConnectionHistory.load(ctx))
            ),
            createdAt = System.currentTimeMillis()
        )
    }

    /**
     * REPLACE the live state with [data] (see the file header
     * for why replace, never merge). Callers confirm with the
     * user first. Also re-syncs the auto-update alarm, since
     * the restored subscriptions may carry different flags.
     */
    fun apply(ctx: Context, data: BackupData) {
        ProfileStore.save(ctx, data.profiles)
        SubscriptionStore.save(ctx, data.subscriptions)
        AppSettings.setTheme(ctx, data.settings.theme)
        AppSettings.setLang(ctx, data.settings.lang)
        FeatureStore.setIranMode(ctx, data.settings.iranMode)
        FeatureStore.setBlockAds(ctx, data.settings.blockAds)
        FeatureStore.setAutoScan(ctx, data.settings.autoScan)
        FeatureStore.setSmartConnect(ctx, data.settings.smartConnect)
        FeatureStore.setAutoConnectBoot(ctx, data.settings.autoConnectBoot)
        FeatureStore.setKillSwitch(ctx, data.settings.killSwitch)
        FeatureStore.setCustomRouting(ctx, data.settings.customRouting)
        ConnectionHistory.save(ctx, ConnectionHistory.decode(data.settings.connHistory))
        val mode = try {
            PerAppMode.valueOf(data.settings.perAppMode)
        } catch (_: Exception) {
            PerAppMode.ALL
        }
        PerAppStore.saveSelection(ctx, PerAppSelection(mode, data.settings.perAppPackages))
        ctx.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).edit()
            .putLong(MainActivity.SEL_KEY_V2RAY, data.settings.selectedV2ray)
            .putLong(MainActivity.SEL_KEY_WG, data.settings.selectedWg)
            .putLong(MainActivity.SEL_KEY_MASQUE, data.settings.selectedMasque)
            .apply()
        SubAutoUpdateScheduler.sync(ctx)
    }
}
