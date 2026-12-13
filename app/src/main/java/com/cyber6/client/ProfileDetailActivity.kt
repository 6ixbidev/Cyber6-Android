package com.cyber6.client

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.util.Base64
import android.widget.Toast
import org.json.JSONObject

/**
 * Profile detail / config page (Cyber6, black + neon) — generalised
 * in v0.4.3 to handle BOTH profile kinds:
 *
 * - WireGuard family (WG/AWG/WARP): the parsed .conf in labelled
 *   section cards — Interface, Peer, Amnezia (only when params
 *   exist) — plus the Endpoint & IP Scanner card. The scanner lives
 *   ONLY here, bound to this profile; its Apply action writes the
 *   winning endpoint back into the config.
 * - V2Ray family (VLESS/VMESS/TROJAN/SS): the share link's parsed
 *   fields in section cards — Profile, Security, Transport. NO
 *   scanner (scanning is a WireGuard-only concept here). Sensitive
 *   values follow the same rules as the WG page: UUID is shown
 *   masked (tap-to-copy copies the full value), passwords are masked
 *   and not copyable, and a VLESS encryption string is shown only as
 *   its type prefix (mlkem768x25519plus.…), never in full.
 *
 * Tapping a copyable field copies its value to the clipboard.
 * The Name row in the Profile section (both families, v0.9.10) is
 * the exception: it carries a pencil hint and opens the rename
 * dialog; renaming changes only the display name in the store.
 * "Use this profile" (both kinds) writes THIS FAMILY's selection
 * key (v0.9.4 per-family selection: SEL_KEY_WG for WireGuard
 * profiles, SEL_KEY_V2RAY otherwise); MainActivity re-reads both
 * keys in onResume (v0.4.3 fix).
 *
 * v1.7.0: the TLS fragmentation row (ROADMAP item 6) sits
 * in the Profile section for Xray profiles with an outer TCP
 * TLS/REALITY handshake; «اکسپورت کانفیگ» sits under that action for every
 * family — copy/QR for V2Ray, copy/QR/.conf file for WireGuard,
 * and copy/QR/.json file for MASQUE (see Export.kt).
 */
class ProfileDetailActivity : Activity() {

