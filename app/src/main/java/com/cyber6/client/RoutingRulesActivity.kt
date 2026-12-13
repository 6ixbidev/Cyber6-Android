package com.cyber6.client

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * Cyber6 v1.7.0 — custom routing rules page (ROADMAP item 7,
 * drawer item «قوانین روتینگ»).
 *
 * One ordered direct/proxy/block rule list above the Iran-mode
 * preset (see [CustomRouting] for the exact semantics and the
 * MASQUE limitation, which this page states plainly). Edits
 * persist immediately through [FeatureStore] and apply on the
 * next connect, like Iran mode.
 */
class RoutingRulesActivity : Activity() {

    private lateinit var contentBox: LinearLayout
    private var settings: CustomRoutingSettings = CustomRoutingSettings()

    override fun onCreate(savedInstanceState: Bundle?) {
        AppSettings.applyTo(this)
        super.onCreate(savedInstanceState)
        settings = FeatureStore.customRouting(this)
        buildUi()
        refresh()
    }

    private fun dp(v: Int) = Ui.dp(this, v)

    private fun buildUi() {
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
        val backBtn = GlyphView(this, GlyphView.BACK).apply {
            color = Ui.TEXT
            isClickable = true
            background = Ui.pressBg()
            setOnClickListener { finish() }
        }
        toolbar.addView(backBtn, LinearLayout.LayoutParams(dp(44), dp(44)))
        toolbar.addView(TextView(this).apply {
            text = S.routingRules
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Ui.TEXT)
            setPadding(dp(6), 0, 0, 0)
        })
        root.addView(toolbar, LinearLayout.LayoutParams(-1, dp(54)))
        root.addView(
            View(this).apply { setBackgroundColor(Ui.CARD_BORDER) },
            LinearLayout.LayoutParams(-1, dp(1))
        )

