package com.cyber6.client

import android.app.Activity
import android.content.Context
import android.graphics.drawable.ColorDrawable
import android.content.res.Configuration
import android.view.View
import android.view.WindowInsets

/**
 * Cyber6 v0.8 — appearance settings: theme (dark/light) + UI
 * language (English/Persian), persisted in their OWN
 * SharedPreferences file ("appearance"), separate from profiles,
 * subscriptions and the per-app store. Defaults preserve the
 * pre-v0.8 behaviour: dark theme, English.
 *
 * Every activity calls [applyTo] as the FIRST statement of
 * onCreate: it syncs [Ui]'s palette and [S]'s language from the
 * persisted values and picks the matching framework theme (so
 * AlertDialogs follow the app theme too). Toggling either setting
 * is applied by recreating the activity — all screens are built in
 * code, so a recreate re-renders everything in the new
 * theme/language, RTL included.
 */
object AppSettings {
    private const val PREFS = "appearance"
    private const val KEY_THEME = "theme" // "dark" | "light"
    private const val KEY_LANG = "lang"   // "en" | "fa"

    const val THEME_DARK = "dark"
    const val THEME_LIGHT = "light"
    const val THEME_SYSTEM = "system"
    const val LANG_EN = "en"
    const val LANG_FA = "fa"

    fun theme(ctx: Context): String =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_THEME, THEME_DARK) ?: THEME_DARK

    fun lang(ctx: Context): String =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_LANG, LANG_EN) ?: LANG_EN

    fun isLight(ctx: Context): Boolean = when (theme(ctx)) {
        THEME_LIGHT -> true
        THEME_SYSTEM -> (ctx.resources.configuration.uiMode and
            Configuration.UI_MODE_NIGHT_MASK) != Configuration.UI_MODE_NIGHT_YES
        else -> false
    }
    fun isFa(ctx: Context): Boolean = lang(ctx) == LANG_FA

    fun setTheme(ctx: Context, value: String) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_THEME, value).apply()
    }

    fun setLang(ctx: Context, value: String) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_LANG, value).apply()
    }

    /**
     * Sync Ui/S singletons + the framework theme from the persisted
     * settings. Call before any view is created.
     */
    fun applyTo(activity: Activity) {
        val light = isLight(activity)
        Ui.light = light
        S.fa = isFa(activity)
        activity.setTheme(
            if (light) R.style.Theme_Cyber6_Light else R.style.Theme_Cyber6
        )
    }

    /**
     * Window chrome for the active theme: pure background colour
     * (black / white) behind the content, matching status/navigation
     * bars, and dark status-bar icons in the light theme. Call after
     * setContentView; [root] also gets the layout direction for the
     * active language (Persian = RTL).
     */
    fun styleWindow(activity: Activity, root: View) {
        val window = activity.window
        window.setBackgroundDrawable(ColorDrawable(Ui.BG))
        window.statusBarColor = Ui.BG
        window.navigationBarColor = Ui.BG
        @Suppress("DEPRECATION")
        var flags = window.decorView.systemUiVisibility
        flags = if (Ui.light) {
            var f = flags or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                f = f or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            }
            f
        } else {
            var f = flags and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv()
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                f = f and View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR.inv()
            }
            f
        }
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = flags
        root.layoutDirection =
            if (S.fa) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        // targetSdk 35 / Android 15 enforces edge-to-edge: content is
        // drawn behind the system bars. Pad the root by the system-bar
        // insets (on top of its own padding) so nothing hides under
        // the status/navigation bars. Older Android keeps the
        // system-fitted layout unchanged.
        if (android.os.Build.VERSION.SDK_INT >= 35) {
            val baseL = root.paddingLeft
            val baseT = root.paddingTop
            val baseR = root.paddingRight
            val baseB = root.paddingBottom
            root.setOnApplyWindowInsetsListener { v, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars())
                v.setPadding(
                    baseL + bars.left, baseT + bars.top,
                    baseR + bars.right, baseB + bars.bottom
                )
                insets
            }
            root.requestApplyInsets()
        }
    }
}
