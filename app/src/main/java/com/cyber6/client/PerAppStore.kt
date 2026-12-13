package com.cyber6.client

import android.content.Context

/**
 * Cyber6 v0.7 — persistence for the per-app tunnel (split tunnelling)
 * settings: one [PerAppMode] + one shared set of selected package
 * names, in their own SharedPreferences file. The settings are
 * GLOBAL (not per profile): they are written into the shared tun
 * inbound by [ConfigBuilder], so they apply identically whether the
 * connected profile is a V2Ray outbound or a WireGuard endpoint
 * (cross-profile rule).
 *
 * Changes take effect on the NEXT connect — the running tunnel (if
 * any) is never restarted silently; the settings screen says so.
 */
object PerAppStore {
    private const val PREFS = "per_app_tunnel"
    private const val KEY_MODE = "mode"
    private const val KEY_PACKAGES = "packages"

    /** The current selection, ready to hand to [ConfigBuilder.build]. */
    fun selection(ctx: Context): PerAppSelection {
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val mode = try {
            PerAppMode.valueOf(prefs.getString(KEY_MODE, PerAppMode.ALL.name) ?: PerAppMode.ALL.name)
        } catch (_: Exception) {
            PerAppMode.ALL
        }
        val packages = prefs.getStringSet(KEY_PACKAGES, emptySet())
            ?.filter { it.isNotEmpty() && it != PerAppSelection.OWN_PACKAGE }
            ?.sorted()
            ?: emptyList()
        return PerAppSelection(mode, packages)
    }

    fun mode(ctx: Context): PerAppMode = selection(ctx).mode

    fun selectedPackages(ctx: Context): Set<String> = selection(ctx).packages.toSet()

    fun saveMode(ctx: Context, mode: PerAppMode) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_MODE, mode.name).apply()
    }

    /**
     * v1.5.0: write a whole selection at once — the backup
     * restore path (the settings screen keeps using the
     * incremental [saveMode] / [setSelected]). The own package
     * is filtered out exactly as [selection] filters it on read.
     */
    fun saveSelection(ctx: Context, sel: PerAppSelection) {
        val pkgs = sel.packages
            .filter { it.isNotEmpty() && it != PerAppSelection.OWN_PACKAGE }
            .toSet()
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_MODE, sel.mode.name)
            .putStringSet(KEY_PACKAGES, pkgs)
            .apply()
    }

    /** Add/remove one package from the selection set (persisted at once). */
    fun setSelected(ctx: Context, pkg: String, selected: Boolean) {
        if (pkg == PerAppSelection.OWN_PACKAGE) return // never selectable
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val current = (prefs.getStringSet(KEY_PACKAGES, emptySet()) ?: emptySet()).toMutableSet()
        if (selected) current.add(pkg) else current.remove(pkg)
        prefs.edit().putStringSet(KEY_PACKAGES, current).apply()
    }
}
