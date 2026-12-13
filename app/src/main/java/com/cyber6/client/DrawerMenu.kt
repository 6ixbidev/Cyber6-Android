package com.cyber6.client

/**
 * v1.3.3 — the drawer's per-section visibility matrix.
 *
 * The drawer is built once, but one of its items is
 * section-dependent (the user asked for a dynamic menu):
 *
 *  - «افزودن پروفایل» (Add profile): HIDDEN in the V2Ray
 *    section (v1.9.1 user request), visible in WireGuard
 *    and MASQUE. The Subscriptions drawer row was removed
 *    entirely in v1.9.1.
 *
 * Every other drawer item is visible in all sections.
 * MainActivity re-applies this matrix on every section switch
 * ([MainActivity.showPage]) and every drawer open, so no
 * stale item from the previous section can survive. The
 * functions are pure so the matrix and the switch behaviour
 * are JVM-tested (XrayTestMain).
 */
object DrawerMenu {
    // Page indices — MainActivity.currentPage (0 = the page the
    // app opens on).
    const val PAGE_V2RAY = 0
    const val PAGE_WIREGUARD = 1
    const val PAGE_MASQUE = 2

    // v1.9.0: auto-scan moved to the hero card.
    // v1.9.1: Subscriptions drawer row removed.
    // v1.9.2: Add-profile drawer row removed.
    // No section-dependent drawer rows remain.

    /** Section-dependent drawer rows visible on [page]. */
    fun visibleItems(page: Int): Set<String> = emptySet()
}

/**
 * v1.3.4 — the import sheet's per-section composition, pure.
 *
 * The sheet is what every import entry point opens — the page
 * header's Import button, the drawer item, and (v1.3.4) the
 * empty state's call-to-action. Its contents are a function
 * of the ACTIVE section alone:
 *
 *  - MASQUE: the two fetch cards + the four generic sources
 *    (v1.7.0 — a MASQUE export can be imported again from
 *    clipboard/file/paste/QR; fetching a fresh profile stays
 *    first because it is the safer way to give someone MASQUE);
 *  - WireGuard: the four generic sources + «دریافت WARP
 *    رایگان» (the user's placement rule: that card lives
 *    only in the WireGuard import panel);
 *  - V2Ray: the four generic sources + the subscription
 *    option (subscriptions are a V2Ray-section feature).
 *
 * MainActivity.populateSheetOptions renders exactly this
 * plan, so the composition — and with it the empty state's
 * routing — is JVM-tested (XrayTestMain).
 */
object ImportSheetPlan {

    enum class Option { CLIPBOARD, FILE, PASTE, QR, SUBSCRIPTION, WARP_FETCH, MASQUE_H3, MASQUE_H2 }

    /** The sheet's options for [page], in display order. */
    fun optionsFor(page: Int): List<Option> = when (page) {
        DrawerMenu.PAGE_MASQUE -> listOf(
            Option.MASQUE_H3, Option.MASQUE_H2,
            Option.CLIPBOARD, Option.FILE, Option.PASTE, Option.QR
        )
        DrawerMenu.PAGE_WIREGUARD -> listOf(
            Option.CLIPBOARD, Option.FILE, Option.PASTE, Option.QR, Option.WARP_FETCH
        )
        else -> listOf(
            Option.CLIPBOARD, Option.FILE, Option.PASTE, Option.QR, Option.SUBSCRIPTION
        )
    }
}
