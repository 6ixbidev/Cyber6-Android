package com.cyber6.client

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * v1.9.1 — one Cyber6 look for every dialog/menu (user
 * report: the framework AlertDialog was a plain grey box
 * that clashed with the neon UI).
 *
 * [builder] returns a Builder whose show() styles the
 * dialog shell: lifted card surface, rounded corners,
 * neon-tinted hairline, themed title/message/buttons.
 * [showMenu] renders item menus (language, sort,
 * subscription actions, backup…) as custom neon rows
 * instead of the framework list.
 */
object CyberDialog {

    fun builder(ctx: Context): AlertDialog.Builder =
        object : AlertDialog.Builder(ctx) {
            override fun show(): AlertDialog {
                val dialog = super.show()
                style(dialog)
                return dialog
            }
        }

    fun style(dialog: AlertDialog) {
        val ctx = dialog.context
        dialog.window?.apply {
            setBackgroundDrawable(
                GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = Ui.dp(ctx, 22).toFloat()
                    setColor(Ui.CARD)
                    setStroke(Ui.dp(ctx, 1), Ui.CARD_BORDER)
                }
            )
            setDimAmount(0.72f)
        }
        dialog.findViewById<TextView>(android.R.id.title)?.apply {
            setTextColor(Ui.TEXT)
            textSize = 17f
            setTypeface(typeface, Typeface.BOLD)
        }
        dialog.findViewById<TextView>(android.R.id.message)?.apply {
            setTextColor(Ui.TEXT_SECONDARY)
            textSize = 14f
            setLineSpacing(0f, 1.25f)
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.apply {
            setTextColor(Ui.NEON)
            setTypeface(typeface, Typeface.BOLD)
            isAllCaps = false
        }
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.apply {
            setTextColor(Ui.TEXT_SECONDARY)
            isAllCaps = false
        }
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.apply {
            setTextColor(Ui.TEXT_SECONDARY)
            isAllCaps = false
        }
        dialog.listView?.apply {
            divider = ColorDrawable(Ui.CARD_BORDER)
            dividerHeight = Ui.dp(ctx, 1)
            selector = Ui.pressBg()
        }
    }

    /**
     * Item menu with Cyber6 rows. [checkedIndex] shows a neon
     * check, [destructiveIndex] renders that row red.
     */
    fun showMenu(
        ctx: Context,
        title: String,
        items: List<String>,
        checkedIndex: Int = -1,
        destructiveIndex: Int = -1,
        onPick: (Int) -> Unit
    ) {
        lateinit var dialog: AlertDialog
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(ctx, 10), Ui.dp(ctx, 16), Ui.dp(ctx, 10), Ui.dp(ctx, 10))
        }
        // Title with neon accent bar.
        val titleRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Ui.dp(ctx, 10), 0, Ui.dp(ctx, 10), Ui.dp(ctx, 12))
        }
        titleRow.addView(View(ctx).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = Ui.dp(ctx, 2).toFloat()
                setColor(Ui.NEON)
            }
        }, LinearLayout.LayoutParams(Ui.dp(ctx, 4), Ui.dp(ctx, 22)))
        titleRow.addView(TextView(ctx).apply {
            text = title
            textSize = 17f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Ui.TEXT)
            setPadding(Ui.dp(ctx, 10), 0, 0, 0)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        box.addView(titleRow)
        box.addView(View(ctx).apply { setBackgroundColor(Ui.CARD_BORDER) },
            LinearLayout.LayoutParams(-1, Ui.dp(ctx, 1)).apply {
                setMargins(Ui.dp(ctx, 10), 0, Ui.dp(ctx, 10), Ui.dp(ctx, 6))
            })

        items.forEachIndexed { index, label ->
            val destructive = index == destructiveIndex
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(Ui.dp(ctx, 12), Ui.dp(ctx, 13), Ui.dp(ctx, 12), Ui.dp(ctx, 13))
                isClickable = true
                background = Ui.cardBgState(ctx, selected = index == checkedIndex, radiusDp = 14)
                setOnClickListener {
                    dialog.dismiss()
                    onPick(index)
                }
            }
            row.addView(TextView(ctx).apply {
                text = label
                textSize = 15f
                setTextColor(
                    when {
                        destructive -> Ui.STATE_RED
                        index == checkedIndex -> Ui.NEON
                        else -> Ui.TEXT
                    }
                )
                if (index == checkedIndex) setTypeface(typeface, Typeface.BOLD)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(TextView(ctx).apply {
                text = if (index == checkedIndex) "✓" else "›"
                textSize = 16f
                setTextColor(if (destructive) Ui.STATE_RED else Ui.TEXT_MUTED)
            })
            box.addView(row, LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = Ui.dp(ctx, 4)
            })
        }

        val scroll = ScrollView(ctx).apply { addView(box) }
        dialog = builder(ctx).setView(scroll).show()
        dialog.window?.setLayout(
            (ctx.resources.displayMetrics.widthPixels * 0.88f).toInt(),
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }
}