        val scroll = ScrollView(this)
        contentBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(20))
        }
        scroll.addView(contentBox)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        AppSettings.styleWindow(this, root)
    }

    private fun save() {
        FeatureStore.setCustomRouting(this, settings)
        refresh()
    }

    private fun refresh() {
        contentBox.removeAllViews()

        contentBox.addView(TextView(this).apply {
            text = S.routingIntro
            textSize = 13f
            setTextColor(Ui.TEXT_SECONDARY)
        })
        contentBox.addView(TextView(this).apply {
            text = S.routingMasqueNote
            textSize = 12.5f
            setTextColor(Ui.WARNING)
            setPadding(0, dp(8), 0, 0)
        })

        // Master toggle card.
        val toggleCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = Ui.cardBg(this@RoutingRulesActivity, settings.enabled)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            isClickable = true
            setOnClickListener {
                settings = settings.copy(enabled = !settings.enabled)
                save()
            }
        }
        toggleCard.addView(TextView(this).apply {
            text = S.routingEnabled
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Ui.TEXT)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        toggleCard.addView(TextView(this).apply {
            text = if (settings.enabled) {
                S.onWord + " · " + S.routingCount(settings.activeRules.size)
            } else {
                S.offWord
            }
            textSize = 13.5f
            setTextColor(if (settings.enabled) Ui.NEON else Ui.TEXT_MUTED)
        })
        contentBox.addView(
            toggleCard,
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) }
        )

        if (settings.rules.isEmpty()) {
            contentBox.addView(TextView(this).apply {
                text = S.routingNoRules
                textSize = 13.5f
                setTextColor(Ui.TEXT_MUTED)
                gravity = Gravity.CENTER
                setPadding(dp(12), dp(28), dp(12), dp(8))
            })
        } else {
            settings.rules.forEachIndexed { index, rule ->
                contentBox.addView(ruleCard(index, rule))
            }
        }

        val addBtn = Button(this).apply {
            text = S.routingAddRule
            Ui.stylePrimary(this, this@RoutingRulesActivity)
            isEnabled = settings.rules.size < CustomRouting.MAX_RULES
            setOnClickListener { showEditor(null) }
        }
        contentBox.addView(
            addBtn,
            LinearLayout.LayoutParams(-1, dp(50)).apply { topMargin = dp(18) }
        )
    }

    private fun actionLabel(action: RoutingAction): String = when (action) {
        RoutingAction.DIRECT -> S.routingActionDirect
        RoutingAction.PROXY -> S.routingActionProxy
        RoutingAction.BLOCK -> S.routingActionBlock
    }

    private fun actionColor(action: RoutingAction): Int = when (action) {
        RoutingAction.DIRECT -> Ui.TURQ
        RoutingAction.PROXY -> Ui.NEON
        RoutingAction.BLOCK -> Ui.STATE_RED
    }

    private fun actionHint(action: RoutingAction): String = when (action) {
        RoutingAction.DIRECT -> S.routingActionDirectHint
        RoutingAction.PROXY -> S.routingActionProxyHint
        RoutingAction.BLOCK -> S.routingActionBlockHint
    }

    private fun ruleCard(index: Int, rule: CustomRoutingRule): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.cardBg(
                this@RoutingRulesActivity,
                settings.enabled && rule.enabled
            )
            setPadding(dp(16), dp(12), dp(16), dp(10))
            alpha = if (rule.enabled) 1f else 0.55f
        }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(TextView(this).apply {
            text = "${index + 1}. " + actionLabel(rule.action)
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(actionColor(rule.action))
        }, LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(TextView(this).apply {
            text = S.routingRuleSummary(rule.domains.size, rule.ips.size)
            textSize = 12f
            setTextColor(Ui.TEXT_MUTED)
        })
        card.addView(head)

        val entries = (rule.domains + rule.ips)
        if (entries.isNotEmpty()) {
            card.addView(TextView(this).apply {
                text = entries.take(8).joinToString("\n") +
                    if (entries.size > 8) "\n…" else ""
                textSize = 12.5f
                typeface = Typeface.MONOSPACE
                setTextColor(Ui.TEXT_SECONDARY)
                setPadding(0, dp(8), 0, 0)
            })
        }

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, 0)
        }
        fun actionButton(label: String, enabled: Boolean = true, onClick: () -> Unit) {
            actions.addView(TextView(this).apply {
                text = label
                textSize = 13f
                setTextColor(if (enabled) Ui.NEON else Ui.TEXT_MUTED)
                setPadding(dp(7), dp(8), dp(7), dp(8))
                isClickable = enabled
                background = Ui.pressBg()
                setOnClickListener { if (enabled) onClick() }
            })
        }
        actionButton(if (rule.enabled) S.onWord else S.offWord) {
            updateRule(index, rule.copy(enabled = !rule.enabled))
        }
        actionButton(S.routingEdit) { showEditor(index) }
        actionButton(S.routingMoveUp, index > 0) { moveRule(index, -1) }
        actionButton(
            S.routingMoveDown,
            index < settings.rules.lastIndex
        ) { moveRule(index, 1) }
        actionButton(S.routingDelete) {
            settings = settings.copy(
                rules = settings.rules.filterIndexed { i, _ -> i != index }
            )
            save()
        }
        card.addView(actions)

        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(12), 0, 0)
            addView(card)
        }
    }

    private fun updateRule(index: Int, rule: CustomRoutingRule) {
        settings = settings.copy(
            rules = settings.rules.mapIndexed { i, r -> if (i == index) rule else r }
        )
        save()
    }

    private fun moveRule(index: Int, delta: Int) {
        val target = index + delta
        if (target !in settings.rules.indices) return
        val rules = settings.rules.toMutableList()
        val rule = rules.removeAt(index)
        rules.add(target, rule)
        settings = settings.copy(rules = rules)
        save()
    }

    /** Add ([index] null) or edit one rule. */
    private fun showEditor(index: Int?) {
        val existing = index?.let { settings.rules[it] }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(4))
        }

        val initialAction = existing?.action ?: RoutingAction.DIRECT
        val actionGroup = RadioGroup(this).apply {
            orientation = RadioGroup.HORIZONTAL
        }
        val actionButtons = RoutingAction.values().map { action ->
            RadioButton(this).apply {
                // Programmatic RadioButtons otherwise all keep
                // NO_ID (-1), so RadioGroup cannot track which
                // one is checked and selection stays on Direct.
                id = View.generateViewId()
                text = actionLabel(action)
                setTextColor(Ui.TEXT)
                Ui.styleRadio(this)
                tag = action
            }.also { actionGroup.addView(it) }
        }
        box.addView(actionGroup)

        // v1.7.1: plain-language hint for the selected action,
        // updated as the radio selection changes.
        val actionHintView = TextView(this).apply {
            text = actionHint(initialAction)
            textSize = 12.5f
            setTextColor(Ui.TEXT_SECONDARY)
            setPadding(0, dp(6), 0, 0)
        }
        box.addView(actionHintView)
        actionGroup.setOnCheckedChangeListener { group, checkedId ->
            val action = group.findViewById<RadioButton>(checkedId)
                ?.tag as? RoutingAction
            if (action != null) actionHintView.text = actionHint(action)
        }
        actionGroup.check(
            actionButtons.first { it.tag == initialAction }.id
        )

        fun field(label: String, hint: String, value: String): EditText {
            box.addView(TextView(this).apply {
                text = label
                textSize = 12.5f
                setTextColor(Ui.TEXT_SECONDARY)
                setPadding(0, dp(14), 0, dp(6))
            })
            val input = EditText(this).apply {
                setText(value)
                this.hint = hint
                inputType = InputType.TYPE_CLASS_TEXT or
                    InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                    InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                minLines = 2
                gravity = Gravity.TOP
                Ui.styleInput(this, this@RoutingRulesActivity)
            }
            box.addView(input)
            return input
        }

        val domainsInput = field(
            S.routingDomainsLabel,
            S.routingDomainsHint,
            existing?.domains?.joinToString("\n").orEmpty()
        )
        val ipsInput = field(
            S.routingIpsLabel,
            S.routingIpsHint,
            existing?.ips?.joinToString("\n").orEmpty()
        )
        val enabledBox = CheckBox(this).apply {
            text = S.routingRuleEnabled
            setTextColor(Ui.TEXT)
            isChecked = existing?.enabled ?: true
            setPadding(0, dp(12), 0, 0)
        }
        box.addView(enabledBox)

        val scroll = ScrollView(this).apply { addView(box) }
        val dialog = CyberDialog.builder(this)
            .setTitle(if (existing == null) S.routingAddRule else S.routingEditRule)
            .setView(scroll)
            .setPositiveButton(S.save, null)
            .setNegativeButton(S.cancel, null)
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val domains = CustomRouting.parseDomains(domainsInput.text.toString())
            val ips = CustomRouting.parseIps(ipsInput.text.toString())
            val invalid = domains.invalid + ips.invalid
            when {
                invalid.isNotEmpty() -> Toast.makeText(
                    this,
                    S.routingInvalidEntries(invalid.joinToString(", ")),
                    Toast.LENGTH_LONG
                ).show()
                domains.valid.isEmpty() && ips.valid.isEmpty() -> Toast.makeText(
                    this, S.routingEmptyRule, Toast.LENGTH_LONG
                ).show()
                domains.valid.size + ips.valid.size >
                    CustomRouting.MAX_ENTRIES_PER_RULE ||
                    settings.rules.filterIndexed { i, _ -> i != index }
                        .sumOf { it.domains.size + it.ips.size } +
                    domains.valid.size + ips.valid.size >
                    CustomRouting.MAX_TOTAL_ENTRIES -> Toast.makeText(
                    this, S.routingTooManyEntries, Toast.LENGTH_LONG
                ).show()
                else -> {
                    val action = actionButtons
                        .firstOrNull { it.isChecked }?.tag as? RoutingAction
                        ?: RoutingAction.DIRECT
                    val rule = CustomRoutingRule(
                        id = existing?.id ?: System.nanoTime(),
                        enabled = enabledBox.isChecked,
                        action = action,
                        domains = domains.valid,
                        ips = ips.valid
                    )
                    settings = if (index == null) {
                        settings.copy(
                            enabled = true,
                            rules = settings.rules + rule
                        )
                    } else {
                        settings.copy(
                            rules = settings.rules.mapIndexed { i, r ->
                                if (i == index) rule else r
                            }
                        )
                    }
                    save()
                    dialog.dismiss()
                }
            }
        }
    }
}
