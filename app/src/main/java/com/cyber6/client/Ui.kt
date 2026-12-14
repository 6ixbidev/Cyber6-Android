package com.cyber6.client

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.StateListDrawable
import android.widget.Button
import android.widget.EditText
import android.widget.RadioButton
import android.widget.TextView

/**
 * Cyber6 theme — Happ-style neon, in two user-selectable themes
 * (v0.8): DARK (deep navy-black background) and LIGHT (soft
 * blue-grey background, revised 2026-12-09 after the user found
 * pure white too stark). The neon
 * light-blue accent lives in both; on white it deepens slightly so
 * text and strokes stay legible.
 *
 * All colours are computed properties of the active palette
 * ([light] is synced from [AppSettings] by every activity before
 * it builds its UI), so every screen — home, lists, detail,
 * scanner, per-app, dialogs — follows the same theme. Toggling
 * the theme recreates the activity, which re-reads these values.
 *
 * State colours for the connect hero (user, 2026-12-03): BLUE
 * (the neon accent) = idle/disconnected, GREEN = connected, RED =
 * a failed connect attempt, or a connected/selected config whose
 * real ping failed (the "-1" case).
 */
object Ui {
    /** false = dark theme (default), true = light theme. */
    @Volatile var light: Boolean = false

    // ---- page / surfaces ----
    /** Page background: deep navy-black / soft blue-grey. */
    val BG: Int get() = if (light) Color.parseColor("#E6EDF4") else Color.parseColor("#030B16")
    /** Bars (top bar / bottom nav): same background as the page. */
    val BG_PURE: Int get() = BG
    // v1.3.4: in the dark theme the card surface is a lifted
    // very-dark blue-black (#0A0F14 family) floating on the pure
    // black page, edged by a neon-tinted hairline (CARD_BORDER);
    // in the light theme cards keep their pale fill and gain
    // soft elevation shadows instead (see applyCardShadow).
    val CARD: Int get() = if (light) Color.parseColor("#F7FAFC") else Color.parseColor("#071627")
    val CARD_PRESSED: Int get() = if (light) Color.parseColor("#DCEAF3") else Color.parseColor("#0B2138")
    val CARD_BORDER: Int get() = if (light) Color.parseColor("#B7CCDC") else Color.parseColor("#174A73")

    // ---- neon accent ----
    val NEON: Int get() = if (light) Color.parseColor("#0077B6") else Color.parseColor("#159BFF")
    val NEON_SOFT: Int get() = if (light) Color.parseColor("#0096C7") else Color.parseColor("#62C7FF")
    val NEON_GLOW: Int get() = if (light) Color.parseColor("#330077B6") else Color.parseColor("#33159BFF")
    val NEON_TINT: Int get() = if (light) Color.parseColor("#1F0077B6") else Color.parseColor("#14159BFF")
    /** v1.3.4: the turquoise end of the connect ring's gradient. */
    val TURQ: Int get() = if (light) Color.parseColor("#008F7A") else Color.parseColor("#2477FF")

    // ---- state colours (connect hero) ----
    val STATE_GREEN: Int get() = if (light) Color.parseColor("#14804A") else Color.parseColor("#34D17B")
    val STATE_GREEN_SOFT: Int get() = Color.parseColor("#3DA56B")
    val STATE_PURPLE: Int get() = if (light) Color.parseColor("#9333EA") else Color.parseColor("#A855F7")
    val STATE_RED: Int get() = if (light) Color.parseColor("#D64545") else Color.parseColor("#EF7D7D")
    val STATE_YELLOW: Int get() = if (light) Color.parseColor("#B45309") else Color.parseColor("#FACC15")
    /** v3.0.6: orange Scanning state (WG/MASQUE rescan). */
    val STATE_ORANGE: Int get() = if (light) Color.parseColor("#E85D04") else Color.parseColor("#FF7A1A")

    // ---- text ----
    val TEXT: Int get() = if (light) Color.parseColor("#102A43") else Color.parseColor("#FFFFFF")
    val TEXT_SECONDARY: Int get() = if (light) Color.parseColor("#486581") else Color.parseColor("#9AA7B4")
    val TEXT_MUTED: Int get() = if (light) Color.parseColor("#627D98") else Color.parseColor("#5C6B7A")

    val WARNING: Int get() = if (light) Color.parseColor("#C77400") else Color.parseColor("#FFB74D")
    /** Text colour placed ON a filled neon surface. */
    val DARK_ON_NEON: Int get() = if (light) Color.WHITE else Color.parseColor("#02141C")

    // ---- connect disc fills ----
    val DISC_FILL: Int get() = if (light) Color.parseColor("#F7FAFC") else Color.parseColor("#071627")
    val DISC_FILL_ON: Int get() = if (light) Color.parseColor("#260077B6") else Color.parseColor("#1A159BFF")

