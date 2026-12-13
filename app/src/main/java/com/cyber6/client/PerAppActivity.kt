package com.cyber6.client

import android.app.Activity
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Process
import android.provider.Settings
import android.widget.Button
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

/**
 * Cyber6 v0.7 — Per-app tunnel (split tunnelling) settings.
 *
 * One selection list + a three-state mode, v2rayNG-style:
 *  - All apps use the tunnel (default; the list is ignored)
 *  - Only selected apps use the tunnel  -> tun include_package
 *  - Selected apps bypass the tunnel    -> tun exclude_package
 *
 * The settings are global and persisted by [PerAppStore]; they are
 * baked into the config at connect time, so changes apply on the
 * NEXT connect — the note under the mode switch says exactly that,
 * and says it louder while a tunnel is up (nothing is restarted
 * silently). Cyber6 itself is never listed: Android cannot
 * meaningfully include/exclude the VPN app in its own tunnel.
 *
 * The installed-apps list is loaded off the UI thread (a
 * PackageManager sweep can take a while) with a progress indicator.
 */
class PerAppActivity : Activity() {

    private data class AppEntry(
        val label: String,
        val pkg: String,
        val icon: Drawable?,
        val system: Boolean
    )

    private lateinit var noteText: TextView
    private lateinit var countText: TextView
    private lateinit var miuiBanner: LinearLayout
    private var loadedOnce = false
    private lateinit var progressBar: ProgressBar
    private lateinit var listView: ListView
    private lateinit var systemSwitch: Switch
    private val adapter = AppsAdapter()

