package com.cyber6.client

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * Settings sections reached from the drawer, modelled on the
 * reference app's menu: Config Maker, Logs, Battery Management,
 * General settings, Xray settings and Support. Every row is a
 * real Cyber6 control or a real system action — no dead toggles.
 */
class SettingsActivity : Activity() {

    private fun dp(v: Int) = Ui.dp(this, v)

    override fun onCreate(savedInstanceState: Bundle?) {
        AppSettings.applyTo(this)
        super.onCreate(savedInstanceState)
        val mode = intent.getStringExtra(EXTRA_MODE) ?: MODE_GENERAL
        val title = when (mode) {
            MODE_MAKER -> S.configMaker
            MODE_LOGS -> S.logsLabel
            MODE_BATTERY -> S.batteryLabel
            MODE_XRAY -> S.xraySettings
            MODE_WIREGUARD -> S.wireguardSettings
            MODE_MASQUE -> S.masqueSettings
            MODE_SUPPORT -> S.supportLabel
            MODE_IRAN -> S.iranRoutingLabel
            else -> S.generalSettings
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ui.BG)
        }
        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Ui.BG_PURE)
            setPadding(dp(6), 0, dp(16), 0)
        }
        toolbar.addView(GlyphView(this, GlyphView.BACK).apply {
            color = Ui.TEXT
            isClickable = true
            background = Ui.pressBg()
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(dp(44), dp(44)))
        toolbar.addView(TextView(this).apply {
            text = title
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Ui.TEXT)
            setPadding(dp(6), 0, 0, 0)
        })
        root.addView(toolbar, LinearLayout.LayoutParams(-1, dp(56)))
        root.addView(View(this).apply { setBackgroundColor(Ui.CARD_BORDER) },
            LinearLayout.LayoutParams(-1, dp(1)))

        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(20))
        }
        val scroll = ScrollView(this).apply { addView(body) }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        when (mode) {
            MODE_MAKER -> buildMaker(body)
            MODE_LOGS -> buildLogs(body)
            MODE_BATTERY -> buildBattery(body)
            MODE_XRAY -> buildXray(body)
            MODE_WIREGUARD -> buildWireGuard(body)
            MODE_MASQUE -> buildMasque(body)
            MODE_SUPPORT -> buildSupport(body)
            MODE_IRAN -> buildIran(body)
            else -> buildGeneral(body)
        }
        setContentView(root)
        AppSettings.styleWindow(this, root)
    }

    // ---------- row helpers ----------

    private fun card(body: LinearLayout): LinearLayout {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.cardBg(this@SettingsActivity)
            setPadding(dp(6), dp(6), dp(6), dp(6))
        }
        body.addView(card, LinearLayout.LayoutParams(-1, -2).apply {
            bottomMargin = dp(14)
        })
        return card
    }

    private fun row(
        card: LinearLayout,
        label: String,
        sub: String?,
        value: String?,
        icon: Int? = null,
        onClick: (() -> Unit)? = null
    ): TextView {
        val valueView = TextView(this).apply {
            text = value ?: ""
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Ui.NEON)
        }
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        texts.addView(TextView(this).apply {
            text = label
            textSize = 15f
            setTextColor(Ui.TEXT)
        })
        if (sub != null) {
            texts.addView(TextView(this).apply {
                text = sub
                textSize = 12f
                setTextColor(Ui.TEXT_MUTED)
                setPadding(0, dp(2), 0, 0)
            })
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(11), dp(12), dp(11))
            if (onClick != null) {
                isClickable = true
                background = Ui.pressBg()
                setOnClickListener { onClick() }
            }
        }
        if (icon != null) {
            row.addView(GlyphView(this, icon),
                LinearLayout.LayoutParams(dp(26), dp(26)).apply {
                    marginEnd = dp(12)
                })
        }
        row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(valueView)
        card.addView(row)
        return valueView
    }

    private fun toggleRow(
        card: LinearLayout,
        label: String,
        sub: String?,
        get: () -> Boolean,
        set: (Boolean) -> Unit
    ) {
        lateinit var valueView: TextView
        valueView = row(card, label, sub, "") {
            set(!get())
            valueView.text = if (get()) S.onWord else S.offWord
            valueView.setTextColor(
                if (get()) Ui.STATE_GREEN else Ui.TEXT_MUTED
            )
        }
        valueView.text = if (get()) S.onWord else S.offWord
        valueView.setTextColor(if (get()) Ui.STATE_GREEN else Ui.TEXT_MUTED)
    }

    private fun note(body: LinearLayout, text: String) {
        body.addView(TextView(this).apply {
            this.text = text
            textSize = 12.5f
            setTextColor(Ui.TEXT_MUTED)
            setPadding(dp(4), 0, dp(4), dp(12))
        })
    }

    // ---------- sections ----------

    private fun buildGeneral(body: LinearLayout) {
        val connection = card(body)
        row(connection, S.connectionModeLabel,
            if (FeatureStore.proxyMode(this)) S.proxyModeLabel
            else S.tunnelVpnLabel, null) {
            CyberDialog.showMenu(
                this, S.connectionModeLabel,
                listOf(S.tunnelVpnLabel, S.proxyModeLabel),
                checkedIndex = if (FeatureStore.proxyMode(this)) 1 else 0
            ) { which ->
                FeatureStore.setProxyMode(this, which == 1)
                recreate()
            }
        }
        note(body, S.proxyModeNote)
        row(connection, "Copy SOCKS5", "127.0.0.1:10808", null) {
            val cm = getSystemService(
                android.content.ClipboardManager::class.java)
            cm.setPrimaryClip(android.content.ClipData.newPlainText(
                "Cyber6", "127.0.0.1:10808"))
            android.widget.Toast.makeText(this, "Copied",
                android.widget.Toast.LENGTH_SHORT).show()
        }
        row(connection, "Copy HTTP", "127.0.0.1:8080", null) {
            val cm = getSystemService(
                android.content.ClipboardManager::class.java)
            cm.setPrimaryClip(android.content.ClipData.newPlainText(
                "Cyber6", "127.0.0.1:8080"))
            android.widget.Toast.makeText(this, "Copied",
                android.widget.Toast.LENGTH_SHORT).show()
        }
        toggleRow(connection, S.autoConnectBoot, S.autoConnectBootSub,
            { FeatureStore.autoConnectBoot(this) },
            { FeatureStore.setAutoConnectBoot(this, it) })
        val bytes = ExternalState.monthlyTrafficBytes(this)
        val usage = when {
            bytes >= 1_000_000_000L ->
                String.format("%.2f GB", bytes / 1e9)
            bytes >= 1_000_000L ->
                String.format("%.1f MB", bytes / 1e6)
            bytes >= 1_000L ->
                String.format("%.1f KB", bytes / 1e3)
            else -> "$bytes B"
        }
        row(connection, S.trafficUsageLabel, S.trafficThisMonth(usage),
            null) {
            startActivity(Intent(this, UsageActivity::class.java))
        }
        body.addView(TextView(this).apply {
            text = S.privacySecurityLabel
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Ui.TEXT)
            setPadding(dp(4), dp(2), dp(4), dp(8))
        })
        val privacy = card(body)
        toggleRow(privacy, S.killSwitch, S.killSwitchSub,
            { FeatureStore.killSwitch(this) },
            { FeatureStore.setKillSwitch(this, it) })
        note(body, S.generalNote)
    }

    private fun buildIran(body: LinearLayout) {
        val card = card(body)
        row(card, S.perAppTunnel, null, null) {
            startActivity(Intent(this, PerAppActivity::class.java))
        }
        toggleRow(card, S.iranMode, S.iranModeSub,
            { FeatureStore.iranMode(this) },
            { FeatureStore.setIranMode(this, it) })
        toggleRow(card, S.blockAdsLabel, S.blockAdsSub,
            { FeatureStore.blockAds(this) },
            { FeatureStore.setBlockAds(this, it) })
        row(card, S.routingRules, S.routingRulesSub, null) {
            startActivity(Intent(this, RoutingRulesActivity::class.java))
        }
        note(body, S.generalNote)
    }

    private fun privacyToggles(card: LinearLayout) {
        row(card, S.shareLanLabel, S.shareLanSub, null) {
            startActivity(Intent(this, ShareActivity::class.java))
        }
    }

    private fun openProfiles(page: Int) {
        startActivity(
            Intent(this, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_OPEN_PROFILES_PAGE, page)
                .addFlags(
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                )
        )
        finish()
    }

    private fun buildXray(body: LinearLayout) {
        val card = card(body)
        toggleRow(card, S.smartConnectLabel, S.smartConnectSub,
            { FeatureStore.smartConnect(this) },
            { FeatureStore.setSmartConnect(this, it) })
        privacyToggles(card)
        note(body, S.xrayNote)
    }

    private fun buildWireGuard(body: LinearLayout) {
        val card = card(body)
        toggleRow(card, S.autoScanLabel, S.autoScanSub,
            { FeatureStore.autoScan(this) },
            { FeatureStore.setAutoScan(this, it) })
        row(card, S.wgScanSub, null, null) { openWgScanner() }
        privacyToggles(card)
    }

    private fun buildMasque(body: LinearLayout) {
        val card = card(body)
        toggleRow(card, S.autoScanLabel, S.autoScanSub,
            { FeatureStore.autoScan(this) },
            { FeatureStore.setAutoScan(this, it) })
        row(card, S.masqueEndpointScanSub, null, null) {
            openMasqueScanner(MasqueScannerActivity.MODE_ENDPOINT)
        }
        row(card, S.masqueSniScanSub, null, null) {
            openMasqueScanner(MasqueScannerActivity.MODE_SNI)
        }
    }


    private fun openWgScanner() {
        val sel = getSharedPreferences("ui", Context.MODE_PRIVATE)
            .getLong(MainActivity.SEL_KEY_WG, -1L)
        val profile = ProfileStore.load(this)
            .firstOrNull { it.id == sel }
            ?: ProfileStore.load(this).firstOrNull {
                it.badge in ProfileBadges.WG
            }
        if (profile == null) { openProfiles(1); return }
        startActivity(Intent(this, ScannerActivity::class.java)
            .putExtra(ScannerActivity.EXTRA_PROFILE_ID, profile.id))
    }

    private fun openMasqueScanner(mode: String) {
        val sel = getSharedPreferences("ui", Context.MODE_PRIVATE)
            .getLong(MainActivity.SEL_KEY_MASQUE, -1L)
        val profile = ProfileStore.load(this)
            .firstOrNull { it.id == sel }
            ?: ProfileStore.load(this).firstOrNull {
                it.badge == "MASQUE"
            }
        if (profile == null) { openProfiles(2); return }
        startActivity(Intent(this, MasqueScannerActivity::class.java)
            .putExtra(MasqueScannerActivity.EXTRA_PROFILE_ID, profile.id)
            .putExtra(MasqueScannerActivity.EXTRA_MODE, mode))
    }

    private fun buildMaker(body: LinearLayout) {
        note(body, S.makerNote)
        val input = EditText(this).apply {
            hint = "vless://…  vmess://…  trojan://…  ss://…"
            textSize = 13f
            minLines = 5
            gravity = Gravity.TOP
            Ui.styleInput(this, this@SettingsActivity)
        }
        body.addView(input, LinearLayout.LayoutParams(-1, -2))
        val add = Button(this).apply {
            text = S.importLabel
            Ui.stylePrimary(this, this@SettingsActivity)
            setOnClickListener {
                val found = ProfileParser.parse(input.text.toString())
                if (found.isEmpty()) {
                    Toast.makeText(
                        this@SettingsActivity, S.nothingRecognised,
                        Toast.LENGTH_SHORT
                    ).show()
                    return@setOnClickListener
                }
                val existing = ProfileStore.load(this@SettingsActivity)
                // Config Maker is a manual import: never into the
                // built-in Cyber6 group (manual group instead).
                val (fresh, _) = ProfileDuplicates.partitionNew(
                    existing, BuiltInSubscription.sanitizeManualImport(found)
                )
                if (fresh.isEmpty()) {
                    Toast.makeText(
                        this@SettingsActivity, S.duplicateConfigError,
                        Toast.LENGTH_SHORT
                    ).show()
                    return@setOnClickListener
                }
                ProfileStore.save(this@SettingsActivity, existing + fresh)
                Toast.makeText(
                    this@SettingsActivity,
                    S.importedCount(fresh.size), Toast.LENGTH_SHORT
                ).show()
                finish()
            }
        }
        body.addView(add, LinearLayout.LayoutParams(-1, dp(48)).apply {
            topMargin = dp(14)
        })
    }

    private fun buildLogs(body: LinearLayout) {
        // Recents clear-all diagnostics (Xiaomi test): guard
        // heartbeat status + last stop event.
        note(body, TaskDiag.summary(this))
        val lines = CoreLog.snapshot()
        val logText = if (lines.isEmpty()) S.noLogs else lines.joinToString("\n")
        val logView = TextView(this).apply {
            this.text = logText
            textSize = 11f
            setTextColor(Ui.TEXT_SECONDARY)
            setTextIsSelectable(true)
        }
        val card = card(body)
        card.addView(logView, LinearLayout.LayoutParams(-1, -2).apply {
            setMargins(dp(10), dp(8), dp(10), dp(8))
        })
        val copy = Button(this).apply {
            text = S.copyLabel
            Ui.styleOutline(this, this@SettingsActivity)
            setOnClickListener {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE)
                    as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("Cyber6 log", logText))
                Toast.makeText(
                    this@SettingsActivity, S.copiedLabel, Toast.LENGTH_SHORT
                ).show()
            }
        }
        body.addView(copy, LinearLayout.LayoutParams(-1, dp(46)))
        val clear = Button(this).apply {
            text = S.clearLabel
            Ui.styleOutline(this, this@SettingsActivity)
            setOnClickListener {
                CoreLog.clear()
                recreate()
            }
        }
        body.addView(clear, LinearLayout.LayoutParams(-1, dp(46)).apply {
            topMargin = dp(10)
        })
    }

    private fun buildBattery(body: LinearLayout) {
        note(body, S.changesSaveAuto)
        val toggles = listOf(
            FeatureStore.batteryBgStats(this),
            FeatureStore.batteryLightNotif(this),
            FeatureStore.batteryStillEffects(this)
        )
        val level = toggles.count { it } * 100 / 3
        // Optimization level card with segmented bars.
        val levelCard = card(body)
        val levelRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(4))
        }
        levelRow.addView(TextView(this).apply {
            text = S.optimizationLevel
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Ui.TEXT)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        levelRow.addView(TextView(this).apply {
            text = "$level%"
            textSize = 26f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Ui.NEON)
        })
        levelCard.addView(levelRow)
        levelCard.addView(TextView(this).apply {
            text = S.optimizationSub
            textSize = 12.5f
            setTextColor(Ui.TEXT_MUTED)
            setPadding(dp(12), dp(4), dp(12), dp(10))
        })
        // Power mode segmented buttons.
        body.addView(TextView(this).apply {
            text = S.powerModeLabel
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Ui.TEXT)
            setPadding(dp(4), dp(2), dp(4), dp(8))
        })
        val modes = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val labels = listOf(S.balancedLabel, S.saverLabel, S.maxSaverLabel)
        for ((index, label) in labels.withIndex()) {
            val selected = FeatureStore.powerMode(this) == index
            val btn = TextView(this).apply {
                text = label
                textSize = 13.5f
                gravity = Gravity.CENTER
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(if (selected) Ui.NEON else Ui.TEXT)
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                    cornerRadius = dp(14).toFloat()
                    setColor(Ui.CARD)
                    setStroke(dp(if (selected) 2 else 1),
                        if (selected) Ui.NEON else Ui.CARD_BORDER)
                }
                setPadding(dp(6), dp(14), dp(6), dp(14))
                isClickable = true
                setOnClickListener {
                    FeatureStore.setPowerMode(this@SettingsActivity, index)
                    recreate()
                }
            }
            modes.addView(btn, LinearLayout.LayoutParams(0, -2, 1f).apply {
                if (index > 0) marginStart = dp(8)
            })
        }
        body.addView(modes, LinearLayout.LayoutParams(-1, -2).apply {
            bottomMargin = dp(16)
        })
        body.addView(TextView(this).apply {
            text = S.batterySavingSettings
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Ui.TEXT)
            setPadding(dp(4), 0, dp(4), dp(8))
        })
        val card = card(body)
        toggleRow(card, S.bgStatsLabel, S.bgStatsSub,
            { FeatureStore.batteryBgStats(this) },
            { FeatureStore.setBatteryBgStats(this, it); recreate() })
        toggleRow(card, S.lightNotifLabel, S.lightNotifSub,
            { FeatureStore.batteryLightNotif(this) },
            { FeatureStore.setBatteryLightNotif(this, it); recreate() })
        toggleRow(card, S.stillEffectsLabel, S.stillEffectsSub,
            { FeatureStore.batteryStillEffects(this) },
            { FeatureStore.setBatteryStillEffects(this, it); recreate() })
        // System battery optimisation exemption.
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val ignoring = pm.isIgnoringBatteryOptimizations(packageName)
        val sysCard = card(body)
        row(sysCard, S.batteryOptLabel, S.batteryOptSub,
            if (ignoring) S.onWord else S.offWord, null)
        note(body, S.batteryNote)
        if (!ignoring) {
            val btn = Button(this).apply {
                text = S.batteryAllow
                Ui.stylePrimary(this, this@SettingsActivity)
                setOnClickListener {
                    runCatching {
                        startActivity(
                            Intent(
                                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                Uri.parse("package:$packageName")
                            )
                        )
                    }.onFailure {
                        runCatching {
                            startActivity(
                                Intent(
                                    Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS
                                )
                            )
                        }
                    }
                }
            }
            body.addView(btn, LinearLayout.LayoutParams(-1, dp(48)))
        }
    }

    private fun buildSupport(body: LinearLayout) {
        val card = card(body)
        row(card, "Cyber6", S.secureTools, null, null)
        row(card, S.versionLabel, null,
            runCatching {
                packageManager.getPackageInfo(packageName, 0).versionName
            }.getOrNull() ?: "", null)
        row(card, "Telegram", "@the6ixbiprojects", null, GlyphView.PLANE) {
            startActivity(Intent(Intent.ACTION_VIEW,
                android.net.Uri.parse("https://t.me/the6ixbiprojects")))
        }
        row(card, "GitHub", "6ixbidev/Cyber6-Android", null, GlyphView.CODE) {
            startActivity(Intent(Intent.ACTION_VIEW,
                android.net.Uri.parse("https://github.com/6ixbidev/Cyber6-Android")))
        }
        row(card, Guide.label, Guide.sub, null) { Guide.show(this) }
        row(card, S.checkUpdatesLabel, null, null) {
            UpdateChecker.check(this)
        }
        note(body, S.aboutBody)
    }

    companion object {
        const val EXTRA_MODE = "mode"
        const val MODE_MAKER = "maker"
        const val MODE_LOGS = "logs"
        const val MODE_BATTERY = "battery"
        const val MODE_GENERAL = "general"
        const val MODE_XRAY = "xray"
        const val MODE_WIREGUARD = "wireguard"
        const val MODE_MASQUE = "masque"
        const val MODE_SUPPORT = "support"
        const val MODE_IRAN = "iran"
    }
}