    val GOOD: Int get() = if (light) Color.parseColor("#14804A") else Color.parseColor("#69F0AE")
    val IDLE_DOT: Int get() = if (light) Color.parseColor("#9FB3C8") else Color.parseColor("#5C6B7A")

    // Real-ping latency colours (card dot + ms text).
    val PING_YELLOW: Int get() = if (light) Color.parseColor("#B58900") else Color.parseColor("#FFD60A")
    val PING_ORANGE: Int get() = if (light) Color.parseColor("#E85D04") else Color.parseColor("#FF7A1A")
    val PING_BAD: Int get() = STATE_RED

    fun dp(ctx: Context, v: Int) = (v * ctx.resources.displayMetrics.density).toInt()

    /**
     * v1.3.4: tabular (fixed-width) figures for a numeric
     * TextView, so stat values stop jittering sideways as they
     * change (speeds, totals, ping, the session timer, the LOG
     * count). Roboto carries real tabular figures behind the
     * "tnum" feature; where a font lacks them the setting is a
     * harmless no-op. Text styling is otherwise untouched.
     */
    fun tabular(tv: TextView) {
        tv.fontFeatureSettings = "tnum"
    }

    /**
     * v1.3.4: the light theme's card separation — a soft
     * elevation shadow instead of a flat border look (the dark
     * theme separates its cards by the lifted surface colour
     * and needs no shadow on black). The shadow is cast from
     * the card background's rounded-rect outline.
     */
    fun applyCardShadow(ctx: Context, view: android.view.View, elevDp: Int = 3) {
        if (light) view.elevation = dp(ctx, elevDp).toFloat()
    }