    private var allApps: List<AppEntry> = emptyList()
    private var visibleApps: List<AppEntry> = emptyList()
    private var query: String = ""
    private var showSystem: Boolean = false
    private val selected: MutableSet<String> = mutableSetOf()
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        AppSettings.applyTo(this)
        super.onCreate(savedInstanceState)
        selected.addAll(PerAppStore.selectedPackages(this))
        buildUi()
        loadApps()
    }

    private fun dp(v: Int) = Ui.dp(this, v)

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ui.BG)
        }
        // v0.8: custom top bar (back arrow + title), same on all screens.
        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Ui.BG_PURE)
            setPadding(dp(6), 0, dp(16), 0)
        }
        val backBtn = GlyphView(this, GlyphView.BACK).apply {
            color = Ui.TEXT
            isClickable = true
            background = Ui.pressBg()
            setOnClickListener { finish() }
        }
        toolbar.addView(backBtn, LinearLayout.LayoutParams(dp(44), dp(44)))
        toolbar.addView(TextView(this).apply {
            text = S.perAppTitle
            textSize = 18f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(Ui.TEXT)
            setPadding(dp(6), 0, 0, 0)
        })
        root.addView(toolbar, LinearLayout.LayoutParams(-1, dp(56)))
        root.addView(View(this).apply { setBackgroundColor(Ui.CARD_BORDER) },
            LinearLayout.LayoutParams(-1, dp(1)))

        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(8))
        }
        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))

        body.addView(Ui.sectionLabel(this, S.modeLabel))
        val modes = RadioGroup(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(6), 0, dp(2))
        }
        val rbAll = modeRadio(modes, PerAppMode.ALL, S.modeAll)
        val rbOnly = modeRadio(modes, PerAppMode.ONLY_SELECTED, S.modeOnly)
        val rbExcept = modeRadio(modes, PerAppMode.EXCEPT_SELECTED, S.modeExcept)
        body.addView(modes)
        when (PerAppStore.mode(this)) {
            PerAppMode.ALL -> rbAll.isChecked = true
            PerAppMode.ONLY_SELECTED -> rbOnly.isChecked = true
            PerAppMode.EXCEPT_SELECTED -> rbExcept.isChecked = true
        }
        modes.setOnCheckedChangeListener { _, checkedId ->
            val mode = when (checkedId) {
                rbOnly.id -> PerAppMode.ONLY_SELECTED
                rbExcept.id -> PerAppMode.EXCEPT_SELECTED
                else -> PerAppMode.ALL
            }
            PerAppStore.saveMode(this, mode)
            updateNote()
            if (mode == PerAppMode.ONLY_SELECTED && selected.isEmpty()) {
                toast(S.toastNoAppsSelected)
            }
        }

        noteText = TextView(this).apply {
            textSize = 12.5f
            setTextColor(Ui.WARNING)
            setPadding(0, dp(4), 0, dp(8))
        }
        body.addView(noteText)
        updateNote()

        body.addView(Ui.sectionLabel(this, S.appsLabel))
        countText = TextView(this).apply {
            textSize = 11.5f
            setTextColor(Ui.TEXT_MUTED)
            setPadding(0, dp(2), 0, 0)
        }
        body.addView(countText)

        // MIUI/HyperOS permission hint, shown only when the
        // enumeration came back suspiciously small (<50).
        miuiBanner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = Ui.cardBg(this@PerAppActivity)
        }
        miuiBanner.addView(TextView(this).apply {
            text = S.miuiAppsBanner
            textSize = 13f
            setTextColor(Ui.WARNING)
        })
        miuiBanner.addView(Button(this).apply {
            text = S.openAppSettings
            Ui.styleOutline(this, this@PerAppActivity)
            setOnClickListener { openAppSettings() }
        }, LinearLayout.LayoutParams(-1, dp(46)).apply {
            topMargin = dp(10)
        })
        body.addView(miuiBanner, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(8)
        })

        val search = EditText(this).apply {
            hint = S.searchApps
            isSingleLine = true
            Ui.styleInput(this, this@PerAppActivity)
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) {
                    query = s?.toString()?.trim().orEmpty()
                    applyFilter()
                }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        }
        body.addView(search, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(8); bottomMargin = dp(4)
        })

        val sysRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(4))
        }
        sysRow.addView(TextView(this).apply {
            text = S.showSystemApps
            textSize = 13.5f
            setTextColor(Ui.TEXT_SECONDARY)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        systemSwitch = Switch(this).apply {
            setOnCheckedChangeListener { _, checked ->
                showSystem = checked
                applyFilter()
            }
        }
        sysRow.addView(systemSwitch)
        body.addView(sysRow)

        progressBar = ProgressBar(this).apply {
            isIndeterminate = true
            visibility = View.VISIBLE
        }
        body.addView(progressBar, LinearLayout.LayoutParams(-1, -2))

        listView = ListView(this).apply {
            adapter = this@PerAppActivity.adapter
            divider = null
            dividerHeight = 0
        }
        body.addView(listView, LinearLayout.LayoutParams(-1, 0, 1f))

        body.addView(TextView(this).apply {
            text = S.perAppFootnote
            textSize = 11.5f
            setTextColor(Ui.TEXT_MUTED)
            setPadding(0, dp(6), 0, dp(2))
        })

        setContentView(root)
        AppSettings.styleWindow(this, root)
    }

    private fun modeRadio(group: RadioGroup, mode: PerAppMode, label: String): RadioButton {
        val rb = RadioButton(this).apply {
            id = View.generateViewId()
            text = label
            textSize = 14.5f
            setPadding(dp(4), dp(5), dp(4), dp(5))
            Ui.styleRadio(this)
            tag = mode
        }
        group.addView(rb)
        return rb
    }

    private fun updateNote() {
        val mode = PerAppStore.mode(this)
        val base = when (mode) {
            PerAppMode.ALL -> S.noteAllApps
            PerAppMode.ONLY_SELECTED ->
                if (selected.isEmpty()) S.noteOnlyEmpty else S.noteOnlyN(selected.size)
            PerAppMode.EXCEPT_SELECTED ->
                if (selected.isEmpty()) S.noteExceptEmpty else S.noteExceptN(selected.size)
        }
        noteText.text = if (CoreState.isActive) {
            "$base\n${S.noteWhileConnected}"
        } else {
            "$base ${S.noteNextConnect}"
        }
    }

    // ---------- app list loading (off the UI thread) ----------

    private fun loadApps() {
        val pm = packageManager
        Thread {
            var launcherCount = 0
            var totalCount = 0
            val entries = try {
                // No QUERY_ALL_PACKAGES (sensitive; Play Protect).
                // MIUI/HyperOS restricts installed-app enumeration
                // harder than stock Android (Samsung list was
                // complete, Xiaomi was not — device report
                // 2026-12-13), so merge EVERY visibility source
                // the platform allows and dedupe by package:
                //  1. queryIntentActivities MAIN/LAUNCHER (declared
                //     in manifest <queries>), MATCH_ALL included
                //  2. LauncherApps.getActivityList (the launcher's
                //     own view; bypasses some MIUI filtering)
                //  3. getInstalledApplications / getInstalledPackages
                //     (whatever package visibility allows)
                val byPackage = LinkedHashMap<String, ApplicationInfo>()
                val launcherPackages = HashSet<String>()
                val launcherIntent = Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_LAUNCHER)
                for (flags in intArrayOf(0, PackageManager.MATCH_ALL)) {
                    runCatching {
                        pm.queryIntentActivities(launcherIntent, flags)
                            .forEach { ri ->
                                val info = ri.activityInfo?.applicationInfo
                                if (info != null) {
                                    byPackage[info.packageName] = info
                                    launcherPackages.add(info.packageName)
                                }
                            }
                    }
                }
                runCatching {
                    val launcherApps = getSystemService(LauncherApps::class.java)
                    launcherApps?.getActivityList(null, Process.myUserHandle())
                        ?.forEach { activity ->
                            val info = activity.applicationInfo
                            byPackage[info.packageName] = info
                            launcherPackages.add(info.packageName)
                        }
                }
                runCatching {
                    pm.getInstalledApplications(PackageManager.MATCH_ALL)
                        .forEach { info -> byPackage.putIfAbsent(info.packageName, info) }
                }
                runCatching {
                    pm.getInstalledPackages(PackageManager.MATCH_ALL)
                        .forEach { pkg ->
                            pkg.applicationInfo?.let { info ->
                                byPackage.putIfAbsent(info.packageName, info)
                            }
                        }
                }
                launcherCount = launcherPackages.size
                totalCount = byPackage.size
                byPackage.values
                    .asSequence()
                    .filter { it.packageName != PerAppSelection.OWN_PACKAGE }
                    .map { info ->
                        AppEntry(
                            label = runCatching { info.loadLabel(pm).toString() }
                                .getOrDefault(info.packageName),
                            pkg = info.packageName,
                            icon = runCatching { info.loadIcon(pm) }.getOrNull(),
                            // Anything with a launcher entry is
                            // user-facing and is NEVER hidden by
                            // the system filter (MIUI marks many
                            // preinstalled user apps FLAG_SYSTEM).
                            system = info.packageName !in launcherPackages &&
                                (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
                                (info.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
                        )
                    }
                    .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label })
                    .toList()
            } catch (e: Exception) {
                emptyList()
            }
            mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                allApps = entries
                progressBar.visibility = View.GONE
                applyFilter()
                countText.text = S.appsFound(
                    visibleApps.size, launcherCount, totalCount)
                miuiBanner.visibility =
                    if (totalCount < 50) View.VISIBLE else View.GONE
                loadedOnce = true
                if (entries.isEmpty()) toast(S.toastCouldNotListApps)
            }
        }.start()
    }

    override fun onResume() {
        super.onResume()
        // Returning from system settings (MIUI permission):
        // re-enumerate so the full list appears immediately.
        if (loadedOnce) loadApps()
    }

    private fun openAppSettings() {
        // MIUI permission editor first (lands on the page with
        // "Get installed apps" under Other permissions),
        // stock app-details as fallback.
        val miui = Intent("miui.intent.action.APP_PERM_EDITOR").apply {
            setClassName(
                "com.miui.securitycenter",
                "com.miui.permcenter.permissions.PermissionsEditorActivity"
            )
            putExtra("extra_pkgname", packageName)
        }
        val opened = runCatching {
            if (packageManager.resolveActivity(miui, 0) != null) {
                startActivity(miui); true
            } else false
        }.getOrDefault(false)
        if (!opened) {
            runCatching {
                startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                        .setData(Uri.parse("package:$packageName"))
                )
            }
        }
    }

    private fun applyFilter() {
        // Selected apps pinned to the top (alphabetical within
        // each group), under search/system filter too.
        visibleApps = allApps.filter { app ->
            (showSystem || !app.system) &&
                (query.isEmpty() ||
                    app.label.contains(query, ignoreCase = true) ||
                    app.pkg.contains(query, ignoreCase = true))
        }.sortedWith(
            compareByDescending<AppEntry> { it.pkg in selected }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.label }
        )
        adapter.notifyDataSetChanged()
        if (::countText.isInitialized && allApps.isNotEmpty()) {
            countText.text = S.appsFound(
                visibleApps.size,
                allApps.count { !it.system }, allApps.size)
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    // ---------- adapter ----------

    private inner class AppsAdapter : BaseAdapter() {
        override fun getCount() = visibleApps.size
        override fun getItem(pos: Int) = visibleApps[pos]
        override fun getItemId(pos: Int) = visibleApps[pos].pkg.hashCode().toLong()

        override fun getView(pos: Int, convertView: View?, parent: ViewGroup?): View {
            val app = visibleApps[pos]
            val row = (convertView as? LinearLayout) ?: buildRow()
            val icon = row.getChildAt(0) as ImageView
            val texts = row.getChildAt(1) as LinearLayout
            val name = texts.getChildAt(0) as TextView
            val pkg = texts.getChildAt(1) as TextView
            val check = row.getChildAt(2) as CheckBox

            icon.setImageDrawable(app.icon)
            name.text = app.label
            pkg.text = app.pkg
            check.setOnCheckedChangeListener(null)
            check.isChecked = app.pkg in selected
            check.setOnCheckedChangeListener { _, checked ->
                setAppSelected(app.pkg, checked)
            }
            row.setOnClickListener {
                setAppSelected(app.pkg, app.pkg !in selected)
                check.isChecked = app.pkg in selected
            }
            return row
        }

        private fun buildRow(): LinearLayout {
            val row = LinearLayout(this@PerAppActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(6), dp(8), dp(2), dp(8))
            }
            row.addView(ImageView(this@PerAppActivity).apply {
                layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
            })
            val texts = LinearLayout(this@PerAppActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), 0, dp(8), 0)
            }
            texts.addView(TextView(this@PerAppActivity).apply {
                textSize = 15f
                setTextColor(Ui.TEXT)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            texts.addView(TextView(this@PerAppActivity).apply {
                textSize = 12f
                setTextColor(Ui.TEXT_MUTED)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(CheckBox(this@PerAppActivity).apply {
                buttonTintList = android.content.res.ColorStateList(
                    arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                    intArrayOf(Ui.NEON, Ui.TEXT_SECONDARY)
                )
            })
            return row
        }
    }

    private fun setAppSelected(pkg: String, on: Boolean) {
        if (on) selected.add(pkg) else selected.remove(pkg)
        PerAppStore.setSelected(this, pkg, on)
        updateNote()
        // Live re-sort: ticked apps jump to the top group,
        // unticked drop back into the alphabetical rest.
        applyFilter()
    }
}