    private var profileId: Long = -1L
    private lateinit var contentBox: LinearLayout
    private lateinit var titleText: TextView
    private lateinit var badgeText: TextView
    private lateinit var toolbarTitle: TextView
    // v1.7.0: the export waiting for the SAF save flow's result.
    private var pendingExport: ExportPayload? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        AppSettings.applyTo(this)
        super.onCreate(savedInstanceState)
        profileId = intent.getLongExtra(EXTRA_ID, -1L)
        buildUi()
    }

    override fun onResume() {
        super.onResume()
        refresh() // endpoint may have been changed by the scanner's Apply
    }

    private fun dp(v: Int) = Ui.dp(this, v)

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ui.BG)
        }
        // v0.8: custom top bar (drawn back arrow + title).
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
        toolbarTitle = TextView(this).apply {
            text = S.profileDetails
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Ui.TEXT)
            setPadding(dp(6), 0, 0, 0)
        }
        toolbar.addView(toolbarTitle)
        root.addView(toolbar, LinearLayout.LayoutParams(-1, dp(54)))
        root.addView(View(this).apply { setBackgroundColor(Ui.CARD_BORDER) },
            LinearLayout.LayoutParams(-1, dp(1)))

        // title row: badge pill + name
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(6))
        }
        badgeText = TextView(this).apply {
            textSize = 11f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Ui.NEON)
            background = Ui.badgeBg(this@ProfileDetailActivity)
            setPadding(dp(9), dp(4), dp(9), dp(4))
        }
        titleRow.addView(badgeText)
        titleText = TextView(this).apply {
            textSize = 19f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Ui.TEXT)
            setPadding(dp(12), 0, 0, 0)
        }
        titleRow.addView(titleText)
        root.addView(titleRow)

        val scroll = ScrollView(this)
        contentBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(6), dp(16), dp(16))
        }
        scroll.addView(contentBox)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        setContentView(root)
        AppSettings.styleWindow(this, root)
    }

    // ---------------- section cards ----------------

    /** [copyValue] lets a row display a masked/truncated [value] but
     *  copy the full one (used for the V2Ray UUID / Reality key).
     *  [rename] marks the profile Name row (v0.9.10): it shows a
     *  pencil hint instead of the copy icon, and tapping it opens
     *  the rename dialog rather than copying. [fragment] marks
     *  the TLS fragmentation row: a chevron hint, and tapping it
     *  opens the fragmentation dialog. */
    private data class Row(
        val key: String,
        val value: String,
        val copyable: Boolean,
        val copyValue: String? = null,
        val rename: Boolean = false,
        val fragment: Boolean = false,
        val editSni: Boolean = false
    )

    private fun sectionCard(title: String, rows: List<Row>): LinearLayout {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(10), 0, 0)
        }
        wrap.addView(Ui.sectionLabel(this, title))
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.cardBg(this@ProfileDetailActivity)
            setPadding(dp(14), dp(6), dp(14), dp(6))
        }
        rows.forEachIndexed { i, row ->
            if (i > 0) card.addView(View(this).apply { setBackgroundColor(Ui.CARD_BORDER) },
                LinearLayout.LayoutParams(-1, dp(1)))
            val rowView = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(9), 0, dp(9))
            }
            val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            texts.addView(TextView(this).apply {
                text = row.key
                textSize = 11f
                setTextColor(Ui.TEXT_MUTED)
            })
            texts.addView(TextView(this).apply {
                text = row.value
                textSize = 13.5f
                typeface = Typeface.MONOSPACE
                setTextColor(Ui.TEXT)
                setPadding(0, dp(2), 0, 0)
            })
            rowView.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
            if (row.rename) {
                rowView.addView(GlyphView(this, GlyphView.PENCIL).apply {
                    color = Ui.TEXT_MUTED
                }, LinearLayout.LayoutParams(dp(18), dp(18)).apply {
                    setMargins(dp(8), 0, dp(2), 0)
                })
                rowView.isClickable = true
                rowView.background = Ui.pressBg()
                rowView.setOnClickListener { showRenameDialog() }
            } else if (row.editSni) {
                rowView.addView(GlyphView(this, GlyphView.PENCIL).apply {
                    color = Ui.TEXT_MUTED
                }, LinearLayout.LayoutParams(dp(18), dp(18)).apply {
                    setMargins(dp(8), 0, dp(2), 0)
                })
                rowView.isClickable = true
                rowView.background = Ui.pressBg()
                rowView.setOnClickListener { showMasqueSniDialog() }
            } else if (row.fragment) {
                rowView.addView(GlyphView(this, GlyphView.CHEVRON).apply {
                    color = Ui.TEXT_MUTED
                }, LinearLayout.LayoutParams(dp(18), dp(18)).apply {
                    setMargins(dp(8), 0, dp(2), 0)
                })
                rowView.isClickable = true
                rowView.background = Ui.pressBg()
                rowView.setOnClickListener { showFragmentDialog() }
            } else if (row.copyable) {
                val copyIcon = CopyIconView(this)
                rowView.addView(copyIcon,
                    LinearLayout.LayoutParams(dp(20), dp(20)).apply {
                        setMargins(dp(8), 0, dp(2), 0)
                    })
                rowView.isClickable = true
                rowView.setOnClickListener { copy(row.key, row.copyValue ?: row.value, copyIcon) }
            }
            card.addView(rowView)
        }
        wrap.addView(card, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        return wrap
    }

    private fun copy(label: String, value: String, icon: CopyIconView? = null) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, value))
        Toast.makeText(this, S.copied(label), Toast.LENGTH_SHORT).show()
        // v1.3.4: brief animated check on the row's icon — the
        // glyph flips to a green check with a small scale pulse
        // and reverts after ~1.2 s (the toast is unchanged).
        if (icon != null) {
            icon.checked = true
            icon.animate().scaleX(1.2f).scaleY(1.2f).setDuration(130)
                .withEndAction {
                    icon.animate().scaleX(1f).scaleY(1f).setDuration(130).start()
                }.start()
            icon.postDelayed({ icon.checked = false }, 1200)
        }
    }

    // ---------------- rename (v0.9.10) ----------------

    /** Rename dialog for the Name row: current name prefilled and
     *  selected; Save stays disabled while the field is blank after
     *  trimming. Only the display name changes — the raw config /
     *  link text is never touched (names are display-only; selection
     *  and the live-tunnel match key off the profile id). */
    private fun showRenameDialog() {
        val p = ProfileStore.load(this).firstOrNull { it.id == profileId } ?: return
        if (BuiltInSubscription.isBuiltInProfile(p)) return
        val input = EditText(this).apply {
            setText(p.name)
            setSingleLine(true)
            setSelection(text.length)
            Ui.styleInput(this, this@ProfileDetailActivity)
        }
        val dialog = CyberDialog.builder(this)
            .setTitle(S.renameProfileTitle)
            .setView(input)
            .setPositiveButton(S.save) { _, _ ->
                val newName = input.text.toString().trim()
                if (newName.isNotBlank() && newName != p.name) renameProfile(newName)
            }
            .setNegativeButton(S.cancel, null)
            .show()
        val saveBtn = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        saveBtn.isEnabled = input.text.toString().trim().isNotEmpty()
        input.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                saveBtn.isEnabled = !s.isNullOrBlank()
            }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
    }

    private fun showMasqueSniDialog() {
        val p = ProfileStore.load(this).firstOrNull { it.id == profileId } ?: return
        val info = MasqueProfile.parse(p.raw) ?: return
        val input = EditText(this).apply {
            setText(info.effectiveSni)
            setSingleLine(true)
            setSelection(text.length)
            Ui.styleInput(this, this@ProfileDetailActivity)
        }
        CyberDialog.builder(this)
            .setTitle(S.rowSni)
            .setMessage(S.masqueSniHint)
            .setView(input)
            .setPositiveButton(S.save) { _, _ ->
                val v = input.text.toString().trim()
                val list = ProfileStore.load(this)
                val idx = list.indexOfFirst { it.id == profileId }
                if (idx >= 0) {
                    list[idx] = list[idx].copy(
                        raw = MasqueProfile.withSni(
                            list[idx].raw,
                            if (v == MasqueProfile.DEFAULT_SNI) "" else v
                        )
                    )
                    ProfileStore.save(this, list)
                    refresh()
                }
            }
            .setNegativeButton(S.cancel, null)
            .show()
    }

    private fun renameProfile(newName: String) {
        val list = ProfileStore.load(this)
        val idx = list.indexOfFirst { it.id == profileId }
        if (idx < 0) return
        list[idx] = list[idx].copy(name = newName)
        ProfileStore.save(this, list)
        Toast.makeText(this, S.renamedTo(newName), Toast.LENGTH_SHORT).show()
        // Re-render this page (title + sections) with the new name;
        // MainActivity reloads the store in its onResume, so the
        // profiles list and the hero's selected line follow.
        refresh()
    }

    // ---------------- TLS fragmentation (v1.7.0) ----------------

    /** The fragmentation row, or null when this profile has no
     *  outer TCP TLS/REALITY handshake to fragment (HY2/TUIC,
     *  Shadowsocks, plain security=none, KCP, WG, MASQUE). */
    private fun fragmentRow(p: Profile): Row? {
        if (!TlsFragment.supports(p.badge, p.raw)) return null
        return Row(
            S.rowTlsFragment,
            fragmentValueText(TlsFragmentMode.fromStored(p.tlsFragment)),
            false,
            fragment = true
        )
    }

    private fun fragmentValueText(mode: TlsFragmentMode): String = when (mode) {
        TlsFragmentMode.OFF -> S.fragmentOff
        TlsFragmentMode.MILD -> S.fragmentMild
        TlsFragmentMode.STRONG -> S.fragmentStrong
    }

    private fun showFragmentDialog() {
        val p = ProfileStore.load(this).firstOrNull { it.id == profileId } ?: return
        if (!TlsFragment.supports(p.badge, p.raw)) return
        val values = arrayOf(
            TlsFragmentMode.OFF,
            TlsFragmentMode.MILD,
            TlsFragmentMode.STRONG
        )
        // AlertDialog does not show both setMessage(...) and a
        // choice list, so keep the explanation and radios in one
        // custom view (same failure as the export dialog).
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(4))
        }
        box.addView(TextView(this).apply {
            text = S.fragmentDialogMsg
            textSize = 14f
            setTextColor(Ui.TEXT_SECONDARY)
            setPadding(0, 0, 0, dp(10))
        })
        val group = RadioGroup(this).apply {
            orientation = RadioGroup.VERTICAL
        }
        val buttons = values.map { mode ->
            RadioButton(this).apply {
                id = View.generateViewId()
                text = fragmentValueText(mode)
                setTextColor(Ui.TEXT)
                Ui.styleRadio(this)
                tag = mode
            }.also { group.addView(it) }
        }
        box.addView(group)
        val current = TlsFragmentMode.fromStored(p.tlsFragment)
        group.check(buttons.first { it.tag == current }.id)

        lateinit var dialog: AlertDialog
        group.setOnCheckedChangeListener { checkedGroup, checkedId ->
            val mode = checkedGroup.findViewById<RadioButton>(checkedId)
                ?.tag as? TlsFragmentMode ?: return@setOnCheckedChangeListener
            setTlsFragment(mode)
            dialog.dismiss()
        }
        dialog = CyberDialog.builder(this)
            .setTitle(S.fragmentDialogTitle)
            .setView(box)
            .setNegativeButton(S.cancel, null)
            .show()
    }

    private fun setTlsFragment(mode: TlsFragmentMode) {
        val list = ProfileStore.load(this)
        val idx = list.indexOfFirst { it.id == profileId }
        if (idx < 0) return
        if (list[idx].tlsFragment == mode.stored) return
        list[idx] = list[idx].copy(tlsFragment = mode.stored)
        ProfileStore.save(this, list)
        Toast.makeText(
            this,
            S.fragmentSetToast(fragmentValueText(mode)),
            Toast.LENGTH_SHORT
        ).show()
        refresh()
    }

    // ---------------- content ----------------

    private fun refresh() {
        contentBox.removeAllViews()
        val p = ProfileStore.load(this).firstOrNull { it.id == profileId }
        if (p == null) {
            titleText.text = S.profileNotFound
            badgeText.text = "?"
            return
        }
        badgeText.text = p.badge
        badgeText.setTextColor(Ui.tintFor(p.badge))
        titleText.text = p.name

        val builtIn = BuiltInSubscription.isBuiltInProfile(p)
        val isWg = p.badge in MainActivity.WG_BADGES
        // v1.1: MASQUE profiles get their own branch (below) — the
        // raw is registration JSON, not a link or a .conf.
        val isMasque = p.badge == MasqueProfile.BADGE
        toolbarTitle.text = when {
            isMasque -> S.masqueProfile
            isWg -> S.wgProfile
            else -> S.v2rayProfile
        }

        if (builtIn) {
            // Built-in Cyber6 configs: only name, server address
            // and port are visible — nothing else, not editable.
            builtInSection(p)
        } else if (isMasque) {
            masqueSections(p)
        } else if (!isWg) {
            // V2Ray family: parsed link fields, NO scanner card.
            val v2Sections = v2raySections(p)
            if (v2Sections.isEmpty()) {
                // Unparseable link: still offer the rename row.
                contentBox.addView(sectionCard(S.secProfile,
                    listOfNotNull(
                        Row(S.rowName, p.name, false, rename = true),
                        fragmentRow(p)
                    )))
                // v1.6.0: a HY2/TUIC raw link carries its
                // password in the userinfo — never render it.
                val rows = listOf(
                    Row(
                        S.secConfig,
                        if (p.badge in ProfileBadges.SINGBOX_V2RAY) S.hidden
                        else p.raw.trim(),
                        false
                    )
                )
                contentBox.addView(sectionCard(S.secConfig, rows))
            } else {
                v2Sections.forEachIndexed { i, (title, rows) ->
                    val shown = if (i == 0) {
                        rows + listOfNotNull(fragmentRow(p))
                    } else rows
                    if (shown.isNotEmpty()) contentBox.addView(sectionCard(title, shown))
                }
            }
            // v1.2.9: the Xray engine's durable last-failure
            // record (XrayBridge) — the MASQUE card below, for
            // profiles whose last session ran (and failed) on
            // the Xray engine. v1.6.0: HY2/TUIC never run on
            // Xray, so they never get this card.
            if (p.badge in ProfileBadges.XRAY_ONLY) addXrayFailureCard(p)
        } else {

        // v0.9.10: a Profile section with the tappable Name row,
        // exactly like the V2Ray page — shown even when the config
        // itself is unparseable, so rename is always reachable.
        contentBox.addView(sectionCard(S.secProfile,
            listOf(Row(S.rowName, p.name, false, rename = true))))

        val sections = parseSections(p.raw)
        val iface = sections["interface"]
        val peer = sections["peer"]

        if (iface == null && peer == null) {
            // Unparseable config: show the raw text in one card.
            val rows = listOf(Row(S.secConfig, p.raw.trim(), false))
            contentBox.addView(sectionCard(S.secConfig, rows))
        } else {
            val awgKeys = listOf("jc", "jmin", "jmax", "s1", "s2", "s3", "s4",
                "h1", "h2", "h3", "h4", "i1", "i2", "i3", "i4", "i5")
            iface?.let { m ->
                val rows = mutableListOf<Row>()
                m["address"]?.let { rows.add(Row(S.rowAddress, it, true)) }
                m["dns"]?.let { rows.add(Row(S.rowDns, it, true)) }
                m["mtu"]?.let { rows.add(Row("MTU", it, false)) }
                m["listenport"]?.let { rows.add(Row(S.rowListenPort, it, false)) }
                m["privatekey"]?.let {
                    rows.add(Row(S.rowPrivateKey, maskKey(it), false))
                }
                if (rows.isNotEmpty()) contentBox.addView(sectionCard(S.secInterface, rows))

                val awgRows = awgKeys.filter { m.containsKey(it) }
                    .map { Row(it.uppercase(), m[it]!!, true) }
                if (awgRows.isNotEmpty())
                    contentBox.addView(sectionCard(S.secAmnezia, awgRows))
            }
            peer?.let { m ->
                val rows = mutableListOf<Row>()
                m["endpoint"]?.let { rows.add(Row(S.rowEndpoint, it, true)) }
                m["allowedips"]?.let { rows.add(Row(S.rowAllowedIps, it, true)) }
                m["publickey"]?.let { rows.add(Row(S.rowPublicKey, it, true)) }
                m["presharedkey"]?.let { rows.add(Row(S.rowPresharedKey, maskKey(it), false)) }
                m["persistentkeepalive"]?.let { rows.add(Row(S.rowKeepalive, it, false)) }
                if (rows.isNotEmpty()) contentBox.addView(sectionCard(S.secPeer, rows))
            }
        }

        } // end WireGuard-family branch

        // --- action: select this profile (all families) ---
        // v0.9.4: selection is per family — write only THIS profile's
        // family key; the other families' selections are untouched.
        // v1.1: MASQUE is the third family (SEL_KEY_MASQUE).
        val selectBtn = Button(this).apply {
            text = S.useThisProfile
            Ui.styleOutline(this, this@ProfileDetailActivity)
            setOnClickListener {
                val key = when {
                    isMasque -> MainActivity.SEL_KEY_MASQUE
                    isWg -> MainActivity.SEL_KEY_WG
                    else -> MainActivity.SEL_KEY_V2RAY
                }
                getSharedPreferences("ui", Context.MODE_PRIVATE).edit()
                    .putLong(key, profileId).apply()
                Toast.makeText(this@ProfileDetailActivity,
                    S.selectedToast,
                    Toast.LENGTH_LONG).show()
                finish()
            }
        }
        contentBox.addView(selectBtn, LinearLayout.LayoutParams(-1, dp(50)).apply {
            topMargin = dp(18)
        })

        // --- action: export this config (v1.7.0, all families;
        // never for built-in Cyber6 configs) ---
        if (!builtIn) {
            val exportBtn = Button(this).apply {
                text = S.exportConfig
                Ui.styleOutline(this, this@ProfileDetailActivity)
                setOnClickListener {
                    val current = ProfileStore.load(this@ProfileDetailActivity)
                        .firstOrNull { it.id == profileId } ?: p
                    ConfigExport.forProfile(current)?.let { payload ->
                        ConfigExportUi.show(
                            this@ProfileDetailActivity, payload
                        ) { saveExportFile(it) }
                    }
                }
            }
            contentBox.addView(exportBtn, LinearLayout.LayoutParams(-1, dp(50)).apply {
                topMargin = dp(10)
            })
        }

        // --- action: delete this config (all families) ---
        val deleteBtn = Button(this).apply {
            text = S.deleteConfig
            Ui.styleOutline(this, this@ProfileDetailActivity)
            setTextColor(Ui.STATE_RED)
            setOnClickListener { confirmDelete(p) }
        }
        contentBox.addView(deleteBtn, LinearLayout.LayoutParams(-1, dp(50)).apply {
            topMargin = dp(10)
        })

        // --- MASQUE scanner card (v1.1): MASQUE profiles get
        // their own scanner (real MASQUE handshake probes), opened
        // from here exactly like the WG one. ---
        if (isMasque) {
            val mWrap = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(16), 0, 0)
            }
            mWrap.addView(Ui.sectionLabel(this, S.secScanner))
            val mCard = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = Ui.cardBg(this@ProfileDetailActivity)
                setPadding(dp(14), dp(12), dp(14), dp(14))
            }
            mCard.addView(TextView(this).apply {
                text = S.masqueScannerCardDesc
                textSize = 12.5f
                setTextColor(Ui.TEXT_SECONDARY)
            })
            val mBtn = Button(this).apply {
                text = S.openMasqueEndpointScanner
                Ui.stylePrimary(this, this@ProfileDetailActivity)
                setOnClickListener {
                    startActivity(Intent(this@ProfileDetailActivity, MasqueScannerActivity::class.java)
                        .putExtra(MasqueScannerActivity.EXTRA_PROFILE_ID, profileId)
                        .putExtra(
                            MasqueScannerActivity.EXTRA_MODE,
                            MasqueScannerActivity.MODE_ENDPOINT
                        ))
                }
            }
            mCard.addView(mBtn, LinearLayout.LayoutParams(-1, dp(50)).apply {
                topMargin = dp(12)
            })
            val sniBtn = Button(this).apply {
                text = S.openMasqueSniScanner
                Ui.stylePrimary(this, this@ProfileDetailActivity)
                setOnClickListener {
                    startActivity(Intent(this@ProfileDetailActivity, MasqueScannerActivity::class.java)
                        .putExtra(MasqueScannerActivity.EXTRA_PROFILE_ID, profileId)
                        .putExtra(
                            MasqueScannerActivity.EXTRA_MODE,
                            MasqueScannerActivity.MODE_SNI
                        ))
                }
            }
            mCard.addView(sniBtn, LinearLayout.LayoutParams(-1, dp(50)).apply {
                topMargin = dp(10)
            })
            mWrap.addView(mCard, LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = dp(6)
            })
            contentBox.addView(mWrap)
            return
        }

        // --- scanner card: WireGuard ONLY — the scanner lives HERE,
        // inside the WG profile page (never on a V2Ray detail page) ---
        if (!isWg) return
        val scannerWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(16), 0, 0)
        }
        scannerWrap.addView(Ui.sectionLabel(this, S.secScanner))
        val scannerCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.cardBg(this@ProfileDetailActivity)
            setPadding(dp(14), dp(12), dp(14), dp(14))
        }
        scannerCard.addView(TextView(this).apply {
            text = S.scannerCardDesc
            textSize = 12.5f
            setTextColor(Ui.TEXT_SECONDARY)
        })
        val scanBtn = Button(this).apply {
            text = S.openScanner
            Ui.stylePrimary(this, this@ProfileDetailActivity)
            setOnClickListener {
                startActivity(Intent(this@ProfileDetailActivity, ScannerActivity::class.java)
                    .putExtra(ScannerActivity.EXTRA_PROFILE_ID, profileId))
            }
        }
        scannerCard.addView(scanBtn, LinearLayout.LayoutParams(-1, dp(50)).apply {
            topMargin = dp(12)
        })
        scannerWrap.addView(scannerCard, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(6)
        })
        contentBox.addView(scannerWrap)
    }

    /** Built-in Cyber6 profile: name / server / port only. */
    private fun builtInSection(p: Profile) {
        val rows = mutableListOf(Row(S.rowName, p.name, false))
        val (server, port) = serverPort(p)
        if (!server.isNullOrBlank()) rows.add(Row(S.rowServer, server, false))
        if (!port.isNullOrBlank()) rows.add(Row(S.rowPort, port, false))
        contentBox.addView(sectionCard(S.secProfile, rows))
    }

    private fun serverPort(p: Profile): Pair<String?, String?> = try {
        when {
            p.badge == "VMESS" -> {
                var b64 = p.raw.substringAfter("://").substringBefore('#')
                    .substringBefore('?').trim()
                while (b64.length % 4 != 0) b64 += "="
                val j = JSONObject(
                    String(Base64.decode(b64, Base64.DEFAULT), Charsets.UTF_8)
                )
                j.optString("add").trim().ifBlank { null } to
                    j.optString("port").trim().ifBlank { null }
            }
            p.badge in ProfileBadges.SINGBOX_V2RAY -> {
                val info = ConfigBuilder.quicInfo(p.badge, p.raw)
                info?.server to info?.portDisplay
            }
            else -> {
                val u = ConfigBuilder.parseUri(p.raw)
                u.host.ifBlank { null } to
                    (u.port?.toString() ?: u.portSpec.ifBlank { null })
            }
        }
    } catch (_: Exception) {
        null to null
    }

    /**
     * v1.1 — MASQUE sections: the shared Profile card (Name row,
     * rename in place) plus the registration fields parsed from
     * the profile's stored JSON: transport, endpoint, assigned
     * IPs, device id; access token and private key masked like
     * the WG private key (never copyable).
     */
    private fun masqueSections(p: Profile) {
        contentBox.addView(sectionCard(S.secProfile,
            listOf(Row(S.rowName, p.name, false, rename = true))))
        val info = MasqueProfile.parse(p.raw)
        if (info == null) {
            contentBox.addView(sectionCard(S.secConfig,
                listOf(Row(S.secConfig, p.raw.trim(), false))))
            return
        }
        val rows = mutableListOf<Row>()
        rows.add(Row(
            S.rowTransportKind,
            if (info.isH2) "H2 — HTTP/2 CONNECT-IP (TCP ${info.activePort})"
            else "H3 — HTTP/3 QUIC CONNECT-IP (UDP ${info.activePort})",
            false
        ))
        // v1.1.2: the endpoint is ip:port end-to-end (the scanner
        // may have moved it off 443).
        rows.add(Row(S.rowEndpoint, info.activeEndpointPort, true))
        rows.add(Row(S.rowSni, info.effectiveSni, false, editSni = true))
        if (info.ipv4.isNotEmpty()) rows.add(Row(S.rowAssignedV4, info.ipv4, true))
        if (info.ipv6.isNotEmpty()) rows.add(Row(S.rowAssignedV6, info.ipv6, true))
        if (info.deviceId.isNotEmpty()) rows.add(Row(S.rowDeviceId, info.deviceId, true))
        if (info.accessToken.isNotEmpty())
            rows.add(Row(S.rowAccessToken, maskKey(info.accessToken), false))
        if (info.privateKey.isNotEmpty())
            rows.add(Row(S.rowPrivateKey, maskKey(info.privateKey), false))
        if (info.endpointPubKey.isNotEmpty())
            rows.add(Row(S.rowPublicKey, truncate(info.endpointPubKey, 48), true,
                copyValue = info.endpointPubKey))
        contentBox.addView(sectionCard(S.secMasque, rows))
        // v1.1.3: the durable last-failure record (MasqueBridge)
        // for THIS profile — the stage the attempt died at and
        // the core's error, both tap-to-copy, so a failed connect
        // can be reported exactly instead of described from
        // symptoms. Shown only when a failure was recorded for
        // this profile id.
        val failure = MasqueBridge.readLastFailure(this)
        if (failure != null && failure.profileId == p.id) {
            val frows = mutableListOf<Row>()
            if (failure.stage.isNotEmpty())
                frows.add(Row(S.rowFailureStage, failure.stage, true))
            if (failure.error.isNotEmpty())
                frows.add(Row(S.rowFailureError, failure.error, true))
            if (failure.atMillis > 0L)
                frows.add(Row(S.rowFailureTime,
                    java.text.DateFormat.getDateTimeInstance(
                        java.text.DateFormat.SHORT, java.text.DateFormat.MEDIUM
                    ).format(java.util.Date(failure.atMillis)), false))
            if (frows.isNotEmpty())
                contentBox.addView(sectionCard(S.secLastFailure, frows))
        }
    }

    /**
     * v1.2.9: the durable last-failure record (XrayBridge) for
     * THIS profile — the stage the Xray attempt died at and the
     * core's error, both tap-to-copy, so a failed Xray connect
     * can be reported exactly instead of described from symptoms.
     * (The MASQUE twin lives in masqueSections.)
     *
     * v1.3.1: the card is now ALWAYS rendered for V2Ray profiles
     * and also renders the ATTEMPT TRAIL (XrayBridge TRAIL_* +
     * STAGE_* entries for this profile's most recent attempt).
     * The v1.3.0 field failure produced NO failure record (the
     * :xray process died before its first report), so the old
     * conditional card rendered literally nothing and the user
     * "found no error" — the section itself was invisible. Now:
     * a recorded failure shows as before; the trail shows every
     * step the attempt took across both processes; a trail that
     * ends at service_start_issued with no service-side entry
     * gains an explicit Diagnosis row ("the service never
     * reported"); and with neither record nor trail, the card
     * still renders, saying so.
     *
     * v1.3.4: DE-EMPHASISED. The Xray path is field-proven now
     * (v1.3.2), so the card renders ONLY when there is something
     * to diagnose: a last-failure record for this profile, or an
     * attention-worthy trail (XrayBridge.trailNeedsAttention —
     * a failure stage, an ERROR report, or a start the service
     * never answered). A healthy profile's Details shows no
     * diagnostics section at all. The trail/recording machinery
     * itself is untouched — only the rendering is gated.
     */
    private fun addXrayFailureCard(p: Profile) {
        val failure = XrayBridge.readLastFailure(this)
        val hasFailure = failure != null && failure.profileId == p.id
        val profileTrail = XrayBridge.readTrail(this).filter { it.profileId == p.id }
        if (!hasFailure && !XrayBridge.trailNeedsAttention(profileTrail)) return
        val frows = mutableListOf<Row>()
        if (failure != null && failure.profileId == p.id) {
            if (failure.stage.isNotEmpty())
                frows.add(Row(S.rowFailureStage, failure.stage, true))
            if (failure.error.isNotEmpty())
                frows.add(Row(S.rowFailureError, failure.error, true))
            if (failure.atMillis > 0L)
                frows.add(Row(S.rowFailureTime,
                    java.text.DateFormat.getDateTimeInstance(
                        java.text.DateFormat.SHORT, java.text.DateFormat.MEDIUM
                    ).format(java.util.Date(failure.atMillis)), false))
        }
        val trail = profileTrail
        if (trail.isNotEmpty()) {
            val timeFmt = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US)
            for (e in trail) {
                val v = buildString {
                    append(timeFmt.format(java.util.Date(e.atMillis)))
                    if (e.detail.isNotEmpty()) append(" — ").append(e.detail)
                }
                frows.add(Row(e.stage, v, true))
            }
            if (!XrayBridge.trailServiceReported(trail) &&
                trail.any { it.stage == XrayBridge.TRAIL_SERVICE_START_ISSUED }
            ) {
                frows.add(Row(S.rowDiagnosis, S.xrayServiceNeverReported, false))
            }
        }
        // v1.3.2: the captured logcat tail (XrayBridge
        // LOGCAT_FILE), snapshotted by the main process when the
        // attempt ended abnormally (watchdog / ERROR report).
        // A native death in the :xray process — the class the
        // v1.3.1 trail convicted — prints its evidence ONLY to
        // logcat (gomobile "go/Seq" aborts, libc tombstones), so
        // this is where the exact fatal line lives. The visible
        // value is the capture's last lines; tapping copies the
        // FULL capture.
        val logcat = XrayBridge.readLogcat(this)
        if (!logcat.isNullOrBlank()) {
            val tailText = logcat.lines()
                .filter { it.isNotBlank() }
                .takeLast(25)
                .joinToString("\n")
            frows.add(Row(S.rowEngineLogcat, tailText, true, copyValue = logcat))
        }
        // v1.3.4: no placeholder row — the gate above guarantees
        // a failure record or an attention-worthy trail, and if
        // even those produced no rows the section stays absent.
        if (frows.isNotEmpty())
            contentBox.addView(sectionCard(S.secLastFailure, frows))
    }

    private fun maskKey(v: String): String =
        if (v.length > 8) v.take(4) + S.hiddenSuffix() else S.hidden

    // ---------------- V2Ray link fields ----------------

    private fun maskUuid(v: String): String =
        if (v.length > 12) v.take(8) + S.hiddenSuffix() else S.hidden

    private fun truncate(v: String, n: Int): String =
        if (v.length > n) v.take(n) + "…" else v

    /** Only the scheme/appearance/rtt prefix of a VLESS encryption
     *  string — the key material after the third dot is never shown. */
    private fun encryptionPrefix(enc: String): String {
        if (enc.equals("none", ignoreCase = true)) return "none"
        val parts = enc.split('.')
        return if (parts.size > 3) parts.take(3).joinToString(".") + ".…" else enc
    }

    /** Labelled sections for a V2Ray-section profile; empty if the
     *  link cannot be parsed (caller falls back to a raw-text card). */
    private fun v2raySections(p: Profile): List<Pair<String, List<Row>>> {
        return try {
            when {
                p.badge == "VMESS" -> vmessSections(p)
                p.badge in ProfileBadges.SINGBOX_V2RAY -> quicSections(p)
                else -> linkSections(p)
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    /**
     * v1.6.0 HY2/TUIC sections, built from the secret-free
     * [ConfigBuilder.quicInfo]: password and obfs password are
     * shown only as hidden rows; the TUIC UUID is masked with
     * tap-to-copy, like a VLESS UUID.
     */
    private fun quicSections(p: Profile): List<Pair<String, List<Row>>> {
        val info = ConfigBuilder.quicInfo(p.badge, p.raw) ?: return emptyList()
        val profile = mutableListOf<Row>()
        profile.add(Row(S.rowName, p.name, false, rename = true))
        profile.add(Row(S.rowProtocol, p.badge, false))
        profile.add(Row(S.rowServer, info.server, true))
        profile.add(Row(S.rowPort, info.portDisplay, false))
        info.uuid?.let {
            profile.add(Row("UUID", maskUuid(it), true, copyValue = it))
        }
        profile.add(Row(S.rowPassword, S.hidden, false))

        val security = mutableListOf<Row>()
        security.add(Row(S.rowSecurity, "TLS", false))
        info.sni?.let { security.add(Row(S.rowSni, it, true)) }
        if (info.disableSni) security.add(Row(S.rowDisableSni, S.yes, false))
        if (info.insecure) security.add(Row(S.rowInsecure, S.yes, false))
        info.alpn?.let { security.add(Row("ALPN", it, true)) }
        info.obfsType?.let { security.add(Row(S.rowObfs, it, false)) }

        val transport = mutableListOf<Row>()
        transport.add(Row(S.rowTransport, "QUIC", false))
        info.network?.let { transport.add(Row(S.rowNetwork, it, false)) }
        info.upMbps?.let { transport.add(Row(S.rowUpMbps, it, false)) }
        info.downMbps?.let { transport.add(Row(S.rowDownMbps, it, false)) }
        info.congestionControl?.let {
            transport.add(Row(S.rowCongestion, it, false))
        }
        info.udpRelayMode?.let { transport.add(Row(S.rowUdpRelay, it, false)) }
        if (info.udpOverStream) transport.add(Row(S.rowUdpOverStream, S.yes, false))
        if (info.zeroRtt) transport.add(Row(S.rowZeroRtt, S.yes, false))
        info.heartbeat?.let { transport.add(Row(S.rowHeartbeat, it, false)) }

        return listOf(
            S.secProfile to profile,
            S.secSecurity to security,
            S.secTransport to transport
        )
    }

    private fun linkSections(p: Profile): List<Pair<String, List<Row>>> {
        val u = ConfigBuilder.parseUri(p.raw)
        val q = u.params
        fun qv(k: String) = q[k]?.takeIf { it.isNotBlank() }

        val profile = mutableListOf<Row>()
        profile.add(Row(S.rowName, p.name, false, rename = true))
        profile.add(Row(S.rowProtocol, p.badge, false))
        if (u.host.isNotBlank()) profile.add(Row(S.rowServer, u.host, true))
        u.port?.let { profile.add(Row(S.rowPort, it.toString(), false)) }

        val security = mutableListOf<Row>()
        when (p.badge) {
            "VLESS" -> {
                if (u.userinfo.isNotBlank())
                    profile.add(Row("UUID", maskUuid(u.userinfo), true, copyValue = u.userinfo))
                qv("encryption")?.let {
                    security.add(Row(S.rowEncryption, encryptionPrefix(it), false))
                }
                qv("flow")?.let { security.add(Row(S.rowFlow, it, true)) }
            }
            "TROJAN" -> {
                if (u.userinfo.isNotBlank())
                    profile.add(Row(S.rowPassword, S.hidden, false))
            }
            "SS" -> {
                if (u.userinfo.isNotBlank()) {
                    val (method, _) = ssCredentials(u.userinfo)
                    if (!method.isNullOrBlank())
                        profile.add(Row(S.rowMethod, method, true))
                    profile.add(Row(S.rowPassword, S.hidden, false))
                }
                qv("plugin")?.let { profile.add(Row(S.rowPlugin, it, true)) }
            }
        }
        if (p.badge == "VLESS" || p.badge == "TROJAN") {
            val secValue = qv("security")
                ?: if (p.badge == "TROJAN") "tls (default)" else "none"
            security.add(0, Row(S.rowSecurity, secValue, false))
            (qv("sni") ?: qv("peer"))?.let { security.add(Row(S.rowSni, it, true)) }
            qv("fp")?.let { security.add(Row(S.rowFingerprint, it, false)) }
            qv("alpn")?.let { security.add(Row("ALPN", it, true)) }
            qv("pbk")?.let {
                security.add(Row(S.rowRealityPbk, truncate(it, 12), true, copyValue = it))
            }
            qv("sid")?.let { security.add(Row(S.rowRealitySid, it, true)) }
            qv("spx")?.let { security.add(Row(S.rowRealitySpx, it, true)) }
        }

        val transport = mutableListOf<Row>()
        if (p.badge == "VLESS" || p.badge == "TROJAN") {
            transport.add(Row(S.rowTransport, qv("type") ?: "tcp", false))
            qv("host")?.let { transport.add(Row(S.rowHost, it, true)) }
            qv("path")?.let { transport.add(Row(S.rowPath, it, true)) }
            qv("servicename")?.let { transport.add(Row(S.rowServiceName, it, true)) }
            qv("headertype")?.let { transport.add(Row(S.rowHeaderType, it, false)) }
            qv("mode")?.let { transport.add(Row(S.rowMode, it, false)) }
        }
        return listOf(
            S.secProfile to profile,
            S.secSecurity to security,
            S.secTransport to transport
        )
    }

    private fun vmessSections(p: Profile): List<Pair<String, List<Row>>> {
        var b64 = p.raw.substringAfter("://").substringBefore('#')
            .substringBefore('?').trim()
        while (b64.length % 4 != 0) b64 += "="
        val j = JSONObject(String(Base64.decode(b64, Base64.DEFAULT), Charsets.UTF_8))
        fun s(k: String) = j.optString(k).trim()

        val profile = mutableListOf<Row>()
        profile.add(Row(S.rowName, p.name, false, rename = true))
        profile.add(Row(S.rowProtocol, "VMESS", false))
        if (s("add").isNotBlank()) profile.add(Row(S.rowServer, s("add"), true))
        if (s("port").isNotBlank()) profile.add(Row(S.rowPort, s("port"), false))
        if (s("id").isNotBlank())
            profile.add(Row("UUID", maskUuid(s("id")), true, copyValue = s("id")))

        val security = mutableListOf<Row>()
        security.add(Row(S.rowCipher, s("scy").ifBlank { "auto" }, false))
        val tls = s("tls")
        security.add(Row(S.rowSecurity, if (tls.isBlank()) "none" else tls.uppercase(), false))
        if (s("sni").isNotBlank()) security.add(Row(S.rowSni, s("sni"), true))
        if (s("fp").isNotBlank()) security.add(Row(S.rowFingerprint, s("fp"), false))
        if (s("alpn").isNotBlank()) security.add(Row("ALPN", s("alpn"), true))

        val transport = mutableListOf<Row>()
        transport.add(Row(S.rowTransport, s("net").ifBlank { "tcp" }, false))
        if (s("type").isNotBlank() && s("type") != "none")
            transport.add(Row(S.rowHeaderType, s("type"), false))
        if (s("host").isNotBlank()) transport.add(Row(S.rowHost, s("host"), true))
        if (s("path").isNotBlank()) transport.add(Row(S.rowPath, s("path"), true))

        return listOf(
            S.secProfile to profile,
            S.secSecurity to security,
            S.secTransport to transport
        )
    }

    /** SS userinfo is "method:password", possibly base64 (SIP002). */
    private fun ssCredentials(userinfo: String): Pair<String?, String?> {
        val plain = if (userinfo.contains(':')) userinfo else try {
            String(
                Base64.decode(userinfo, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING),
                Charsets.UTF_8
            )
        } catch (_: Exception) {
            userinfo
        }
        return if (plain.contains(':'))
            plain.substringBefore(':') to plain.substringAfter(':')
        else null to null
    }

    /** Ordered key=value maps per [Interface] / [Peer] section. */
    private fun parseSections(raw: String): Map<String, LinkedHashMap<String, String>> {
        val sections = mutableMapOf<String, LinkedHashMap<String, String>>()
        var current: LinkedHashMap<String, String>? = null
        for (rawLine in raw.lines()) {
            val line = rawLine.trim()
            when {
                line.equals("[Interface]", true) ->
                    current = sections.getOrPut("interface") { linkedMapOf() }
                line.equals("[Peer]", true) ->
                    current = sections.getOrPut("peer") { linkedMapOf() }
                line.contains('=') && current != null -> {
                    val k = line.substringBefore('=').trim().lowercase()
                    val v = line.substringAfter('=').trim()
                    current[k] = v
                }
            }
        }
        return sections
    }

    // ---------------- export file (v1.7.0) ----------------

    /** Save a WireGuard .conf / MASQUE .json via SAF create-document. */
    private fun confirmDelete(profile: Profile) {
        val dialog = CyberDialog.builder(this)
            .setTitle(S.deleteProfileTitle)
            .setMessage(profile.name)
            .setPositiveButton(S.delete) { _, _ ->
                val profiles = ProfileStore.load(this)
                profiles.removeAll { it.id == profile.id }
                ProfileStore.save(this, profiles)
                Toast.makeText(
                    this, S.profileDeleted(profile.name), Toast.LENGTH_LONG
                ).show()
                finish()
            }
            .setNegativeButton(S.cancel, null)
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(Ui.STATE_RED)
    }

    private fun saveExportFile(payload: ExportPayload) {
        if (payload.fileName == null || payload.mimeType == null) return
        pendingExport = payload
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = payload.mimeType
            putExtra(Intent.EXTRA_TITLE, payload.fileName)
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQ_EXPORT_FILE)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_EXPORT_FILE) return
        val payload = pendingExport
        pendingExport = null
        if (resultCode != RESULT_OK || payload == null) return
        val uri: Uri = data?.data ?: return
        try {
            val stream = contentResolver.openOutputStream(uri)
                ?: throw IllegalStateException("no output stream")
            stream.use { it.write(payload.text.toByteArray(Charsets.UTF_8)) }
            Toast.makeText(this, S.exportFileSaved, Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(
                this, S.exportFileFailed(e.message), Toast.LENGTH_LONG
            ).show()
        }
    }

    companion object {
        const val EXTRA_ID = "profile_id"
        private const val REQ_EXPORT_FILE = 2001
    }
}