    /**
     * Rounded card; [selected] swaps the border for a neon one
     * + faint neon tint. v3.0.8: [pinned] (user-pinned config)
     * gets a stronger neon border glow too (user rule).
     */
    fun cardBg(
        ctx: Context, selected: Boolean = false, radiusDp: Int = 16,
        pinned: Boolean = false
    ): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(ctx, radiusDp).toFloat()
            setColor(if (selected || pinned) NEON_TINT else CARD)
            setStroke(
                dp(ctx, if (selected || pinned) 2 else 1),
                if (selected || pinned) NEON else CARD_BORDER
            )
        }

    /** Card background with press feedback (pressed = slightly lifted fill). */
    fun cardBgState(
        ctx: Context, selected: Boolean = false, radiusDp: Int = 16,
        pinned: Boolean = false
    ): StateListDrawable =
        StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed),
                GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(ctx, radiusDp).toFloat()
                    setColor(if (selected || pinned) NEON_TINT else CARD_PRESSED)
                    setStroke(dp(ctx, if (selected || pinned) 2 else 1), NEON)
                })
            addState(intArrayOf(), cardBg(ctx, selected, radiusDp, pinned))
        }

    /** Small pill badge: translucent neon fill, neon text (set by caller). */
    fun badgeBg(ctx: Context): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(ctx, 999).toFloat()
        setColor(NEON_GLOW)
        setStroke(dp(ctx, 1), NEON)
    }

    /** Input field with subtle border. */
    fun inputBg(ctx: Context): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(ctx, 12).toFloat()
        setColor(CARD)
        setStroke(dp(ctx, 1), CARD_BORDER)
    }

    /**
     * Big circular connect button background (kept for compatibility;
     * the v0.8 hero draws its own rings in ConnectButtonView).
     */
    fun connectBg(ctx: Context, on: Boolean): LayerDrawable {
        val halo = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(NEON_GLOW)
        }
        val disc = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(if (on) DISC_FILL_ON else DISC_FILL)
            setStroke(dp(ctx, 3), if (on) NEON_SOFT else NEON)
        }
        return LayerDrawable(arrayOf(halo, disc)).apply {
            val haloPad = dp(ctx, 7)
            setLayerInset(0, 0, 0, 0, 0)
            setLayerInset(1, haloPad, haloPad, haloPad, haloPad)
        }
    }

    /** Filled neon primary button (contrasting text). */
    fun stylePrimary(btn: Button, ctx: Context) {
        btn.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(ctx, 14).toFloat()
            setColor(NEON)
        }
        btn.setTextColor(DARK_ON_NEON)
        btn.setTypeface(btn.typeface, android.graphics.Typeface.BOLD)
        btn.setAllCaps(false)
    }

    /** Outlined neon secondary button (card fill, neon text). */
    fun styleOutline(btn: Button, ctx: Context) {
        btn.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(ctx, 14).toFloat()
            setColor(CARD)
            setStroke(dp(ctx, 1), NEON)
        }
        btn.setTextColor(NEON)
        btn.setTypeface(btn.typeface, android.graphics.Typeface.BOLD)
        btn.setAllCaps(false)
    }

    fun styleInput(et: EditText, ctx: Context) {
        et.background = inputBg(ctx)
        et.setPadding(dp(ctx, 12), dp(ctx, 10), dp(ctx, 12), dp(ctx, 10))
        et.setTextColor(TEXT)
        et.setHintTextColor(TEXT_MUTED)
    }

    fun styleRadio(rb: RadioButton) {
        rb.setTextColor(TEXT)
        rb.buttonTintList = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(NEON, TEXT_SECONDARY)
        )
    }

    /** Neon glow on a text label (used for the selected bottom-nav item + hero title). */
    fun glow(tv: TextView, on: Boolean) {
        if (on) tv.setShadowLayer(14f, 0f, 0f, NEON) else tv.setShadowLayer(0f, 0f, 0f, 0)
    }

    /** Latency dot colour for a measured delay (see PingTester). */
    fun pingColor(ms: Int): Int = when {
        ms < 0 -> PING_BAD
        ms <= 400 -> GOOD
        ms <= 700 -> PING_YELLOW
        ms <= 1000 -> PING_ORANGE
        else -> PING_BAD
    }

    /** Distinct accent tint per protocol, used for card icon blocks. */
    fun tintFor(badge: String): Int = when (badge) {
        "VLESS" -> NEON
        "VMESS" -> if (light) Color.parseColor("#7C4DFF") else Color.parseColor("#B388FF")
        "TROJAN" -> if (light) Color.parseColor("#E5534B") else Color.parseColor("#FF8A80")
        "SS" -> if (light) Color.parseColor("#00A37A") else Color.parseColor("#64FFDA")
        "HY2" -> if (light) Color.parseColor("#C2188B") else Color.parseColor("#FF80C8")
        "TUIC" -> if (light) Color.parseColor("#0277BD") else Color.parseColor("#4FC3F7")
        "WG" -> if (light) Color.parseColor("#0BA85E") else Color.parseColor("#69F0AE")
        "AWG" -> if (light) Color.parseColor("#C77400") else Color.parseColor("#FFCC80")
        "WARP" -> NEON_SOFT
        "MASQUE" -> if (light) Color.parseColor("#B26A00") else Color.parseColor("#FFB74D")
        else -> TEXT_SECONDARY
    }

    /** Short glyph letters shown in a profile card's protocol icon block. */
    fun glyphFor(badge: String): String = when (badge) {
        "VLESS" -> "VL"; "VMESS" -> "VM"; "TROJAN" -> "TR"; "SS" -> "SS"
        "HY2" -> "H2"; "TUIC" -> "TU"
        "WG" -> "WG"; "AWG" -> "AW"; "WARP" -> "WA"; "MASQUE" -> "MQ"
        else -> badge.take(2)
    }

    /** Rounded-square icon block: translucent protocol tint fill + tint stroke. */
    fun iconBg(ctx: Context, badge: String, radiusDp: Int = 12): GradientDrawable {
        val tint = tintFor(badge)
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(ctx, radiusDp).toFloat()
            setColor(Color.argb(38, Color.red(tint), Color.green(tint), Color.blue(tint)))
            setStroke(dp(ctx, 1), Color.argb(140, Color.red(tint), Color.green(tint), Color.blue(tint)))
        }
    }

    /** Translucent filled disc used as a pulsing halo. */
    fun haloBg(): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(NEON_GLOW)
    }

    /** Chip (subscription row): pill with subtle border. */
    fun chipBg(ctx: Context, active: Boolean = true): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(ctx, 999).toFloat()
        setColor(if (active) NEON_TINT else CARD)
        setStroke(dp(ctx, 1), if (active) NEON else CARD_BORDER)
    }

    /** Small count pill for page headers. */
    fun countBg(ctx: Context): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(ctx, 999).toFloat()
        setColor(CARD)
        setStroke(dp(ctx, 1), CARD_BORDER)
    }

    /** Press feedback for bottom-nav items (pressed = card fill). */
    fun pressBg(): StateListDrawable = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_pressed),
            GradientDrawable().apply { setColor(CARD_PRESSED) })
        addState(intArrayOf(), GradientDrawable().apply { setColor(Color.TRANSPARENT) })
    }

    /** Small-caps grey section title used across screens. */
    fun sectionLabel(ctx: Context, text: String): TextView = TextView(ctx).apply {
        this.text = text.uppercase()
        textSize = 11f
        letterSpacing = 0.12f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(TEXT_MUTED)
    }
}
