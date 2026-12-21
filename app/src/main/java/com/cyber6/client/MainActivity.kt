package com.cyber6.client

import android.animation.ArgbEvaluator
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.Manifest
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Build
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.util.Log
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * Cyber6 main screen.
 *
 * v0.8 — THE DESIGN BUILD. The home screen now follows the user's
 * reference screenshots: a custom top bar (hamburger on one side,
 * drawn logo + app name on the other — NO three-dot overflow menu),
 * a hero with a glowing "CYBER6" title, a HUGE circular connect
 * button with concentric glowing gradient rings, a state-coloured
 * status line, the selected-profile line, live Download/Upload
 * stat cards (totals + speeds from the core's status feed), and a
 * 3-column info card (connected: real PING / exit-IP COUNTRY /
 * core LOG lines; disconnected: Secure/Fast/Stable). A particle-dot
 * wave runs along the bottom edge above the two-tab bottom nav
 * (V2Ray / WireGuard — exactly two, no side rail).
 *
 * State colours (user spec): BLUE neon = idle, GREEN = connected,
 * RED = connect failed, or the connected config's real ping failed
 * ("-1"). Themes: pure black (dark) / pure white (light), toggled
 * in the drawer, as is the FA/EN language (Persian = RTL). Import
 * is a custom bottom sheet (clipboard / file / paste / QR /
 * subscription) — QR scanning is QrScanActivity (ZXing core only).
 *
 * Everything from v0.4–v0.7 keeps working underneath: real tunnel
 * via Cyber6VpnService, subscriptions with group chips (v0.5),
 * REAL ping (v0.6), per-app tunnel settings baked in at connect
 * time (v0.7, reachable from the drawer).
 *
 * v0.9.1 — LAYOUT FIX (user report on v0.9: with the hero, page
 * header and search all stacked in a fixed column above the
 * profile ListView, the list was squeezed into a tiny strip at
 * the bottom and the configs were effectively invisible). The
 * home is now split into two screens in this activity:
 *  - HOME is hero-only, like the reference screenshots: top bar,
 *    title, connect button, status, selected-profile line, stat
 *    cards, info card, particle wave, bottom nav. No list here.
 *  - PROFILES is a full-screen page (own top bar: back + title)
 *    carrying the two family pages exactly as before — search,
 *    group chips, cards (select / Details / Ping / Test all /
 *    long-press delete), empty states, Import — with the list at
 *    full height between the profiles top bar and the bottom nav.
 * The hero's selected-profile line opens the profiles screen;
 * back (system or the bar's arrow) returns HOME, where the hero
 * reads the persisted selection — so picking a config and going
 * back retargets Connect immediately.
 *
 * v0.9.2 — five user fixes: (1) the hero's stat/info cards are
 * anchored near the bottom of HOME (internal spacer) instead of
 * huddling under the connect button; (2) bottom-nav tabs ALWAYS
 * land on HOME — they only switch the active family context,
 * never open/stay on the profiles screen (which is reached only
 * via the selected-profile line, opening the active family);
 * (3) the exit-IP country lookup uses HTTPS endpoints (the plain
 * -HTTP one was blocked by Android's cleartext policy — see
 * LiveStats); (4) "Test all" measures concurrently through ONE
 * batch core (see PingTester) with a 4 s timeout; (5) the
 * profiles screen has a persisted sort control (Default / By
 * ping / By name) applied as a view sort in [applyFilter].
 *
 * v0.9.4 — two user directives: (1) the ping test is REMOVED for
 * the WireGuard family — no per-card Ping button and no "Test
 * all" on the WireGuard page, the batch engine excludes WG
 * profiles entirely, the home PING column shows "—" for a WG
 * connection, and stale WG ping values from older versions are
 * cleared at load (see ProfileStore); "By ping" sort is not
 * offered on the WG page (it degrades to stored order there).
 * (2) Selection is PER FAMILY (superseding v0.9.2's global
 * selection): each family persists its own selected id
 * ("selected_id_v2ray" / "selected_id_wg"; the old global
 * "selected_id" migrates to its profile's family), a family with
 * profiles but no valid selection falls back to its FIRST
 * profile, and switching tabs retargets the hero (selected line,
 * state colours, Connect) to the ACTIVE family's selection. A
 * live tunnel is never torn down or misrepresented by a tab
 * switch: while connected, the status line keeps naming the
 * actually-connected profile and the PING column / red rule read
 * the LIVE profile, not the hero's target.
 */
class MainActivity : Activity() {

    private class Page(
        val isWG: Boolean,
        // v1.1: the third family page (MASQUE) — like WireGuard it
        // has a static chip row and no ping test; unlike WireGuard
        // its profiles are masquelib registration JSON.
        val isMasque: Boolean = false,
        val container: LinearLayout,
        val list: ListView,
        val adapter: ProfileAdapter,
        val titleText: TextView,
        val countText: TextView,
        val emptyView: LinearLayout,
        val emptyTitle: TextView,
        val emptySub: TextView,
        // v0.5: group filter for the V2Ray page — GROUP_ALL, GROUP_MANUAL
        // (0) or a Subscription.id. Unused on the WireGuard page.
        val chipRow: LinearLayout?,
        val subNote: TextView?,
        var groupFilter: Long = GROUP_ALL,
        var fullItems: List<Profile> = emptyList(),
        var query: String = "",
        var scrollPos: Int = 0,
        var scrollTop: Int = 0,
        // v0.8: entrance-animation generation key (see applyFilter).
        var animKey: String = "",
        // v3.0.9: group-chip rebuild cache (see buildGroupChips).
        var chipKey: String = "",
        var autoSelectRow: View? = null,
        var autoSelectValue: TextView? = null
    )

    private lateinit var pages: List<Page>
    private lateinit var bottomNav: LinearLayout
    private lateinit var navLabels: List<TextView>
    private lateinit var navIcons: List<GlyphView>
    private lateinit var navIndicators: List<View>

    // v0.9.1: the home is split into two screens inside this
    // activity — HOME (hero only, like the reference screenshots)
    // and PROFILES (the two family pages with the lists, full
    // height). [onProfiles] says which one is showing.
    private lateinit var homeScreen: LinearLayout
    private lateinit var profilesScreen: LinearLayout
    private lateinit var profilesTitle: TextView
    private var onProfiles = false

    // v0.8 hero views
    private lateinit var heroView: LinearLayout
    private lateinit var heroTitle: TextView
    private lateinit var titleUnderline: View
    private lateinit var connectBtn: ConnectButtonView
    private lateinit var statusTitle: TextView
    private lateinit var statusSub: TextView
    private lateinit var retryBtn: TextView
    /** v1.3.4: the session duration, its own view beside the headline. */
    private lateinit var sessionTimer: TextView
    /** v1.3.4: buildUi's root frame — the splash overlay mounts here. */
    private lateinit var appRoot: FrameLayout
    private lateinit var selDot: TextView
    private lateinit var selName: TextView
    private lateinit var selChevron: GlyphView
    /** v1.8.3: Download/Upload row — visible only while connected. */
    private lateinit var statsRow: LinearLayout
    private lateinit var downValue: TextView
    private lateinit var downSpeed: TextView
    private lateinit var upValue: TextView
    private lateinit var upSpeed: TextView
    private lateinit var infoIcons: List<GlyphView>
    private lateinit var infoLabels: List<TextView>
    private lateinit var infoValues: List<TextView>
    private lateinit var particleWave: ParticleWaveView

    // v0.9.11: stat/info card chrome that follows the hero state
    // colour — card borders, the arrow discs + glyphs, and the
    // Download/Upload + info LABELS (never the big values or the
    // speed lines, per the user's explicit scoping). One Argb
    // animator (same 450 ms as the connect rings) drives a single
    // [cardAccent]; borders/labels interpolate alongside it via
    // the animator's fraction. [statusTitleColor] is the headline's
    // own animated colour, driven by the same accent in refresh().
    private lateinit var statCardBgs: List<GradientDrawable>
    private lateinit var discBgs: List<GradientDrawable>
    private lateinit var arrowGlyphs: List<GlyphView>
    private lateinit var statLabels: List<TextView>
    private lateinit var infoCardBg: GradientDrawable
    private lateinit var infoDividers: List<View>
    // v1.3.6: the info card's three columns, kept so the PING
    // column (0) can be removed wholesale during WireGuard /
    // MASQUE sessions (InfoCardPolicy) — the card reflows to
    // COUNTRY | LOG around the surviving divider.
    private lateinit var infoCols: List<LinearLayout>
    private var cardAccent: Int = 0
    private var cardBorder: Int = 0
    private var statLabelColor: Int = 0
    private var infoLabelColor: Int = 0
    private var cardAnimator: ValueAnimator? = null
    private val argbEval = ArgbEvaluator()
    private var statusTitleColor: Int = 0
    private var statusAnimator: ValueAnimator? = null

    // v0.8 drawer + import sheet overlays
    private lateinit var drawerScrim: View
    private lateinit var drawerPanel: LinearLayout
    private lateinit var drawerThemeValue: TextView
    private lateinit var drawerLangValue: TextView
    // v1.2: feature-toggle value labels synced from
    // FeatureStore in syncDrawerValues. (v1.9.0: auto-scan
    // moved from the drawer onto the hero card.)
    private lateinit var drawerIranValue: TextView
    private lateinit var drawerAutoConnectValue: TextView
    private lateinit var drawerKillSwitchValue: TextView
    private lateinit var drawerHomeRow: View
    private lateinit var drawerConfigsRow: View
    private lateinit var drawerV2RaySettingsRow: View
    private lateinit var drawerWireGuardSettingsRow: View
    private lateinit var drawerMasqueSettingsRow: View
    private lateinit var drawerRoutingValue: TextView
    // v1.3.3: the section-dependent subscriptions row — its
    // visibility is driven by the DrawerMenu matrix in
    // applyDrawerSection().
    private lateinit var sheetScrim: View
    private lateinit var sheetPanel: LinearLayout
    private lateinit var sheetOptions: LinearLayout
    private var drawerOpen = false
    private var sheetOpen = false
    // v0.9.8: while a WARP auto-fetch runs, it owns the import sheet
    // (progress row showing); the sheet cannot be dismissed under it.
    private var warpFetching = false

    private var profiles: MutableList<Profile> = mutableListOf()
    private var subscriptions: MutableList<Subscription> = mutableListOf()
    private var manualExactProfileId: Long = -1L
    // v0.9.4: PER-FAMILY selection — the V2Ray page and the
    // WireGuard page each remember their own selected profile
    // (persisted as "selected_id_v2ray" / "selected_id_wg"). The
    // hero and Connect always target the ACTIVE family's selection.
    private var selectedIdV2: Long = -1L
    private var selectedIdWg: Long = -1L
    private var selectedIdMasque: Long = -1L
    private var currentPage = 0 // 0 = V2Ray (app opens here), 1 = WireGuard, 2 = MASQUE (v1.1)
    private var pendingStart = false

    // v1.0: the engine the pending VPN start belongs to (the VPN
    // permission result starts whichever service matches), and the
    // profile an Xray start is for (its name/id travel as intent
    // extras — the :xray process cannot read this process's state).
    private var pendingEngine: CoreEngine = CoreEngine.SINGBOX
    private var pendingProxyOnly = false
    private var pendingXrayProfile: Profile? = null

    // v1.0: live state reports from the :xray process (XrayBridge).
    private var xrayReceiver: BroadcastReceiver? = null

    // v1.3.1: Xray connect loudness — the MASQUE watchdog
    // discipline (v1.1.1+) applied to the Xray path after its
    // v1.3.0 silent death: the hero entered CONNECTING
    // optimistically, the :xray process died before its first
    // report (no state file, no failure record, no VPN icon),
    // and NOTHING in the main process ever settled the attempt.
    // [xrayAttemptAt] is stamped when the service start is
    // ISSUED (startVpnService — after any VPN-consent detour, so
    // the clock measures the service's silence, not the user's
    // time on a system dialog) and persisted (KEY_XRAY_ATTEMPT_AT)
    // so the watchdog survives recreation like MASQUE's.
    // [xrayAttemptAcked] records whether the :xray service sent
    // ANY fresh report for this attempt.
    private var xrayAttemptAt = 0L
    private var xrayAttemptAcked = false
    private var xrayWatchdogRunnable: Runnable? = null

    // v1.1: the profile an in-flight MASQUE start is for (its
    // name/id travel as intent extras — the :masque process cannot
    // read this process's state), state/fetch reports from the
    // :masque process (MasqueBridge), and the MASQUE fetch state.
    private var pendingMasqueProfile: Profile? = null
    private var masqueReceiver: BroadcastReceiver? = null
    private var masqueFetching = false
    private var masqueFetchTransport = MasqueProfile.TRANSPORT_H3

    // v1.1.1: MASQUE connect loudness (the v1.1 silent no-op —
    // core/MASQUE.md §8). A Connect tap now sets an OPTIMISTIC
    // CoreState STARTING immediately and arms a two-stage watchdog:
    // [masqueAttemptAt] identifies the attempt, [masqueAttemptAcked]
    // records whether the :masque service sent ANY fresh report
    // for it. If the service never reports, the watchdog turns the
    // attempt into a visible ERROR instead of silence.
    // v1.1.2: the watchdog is a self-reposting 1 s tick that
    // measures BOTH stages from [masqueAttemptAt] — the ATTEMPT
    // START — never from a report's stamp, so no stream of
    // STARTING reports can postpone stage 2; and the attempt
    // start is persisted (ui prefs, KEY_MASQUE_ATTEMPT_AT) so an
    // activity recreation mid-attempt (which drops every posted
    // callback via onDestroy) recovers the ORIGINAL start time
    // instead of silently disarming the watchdog — the v1.1.1
    // one-shot postDelayed pair had exactly that hole.
    private var masqueAttemptAt = 0L
    private var masqueAttemptAcked = false
    private var masqueFetchTimeoutRunnable: Runnable? = null
    private var masqueWatchdogRunnable: Runnable? = null
    // v1.1.3: the last stage marker (MasqueBridge STAGE_*) the
    // :masque side reported for the current/last attempt. When
    // an attempt dies, the hero names this step ("MASQUE died at
    // stage: go_start_called") — the failure's location is read
    // off the surviving marker, not inferred from symptoms.
    private var masqueLastStage: String = MasqueBridge.STAGE_NONE

    // v0.9.2: profiles-screen sort — ONE global, persisted choice
    // (SORT_DEFAULT / SORT_PING / SORT_NAME in the "ui" prefs),
    // applied as a view sort in applyFilter; the stored profile
    // order is never rewritten. Both pages show a chip reflecting it.
    // v0.9.4: each chip also remembers whether it sits on the
    // WireGuard page, where "By ping" is not offered (no ping test
    // for that family) and degrades to the stored order — the chip
    // label shows the mode that page actually uses.
    private var sortMode: Int = SORT_DEFAULT
    private val sortChips = mutableListOf<Pair<TextView, Boolean>>()

    // v0.6 real ping (see PingTester): per-page "Test all" buttons,
    // the set of profile ids currently being measured, and progress
    // counters for the running batch.
    private lateinit var testAllButtons: List<Button>
    private val pingTestingIds = mutableSetOf<Long>()
    private var manualPingTestRunning = false
    private var manualPingTestCancelled = false
    @Volatile private var pingDoneCount = 0
    private var suppressPingResort = false
    @Volatile private var pingTotalCount = 0

    // v1.3.5: hero PING-card tap state (see onPingCardTapped /
    // PingTapGate). pingTapId is the profile the tap measurement
    // targets; while disconnected it doubles as the column-0
    // override — as long as it matches the hero's selected
    // profile, the column renders as PING (pending "…" or the
    // fresh stored value) instead of the idle placeholders. It
    // is cleared on a section switch and when a session starts.
    // pingTapPending marks the in-flight tap run (the dedupe +
    // the pending rendering).
    @Volatile private var pingTapId = -1L
    @Volatile private var pingTapPending = false

    // v1.2 Feature B — the auto-scan connect flow (FeatureStore
    // .autoScan; WARP + MASQUE profiles only). v1.8.1 cadence
    // (user rule): if this profile's last completed scan is at
    // least 24 hours old, scan first and apply the best
    // responder; inside that window connect DIRECTLY with the
    // current endpoint and scan only if that attempt fails.
    // After a scan, CONNECTING retries the next-best responders
    // on engine ERROR, up to [AUTO_SCAN_MAX_ENDPOINTS] endpoints
    // per tap. With the toggle OFF none of this exists.
    private enum class AutoScanPhase {
        IDLE, DIRECT, STOPPING_FOR_SCAN, SCANNING, CONNECTING
    }
    // v3.0.9: ONE explicit stage drives the hero label, so the
    // MASQUE sequence can only ever read Scanning Endpoint ->
    // Scanning SNI -> Connecting -> Connected. (Field report:
    // SNI, then Connecting, then Endpoint again — the label was
    // derived from several flags and the post-SNI refresh plus
    // the validation state re-labelled the hero as Endpoint.)
    private enum class AutoScanStage { NONE, ENDPOINT, SNI, CONNECTING }
    private data class AutoHit(
        val ip: String,
        val port: Int,
        val ms: Long,
        val scoreMs: Long = ms
    ) {
        val candidate: ScanCandidate get() = ScanCandidate(ip, port)
    }
    private var autoScanPhase = AutoScanPhase.IDLE
    private var autoScanStage = AutoScanStage.NONE
    private var autoScanProfileId = -1L
    private var autoScanHits: List<AutoHit> = emptyList()
    private var autoScanIndex = -1
    private var autoScanCapRunnable: Runnable? = null
    private var autoScanDirectValidationToken = 0
    private var masqueProbeReceiver: BroadcastReceiver? = null

    // v1.8.0 adaptive connect-time scan state (30-second budget).
    private var autoScanWave = 0
    private var autoScanStartedAt = 0L
    private var autoScanCustomText = ""
    private var autoScanHistory = ScanHistoryState()
    private val autoScanPlanned = mutableSetOf<ScanCandidate>()
    private val autoScanHitsByCandidate = LinkedHashMap<ScanCandidate, AutoHit>()
    private val autoScanWaveOutcomes = mutableListOf<Pair<ScanCandidate, Int?>>()
    private val autoScanRetestOutcomes = mutableListOf<Pair<ScanCandidate, Int?>>()
    private var autoScanRetesting = false
    private var autoSniScanning = false
    private var autoSniDone = false
    private val autoSniResults = LinkedHashMap<String, Int>()
    @Volatile private var autoScanDeadlineReached = false
    @Volatile private var autoScanEarlyStop = false
    private var masqueProbeRequestId = 0L
    private var nextMasqueProbeRequestId = System.currentTimeMillis()
    // v1.9.0 Smart Connect flow (V2Ray only, hero SMART
    // toggle): TESTING ping-tests the selected group, then
    // CONNECTING dials the ranked candidates with fallback.
    private enum class SmartPhase { IDLE, TESTING, CONNECTING }
    private var smartPhase = SmartPhase.IDLE
    // v1.9.3: last exit-location line pushed to the live
    // service's notification (dedupe per session+line).
    private var notifLocationPushed: String = ""
    private var smartCandidates: List<Profile> = emptyList()
    private var smartIndex = -1
    private var smartAttemptToken = 0
    private var smartBudgetRunnable: Runnable? = null
    // v3.1.0 Smart batches: ranked group, current batch and
    // the visible testing detail (tap cancels the flow).
    private var smartBatches: List<List<Profile>> = emptyList()
    private var smartBatchIndex = 0
    private var smartStatusDetail = ""

    private var prevCoreStatus = CoreState.Status.STOPPED
    // v1.3.3: the session key the post-connect ping last fired
    // for (LivePingGate) — one measurement per connect.
    private var lastLivePingKey: String = ""

    private val connected get() = CoreState.status == CoreState.Status.STARTED
    private val connecting get() = CoreState.status == CoreState.Status.STARTING
    private val coreListener: () -> Unit = { onCoreStateChanged() }
    private var lastDownloadHealthy = false
    private val MIN_DOWNLOAD_BYTES = 10L * 1024L
    private var downloadSessionKey = ""
    private var lastObservedDownTotal = -1L
    private var lastObservedUpTotal = -1L
    private var lastDownloadChangeAt = 0L
    private var lastTrafficChangeAt = 0L
    private var downloadStalled = false
    // v3.0.4 recovery watchdog state (RecoveryPolicy).
    private var recoveryPingInFlightKey = ""
    private var recoveryPingOkKey = ""
    private var recoveryPingOkUntil = 0L
    private var recoverySwitchAt = 0L
    private val recoveryScanAts = mutableMapOf<Long, MutableList<Long>>()
    // v3.0.5 Connection-failed UX: yellow Checking before any
    // red verdict, a stated reason, retry countdown + button.
    private var healthChecking = false
    private var healthFailReason = "" // "" | "no_internet" | "config"
    private var healthRetryAt = 0L
    private var healthSessionKey = ""
    // v3.0.6: orange Scanning (WG/MASQUE recovery rescan) and
    // red Connection failed when that scan finds nothing.
    private var recoveryScanning = false
    private var scanFailed = false
    // v3.0.8: after a scan reconnects, the tunnel is traffic-
    // validated before Connected/green is shown (field report:
    // Connected with orange colour on a dead tunnel, then
    // failed, then rescan). While validating the hero stays
    // orange Scanning.
    private var scanValidationPending = false
    private var scanValidationToken = 0
    // True while a validation-failed tunnel is being stopped
    // before dialing the next scanned endpoint: the STOPPED
    // transition must not end the flow in between.
    private var scanValidationRetrying = false
    // v3.0.7: meaningful-traffic baselines (keepalive bytes
    // must not reset the idle clocks) + network-change rescan.
    // v3.1.0 WG/MASQUE health pulse state.
    private var pulseSessionKey = ""
    private var pulseInFlight = false
    private var pulseLastAttemptAt = 0L
    private var pulseFailures = 0
    private var pulseOkUntil = 0L
    private var meaningfulDownBaseline = -1L
    private var meaningfulUpBaseline = -1L
    private var networkChangeAt = 0L
    private var networkChangeSessionKey = ""

    private fun clearHealthState() {
        healthChecking = false
        healthFailReason = ""
        healthRetryAt = 0L
    }

    /**
     * True unless there is clearly no underlying internet:
     * no non-VPN network with INTERNET capability at all.
     * A present-but-unvalidated network counts as internet
     * (validation is unreliable on some carriers), so we
     * never block a needed switch on a guess.
     */
    private fun hasUnderlyingInternet(): Boolean = runCatching {
        val cm = Cyber6App.connectivity
        cm.allNetworks.any { n ->
            val caps = cm.getNetworkCapabilities(n) ?: return@any false
            !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }
    }.getOrDefault(true)

    /**
     * User rule (2026-12-09): connected health is judged ONLY by
     * the Download card. Download under 10 KB after the first
     * 10 s (broken configs often leak a few bytes), or
     * completely frozen for 15 s mid-session, is red Connection
     * failed; real download movement makes it green Connected
     * again. Ping plays no part.
     */
    private fun updateDownloadStallState() {
        if (!connected) {
            clearHealthState()
            downloadSessionKey = ""
            lastObservedDownTotal = -1L
            lastObservedUpTotal = -1L
            lastDownloadChangeAt = 0L
            lastTrafficChangeAt = 0L
            downloadStalled = false
            return
        }
        val now = System.currentTimeMillis()
        val key = CoreState.engine.name + "@" + CoreState.profileId +
            "@" + CoreState.startedAtMillis
        val snap = TrafficMonitor.snapshot
        val down = snap.downTotal
        if (key != downloadSessionKey) {
            downloadSessionKey = key
            healthSessionKey = key
            clearHealthState()
            lastObservedDownTotal = down
            lastObservedUpTotal = snap.upTotal
            meaningfulDownBaseline = down
            meaningfulUpBaseline = snap.upTotal
            lastDownloadChangeAt = now
            lastTrafficChangeAt = now
            downloadStalled = false
            pulseSessionKey = key
            pulseInFlight = false
            pulseLastAttemptAt = 0L
            pulseFailures = 0
            pulseOkUntil = 0L
            return
        }
        // v3.0.7: only meaningful movement (>= 1 KB since the
        // baseline) resets the idle clocks. Keepalive/leak
        // bytes on a dead tunnel used to reset them forever,
        // so the WG/MASQUE rescan never became due and the
        // hero sat red (field report 2026-12-14).
        val downMoved = RecoveryPolicy.trafficMovedMeaningfully(
            down - meaningfulDownBaseline)
        val upMoved = RecoveryPolicy.trafficMovedMeaningfully(
            snap.upTotal - meaningfulUpBaseline)
        lastObservedDownTotal = down
        lastObservedUpTotal = snap.upTotal
        if (downMoved) {
            meaningfulDownBaseline = down
            lastDownloadChangeAt = now
            downloadStalled = false
        } else if (down >= MIN_DOWNLOAD_BYTES &&
            now - lastDownloadChangeAt >= RecoveryPolicy.V2RAY_STALL_MS) {
            downloadStalled = true
        }
        if (downMoved || upMoved) {
            if (upMoved) meaningfulUpBaseline = snap.upTotal
            lastTrafficChangeAt = now
            pulseFailures = 0
            // Traffic moves on the new network: the tunnel is
            // alive, never rescan/switch a working config.
            if (networkChangeAt > 0L &&
                networkChangeSessionKey == downloadSessionKey
            ) networkChangeAt = 0L
        }
    }

    private fun downloadHealthy(): Boolean {
        if (FeatureStore.proxyMode(this) &&
            CoreState.engine != CoreEngine.MASQUE) return connected
        // ONLY_SELECTED per-app: Cyber6 itself is outside the
        // tunnel, so no background download exists to judge by —
        // an idle selected app must not read as Connection failed
        // (same exemption as Proxy mode). ALL / EXCEPT_SELECTED
        // keep the download rule unchanged.
        if (PerAppStore.selection(this).downloadHealthExempt()) {
            return connected
        }
        updateDownloadStallState()
        if (!connected) return false
        // v3.0.5: while Checking (yellow) or waiting for the
        // network, never red — red only on a config verdict.
        if (healthSessionKey == downloadSessionKey &&
            (healthChecking || healthFailReason == "no_internet")
        ) return true
        if (healthSessionKey == downloadSessionKey &&
            healthFailReason == "config"
        ) return false
        // v3.0.8: WG/MASQUE scanner profile with AUTO-SCAN on
        // never flashes red Connection failed before the
        // rescan: the download-stall verdict (15 s) used to
        // fire before the mid-session rescan was due (20 s
        // both cards unmoved), so the hero went red, then
        // orange Scanning, then green. The scan verdict
        // decides: orange Scanning while it runs, red only
        // when it finds nothing (scanFailed). Anti-loop cap /
        // no-internet / generic WG keep their honest states
        // via healthFailReason above.
        val liveNow = liveProfile()
        if (liveNow != null && RecoveryPolicy.suppressWgMasqueRed(
                FeatureStore.autoScan(this),
                isScannerProfile(liveNow),
                healthFailReason
            )
        ) return true
        // v3.1.0: a successful WG/MASQUE health pulse proved
        // the config alive — idle silence is not a failure.
        if (pulseSessionKey == downloadSessionKey &&
            System.currentTimeMillis() < pulseOkUntil
        ) return true
        // A successful recovery ping proved the config alive:
        // stay green for its grace window even while idle.
        val now = System.currentTimeMillis()
        if (recoveryPingOkKey == downloadSessionKey &&
            now < recoveryPingOkUntil
        ) return true
        val down = TrafficMonitor.snapshot.downTotal
        if (down >= MIN_DOWNLOAD_BYTES) return !downloadStalled
        // Start-of-session grace (v3.0.4: 15 s, same as the
        // mid-session stall): no real download yet (a few
        // leaked bytes do not count) only turns red once 15 s
        // have passed since the tunnel came up.
        val startedAt = CoreState.startedAtMillis
        return startedAt > 0L &&
            now - startedAt < RecoveryPolicy.V2RAY_STALL_MS
    }

    /**
     * v3.0.4 recovery watchdog (user rules 2026-12-13), ticked
     * once a second from [timerRunnable] while connected:
     *
     *  - V2Ray + SMART on: 15 s without real download (start or
     *    mid-session) ping-tests the LIVE config first; only a
     *    failed ping switches to another config via Smart
     *    Connect (never the current one). A successful ping
     *    keeps the session green for [RecoveryPolicy.PING_OK_GRACE_MS].
     *    SMART off keeps the plain Connection-failed display;
     *    ONLY_SELECTED per-app and Proxy mode are exempt (no
     *    own-traffic download exists to judge by).
     *  - WireGuard (WARP) / MASQUE + AUTO-SCAN on: 10 s with
     *    neither download nor upload movement stops the tunnel
     *    and re-runs the auto-scan flow (endpoint, plus SNI for
     *    MASQUE), then reconnects with the best result. Capped
     *    by [RecoveryPolicy.recoveryScanAllowed] so it cannot
     *    loop. Generic WireGuard has no scan ranges and is not
     *    touched; ONLY_SELECTED per-app is exempt for the same
     *    reason as above.
     */
    private fun checkRecoveryWatchdog() {
        if (!connected || smartPhase != SmartPhase.IDLE ||
            autoScanPhase != AutoScanPhase.IDLE
        ) return
        if (PerAppStore.selection(this).downloadHealthExempt()) return
        if (FeatureStore.proxyMode(this) &&
            CoreState.engine != CoreEngine.MASQUE) return
        val live = liveProfile() ?: return
        val now = System.currentTimeMillis()
        // v3.2.0: screen-off/Doze freezes handler timers and
        // suspends network; idle clocks then look ancient on
        // wake and pulses fail against a still-sleeping radio,
        // killing a healthy WG/MASQUE tunnel minutes after the
        // screen closed (field report). While asleep, and for
        // a grace window after waking, never judge the tunnel:
        // reset idle clocks and pulse failures instead.
        val pm = getSystemService(android.os.PowerManager::class.java)
        val asleep = pm != null &&
            (!pm.isInteractive || pm.isDeviceIdleMode)
        val tickGap = if (lastWatchdogTickAt == 0L) 0L
            else now - lastWatchdogTickAt
        lastWatchdogTickAt = now
        if (asleep || tickGap > 10_000L) {
            if (tickGap > 10_000L && !asleep) {
                wakeGraceUntil = now + 45_000L
                TaskDiag.log(this, "wake after ${tickGap / 1000}s: recovery grace")
            }
            lastTrafficChangeAt = now
            lastDownloadChangeAt = now
            pulseFailures = 0
            pulseInFlight = false
            if (healthFailReason.isNotEmpty() || healthChecking) {
                clearHealthState(); refresh()
            }
            return
        }
        if (now < wakeGraceUntil) {
            lastTrafficChangeAt = now
            lastDownloadChangeAt = now
            return
        }
        val startedAt = CoreState.startedAtMillis
        if (startedAt <= 0L) return
        val sessionAge = now - startedAt
        updateDownloadStallState()
        if (healthSessionKey != downloadSessionKey) {
            healthSessionKey = downloadSessionKey
            clearHealthState()
        }
        val isV2ray = live.badge !in WG_BADGES &&
            live.badge != MasqueProfile.BADGE
        val snap = TrafficMonitor.snapshot
        if (isV2ray) {
            // Traffic moving again clears any fail/checking state.
            if (snap.downTotal >= MIN_DOWNLOAD_BYTES &&
                now - lastDownloadChangeAt < RecoveryPolicy.V2RAY_STALL_MS
            ) {
                if (healthFailReason.isNotEmpty() || healthChecking) {
                    clearHealthState(); refresh()
                }
                return
            }
            val stalled = RecoveryPolicy.v2rayDownloadStalled(
                sessionAgeMs = sessionAge,
                downTotal = snap.downTotal,
                msSinceDownloadChange = now - lastDownloadChangeAt
            )
            if (!stalled) return
            if (recoveryPingInFlightKey == downloadSessionKey) return
            if (recoveryPingOkKey == downloadSessionKey &&
                now < recoveryPingOkUntil) return
            // Retry countdown running: wait, UI shows it.
            if (healthFailReason.isNotEmpty() && now < healthRetryAt) return
            if (!hasUnderlyingInternet()) {
                // No internet: never switch config, wait + retry.
                healthChecking = true
                healthFailReason = "no_internet"
                healthRetryAt = now + RecoveryPolicy.RETRY_COUNTDOWN_MS
                refresh()
                return
            }
            // Yellow Checking first; ping verdict decides.
            healthChecking = true
            healthFailReason = ""
            refresh()
            startRecoveryPing(live)
            return
        }
        // WireGuard / MASQUE re-scan recovery (v3.0.5 rules):
        // only AUTO-SCAN on, both cards zero/unmoved, 10 s at
        // connect / 20 s mid-session.
        // v3.1.0 health pulse: custom routing can divert or
        // block our own probe, so (like ONLY_SELECTED above)
        // idle silence is not judged at all there.
        if (FeatureStore.customRouting(this).hasActiveRules) return
        if (pulseSessionKey != downloadSessionKey) {
            pulseSessionKey = downloadSessionKey
            pulseInFlight = false
            pulseLastAttemptAt = 0L
            pulseFailures = 0
            pulseOkUntil = 0L
        }
        val pulseOkActive = now < pulseOkUntil
        if (pulseOkActive) {
            if (healthFailReason.isNotEmpty() || healthChecking) {
                clearHealthState(); refresh()
            }
            return
        }
        if (RecoveryPolicy.pulseDue(
                msSinceTrafficChange = now - lastTrafficChangeAt,
                msSinceLastPulseAttempt =
                    if (pulseLastAttemptAt == 0L) Long.MAX_VALUE
                    else now - pulseLastAttemptAt,
                consecutiveFailures = pulseFailures,
                pulseInFlight = pulseInFlight
            ) && hasUnderlyingInternet()
        ) startHealthPulse(live)
        val hadRealTraffic = snap.downTotal + snap.upTotal >=
            MIN_DOWNLOAD_BYTES
        // v3.0.7: a network/operator change under the live
        // tunnel also makes a rescan due after a 10 s grace
        // with no meaningful traffic (field report: red
        // Connection failed forever after switching network).
        val networkDue = networkChangeAt > 0L &&
            networkChangeSessionKey == downloadSessionKey &&
            RecoveryPolicy.networkChangeRescanDue(
                msSinceNetworkChange = now - networkChangeAt,
                msSinceTrafficChange = now - lastTrafficChangeAt
            )
        val due = networkDue || RecoveryPolicy.wgMasqueRescanDue(
            sessionAgeMs = sessionAge,
            msSinceTrafficChange = now - lastTrafficChangeAt,
            hadRealTraffic = hadRealTraffic
        )
        if (!due) {
            if (healthFailReason.isNotEmpty() || healthChecking) {
                clearHealthState(); refresh()
            }
            return
        }
        if (!hasUnderlyingInternet()) {
            healthChecking = true
            healthFailReason = "no_internet"
            healthRetryAt = now + RecoveryPolicy.RETRY_COUNTDOWN_MS
            refresh()
            return
        }
        // v3.1.0: silence alone never fails/rescans. Only a
        // repeatedly unanswered pulse lets recovery act; a
        // pulse in flight (or not yet failed twice) defers
        // the verdict, forcing a pulse now if none is due.
        if (!RecoveryPolicy.pulseAllowsRecovery(
                pulseFailures, pulseInFlight, now < pulseOkUntil)
        ) {
            if (!pulseInFlight) startHealthPulse(live)
            return
        }
        if (!FeatureStore.autoScan(this)) {
            // AUTO-SCAN off: honest failed state + retry button
            // (manual retry reconnects / scans on demand).
            if (healthFailReason != "config") {
                healthChecking = false
                healthFailReason = "config"
                healthRetryAt = now + RecoveryPolicy.RETRY_COUNTDOWN_MS
                refresh()
            }
            return
        }
        if (!networkDue &&
            healthFailReason.isNotEmpty() && now < healthRetryAt) return
        if (!hasUnderlyingInternet()) {
            healthChecking = true
            healthFailReason = "no_internet"
            healthRetryAt = now + RecoveryPolicy.RETRY_COUNTDOWN_MS
            refresh()
            return
        }
        if (!isScannerProfile(live)) {
            // Generic WireGuard has no scan ranges: failed
            // state with manual retry (reconnect), no fake scan.
            healthChecking = false
            healthFailReason = "config"
            healthRetryAt = now + RecoveryPolicy.RETRY_COUNTDOWN_MS
            refresh()
            return
        }
        val previous = recoveryScanAts[live.id].orEmpty()
        // A real network change bypasses the anti-loop cap:
        // the endpoint that worked on the old network may be
        // unreachable on the new one (still recorded below).
        if (!networkDue &&
            !RecoveryPolicy.recoveryScanAllowed(previous, now)) {
            // Anti-loop cap: show countdown to the allowed
            // retry instead of silently doing nothing (v3.0.5
            // fix for "AUTO-SCAN sometimes does not run").
            healthChecking = false
            healthFailReason = "config"
            healthRetryAt = RecoveryPolicy.recoveryScanRetryAt(previous, now)
            refresh()
            return
        }
        recoveryScanAts[live.id] =
            (previous + now).takeLast(RecoveryPolicy.MAX_RECOVERY_SCANS)
                .toMutableList()
        networkChangeAt = 0L
        clearHealthState()
        beginRecoveryAutoScan(live)
    }

    /**
     * v3.1.0 health pulse: one tiny HTTPS generate_204 request
     * through the live WG/MASQUE tunnel (our own traffic rides
     * it outside the ONLY_SELECTED / custom-routing
     * exemptions). Success proves the config alive and keeps
     * the session green while the user downloads nothing;
     * only repeated failure lets recovery act. At most one
     * small request per interval, only while idle.
     */
    private fun startHealthPulse(live: Profile) {
        if (pulseInFlight || !connected) return
        val key = downloadSessionKey
        pulseInFlight = true
        pulseLastAttemptAt = System.currentTimeMillis()
        Thread {
            var conn: HttpURLConnection? = null
            val ok = try {
                conn = URL("https://cp.cloudflare.com/generate_204")
                    .openConnection() as HttpURLConnection
                conn.connectTimeout = 4_000
                conn.readTimeout = 4_000
                conn.instanceFollowRedirects = false
                conn.setRequestProperty("User-Agent", "Cyber6 pulse")
                conn.responseCode == 204
            } catch (_: Exception) {
                false
            } finally {
                conn?.disconnect()
            }
            handler.post {
                if (pulseSessionKey != key) return@post
                pulseInFlight = false
                if (!connected || downloadSessionKey != key) return@post
                if (ok) {
                    pulseFailures = 0
                    pulseOkUntil = System.currentTimeMillis() +
                        RecoveryPolicy.PULSE_OK_GRACE_MS
                    // Alive on the current network: no rescan.
                    if (networkChangeSessionKey == key) {
                        networkChangeAt = 0L
                    }
                    clearHealthState()
                    refresh()
                } else {
                    pulseFailures++
                    TaskDiag.log(this,
                        "health pulse failed x$pulseFailures " +
                            "(${live.badge})")
                    // Verdict may now allow recovery; re-check
                    // immediately instead of waiting a tick.
                    checkRecoveryWatchdog()
                }
            }
        }.start()
    }

    /** Manual Retry button (v3.0.5): act now, skip countdown. */
    private fun onHealthRetry() {
        if (!connected) return
        val live = liveProfile() ?: return
        val isV2ray = live.badge !in WG_BADGES &&
            live.badge != MasqueProfile.BADGE
        clearHealthState()
        healthRetryAt = 0L
        if (isV2ray) {
            healthChecking = true
            refresh()
            startRecoveryPing(live)
            return
        }
        if (isScannerProfile(live) &&
            autoScanPhase == AutoScanPhase.IDLE
        ) {
            val now = System.currentTimeMillis()
            val previous = recoveryScanAts[live.id].orEmpty()
            recoveryScanAts[live.id] =
                (previous + now).takeLast(RecoveryPolicy.MAX_RECOVERY_SCANS)
                    .toMutableList()
            beginRecoveryAutoScan(live)
        } else {
            // Generic WG / AUTO-SCAN off: reconnect same profile.
            refresh()
            toggleConnect()
            handler.postDelayed({ if (!connected) toggleConnect() }, 1_500L)
        }
    }

    /** Ping the live V2Ray config; switch only when it fails. */
    private fun startRecoveryPing(live: Profile, confirmed: Boolean = false) {
        val key = downloadSessionKey
        val pingKey = LivePingGate.sessionKey(
            CoreState.profileId, CoreState.startedAtMillis
        )
        val downAtStart = TrafficMonitor.snapshot.downTotal
        recoveryPingInFlightKey = key
        fun done(measured: Int?) {
            if (recoveryPingInFlightKey == key) recoveryPingInFlightKey = ""
            if (measured == null || !connected ||
                LivePingGate.sessionKey(
                    CoreState.profileId, CoreState.startedAtMillis
                ) != pingKey
            ) return
            // Download moved during the ping: config is alive,
            // never switch a working config (v3.0.5).
            val moved = TrafficMonitor.snapshot.downTotal - downAtStart >=
                MIN_DOWNLOAD_BYTES
            if (measured >= 0 || moved) {
                storePingResult(live.id, if (measured >= 0) measured else live.lastPingMs)
                recoveryPingOkKey = key
                recoveryPingOkUntil =
                    System.currentTimeMillis() + RecoveryPolicy.PING_OK_GRACE_MS
                clearHealthState()
                refresh()
                return
            }
            if (!confirmed) {
                // One failed ping is not a verdict: confirm once
                // more before any switch (v3.0.5 anti-spurious).
                handler.postDelayed({
                    if (connected && healthSessionKey == key) {
                        startRecoveryPing(live, confirmed = true)
                    }
                }, 1_500L)
                return
            }
            storePingResult(live.id, -2)
            val now = System.currentTimeMillis()
            if (!hasUnderlyingInternet()) {
                healthChecking = true
                healthFailReason = "no_internet"
                healthRetryAt = now + RecoveryPolicy.RETRY_COUNTDOWN_MS
                refresh()
                return
            }
            healthChecking = false
            healthFailReason = "config"
            healthRetryAt = now + RecoveryPolicy.RETRY_COUNTDOWN_MS
            refresh()
            if (!FeatureStore.smartConnect(this)) return
            if (now - recoverySwitchAt < RecoveryPolicy.SWITCH_COOLDOWN_MS) return
            recoverySwitchAt = now
            // Exclude the current config: Smart Connect picks
            // the best OTHER config in the group.
            smartSwitchFromNotification(excludeCurrent = true, nextRank = false)
        }
        if (CoreState.engine == CoreEngine.SINGBOX) {
            measureLiveSingbox(live, pingKey) { done(it) }
            return
        }
        val socksPort = CoreState.socksPort
        if (socksPort <= 0) {
            recoveryPingInFlightKey = ""
            healthChecking = false
            healthFailReason = "config"
            healthRetryAt = System.currentTimeMillis() +
                RecoveryPolicy.RETRY_COUNTDOWN_MS
            refresh()
            return
        }
        Thread {
            val ms = LivePing.measure(socksPort)
            handler.post { done(ms) }
        }.start()
    }

    /**
     * Stop the dead WARP/MASQUE tunnel and re-run the existing
     * auto-scan flow. v3.0.5: wait for the stop with retries
     * (up to ~20 s, re-sending STOP once) instead of giving
     * up after a single 4 s check — that silent give-up was
     * "AUTO-SCAN sometimes does not run".
     */
    private fun beginRecoveryAutoScan(sel: Profile) {
        recoveryScanning = true
        autoScanStage = AutoScanStage.ENDPOINT
        scanFailed = false
        autoScanPhase = AutoScanPhase.STOPPING_FOR_SCAN
        autoScanProfileId = sel.id
        toast(S.autoScanDirectFailedNote)
        fun sendStop() {
            if (sel.badge == "MASQUE") {
                startService(
                    Intent(this, MasqueVpnService::class.java)
                        .setAction(MasqueVpnService.ACTION_STOP)
                )
            } else {
                startService(
                    Intent(this, Cyber6VpnService::class.java)
                        .setAction(Cyber6VpnService.ACTION_STOP)
                )
            }
        }
        sendStop()
        var waitedMs = 0L
        fun poll() {
            if (autoScanPhase != AutoScanPhase.STOPPING_FOR_SCAN ||
                autoScanProfileId != sel.id
            ) return
            if (CoreState.status != CoreState.Status.STARTED) {
                val profile = profiles.firstOrNull { it.id == sel.id }
                if (profile == null) endAutoScanFlow()
                else beginAutoScanFlow(profile)
                return
            }
            waitedMs += 1_000L
            if (waitedMs == 10_000L) sendStop()
            if (waitedMs >= 20_000L) {
                recoveryScanning = false
                scanFailed = true
                endAutoScanFlow()
                healthFailReason = "config"
                healthRetryAt = System.currentTimeMillis() +
                    RecoveryPolicy.RETRY_COUNTDOWN_MS
                refresh()
                return
            }
            handler.postDelayed({ poll() }, 1_000L)
        }
        handler.postDelayed({ poll() }, 1_000L)
        refresh()
    }

    private val trafficListener: () -> Unit = {
        // v2.7.1: large widget IP + location (exit when
        // connected, direct otherwise).
        if (CoreState.status == CoreState.Status.STARTED) {
            val flag = ExitInfo.flagEmoji(ExitInfo.countryCode)
            ExternalState.saveLocation(
                this, ExitInfo.exitIp,
                listOf(flag, ExitInfo.country.orEmpty())
                    .filter { it.isNotEmpty() }.joinToString(" ")
                    .ifEmpty { null }
            )
        } else {
            val flag = ExitInfo.flagEmoji(DirectInfo.countryCode)
            ExternalState.saveLocation(
                this, DirectInfo.ip,
                listOf(flag, DirectInfo.country.orEmpty())
                    .filter { it.isNotEmpty() }.joinToString(" ")
                    .ifEmpty { null }
            )
        }
        updateLiveStats()
        val healthy = downloadHealthy()
        if (healthy != lastDownloadHealthy) {
            lastDownloadHealthy = healthy
            refresh()
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var lastPhysicalKey: String? = null
    // v3.2.0 local connection-history tracking (never sent out).
    private var histPrevStatus: CoreState.Status? = null
    private var histPrevProfileId: Long = -1L
    private var histSessionRecorded: Long = -1L
    private var smartBatchRetriedFor: Int = -1
    // v3.2.0 sleep/Doze guard for the recovery watchdog.
    private var lastWatchdogTickAt: Long = 0L
    private var wakeGraceUntil: Long = 0L
    private var pendingPhysicalKey: String? = null
    private val networkWatchRunnable = object : Runnable {
        override fun run() {
            checkPhysicalNetworkChange()
            handler.postDelayed(this, 4_000L)
        }
    }
    // v1.3.4: the once-a-second tick drives the dedicated
    // session-timer view beside the headline (the sub-line no
    // longer carries the duration) — the same single tick and
    // the same CoreState.startedAtMillis as before, no second
    // timer exists.
    private val timerRunnable = object : Runnable {
        override fun run() {
            if (!connected) return
            sessionTimer.text = SessionTimer.formatElapsed(
                CoreState.startedAtMillis, System.currentTimeMillis()
            )
            val healthy = downloadHealthy()
            checkRecoveryWatchdog()
            if (healthChecking || healthFailReason.isNotEmpty()) refresh()
            handler.postDelayed(this, 1000)
            if (healthy != lastDownloadHealthy) {
                lastDownloadHealthy = healthy
                refresh()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // v0.8: theme + language FIRST (recolours Ui, sets S.fa and
        // the framework theme) — every view below reads them.
        AppSettings.applyTo(this)
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            FeatureStore.setShareHttp(this, false)
            FeatureStore.setShareLan(this, false)
            runCatching {
                stopService(Intent(this, ShareProxyService::class.java))
            }
            // v3.0.7: cold start with no engine running and
            // not Paused — any Cyber6 notification still up
            // is stale (Xiaomi close-all leftover); cancel it.
            if (!ExternalState.paused(this) &&
                !ExternalState.engineServiceRunning(this)
            ) {
                VpnNotification.cancelAllStale(this)
                TaskDiag.log(this,
                    "cold start: cancelled stale notifications")
            }
        }
        instanceRef = java.lang.ref.WeakReference(this)
        sortMode = getSharedPreferences("ui", Context.MODE_PRIVATE)
            .getInt("sort_mode", SORT_DEFAULT)
        profiles = ProfileStore.load(this)
        subscriptions = SubscriptionStore.load(this)
        // v1.5.0: reconcile the hourly auto-update alarm with the
        // subscriptions' toggles (it may have been lost to a
        // force-stop / restore since the last run).
        SubAutoUpdateScheduler.sync(this)
        // v0.9.4: per-family selections (with the one-time migration
        // of the old global key), then make each family's selection
        // valid (first-profile fallback) before anything renders.
        loadSelections()
        normalizeSelections()
        buildUi()
        showPage(0)
        subscriptions.firstOrNull { BuiltInSubscription.isBuiltIn(it) }
            ?.takeIf { it.lastUpdated == 0L && profiles.none { p -> p.group == it.id } }
            ?.let {
                pages[0].groupFilter = it.id
                buildGroupChips(pages[0])
                applyFilter(pages[0])
                updateCurrentSubscriptions()
            }
        UpdateChecker.checkOnLaunch(this)
        CoreState.addListener(coreListener)
        TrafficMonitor.addListener(trafficListener)
        ExitInfo.listener = trafficListener
        // v1.3.3: the disconnected hero shows the DIRECT
        // network's IP + country (DirectInfo) in the location
        // column — same listener, same redraw path.
        DirectInfo.listener = trafficListener
        registerXrayReceiver()
        registerMasqueReceiver()
        // v1.0: an Xray tunnel may already be up (its service lives
        // in its own process and outlives this activity) — mirror
        // its last reported state before the first refresh.
        // v3.0.5: clear a stale VPN notification left by MIUI
        // after close-all when no tunnel is actually up and
        // the session is not Paused (Pause keeps its own).
        if (CoreState.status != CoreState.Status.STARTED &&
            CoreState.status != CoreState.Status.STARTING &&
            !ExternalState.paused(this)
        ) VpnNotification.cancel(this)
        reconcileXrayState()
        // v1.1: same for a MASQUE tunnel.
        reconcileMasqueState()
        reconcileActualVpnState()
        refresh()
        handler.postDelayed(networkWatchRunnable, 4_000L)
        handleSwitchIntent(intent)
        handleExternalToggleIntent(intent)
        handleOpenProfilesIntent(intent)
        handleShareLinkIntent(intent)
        ExternalState.onCoreStateChanged(this)
        ExternalState.updateWidget(this)
        if (CoreState.status != CoreState.Status.STARTED) {
            DirectInfo.refreshIfStale()
        }
        // v1.3.4: cold-start splash (once per process; see
        // maybeShowSplash). Runs after the first refresh so the
        // hero underneath is already in its true state.
        maybeShowSplash()
    }

    override fun onPause() {
        super.onPause()
        if (onProfiles) cancelManualPingTest()
    }

    override fun onResume() {
        super.onResume()
        // Re-read the persisted PER-FAMILY selections (v0.9.4):
        // ProfileDetailActivity's "Use this profile" writes its own
        // family's key while this activity is paused, and before
        // v0.4.3 the in-memory copy was never refreshed — the
        // selection made on the detail page was lost until a cold
        // start (the WireGuard "cannot select" bug). If a family's
        // selection changed while we were away, also switch the
        // active family to it, so the hero retargets immediately.
        val ui = getSharedPreferences("ui", Context.MODE_PRIVATE)
        val storedV2 = ui.getLong(SEL_KEY_V2RAY, selectedIdV2)
        val storedWg = ui.getLong(SEL_KEY_WG, selectedIdWg)
        val storedMasque = ui.getLong(SEL_KEY_MASQUE, selectedIdMasque)
        val changedFamily = when {
            storedMasque != selectedIdMasque -> 2
            storedWg != selectedIdWg -> 1
            storedV2 != selectedIdV2 -> 0
            else -> -1
        }
        selectedIdV2 = storedV2
        selectedIdWg = storedWg
        selectedIdMasque = storedMasque
        profiles = ProfileStore.load(this)
        subscriptions = SubscriptionStore.load(this)
        normalizeSelections()
        if (changedFamily >= 0) showPage(changedFamily)
        reconcileXrayState()
        reconcileMasqueState()
        reconcileActualVpnState()
        if (::particleWave.isInitialized) {
            particleWave.visibility =
                if (FeatureStore.batteryStillEffects(this)) View.GONE
                else View.VISIBLE
        }
        // v1.1.2: re-arm the MASQUE connect watchdog (its tick
        // was dropped with the previous instance's callbacks if
        // this activity was recreated mid-attempt).
        restoreMasqueWatchdog()
        // v1.3.1: the same re-arm for the Xray connect watchdog.
        restoreXrayWatchdog()
        refresh()
        // v3.0.3: silent update check on every entry, including
        // returning from background (throttled inside).
        UpdateChecker.checkOnLaunch(this)
    }

    override fun onDestroy() {
        // v3.0.6: closing the app while disconnected must not
        // leave the VPN notification behind on MIUI. A live
        // tunnel or Pause keeps its notification; nothing is
        // disconnected here.
        if (CoreState.status != CoreState.Status.STARTED &&
            CoreState.status != CoreState.Status.STARTING &&
            !ExternalState.paused(this)
        ) {
            VpnNotification.cancel(this)
            VpnNotification.scheduleCleanup(this)
        }
        if (isFinishing) {
            FeatureStore.setShareHttp(this, false)
            FeatureStore.setShareLan(this, false)
            runCatching {
                stopService(Intent(this, ShareProxyService::class.java))
            }
        }
        if (instanceRef?.get() === this) instanceRef = null
        CoreState.removeListener(coreListener)
        TrafficMonitor.removeListener(trafficListener)
        if (ExitInfo.listener === trafficListener) ExitInfo.listener = null
        if (DirectInfo.listener === trafficListener) DirectInfo.listener = null
        xrayReceiver?.let { runCatching { unregisterReceiver(it) } }
        xrayReceiver = null
        masqueReceiver?.let { runCatching { unregisterReceiver(it) } }
        masqueReceiver = null
        // v1.2: an in-flight auto-scan dies with the activity —
        // its cap/receiver must not outlive it (the scan itself
        // is cancelled so no core instance is left probing).
        if (autoScanPhase == AutoScanPhase.SCANNING) {
            ScanTester.cancel()
            cancelMasqueAutoProbe()
        }
        if (smartPhase == SmartPhase.TESTING) {
            if (PingTester.isRunning) PingTester.cancel()
            if (XrayPing.isRunning) XrayPing.cancel(this)
        }
        endSmartFlow()
        unregisterMasqueProbeReceiver()
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    // ---------------- Xray engine state (v1.0) ----------------

    private fun registerXrayReceiver() {
        if (xrayReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                applyXrayState(XrayBridge.stateFromIntent(intent))
            }
        }
        xrayReceiver = receiver
        val filter = IntentFilter(XrayBridge.ACTION_STATE)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(receiver, filter)
        }
    }

    /**
     * v2.7.2: a remembered/bridge-reported STARTED is not proof
     * the tunnel still exists — the app may have been closed,
     * the engine process killed, or another VPN may have taken
     * over while we were away. On (re)open, verify against the
     * system: our tunnel is up only when a VPN network exists
     * AND VpnService.prepare() is null (another app's VPN makes
     * prepare() return a consent intent) AND the kill-switch
     * blocking VPN is not the one holding the slot. Otherwise
     * land on blue Disconnected, never stale Connected.
     */
    private fun reconcileActualVpnState() {
        if (CoreState.status != CoreState.Status.STARTED) return
        if (FeatureStore.proxyMode(this) &&
            CoreState.engine != CoreEngine.MASQUE
        ) return
        val cm = Cyber6App.connectivity
        @Suppress("DEPRECATION")
        val vpnUp = cm.allNetworks.any { network ->
            cm.getNetworkCapabilities(network)
                ?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        }
        val ours = vpnUp &&
            VpnService.prepare(this) == null &&
            !ExternalState.killSwitchActive(this)
        if (!ours) {
            CoreState.setStopped()
            ExternalState.onCoreStateChanged(this)
        }
    }

    /** Reconcile CoreState from the :xray process's state file. */
    private fun reconcileXrayState() {
        val state = XrayBridge.readState(this) ?: return
        applyXrayState(state)
    }

    /**
     * Mirror one Xray-service state report into CoreState (whose
     * listener drives refresh()). Guards keep a stale Xray record
     * from ever disturbing a live sing-box session, and vice versa:
     * reports are applied when the tunnel they describe is (or was)
     * the Xray one.
     */
    private fun applyXrayState(state: XrayBridge.State) {
        // v1.3.1: a FRESH report for the live attempt is the
        // :xray service's sign of life — it disarms the connect
        // watchdog's first stage (the MASQUE ack rule, verbatim).
        // Stale reports (an old state file reconciled on resume)
        // have an old stamp and never ack a new attempt.
        if (xrayAttemptAt > 0L &&
            state.reportedAtMillis >= xrayAttemptAt - 1_000L &&
            (state.status == XrayBridge.ST_STARTING ||
                state.status == XrayBridge.ST_STARTED)
        ) {
            xrayAttemptAcked = true
        }
        val singboxLive = CoreState.engine == CoreEngine.SINGBOX && CoreState.isActive
        // v3.1.1: a STARTING/STARTED report that lands after
        // the user cancelled Connecting belongs to the dead
        // attempt — never resurrect it. A genuine new attempt
        // clears the user-stop stamp in setStarting first.
        val userStopAt = CoreState.userStopAtMillis()
        if ((state.status == XrayBridge.ST_STARTING ||
                state.status == XrayBridge.ST_STARTED) &&
            userStopAt > 0L &&
            System.currentTimeMillis() - userStopAt < 15_000L &&
            CoreState.status != CoreState.Status.STARTING
        ) {
            if (state.status == XrayBridge.ST_STARTED) {
                // The tunnel came up after the cancel: stop it
                // again so no half-open tunnel is left behind.
                startService(
                    Intent(this, XrayVpnService::class.java)
                        .setAction(XrayVpnService.ACTION_STOP)
                )
            }
            return
        }
        when (state.status) {
            XrayBridge.ST_STARTING -> {
                if (!singboxLive && !(CoreState.status ==
                        CoreState.Status.STARTED &&
                        CoreState.engine == CoreEngine.XRAY &&
                        CoreState.profileId == state.profileId)) {
                    CoreState.setStarting(
                        state.profileName, state.profileId,
                        CoreEngine.XRAY, state.metricsPort
                    )
                }
            }
            XrayBridge.ST_STARTED -> {
                if (!singboxLive) {
                    if (CoreState.status != CoreState.Status.STARTED ||
                        CoreState.engine != CoreEngine.XRAY
                    ) {
                        CoreState.setStarting(
                            state.profileName, state.profileId,
                            CoreEngine.XRAY, state.metricsPort
                        )
                    }
                    CoreState.setMetricsPort(state.metricsPort)
                    // v1.3.3: the session SOCKS port rides the
                    // same report — the hero's exit lookup and
                    // the post-connect ping consume it.
                    CoreState.setSocksPort(state.socksPort)
                    CoreState.setStarted(
                        if (state.startedAtMillis > 0) state.startedAtMillis
                        else System.currentTimeMillis()
                    )
                }
            }
            XrayBridge.ST_STOPPING -> {
                if (CoreState.engine == CoreEngine.XRAY && CoreState.isActive) {
                    CoreState.setStopping()
                }
            }
            XrayBridge.ST_STOPPED -> {
                if (CoreState.engine == CoreEngine.XRAY &&
                    CoreState.status != CoreState.Status.STOPPED
                ) {
                    CoreState.setStopped()
                }
            }
            XrayBridge.ST_ERROR -> {
                // Only an error from an attempt THIS UI tracked
                // (engine already XRAY via its STARTING report) may
                // surface — a stale error file must not flash
                // "Connection failed" on every cold start.
                if (CoreState.engine == CoreEngine.XRAY) {
                    CoreState.setError(state.error)
                    // v1.3.2: the attempt ended abnormally —
                    // snapshot the logcat tail while the ring
                    // buffer still holds the :xray process's
                    // side of the story.
                    captureXrayLogcatAsync()
                }
            }
        }
    }

    // ---------------- MASQUE engine state (v1.1) ----------------

    private fun registerMasqueReceiver() {
        if (masqueReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.action) {
                    MasqueBridge.ACTION_STATE ->
                        applyMasqueState(MasqueBridge.stateFromIntent(intent))
                    MasqueBridge.ACTION_FETCH_DONE -> onMasqueFetchDone()
                }
            }
        }
        masqueReceiver = receiver
        val filter = IntentFilter().apply {
            addAction(MasqueBridge.ACTION_STATE)
            addAction(MasqueBridge.ACTION_FETCH_DONE)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(receiver, filter)
        }
    }

    /** Reconcile CoreState from the :masque process's state file. */
    private fun reconcileMasqueState() {
        val state = MasqueBridge.readState(this) ?: return
        applyMasqueState(state)
    }

    /**
     * Mirror one MASQUE-service state report into CoreState — the
     * [applyXrayState] pattern with MASQUE guards: a report is
     * applied only when no OTHER engine's session is live, and
     * STOPPED/ERROR only touch a session CoreState already tracks
     * as MASQUE.
     */
    private fun applyMasqueState(state: MasqueBridge.State) {
        // v1.1.3: remember the attempt's stage marker from EVERY
        // report (stage-only markers included) — it is how a dead
        // attempt's failure point is named.
        if (state.stage.isNotEmpty()) masqueLastStage = state.stage
        // v1.1.1: a FRESH report (stamped at report() time, at or
        // after this attempt's tap) is the :masque service's sign
        // of life — it disarms the connect watchdog's first stage.
        // Stale reports (an old state file reconciled on resume)
        // have an old stamp and never ack a new attempt.
        if (masqueAttemptAt > 0L &&
            state.reportedAtMillis >= masqueAttemptAt - 1_000L &&
            (state.status == MasqueBridge.ST_STARTING ||
                state.status == MasqueBridge.ST_STARTED)
        ) {
            masqueAttemptAcked = true
        }
        // v1.1.3 STICKY ERROR: once a MASQUE attempt has landed
        // in ERROR, the hero KEEPS that error (status + message)
        // until the user acts — a later STOPPED/STARTING/STOPPING
        // report for the same dead attempt must not silently
        // reset the hero to idle/"Not connected" (the v1.1.2
        // on-device failure could vanish exactly this way: the
        // error was real but evanescent). A NEW attempt cannot be
        // hidden by this guard: it starts in toggleConnect, whose
        // armMasqueAttempt() calls CoreState.setStarting (leaving
        // ERROR) BEFORE the service's reports for it can arrive.
        // A late STARTED still recovers (documented behaviour),
        // and a fresher ERROR replaces the message.
        val masqueErrorSticky = CoreState.engine == CoreEngine.MASQUE &&
            CoreState.status == CoreState.Status.ERROR
        val otherLive = CoreState.isActive && CoreState.engine != CoreEngine.MASQUE
        // v3.1.1: same cancelled-attempt guard as Xray above.
        val userStopAt = CoreState.userStopAtMillis()
        if ((state.status == MasqueBridge.ST_STARTING ||
                state.status == MasqueBridge.ST_STARTED) &&
            userStopAt > 0L &&
            System.currentTimeMillis() - userStopAt < 15_000L &&
            CoreState.status != CoreState.Status.STARTING
        ) {
            if (state.status == MasqueBridge.ST_STARTED) {
                startService(
                    Intent(this, MasqueVpnService::class.java)
                        .setAction(MasqueVpnService.ACTION_STOP)
                )
            }
            return
        }
        when (state.status) {
            MasqueBridge.ST_STARTING -> {
                if (!otherLive && !masqueErrorSticky &&
                    !(CoreState.status == CoreState.Status.STARTED &&
                        CoreState.engine == CoreEngine.MASQUE &&
                        CoreState.profileId == state.profileId)) {
                    CoreState.setStarting(
                        state.profileName, state.profileId, CoreEngine.MASQUE, 0
                    )
                }
            }
            MasqueBridge.ST_STARTED -> {
                if (!otherLive) {
                    if (CoreState.status != CoreState.Status.STARTED ||
                        CoreState.engine != CoreEngine.MASQUE
                    ) {
                        CoreState.setStarting(
                            state.profileName, state.profileId, CoreEngine.MASQUE, 0
                        )
                    }
                    CoreState.setStarted(
                        if (state.startedAtMillis > 0) state.startedAtMillis
                        else System.currentTimeMillis()
                    )
                }
            }
            MasqueBridge.ST_STOPPING -> {
                if (CoreState.engine == CoreEngine.MASQUE && CoreState.isActive) {
                    CoreState.setStopping()
                }
            }
            MasqueBridge.ST_STOPPED -> {
                // v1.1.3: !masqueErrorSticky — see the guard
                // above; a STOPPED trailing an ERROR (service
                // teardown after reporting the failure) must not
                // erase the error the user needs to read.
                if (CoreState.engine == CoreEngine.MASQUE &&
                    CoreState.status != CoreState.Status.STOPPED &&
                    !masqueErrorSticky
                ) {
                    CoreState.setStopped()
                }
            }
            MasqueBridge.ST_ERROR -> {
                if (CoreState.engine == CoreEngine.MASQUE) {
                    CoreState.setError(state.error)
                }
            }
        }
    }

    override fun onBackPressed() {
        when {
            sheetOpen -> hideImportSheet()
            drawerOpen -> closeDrawer()
            // v0.9.1: back from the profiles screen returns HOME.
            onProfiles -> showScreen(profiles = false)
            else -> super.onBackPressed()
        }
    }

    private fun dp(v: Int) = Ui.dp(this, v)

    private fun sessionLine(): String {
        // v0.9.4: while connected, the status line tells the truth
        // about the LIVE tunnel — if the user switched family after
        // connecting, the hero's target is another profile, so the
        // actually-connected one is named here explicitly.
        // v1.3.4: the session duration moved out of this line into
        // its own view beside the headline (see SessionTimer).
        val live = liveProfile()
        val prefix = if (live != null && live.id != heroSel()?.id) "${live.name} · " else ""
        return "$prefix${S.secureLine}"
    }

    private fun formatBytes(bytes: Long): String {
        if (bytes < 0) return S.dash
        val units = arrayOf("B", "KB", "MB", "GB", "TB")
        var value = bytes.toDouble()
        var unit = 0
        while (value >= 1024 && unit < units.size - 1) {
            value /= 1024
            unit++
        }
        return if (unit == 0) "${bytes} B"
        else String.format("%.1f %s", value, units[unit])
    }

    // ---------------- UI ----------------

    private fun buildUi() {
        val rootFrame = FrameLayout(this).apply {
            setBackgroundColor(Ui.BG)
            clipChildren = false
            clipToPadding = false
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ui.BG)
            // The connect hero's rings/sonar must never be clipped by
            // an ancestor (v0.6 bug class) — keep clipping off here.
            clipChildren = false
            clipToPadding = false
        }
        rootFrame.addView(root, FrameLayout.LayoutParams(-1, -1))

        // --- screens (v0.9.1): HOME (hero only) / PROFILES (lists) ---
        val screenFrame = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
        }

        // HOME: top bar + hero + particle wave at the bottom edge.
        // No profile list here at all — tapping the hero's
        // selected-profile line opens the profiles screen, where
        // the list gets the full height (bottom-nav tabs only
        // switch the family context; they never open it, v0.9.2).
        homeScreen = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ui.BG)
            clipChildren = false
            clipToPadding = false
        }
        buildTopBar(homeScreen)
        heroView = buildHero()
        // v0.9.2: the hero fills ALL the space between the top bar
        // and the particle wave, and its own internal spacer pushes
        // the stat/info cards down to the bottom of that space (see
        // buildHero) — in v0.8–v0.9.1 the hero was wrap-height, so
        // everything huddled at the top and the flexible spacer sat
        // uselessly BELOW the whole hero, above the wave.
        homeScreen.addView(heroView, LinearLayout.LayoutParams(-1, 0, 1f))
        particleWave = ParticleWaveView(this).apply { accent = Ui.NEON }
        homeScreen.addView(particleWave, LinearLayout.LayoutParams(-1, dp(26)))
        screenFrame.addView(homeScreen, FrameLayout.LayoutParams(-1, -1))

        // PROFILES: its own top bar (back + title) and the two
        // family pages; each page's ListView now gets the full
        // screen height between this bar and the bottom nav.
        profilesScreen = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ui.BG)
            visibility = View.GONE
        }
        buildProfilesTopBar(profilesScreen)
        val frame = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
        }
        testAllButtons = mutableListOf()
        pages = listOf(
            makePage(S.pageV2Ray, isWireGuard = false),
            makePage(S.pageWireGuard, isWireGuard = true),
            makePage(S.pageMasque, isWireGuard = false, isMasque = true)
        )
        for (p in pages) frame.addView(p.container, FrameLayout.LayoutParams(-1, -1))
        profilesScreen.addView(frame, LinearLayout.LayoutParams(-1, 0, 1f))
        screenFrame.addView(profilesScreen, FrameLayout.LayoutParams(-1, -1))

        root.addView(screenFrame, LinearLayout.LayoutParams(-1, 0, 1f))

        buildBottomNav(root)
        buildDrawer(rootFrame)
        buildImportSheet(rootFrame)

        appRoot = rootFrame
        setContentView(rootFrame)
        AppSettings.styleWindow(this, rootFrame)
    }

    /**
     * v1.3.4: the cold-start splash — the C6 mark glows in over
     * ~600 ms on the app background, then the overlay fades out.
     * Process-lifetime flag ([splashShown]): a rotation/recreate
     * never replays it; only a true cold start (new process)
     * does. The overlay never consumes touches, so the hero is
     * usable underneath the moment it is laid out — the splash
     * delays nothing.
     */
    private fun maybeShowSplash() {
        if (splashShown) return
        splashShown = true
        val overlay = FrameLayout(this).apply {
            setBackgroundColor(Ui.BG)
            isClickable = false
        }
        val halo = View(this).apply {
            background = Ui.haloBg()
            alpha = 0f
        }
        overlay.addView(halo, FrameLayout.LayoutParams(dp(190), dp(190), Gravity.CENTER))
        val logo = LogoView(this).apply {
            alpha = 0f
            scaleX = 0.84f
            scaleY = 0.84f
            translationY = dp(14).toFloat()
        }
        overlay.addView(logo, FrameLayout.LayoutParams(dp(96), dp(96), Gravity.CENTER))
        val wordmark = TextView(this).apply {
            text = "CYBER6"
            textSize = 17f
            letterSpacing = 0.32f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Ui.NEON)
            alpha = 0f
            translationY = dp(10).toFloat()
        }
        overlay.addView(wordmark, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER).apply {
            topMargin = dp(124)
        })
        appRoot.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        logo.animate().alpha(1f).scaleX(1f).scaleY(1f).translationY(0f)
            .setDuration(680).setInterpolator(DecelerateInterpolator(1.6f)).start()
        halo.animate().alpha(0.9f).scaleX(1.18f).scaleY(1.18f)
            .setDuration(760).setInterpolator(DecelerateInterpolator()).start()
        wordmark.animate().alpha(1f).translationY(0f)
            .setStartDelay(180).setDuration(520)
            .setInterpolator(DecelerateInterpolator()).start()
        overlay.postDelayed({
            overlay.animate().alpha(0f).setDuration(340)
                .setInterpolator(DecelerateInterpolator())
                .withEndAction { (overlay.parent as? ViewGroup)?.removeView(overlay) }
                .start()
        }, 780)
    }

    /** Top bar: hamburger (visual left in LTR) … logo + name (visual right). No overflow menu. */
    private fun buildTopBar(root: LinearLayout) {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), 0, dp(14), 0)
            setBackgroundColor(Ui.BG_PURE)
        }
        val burger = GlyphView(this, GlyphView.HAMBURGER).apply {
            color = Ui.TEXT
            isClickable = true
            background = Ui.pressBg()
            contentDescription = S.settings
            setOnClickListener { openDrawer() }
        }
        // v2.1.2: hamburger only — no top-right brand/icon.
        bar.addView(burger, LinearLayout.LayoutParams(dp(46), dp(46)))
        root.addView(bar, LinearLayout.LayoutParams(-1, dp(54)))
    }

    /** Profiles screen top bar: back arrow (→ home) + "Profiles — <family>", same custom-bar treatment as the sub-activities. */
    private fun buildProfilesTopBar(root: LinearLayout) {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Ui.BG_PURE)
            setPadding(dp(6), 0, dp(16), 0)
        }
        val backBtn = GlyphView(this, GlyphView.BACK).apply {
            color = Ui.TEXT
            isClickable = true
            background = Ui.pressBg()
            contentDescription = S.profilesTitle
            setOnClickListener { showScreen(profiles = false) }
        }
        bar.addView(backBtn, LinearLayout.LayoutParams(dp(46), dp(46)))
        profilesTitle = TextView(this).apply {
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Ui.TEXT)
            setPadding(dp(6), 0, 0, 0)
        }
        bar.addView(profilesTitle)
        root.addView(bar, LinearLayout.LayoutParams(-1, dp(54)))
        root.addView(View(this).apply { setBackgroundColor(Ui.CARD_BORDER) },
            LinearLayout.LayoutParams(-1, dp(1)))
    }

    /** Switch between the HOME (hero) and PROFILES (lists) screens. */
    private fun showScreen(profiles: Boolean) {
        val leavingProfiles = !profiles && onProfiles
        onProfiles = profiles
        homeScreen.visibility = if (profiles) View.GONE else View.VISIBLE
        profilesScreen.visibility = if (profiles) View.VISIBLE else View.GONE
        if (::bottomNav.isInitialized) {
            bottomNav.visibility = if (profiles) View.GONE else View.VISIBLE
        }
        syncProfilesTitle()
        updateNavHighlight()
        // Back must feel instant: switch screens FIRST, then
        // cancel the ping test (its cleanup runs off the UI
        // thread — see cancelManualPingTest).
        if (leavingProfiles) cancelManualPingTest()
    }

    private fun syncProfilesTitle() {
        if (!::profilesTitle.isInitialized) return
        val family = when (currentPage) {
            0 -> S.pageV2Ray
            1 -> S.pageWireGuard
            else -> S.pageMasque
        }
        profilesTitle.text = "${S.profilesTitle} · $family"
    }

    /**
     * Bottom-nav click (v0.9.2 behaviour change, user request):
     * a tab tap ALWAYS lands on the HOME (hero) screen — it never
     * opens the profiles screen and never stays on it. The tap
     * switches the active family context ([currentPage] + the nav
     * highlight); the profiles screen is reached solely through
     * the hero's selected-profile line, which opens the ACTIVE
     * family's profiles.
     *
     * v0.9.4 (superseding v0.9.2's global selection): selection is
     * PER FAMILY, so the tap also RETARGETS the hero — selected
     * line, state colours and Connect now use the newly active
     * family's own selected profile (hence the refresh). A live
     * tunnel is untouched: it keeps running, and the status line
     * keeps naming the actually-connected profile (see
     * [sessionLine] / [liveProfile]).
     */
    private fun onNavClicked(idx: Int) {
        showPage(idx)
        if (onProfiles) showScreen(profiles = false)
        refresh()
    }

    /**
     * Which bottom-nav tab is highlighted: the ACTIVE family
     * ([currentPage]) — on both screens (v0.9.2; before, HOME
     * highlighted the selected profile's family instead, which
     * fought the tab-as-context-switch behaviour).
     */
    private fun updateNavHighlight() {
        if (!::navLabels.isInitialized) return
        val active = currentPage
        navLabels.forEachIndexed { i, label ->
            val isActive = i == active
            label.setTextColor(if (isActive) Ui.NEON else Ui.TEXT_SECONDARY)
            Ui.glow(label, isActive)
            // v1.3.4: the tab icons are drawn glyphs — colour them
            // through the glyph's own paint (no text glow).
            navIcons[i].color = if (isActive) Ui.NEON else Ui.TEXT_MUTED
            navIndicators[i].visibility = if (isActive) View.VISIBLE else View.INVISIBLE
        }
    }

    private fun buildHero(): LinearLayout {
        val hero = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(16), dp(8), dp(16), dp(4))
            clipChildren = false
            clipToPadding = false
        }

        heroTitle = TextView(this).apply {
            text = "CYBER6"
            textSize = 34f
            setTypeface(typeface, Typeface.BOLD)
            letterSpacing = 0.10f
            setTextColor(Ui.NEON_SOFT)
            setShadowLayer(18f, 0f, 0f, Ui.NEON)
            gravity = Gravity.CENTER
        }
        hero.addView(heroTitle)
        titleUnderline = View(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.TRANSPARENT, Ui.NEON, Color.TRANSPARENT)
            )
        }
        hero.addView(titleUnderline, LinearLayout.LayoutParams(dp(170), dp(3)).apply {
            topMargin = dp(2)
        })

        connectBtn = ConnectButtonView(this).apply {
            setOnClickListener { heroSwitchTarget()?.let { switchConnectionTo(it) } ?: toggleConnect() }
        }
        hero.addView(connectBtn, LinearLayout.LayoutParams(dp(248), dp(248)).apply {
            topMargin = dp(2)
        })

        // v1.3.4: headline + session timer on ONE row — the
        // duration sits beside «Connected», ticking once a
        // second, and is visible only while connected.
        val statusRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        statusTitle = TextView(this).apply {
            textSize = 17f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Ui.NEON)
            gravity = Gravity.CENTER
            setPadding(0, dp(2), 0, 0)
        }
        statusRow.addView(statusTitle)
        sessionTimer = TextView(this).apply {
            text = "00:00"
            textSize = 15f
            typeface = Typeface.MONOSPACE
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Ui.NEON)
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(2), 0, 0)
            visibility = View.GONE
        }
        Ui.tabular(sessionTimer)
        statusRow.addView(sessionTimer)
        hero.addView(statusRow)
        statusSub = TextView(this).apply {
            textSize = 12.5f
            setTextColor(Ui.TEXT_SECONDARY)
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(2), dp(24), 0)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        hero.addView(statusSub)
        retryBtn = TextView(this).apply {
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Ui.STATE_YELLOW)
            gravity = Gravity.CENTER
            setPadding(dp(18), dp(6), dp(18), dp(6))
            visibility = View.GONE
            setOnClickListener { onHealthRetry() }
        }
        hero.addView(retryBtn)

        // v0.9.11: the breathing room lives HERE — between the top
        // block (title / connect button / status lines) and the
        // compact bottom group (selected line + stat cards + info
        // card), which is thereby anchored to the bottom of the
        // hero, just above the particle wave. (v0.9.2 put this
        // spacer BELOW the selected line; the user asked for the
        // line directly above the cards, as one compact group —
        // see their reference screenshot.) Total fixed hero
        // content is unchanged (~484dp, the v0.8 budget), so on a
        // ~800dp screen the spacer absorbs the slack and nothing
        // overflows; the connect button is NOT shrunk.
        hero.addView(View(this), LinearLayout.LayoutParams(-1, 0, 1f))

        // Selected-profile line: ● Selected | name ›
        val selLine = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(7), dp(10), dp(7))
            isClickable = true
            background = Ui.pressBg()
            setOnClickListener {
                // The selected-profile line is the ONLY door to the
                // profiles screen (v0.9.1), and since v0.9.2 it opens
                // the ACTIVE family's profiles — the family context
                // the bottom-nav tabs set — rather than jumping to
                // wherever the selected profile happens to live.
                showPage(currentPage)
                showScreen(profiles = true)
            }
        }
        selDot = TextView(this).apply {
            text = "●"
            textSize = 10f
            setTextColor(Ui.NEON)
        }
        selLine.addView(selDot)
        selLine.addView(TextView(this).apply {
            text = "  ${S.selectedLabel}"
            textSize = 12.5f
            setTextColor(Ui.TEXT_SECONDARY)
        })
        selLine.addView(TextView(this).apply {
            text = "  |  "
            textSize = 12.5f
            setTextColor(Ui.TEXT_MUTED)
        })
        selName = TextView(this).apply {
            textSize = 13.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Ui.NEON)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        selLine.addView(selName, LinearLayout.LayoutParams(0, -2, 1f))
        selChevron = GlyphView(this, GlyphView.CHEVRON).apply { color = Ui.TEXT_MUTED }
        selLine.addView(selChevron, LinearLayout.LayoutParams(dp(18), dp(18)))
        hero.addView(selLine, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })

        // Download / Upload stat cards — directly under the
        // selected line (v0.9.11 compact bottom group).
        val stats = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
            // v1.8.3: traffic cards appear only after connect;
            // updateLiveStats owns the visibility from here.
            visibility = View.GONE
        }
        statsRow = stats
        // v0.9.11: the cards' backgrounds, arrow discs/glyphs and
        // labels are kept as fields so applyCardChrome() can drive
        // their colours from the hero state (see retargetCardChrome).
        val cardBgs = mutableListOf<GradientDrawable>()
        val dBgs = mutableListOf<GradientDrawable>()
        val glyphs = mutableListOf<GlyphView>()
        val cardLabels = mutableListOf<TextView>()
        fun statCard(down: Boolean): Pair<TextView, TextView> {
            val cardBg = Ui.cardBg(this@MainActivity, false, 14)
            cardBgs.add(cardBg)
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = cardBg
                setPadding(dp(12), dp(9), dp(12), dp(9))
            }
            val discBg = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Ui.NEON_TINT)
                setStroke(dp(1), Ui.NEON)
            }
            dBgs.add(discBg)
            val disc = FrameLayout(this).apply {
                background = discBg
            }
            val glyph = GlyphView(
                this@MainActivity,
                if (down) GlyphView.ARROW_DOWN else GlyphView.ARROW_UP
            ).apply { color = Ui.NEON }
            glyphs.add(glyph)
            disc.addView(
                glyph,
                FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER)
            )
            card.addView(disc, LinearLayout.LayoutParams(dp(38), dp(38)))
            val texts = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), 0, 0, 0)
            }
            val cardLabel = TextView(this@MainActivity).apply {
                text = if (down) S.download else S.upload
                textSize = 11.5f
                setTextColor(Ui.TEXT_SECONDARY)
            }
            cardLabels.add(cardLabel)
            texts.addView(cardLabel)
            val value = TextView(this@MainActivity).apply {
                text = "0 B"
                textSize = 17f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(Ui.TEXT)
            }
            Ui.tabular(value) // v1.3.4: figures must not jitter
            texts.addView(value)
            val speed = TextView(this@MainActivity).apply {
                text = "0 B/s"
                textSize = 11f
                typeface = Typeface.MONOSPACE
                setTextColor(Ui.TEXT_MUTED)
            }
            Ui.tabular(speed)
            texts.addView(speed)
            card.addView(texts)
            // v1.3.4: light-theme cards lift on a soft shadow.
            Ui.applyCardShadow(this@MainActivity, card, 3)
            stats.addView(card, LinearLayout.LayoutParams(0, -2, 1f).apply {
                if (down) marginEnd = dp(5) else marginStart = dp(5)
            })
            return value to speed
        }
        val (dv, ds) = statCard(true)
        val (uv, us) = statCard(false)
        downValue = dv; downSpeed = ds; upValue = uv; upSpeed = us
        statCardBgs = cardBgs; discBgs = dBgs
        arrowGlyphs = glyphs; statLabels = cardLabels
        hero.addView(stats, LinearLayout.LayoutParams(-1, -2))

        // 3-column info card.
        val infoBg = Ui.cardBg(this@MainActivity, false, 14)
        infoCardBg = infoBg
        val info = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = infoBg
            setPadding(dp(6), dp(9), dp(6), dp(9))
        }
        val icons = mutableListOf<GlyphView>()
        val labels = mutableListOf<TextView>()
        val values = mutableListOf<TextView>()
        val dividers = mutableListOf<View>()
        val cols = mutableListOf<LinearLayout>()
        for (i in 0..3) {
            if (i > 0) {
                val divider = View(this).apply { setBackgroundColor(Ui.CARD_BORDER) }
                dividers.add(divider)
                info.addView(divider,
                    LinearLayout.LayoutParams(dp(1), -1).apply {
                        setMargins(0, dp(4), 0, dp(4))
                    })
            }
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
            }
            val icon = GlyphView(this, GlyphView.GAUGE).apply { color = Ui.NEON }
            col.addView(icon, LinearLayout.LayoutParams(dp(24), dp(24)))
            val label = TextView(this).apply {
                textSize = 10.5f
                setTypeface(typeface, Typeface.BOLD)
                letterSpacing = 0.08f
                setTextColor(Ui.TEXT_MUTED)
                gravity = Gravity.CENTER
                setPadding(0, dp(3), 0, 0)
            }
            col.addView(label)
            val value = TextView(this).apply {
                textSize = 13.5f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(Ui.TEXT)
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(4), dp(2), dp(4), 0)
            }
            // v1.3.4: tabular figures (ping ms, LOG line count)
            // so the columns don't jitter as values change.
            Ui.tabular(value)
            col.addView(value)
            icons.add(icon); labels.add(label); values.add(value); cols.add(col)
            info.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        }
        // v1.2.2: the third column is the LOG card while connected —
        // tapping it opens the core-log view (CoreLog). The tap works
        // in every state, so a failed session's log stays readable
        // after disconnect too.
        // Column order changes with state (v1.9.2: NETWORK
        // stays after connecting, user request):
        // connected = NETWORK | PING | COUNTRY | LOG
        // (WG/MASQUE hide PING -> NETWORK | COUNTRY | LOG),
        // disconnected = NETWORK | COUNTRY | feature toggle
        // (SMART on V2Ray, AUTO-SCAN on WG/MASQUE; LOG hidden).
        cols[3].setOnClickListener {
            if (connected) showCoreLog()
        }
        cols[2].setOnClickListener {
            if (!connected) toggleHeroFeature()
        }
        cols[1].setOnClickListener {
            if (connected) onPingCardTapped()
        }
        // v1.3.3: the location column (1) renders TWO lines —
        // flag + country, then the IP beneath it (see
        // locationText) — in both the connected (exit) and
        // disconnected (direct) states.
        values[0].maxLines = 2
        values[1].maxLines = 3
        // v3.0.6: COUNTRY column is country / IP / clean-IP
        // score — three lines; maxLines=2 clipped the score
        // (the "score never shows" field report).
        values[2].maxLines = 3
        infoIcons = icons; infoLabels = labels; infoValues = values
        infoDividers = dividers
        infoCols = cols
        // v1.3.4: light-theme soft shadow (dark lifts by surface).
        Ui.applyCardShadow(this, info, 3)
        hero.addView(info, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })

        // v0.9.11: initialise the card-chrome + headline colours
        // from the (already applied) theme palette, then paint the
        // idle chrome once. refresh() retargets them on every
        // state change from here on.
        cardAccent = Ui.NEON
        cardBorder = Ui.CARD_BORDER
        statLabelColor = Ui.TEXT_SECONDARY
        infoLabelColor = Ui.TEXT_MUTED
        statusTitleColor = Ui.NEON
        applyCardChrome()

        return hero
    }

    private fun buildBottomNav(root: LinearLayout) {
        root.addView(View(this).apply { setBackgroundColor(Ui.CARD_BORDER) },
            LinearLayout.LayoutParams(-1, dp(1)))
        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Ui.BG_PURE)
        }
        val labels = mutableListOf<TextView>()
        val icons = mutableListOf<GlyphView>()
        val indicators = mutableListOf<View>()
        // v1.3.4: the tabs join the drawer's line-icon set — the
        // old text glyphs (◆ ● ▲) were a different visual language
        // (font-dependent shapes, uneven weights). Bolt = V2Ray,
        // Shield = WireGuard, Mask = MASQUE; one stroke weight.
        val glyphKinds = listOf(GlyphView.BOLT, GlyphView.SHIELD, GlyphView.MASK)
        for ((idx, name) in listOf(S.pageV2Ray, S.pageWireGuard, S.pageMasque).withIndex()) {
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(0, dp(5), 0, dp(7))
                isClickable = true
                background = Ui.pressBg()
                setOnClickListener { onNavClicked(idx) }
            }
            val indicator = View(this).apply { background = pillDrawable() }
            item.addView(indicator, LinearLayout.LayoutParams(dp(28), dp(3)).apply { bottomMargin = dp(4) })
            val icon = GlyphView(this, glyphKinds[idx]).apply { color = Ui.TEXT_MUTED }
            item.addView(icon, LinearLayout.LayoutParams(dp(22), dp(22)))
            val label = TextView(this).apply {
                text = name
                textSize = 14f
                setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER
            }
            item.addView(label)
            labels.add(label); icons.add(icon); indicators.add(indicator)
            nav.addView(item, LinearLayout.LayoutParams(0, -1, 1f))
        }
        navLabels = labels; navIcons = icons; navIndicators = indicators
        bottomNav = nav
        root.addView(nav, LinearLayout.LayoutParams(-1, dp(64)))
    }

    private fun pillDrawable() = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(999).toFloat()
        setColor(Ui.NEON)
    }

    // ---------------- drawer (v0.8) ----------------

    private fun buildDrawer(rootFrame: FrameLayout) {
        drawerScrim = View(this).apply {
            setBackgroundColor(Color.argb(150, 0, 0, 0))
            visibility = View.GONE
            alpha = 0f
            setOnClickListener { closeDrawer() }
        }
        rootFrame.addView(drawerScrim, FrameLayout.LayoutParams(-1, -1))

        drawerPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(24).toFloat()
                setColor(Ui.BG_PURE)
                setStroke(dp(1), Ui.CARD_BORDER)
            }
            setPadding(dp(14), dp(20), dp(14), dp(14))
            visibility = View.GONE
            elevation = dp(10).toFloat()
        }
        // Header like the reference: centred logo, name, subtitle.
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        header.addView(LogoView(this), LinearLayout.LayoutParams(dp(56), dp(56)))
        header.addView(TextView(this).apply {
            text = "Cyber6"
            textSize = 21f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Ui.TEXT)
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, 0)
        })
        header.addView(TextView(this).apply {
            text = S.secureTools
            textSize = 12.5f
            setTextColor(Ui.TEXT_MUTED)
            gravity = Gravity.CENTER
            setPadding(0, dp(2), 0, 0)
        })
        drawerPanel.addView(header)
        drawerPanel.addView(View(this).apply { setBackgroundColor(Ui.CARD_BORDER) },
            LinearLayout.LayoutParams(-1, dp(1)).apply {
                setMargins(dp(4), dp(16), dp(4), dp(10))
            })

        val scroll = android.widget.ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
        }
        val menu = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        scroll.addView(menu)
        drawerPanel.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        drawerConfigsRow = drawerItem(GlyphView.FILE, S.configsLabel, null) {
            closeDrawer()
            showScreen(profiles = true)
            refresh()
        }
        menu.addView(drawerConfigsRow)
        fun openSettings(mode: String) {
            closeDrawer()
            startActivity(
                Intent(this, SettingsActivity::class.java)
                    .putExtra(SettingsActivity.EXTRA_MODE, mode)
            )
        }
        menu.addView(drawerItem(GlyphView.GAUGE, S.speedTest, null) {
            closeDrawer()
            startActivity(Intent(this, SpeedTestActivity::class.java))
        })
        menu.addView(drawerItem(GlyphView.LIST, S.logsLabel, null) {
            openSettings(SettingsActivity.MODE_LOGS)
        })
        menu.addView(drawerItem(GlyphView.BOLT, S.batteryLabel, null) {
            openSettings(SettingsActivity.MODE_BATTERY)
        })
        menu.addView(drawerItem(GlyphView.SHIELD, S.iranRoutingLabel, null) {
            openSettings(SettingsActivity.MODE_IRAN)
        })
        menu.addView(drawerItem(GlyphView.THEME, S.generalSettings, null) {
            openSettings(SettingsActivity.MODE_GENERAL)
        })
        drawerV2RaySettingsRow =
            drawerItem(GlyphView.SHIELD, S.xraySettings, null) {
                openSettings(SettingsActivity.MODE_XRAY)
            }
        menu.addView(drawerV2RaySettingsRow)
        drawerWireGuardSettingsRow =
            drawerItem(GlyphView.SHIELD, S.wireguardSettings, null) {
                openSettings(SettingsActivity.MODE_WIREGUARD)
            }
        menu.addView(drawerWireGuardSettingsRow)
        drawerMasqueSettingsRow =
            drawerItem(GlyphView.SHIELD, S.masqueSettings, null) {
                openSettings(SettingsActivity.MODE_MASQUE)
            }
        menu.addView(drawerMasqueSettingsRow)
        menu.addView(drawerItem(GlyphView.INFO, Guide.label, null) {
            closeDrawer()
            Guide.show(this)
        })
        menu.addView(drawerItem(GlyphView.INFO, S.supportLabel, null) {
            openSettings(SettingsActivity.MODE_SUPPORT)
        })
        menu.addView(drawerItem(GlyphView.SYNC, S.backupRestore, null) {
            closeDrawer()
            showBackupDialog()
        })

        drawerPanel.addView(View(this).apply { setBackgroundColor(Ui.CARD_BORDER) },
            LinearLayout.LayoutParams(-1, dp(1)).apply {
                setMargins(dp(4), dp(10), dp(4), dp(10))
            })
        // Theme segmented control, same style as language below.
        val themeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), 0, dp(6), dp(10))
        }
        themeRow.addView(GlyphView(this, GlyphView.THEME).apply {
            color = Ui.TEXT_MUTED
        }, LinearLayout.LayoutParams(dp(24), dp(24)))
        themeRow.addView(TextView(this).apply {
            text = S.themeLabel
            textSize = 14f
            setTextColor(Ui.TEXT)
            setPadding(dp(12), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        val themeSegment = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(12).toFloat()
                setColor(Ui.CARD)
                setStroke(dp(1), Ui.CARD_BORDER)
            }
            setPadding(dp(3), dp(3), dp(3), dp(3))
        }
        fun themeButton(label: String, theme: String): TextView {
            val selected = AppSettings.theme(this) == theme
            return TextView(this).apply {
                text = label
                textSize = 13f
                gravity = Gravity.CENTER
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(if (selected) Color.WHITE else Ui.TEXT_MUTED)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(9).toFloat()
                    setColor(if (selected) Ui.NEON else Color.TRANSPARENT)
                }
                setPadding(dp(9), dp(7), dp(9), dp(7))
                isClickable = true
                setOnClickListener {
                    if (AppSettings.theme(this@MainActivity) != theme) {
                        AppSettings.setTheme(this@MainActivity, theme)
                        recreate()
                    }
                }
            }
        }
        themeSegment.addView(themeButton(S.themeLight, AppSettings.THEME_LIGHT))
        themeSegment.addView(themeButton(S.themeDark, AppSettings.THEME_DARK))
        themeSegment.addView(themeButton(S.themeSystem, AppSettings.THEME_SYSTEM))
        themeRow.addView(themeSegment)
        drawerPanel.addView(themeRow)
        // Language segmented control, like the reference.
        val langRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), 0, dp(6), 0)
        }
        langRow.addView(GlyphView(this, GlyphView.GLOBE).apply {
            color = Ui.TEXT_MUTED
        }, LinearLayout.LayoutParams(dp(24), dp(24)))
        langRow.addView(TextView(this).apply {
            text = S.languageLabel
            textSize = 14f
            setTextColor(Ui.TEXT)
            setPadding(dp(12), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        val segment = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(12).toFloat()
                setColor(Ui.CARD)
                setStroke(dp(1), Ui.CARD_BORDER)
            }
            setPadding(dp(3), dp(3), dp(3), dp(3))
        }
        fun langButton(label: String, lang: String): TextView {
            val selected = AppSettings.lang(this) == lang
            return TextView(this).apply {
                text = label
                textSize = 13f
                gravity = Gravity.CENTER
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(if (selected) Color.WHITE else Ui.TEXT_MUTED)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(9).toFloat()
                    setColor(if (selected) Ui.NEON else Color.TRANSPARENT)
                }
                setPadding(dp(14), dp(7), dp(14), dp(7))
                isClickable = true
                setOnClickListener {
                    if (AppSettings.lang(this@MainActivity) != lang) {
                        AppSettings.setLang(this@MainActivity, lang)
                        recreate()
                    }
                }
            }
        }
        segment.addView(langButton(S.langPersian, AppSettings.LANG_FA))
        segment.addView(langButton(S.langEnglish, AppSettings.LANG_EN))
        langRow.addView(segment)
        drawerPanel.addView(langRow)

        val lp = FrameLayout.LayoutParams(dp(304), -1).apply { gravity = Gravity.START }
        rootFrame.addView(drawerPanel, lp)
        syncDrawerValues()
    }

    private fun drawerItem(
        iconKind: Int,
        label: String,
        valueView: TextView?,
        onClick: () -> Unit
    ): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            isClickable = true
            setOnClickListener { onClick() }
        }
        row.addView(GlyphView(this, iconKind).apply { color = Ui.TEXT_MUTED },
            LinearLayout.LayoutParams(dp(24), dp(24)))
        row.addView(TextView(this).apply {
            text = label
            textSize = 15f
            setTextColor(Ui.TEXT)
            setPadding(dp(14), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        if (valueView != null) {
            valueView.apply {
                textSize = 12.5f
                setTextColor(Ui.TEXT_MUTED)
            }
            row.addView(valueView)
        }
        row.layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
            setMargins(0, dp(1), 0, dp(1))
        }
        return row
    }

    /** Selected pill for Home/Configs, like the reference drawer. */
    private fun styleDrawerRow(row: View, selected: Boolean) {
        row.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(14).toFloat()
            if (selected) {
                setColor(Ui.CARD)
                setStroke(dp(1), Ui.NEON)
            } else {
                setColor(Color.TRANSPARENT)
            }
        }
        val icon = (row as? LinearLayout)?.getChildAt(0) as? GlyphView
        icon?.color = if (selected) Ui.NEON else Ui.TEXT_MUTED
        val label = (row as? LinearLayout)?.getChildAt(1) as? TextView
        label?.setTypeface(
            label.typeface,
            if (selected) Typeface.BOLD else Typeface.NORMAL
        )
    }

    /** Small muted explanation line under a drawer toggle row. */
    private fun drawerSubLine(text: String): View = TextView(this).apply {
        this.text = text
        textSize = 11f
        setTextColor(Ui.TEXT_MUTED)
        setPadding(dp(56), dp(1), dp(18), dp(7))
    }

    private fun syncDrawerValues() {
        if (!::drawerThemeValue.isInitialized) return
        drawerThemeValue.text = when (AppSettings.theme(this)) {
            AppSettings.THEME_LIGHT -> S.themeLight
            AppSettings.THEME_SYSTEM -> S.themeSystem
            else -> S.themeDark
        }
        if (::drawerConfigsRow.isInitialized) {
            styleDrawerRow(drawerConfigsRow, onProfiles)
        }
        if (::drawerKillSwitchValue.isInitialized) {
            drawerKillSwitchValue.text =
                if (FeatureStore.killSwitch(this)) S.onWord else S.offWord
        }
        if (::drawerAutoConnectValue.isInitialized) {
            drawerAutoConnectValue.text =
                if (FeatureStore.autoConnectBoot(this)) S.onWord else S.offWord
        }
        if (::drawerIranValue.isInitialized) {
            drawerIranValue.text = if (FeatureStore.iranMode(this)) S.onWord else S.offWord
            if (::drawerRoutingValue.isInitialized) {
                val routing = FeatureStore.customRouting(this)
                drawerRoutingValue.text = if (routing.enabled) {
                    S.onWord + " · " + routing.activeRules.size
                } else {
                    S.offWord
                }
            }
        }
        applyDrawerSection()
    }

    /**
     * Apply the per-section drawer visibility matrix
     * ([DrawerMenu]) for the ACTIVE section: the Add-profile
     * row is hidden in the V2Ray section. Called from
     * [showPage] (live on every section switch), from
     * [syncDrawerValues] (drawer open + toggle flips) and once
     * at build, so the menu can never show a stale item from
     * the previous section.
     */
    private fun applyDrawerSection() {
        // v1.9.2: no section-dependent drawer rows remain.
    }

    private fun drawerHiddenOffset(): Float {
        val rtl = drawerPanel.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val w = if (drawerPanel.width > 0) drawerPanel.width else dp(284)
        return if (rtl) w.toFloat() else -w.toFloat()
    }

    private fun openDrawer() {
        if (drawerOpen) return
        drawerOpen = true
        // Protocol settings: only the current section's row.
        if (::drawerV2RaySettingsRow.isInitialized) {
            drawerV2RaySettingsRow.visibility =
                if (currentPage == 0) View.VISIBLE else View.GONE
            drawerWireGuardSettingsRow.visibility =
                if (currentPage == 1) View.VISIBLE else View.GONE
            drawerMasqueSettingsRow.visibility =
                if (currentPage == 2) View.VISIBLE else View.GONE
        }
        syncDrawerValues()
        drawerPanel.visibility = View.VISIBLE
        drawerPanel.translationX = drawerHiddenOffset()
        drawerPanel.animate().translationX(0f).setDuration(260)
            .setInterpolator(DecelerateInterpolator()).start()
        drawerScrim.visibility = View.VISIBLE
        drawerScrim.animate().alpha(1f).setDuration(220).start()
    }

    private fun closeDrawer() {
        if (!drawerOpen) return
        drawerOpen = false
        drawerPanel.animate().translationX(drawerHiddenOffset()).setDuration(230)
            .setInterpolator(DecelerateInterpolator())
            .withEndAction { drawerPanel.visibility = View.GONE }
            .start()
        drawerScrim.animate().alpha(0f).setDuration(200)
            .withEndAction { drawerScrim.visibility = View.GONE }
            .start()
    }

    private fun showLanguageDialog() {
        CyberDialog.showMenu(
            this, S.chooseLanguage,
            listOf(S.langEnglish, S.langPersian),
            checkedIndex = if (AppSettings.lang(this) == AppSettings.LANG_FA) 1 else 0
        ) { which ->
                val lang = if (which == 1) AppSettings.LANG_FA else AppSettings.LANG_EN
                if (lang != AppSettings.lang(this)) {
                    AppSettings.setLang(this, lang)
                    recreate()
                } else {
                    closeDrawer()
                }
        }
    }

    // ---------------- import bottom sheet (v0.8) ----------------

    private fun buildImportSheet(rootFrame: FrameLayout) {
        sheetScrim = View(this).apply {
            setBackgroundColor(Color.argb(150, 0, 0, 0))
            visibility = View.GONE
            alpha = 0f
            setOnClickListener { hideImportSheet() }
        }
        rootFrame.addView(sheetScrim, FrameLayout.LayoutParams(-1, -1))

        sheetPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadii = floatArrayOf(
                    dp(22).toFloat(), dp(22).toFloat(), dp(22).toFloat(), dp(22).toFloat(),
                    0f, 0f, 0f, 0f
                )
                setColor(Ui.CARD)
            }
            setPadding(dp(18), dp(10), dp(18), dp(20))
            visibility = View.GONE
            elevation = dp(12).toFloat()
        }
        // Grab handle.
        sheetPanel.addView(View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(999).toFloat()
                setColor(Ui.CARD_BORDER)
            }
        }, LinearLayout.LayoutParams(dp(38), dp(4)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(12)
        })
        sheetPanel.addView(TextView(this).apply {
            text = S.importTitle
            textSize = 17f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Ui.TEXT)
            setPadding(0, 0, 0, dp(6))
        })
        sheetOptions = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        sheetPanel.addView(sheetOptions)

        val lp = FrameLayout.LayoutParams(-1, -2).apply { gravity = Gravity.BOTTOM }
        rootFrame.addView(sheetPanel, lp)
    }

    private fun sheetOption(
        iconKind: Int, label: String, sub: String,
        dismissFirst: Boolean = true, onClick: () -> Unit
    ): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(9), dp(4), dp(9))
            isClickable = true
            background = Ui.pressBg()
            setOnClickListener {
                if (dismissFirst) {
                    hideImportSheet()
                    sheetPanel.postDelayed({ onClick() }, 140)
                } else {
                    // The action runs inside the sheet (v0.9.8 WARP
                    // fetch shows its progress there).
                    onClick()
                }
            }
        }
        val disc = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(12).toFloat()
                setColor(Ui.NEON_TINT)
                setStroke(dp(1), Ui.NEON)
            }
        }
        disc.addView(GlyphView(this, iconKind).apply { color = Ui.NEON },
            FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER))
        row.addView(disc, LinearLayout.LayoutParams(dp(44), dp(44)))
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(13), 0, 0, 0)
        }
        texts.addView(TextView(this).apply {
            text = label
            textSize = 14.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Ui.TEXT)
        })
        texts.addView(TextView(this).apply {
            text = sub
            textSize = 12f
            setTextColor(Ui.TEXT_MUTED)
            setPadding(0, dp(2), 0, 0)
        })
        row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(GlyphView(this, GlyphView.CHEVRON).apply { color = Ui.TEXT_MUTED },
            LinearLayout.LayoutParams(dp(16), dp(16)))
        return row
    }

    /** Rebuild the sheet's options for the current page and slide it up. */
    private fun showImportSheet() {
        if (sheetOpen) return
        sheetOpen = true
        populateSheetOptions()
        sheetPanel.visibility = View.VISIBLE
        sheetPanel.post {
            sheetPanel.translationY = sheetPanel.height.toFloat()
            sheetPanel.animate().translationY(0f).setDuration(280)
                .setInterpolator(DecelerateInterpolator()).start()
        }
        sheetScrim.visibility = View.VISIBLE
        sheetScrim.animate().alpha(1f).setDuration(220).start()
    }

    /** (Re)fills the sheet with the option cards for the current page. */
    private fun populateSheetOptions() {
        // v1.3.4: the composition itself is the pure
        // ImportSheetPlan (per-section, JVM-tested) — this
        // function only maps each planned option to its view,
        // in plan order. Section rules it encodes: MASQUE =
        // the two fetch cards + generic import sources for a
        // MASQUE export (v1.7.0); subscriptions =
        // V2Ray only (v0.5); «دریافت WARP رایگان» = the
        // WireGuard import panel only (v0.9.8, user decision).
        sheetOptions.removeAllViews()
        for (option in ImportSheetPlan.optionsFor(currentPage)) {
            val view = when (option) {
                ImportSheetPlan.Option.MASQUE_H3 ->
                    sheetOption(GlyphView.CLOUD, S.masqueFetchH3, S.masqueFetchH3Sub, dismissFirst = false) {
                        startMasqueFetch(MasqueProfile.TRANSPORT_H3)
                    }
                ImportSheetPlan.Option.MASQUE_H2 ->
                    sheetOption(GlyphView.CLOUD, S.masqueFetchH2, S.masqueFetchH2Sub, dismissFirst = false) {
                        startMasqueFetch(MasqueProfile.TRANSPORT_H2)
                    }
                ImportSheetPlan.Option.CLIPBOARD ->
                    sheetOption(GlyphView.CLIPBOARD, S.fromClipboard, S.fromClipboardSub) {
                        importFromClipboard()
                    }
                ImportSheetPlan.Option.FILE ->
                    sheetOption(GlyphView.FILE, S.fromFile, S.fromFileSub) {
                        importFromFile()
                    }
                ImportSheetPlan.Option.PASTE ->
                    sheetOption(GlyphView.PASTE, S.pasteText, S.pasteTextSub) {
                        showPasteDialog()
                    }
                ImportSheetPlan.Option.QR ->
                    sheetOption(GlyphView.QR, S.qrCode, S.qrCodeSub) {
                        showQrImportChoices()
                    }
                ImportSheetPlan.Option.SUBSCRIPTION ->
                    sheetOption(GlyphView.SUB, S.subscriptionOpt, S.subscriptionOptSub) {
                        showAddSubscriptionDialog()
                    }
                ImportSheetPlan.Option.WARP_FETCH ->
                    sheetOption(GlyphView.CLOUD, S.warpFetch, S.warpFetchSub, dismissFirst = false) {
                        startWarpFetch()
                    }
            }
            sheetOptions.addView(view)
        }
    }

    // ---------------- WARP auto-fetch (v0.9.8) ----------------

    /**
     * One tap = one fresh anonymous WARP registration. The sheet
     * swaps its options for a progress row while [WarpFetcher] runs
     * off the UI thread; success closes the sheet and imports the
     * generated profile through the normal path ([addImported]),
     * failure restores the options and toasts the real error.
     */
    private fun startWarpFetch() {
        if (warpFetching) return
        warpFetching = true
        sheetOptions.removeAllViews()
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(14), dp(4), dp(14))
        }
        row.addView(ProgressBar(this).apply {
            isIndeterminate = true
            indeterminateTintList =
                android.content.res.ColorStateList.valueOf(Ui.NEON)
        }, LinearLayout.LayoutParams(dp(30), dp(30)))
        row.addView(TextView(this).apply {
            text = S.warpFetching
            textSize = 14.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Ui.TEXT)
            setPadding(dp(13), 0, 0, 0)
        })
        sheetOptions.addView(row)
        WarpFetcher.fetchAsync { result ->
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                warpFetching = false
                when (result) {
                    is WarpFetcher.Result.Ok -> {
                        hideImportSheet()
                        addImported(ProfileParser.parse(result.confText, nextWarpAutoName()))
                    }
                    is WarpFetcher.Result.Err -> {
                        populateSheetOptions()
                        toast(S.warpFetchFailed(result.message))
                    }
                }
            }
        }
    }

    /** "WARP · auto", then "WARP · auto 2", "WARP · auto 3", … — one per fetched account. */
    private fun nextWarpAutoName(): String {
        val base = "WARP · auto"
        val names = profiles.map { it.name }.toSet()
        if (base !in names) return base
        var n = 2
        while ("$base $n" in names) n++
        return "$base $n"
    }

    // ---------------- MASQUE fetch (v1.1) ----------------

    /**
     * One tap on a MASQUE fetch card = one fresh anonymous WARP
     * registration + MASQUE enrollment for that transport. The
     * registration itself runs in the `:masque` process
     * (MasqueFetchService — the only place masquelib may load);
     * the sheet swaps its options for a progress row meanwhile,
     * exactly like the WARP fetch. The result arrives as the
     * ACTION_FETCH_DONE broadcast → [onMasqueFetchDone].
     */
    private fun startMasqueFetch(transport: String) {
        if (masqueFetching) return
        masqueFetching = true
        masqueFetchTransport = transport
        sheetOptions.removeAllViews()
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(14), dp(4), dp(14))
        }
        row.addView(ProgressBar(this).apply {
            isIndeterminate = true
            indeterminateTintList =
                android.content.res.ColorStateList.valueOf(Ui.NEON)
        }, LinearLayout.LayoutParams(dp(30), dp(30)))
        row.addView(TextView(this).apply {
            text = S.masqueFetching
            textSize = 14.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Ui.TEXT)
            setPadding(dp(13), 0, 0, 0)
        })
        sheetOptions.addView(row)
        startService(
            Intent(this, MasqueFetchService::class.java)
                .setAction(MasqueFetchService.ACTION_FETCH)
                .putExtra(MasqueFetchService.EXTRA_TRANSPORT, transport)
        )
        // v1.1.1: the fetch is the same fire-and-forget pattern as
        // the v1.1 connect (startService + a passive broadcast
        // wait) — give it the same loudness: if no FETCH_DONE
        // arrives within 60 s, restore the sheet and say so,
        // instead of spinning forever.
        val timeout = Runnable {
            if (masqueFetching) {
                masqueFetching = false
                if (sheetOpen) populateSheetOptions()
                toast(S.masqueFetchTimeout)
            }
        }
        masqueFetchTimeoutRunnable = timeout
        handler.postDelayed(timeout, 60_000L)
    }

    /** The :masque process finished a fetch: read its result file. */
    private fun onMasqueFetchDone() {
        // v1.1.1: the answer arrived — disarm the fetch timeout.
        masqueFetchTimeoutRunnable?.let { handler.removeCallbacks(it) }
        masqueFetchTimeoutRunnable = null
        if (!masqueFetching) return
        masqueFetching = false
        val result = try {
            org.json.JSONObject(
                File(filesDir, MasqueBridge.FETCH_RESULT_FILE).readText()
            )
        } catch (e: Exception) {
            null
        }
        if (result == null || !result.optBoolean("ok")) {
            val msg = result?.optString("error")?.takeIf { it.isNotBlank() }
                ?: "registration failed"
            if (sheetOpen) populateSheetOptions()
            toast(S.masqueFetchFailed(msg))
            return
        }
        val profileJson = result.optString("profile")
        val info = MasqueProfile.parse(profileJson)
        if (info == null) {
            if (sheetOpen) populateSheetOptions()
            toast(S.masqueFetchFailed("bad registration data"))
            return
        }
        val name = nextMasqueAutoName(masqueFetchTransport)
        val created = Profile(
            id = System.currentTimeMillis(),
            name = name,
            badge = MasqueProfile.BADGE,
            raw = profileJson,
            detail = MasqueProfile.detailLine(info)
        )
        profiles.add(created)
        ProfileStore.save(this, profiles)
        normalizeSelections()
        hideImportSheet()
        showPage(2)
        showScreen(profiles = true)
        refresh()
        toast(S.profileAdded(created.name, created.badge))
    }

    /** "MASQUE · H3", then "MASQUE · H3 2", … — one per fetched account. */
    private fun nextMasqueAutoName(transport: String): String {
        val base = if (transport == MasqueProfile.TRANSPORT_H2) "MASQUE · H2" else "MASQUE · H3"
        val names = profiles.map { it.name }.toSet()
        if (base !in names) return base
        var n = 2
        while ("$base $n" in names) n++
        return "$base $n"
    }

    private fun hideImportSheet() {
        if (!sheetOpen) return
        // v0.9.8: while a WARP fetch is in flight it owns the sheet —
        // scrim taps / back presses must not dismiss its progress row.
        // v1.1: same for a MASQUE fetch.
        if (warpFetching || masqueFetching) return
        sheetOpen = false
        val target = if (sheetPanel.height > 0) sheetPanel.height.toFloat() else dp(420).toFloat()
        sheetPanel.animate().translationY(target).setDuration(240)
            .setInterpolator(DecelerateInterpolator())
            .withEndAction { sheetPanel.visibility = View.GONE }
            .start()
        sheetScrim.animate().alpha(0f).setDuration(200)
            .withEndAction { sheetScrim.visibility = View.GONE }
            .start()
    }

    // ---------------- pages ----------------

    private fun makePage(title: String, isWireGuard: Boolean, isMasque: Boolean = false): Page {
        lateinit var page: Page
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ui.BG)
        }

        // header: title + count pill + Test all + Import
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(2))
        }
        val titleText = TextView(this).apply {
            text = title
            textSize = 20f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Ui.TEXT)
        }
        header.addView(titleText)
        val countText = TextView(this).apply {
            text = "0"
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Ui.NEON)
            background = Ui.countBg(this@MainActivity)
            setPadding(dp(9), dp(2), dp(9), dp(2))
        }
        Ui.tabular(countText) // v1.3.4
        header.addView(countText, LinearLayout.LayoutParams(-2, -2).apply {
            setMargins(dp(10), 0, 0, 0)
        })
        header.addView(View(this), LinearLayout.LayoutParams(0, 0, 1f))
        // v0.6: "Test all" — real ping for every profile on this page
        // (tapping it again while a batch runs cancels).
        // v0.9.4: V2Ray page ONLY — the WireGuard family has no ping
        // test, so its header carries no Test-all button at all.
        // v1.1: MASQUE is the same (its delay test is the endpoint
        // scanner's real handshake probe, not a batch).
        if (!isWireGuard && !isMasque) {
            val testAllBtn = Button(this).apply {
                text = S.testAll
                textSize = 13f
                Ui.styleOutline(this, this@MainActivity)
                setOnClickListener { onTestAllClicked(page) }
            }
            (testAllButtons as MutableList<Button>).add(testAllBtn)
            header.addView(testAllBtn, LinearLayout.LayoutParams(-2, dp(38)).apply {
                setMargins(0, 0, dp(8), 0)
            })
        }
        val addBtn = Button(this).apply {
            text = "+ ${S.importLabel}"
            textSize = 13f
            Ui.styleOutline(this, this@MainActivity)
            setOnClickListener { showImportSheet() }
        }
        header.addView(addBtn, LinearLayout.LayoutParams(-2, dp(38)))
        val cleanupBtn = Button(this).apply {
            text = "⋮"
            textSize = 18f
            gravity = Gravity.CENTER
            includeFontPadding = false
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            setPadding(0, 0, 0, 0)
            Ui.styleOutline(this, this@MainActivity)
            contentDescription = S.cleanupConfigs
            setOnClickListener { showCleanupMenu(page) }
        }
        header.addView(cleanupBtn, LinearLayout.LayoutParams(dp(42), dp(38)).apply {
            setMargins(dp(8), 0, 0, 0)
        })
        container.addView(header)

        // Subscription / group row.
        // V2Ray page (v0.5): a horizontally scrollable chip row —
        // "All profiles", "Default group", one chip per subscription,
        // and a trailing "+ Sub" chip — plus a real update button and
        // an info line under it (last-updated / counts).
        // WireGuard page: subscriptions are a V2Ray-page feature, so
        // the row stays a simple static label (nothing to break).
        var chipRow: LinearLayout? = null
        var subNoteView: TextView? = null
        val subRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(8), dp(16), 0)
        }
        if (!isWireGuard && !isMasque) {
            val chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            chipRow = chips
            val scroll = HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false
                addView(chips)
            }
            subRow.addView(scroll, LinearLayout.LayoutParams(0, -2, 1f))
            val updateBtn = RefreshIconView(this).apply {
                setOnClickListener { updateCurrentSubscriptions() }
            }
            subRow.addView(updateBtn, LinearLayout.LayoutParams(dp(40), dp(34)).apply {
                setMargins(dp(8), 0, 0, 0)
            })
            container.addView(subRow)
            val note = TextView(this).apply {
                textSize = 11.5f
                setTextColor(Ui.TEXT_MUTED)
                setPadding(dp(16), dp(4), dp(16), 0)
            }
            subNoteView = note
            container.addView(note)
        } else {
            val chip = TextView(this).apply {
                text = S.allProfiles
                textSize = 12.5f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(Ui.NEON)
                background = Ui.chipBg(this@MainActivity)
                setPadding(dp(12), dp(5), dp(12), dp(5))
            }
            subRow.addView(chip)
            val note = TextView(this).apply {
                text = if (isMasque) S.masquePageNote else S.manualProfiles
                textSize = 12f
                setTextColor(Ui.TEXT_MUTED)
                setPadding(dp(10), 0, 0, 0)
            }
            subRow.addView(note)
            container.addView(subRow)
        }

        // search / filter + sort control (v0.9.2): the search field
        // and a compact "Sort: <mode> ▾" chip share one row. The
        // chip opens a single-choice dialog; the choice is global,
        // persisted, and applied as a view sort in applyFilter.
        val search = EditText(this).apply {
            hint = S.searchProfiles
            textSize = 14f
            setSingleLine(true)
            Ui.styleInput(this, this@MainActivity)
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) {
                    page.query = s?.toString()?.trim().orEmpty()
                    applyFilter(page)
                }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        }
        val searchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        searchRow.addView(search, LinearLayout.LayoutParams(0, -2, 1f))
        val sortChip = TextView(this).apply {
            textSize = 12.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Ui.TEXT_SECONDARY)
            background = Ui.chipBg(this@MainActivity, false)
            setPadding(dp(12), dp(7), dp(12), dp(7))
            setOnClickListener { showSortDialog(page) }
        }
        sortChips.add(sortChip to (isWireGuard || isMasque))
        searchRow.addView(sortChip, LinearLayout.LayoutParams(-2, -2).apply {
            setMargins(dp(8), 0, 0, 0)
        })
        container.addView(searchRow, LinearLayout.LayoutParams(-1, -2).apply {
            setMargins(dp(16), dp(10), dp(16), dp(2))
        })
        syncSortChips()

        // content: list OR empty state. v0.9.1: on the profiles
        // screen this frame gets the full remaining height (the
        // hero no longer sits above the pages), so the list is
        // fully usable — the v0.8/v0.9 squeeze is gone.
        val content = FrameLayout(this)
        val adapter = ProfileAdapter()
        // Auto select header above all configs (user request):
        // toggles Smart Connect (V2Ray) / auto-scan (WG/MASQUE).
        val autoValue = TextView(this)
        val autoRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
            isClickable = true
            setOnClickListener {
                if (isWireGuard || isMasque) {
                    FeatureStore.setAutoScan(
                        this@MainActivity, !FeatureStore.autoScan(this@MainActivity)
                    )
                } else {
                    FeatureStore.setSmartConnect(
                        this@MainActivity,
                        !FeatureStore.smartConnect(this@MainActivity)
                    )
                }
                refresh()
            }
        }
        autoRow.addView(GlyphView(this, GlyphView.BOLT).apply {
            color = Ui.NEON
        }, LinearLayout.LayoutParams(dp(24), dp(24)))
        val autoTexts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, 0, 0)
        }
        autoTexts.addView(TextView(this).apply {
            text = S.autoSelectLabel
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Ui.TEXT)
        })
        autoTexts.addView(TextView(this).apply {
            text = S.autoSelectSub
            textSize = 11.5f
            setTextColor(Ui.TEXT_MUTED)
        })
        autoRow.addView(autoTexts, LinearLayout.LayoutParams(0, -2, 1f))
        autoValue.apply {
            textSize = 12.5f
            setTypeface(typeface, Typeface.BOLD)
        }
        autoRow.addView(autoValue)
        val autoWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(6), dp(10), dp(2))
            addView(autoRow)
        }
        val list = ListView(this).apply {
            addHeaderView(autoWrap, null, false)
            divider = null
            dividerHeight = 0
            setPadding(dp(6), dp(4), dp(6), dp(10))
            clipToPadding = false
            // Selection / details / delete are handled by click
            // listeners attached to the card itself in
            // ProfileAdapter.getView (v0.4.3): a card tap SELECTS the
            // profile on BOTH pages, and a separate "Details" button
            // on the card opens the detail page. ListView item
            // listeners are intentionally not used — a clickable child
            // (the Details button) would swallow them anyway.
        }
        list.adapter = adapter
        content.addView(list, FrameLayout.LayoutParams(-1, -1))

        val emptyView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(32), dp(40), dp(32), 0)
            visibility = View.GONE
        }
        // v1.3.4: the empty state carries the C6 mark itself (the
        // real logo, as in the top bar / splash) instead of the
        // per-family letter block. The title, line and Import CTA
        // below are unchanged; the CTA opens this section's own
        // import sheet (ImportSheetPlan for the current page).
        val emptyIcon = LogoView(this)
        emptyView.addView(emptyIcon, LinearLayout.LayoutParams(dp(76), dp(76)))
        val emptyTitle = TextView(this).apply {
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Ui.TEXT)
            gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, 0)
        }
        emptyView.addView(emptyTitle)
        val emptySub = TextView(this).apply {
            textSize = 13f
            setTextColor(Ui.TEXT_MUTED)
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, 0)
        }
        emptyView.addView(emptySub)
        val emptyImport = Button(this).apply {
            text = S.importAProfile
            Ui.stylePrimary(this, this@MainActivity)
            setOnClickListener { showImportSheet() }
        }
        emptyView.addView(emptyImport, LinearLayout.LayoutParams(-2, dp(46)).apply {
            topMargin = dp(18)
        })
        content.addView(emptyView, FrameLayout.LayoutParams(-1, -1))
        container.addView(content, LinearLayout.LayoutParams(-1, 0, 1f))

        page = Page(isWireGuard, isMasque, container, list, adapter, titleText, countText,
            emptyView, emptyTitle, emptySub, chipRow, subNoteView)
        page.autoSelectRow = autoRow
        page.autoSelectValue = autoValue
        return page
    }

    private fun sortModeLabel(mode: Int): String = when (mode) {
        SORT_PING -> S.sortByPing
        SORT_NAME -> S.sortByName
        else -> S.sortDefault
    }

    /**
     * The sort mode a page actually uses (v0.9.4): on the WireGuard
     * page "By ping" does not exist (that family has no ping test),
     * so a global By-ping choice degrades to the stored order there
     * while the V2Ray page keeps the real ping order.
     */
    private fun effectiveSortMode(page: Page): Int =
        if ((page.isWG || page.isMasque) && sortMode == SORT_PING) SORT_DEFAULT else sortMode

    private fun syncSortChips() {
        for ((chip, isWg) in sortChips) {
            val mode = if (isWg && sortMode == SORT_PING) SORT_DEFAULT else sortMode
            chip.text = "${S.sortLabel}: ${sortModeLabel(mode)} ▾"
        }
    }

    private fun showSortDialog(page: Page) {
        // v0.9.4: the WireGuard page's dialog offers only Default /
        // By name — "By ping" would be a no-op there (see
        // effectiveSortMode), so it is not presented at all.
        val modes = if (page.isWG || page.isMasque) listOf(SORT_DEFAULT, SORT_NAME)
        else listOf(SORT_DEFAULT, SORT_PING, SORT_NAME)
        val labels = modes.map { sortModeLabel(it) }
        val checked = modes.indexOf(effectiveSortMode(page)).coerceAtLeast(0)
        CyberDialog.showMenu(this, S.sortLabel, labels, checkedIndex = checked) { which ->
                val chosen = modes[which]
                if (chosen != sortMode) {
                    sortMode = chosen
                    getSharedPreferences("ui", Context.MODE_PRIVATE).edit()
                        .putInt("sort_mode", sortMode).apply()
                    syncSortChips()
                    // View sort only — re-filter all pages; the
                    // stored profile order is untouched.
                    pages.forEach { applyFilter(it) }
                }
        }
    }

    private fun pageProfiles(page: Page): List<Profile> = when {
        page.isMasque -> masqueProfiles()
        page.isWG -> wgProfiles()
        else -> v2rayProfiles()
    }

    private fun syncSubscriptionCounts() {
        var changed = false
        subscriptions = subscriptions.map { sub ->
            val count = profiles.count { it.group == sub.id }
            if (count == sub.profileCount) sub else {
                changed = true
                sub.copy(profileCount = count)
            }
        }.toMutableList()
        if (changed) SubscriptionStore.save(this, subscriptions)
    }

    private fun showCleanupMenu(page: Page) {
        val items = if (page.isWG || page.isMasque) {
            listOf(S.deleteDuplicateConfigs)
        } else {
            listOf(S.deleteDuplicateConfigs, S.deleteBrokenConfigs)
        }
        CyberDialog.showMenu(this, S.cleanupConfigs, items) { which ->
            when (which) {
                0 -> confirmDeleteDuplicates(page)
                1 -> confirmDeleteBrokenConfigs()
            }
        }
    }

    private fun confirmDeleteDuplicates(page: Page) {
        val selectedId = when {
            page.isMasque -> selectedIdMasque
            page.isWG -> selectedIdWg
            else -> selectedIdV2
        }
        val keepIds = listOfNotNull(
            liveProfile()?.id,
            selectedId.takeIf { it >= 0 }
        )
        val ids = ProfileDuplicates.duplicateIds(pageProfiles(page), keepIds)
        if (ids.isEmpty()) {
            toast(S.noDuplicateConfigs)
            return
        }
        val dialog = CyberDialog.builder(this)
            .setTitle(S.deleteDuplicateConfigs)
            .setMessage(S.deleteDuplicatesMsg(ids.size))
            .setPositiveButton(S.delete) { _, _ ->
                profiles.removeAll { it.id in ids }
                normalizeSelections()
                syncSubscriptionCounts()
                ProfileStore.save(this, profiles)
                refresh()
                toast(S.duplicateConfigsDeleted(ids.size))
            }
            .setNegativeButton(S.cancel, null)
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(Ui.STATE_RED)
    }

    private fun confirmDeleteBrokenConfigs() {
        val ids = v2rayProfiles()
            .filter { it.lastPingMs == -2 }
            .mapTo(mutableSetOf()) { it.id }
        if (ids.isEmpty()) {
            toast(S.noBrokenConfigs)
            return
        }
        val dialog = CyberDialog.builder(this)
            .setTitle(S.deleteBrokenConfigs)
            .setMessage(S.deleteBrokenMsg(ids.size))
            .setPositiveButton(S.delete) { _, _ ->
                profiles.removeAll { it.id in ids }
                normalizeSelections()
                syncSubscriptionCounts()
                ProfileStore.save(this, profiles)
                refresh()
                toast(S.brokenConfigsDeleted(ids.size))
            }
            .setNegativeButton(S.cancel, null)
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(Ui.STATE_RED)
    }

    /**
     * By-ping order during/after a test: measured fastest first,
     * untested (including still-testing, whatever their old value)
     * in the middle by name, timeouts last.
     */
    private fun pingOrder(): Comparator<Profile> = Comparator { a, b ->
        fun rank(p: Profile) = when {
            p.id in pingTestingIds -> 1
            p.lastPingMs >= 0 -> 0
            p.lastPingMs == -2 -> 2
            else -> 1
        }
        val ra = rank(a)
        val rb = rank(b)
        when {
            ra != rb -> ra - rb
            ra == 0 -> a.lastPingMs - b.lastPingMs
            else -> String.CASE_INSENSITIVE_ORDER.compare(a.name, b.name)
        }
    }

    /** v3.0.8: pin/unpin a config card; persisted + backup. */
    private fun togglePin(profile: Profile) {
        val idx = profiles.indexOfFirst { it.id == profile.id }
        if (idx < 0) return
        profiles[idx] = profiles[idx].copy(pinned = !profiles[idx].pinned)
        ProfileStore.save(this, profiles)
        runCatching {
            window.decorView.performHapticFeedback(
                HapticFeedbackConstants.CONTEXT_CLICK
            )
        }
        refresh()
    }

    private fun applyFilter(page: Page) {
        // Group filter first (V2Ray page only; the WireGuard page has
        // no groups and groupFilter stays GROUP_ALL there).
        val grouped = when {
            page.isWG || page.isMasque -> page.fullItems
            page.groupFilter == GROUP_ALL -> page.fullItems
            page.groupFilter == GROUP_MANUAL -> page.fullItems.filter { it.group == 0L }
            else -> page.fullItems.filter { it.group == page.groupFilter }
        }
        val q = page.query
        val filtered = if (q.isEmpty()) grouped
        else grouped.filter {
            it.name.contains(q, ignoreCase = true) || it.badge.contains(q, ignoreCase = true) ||
                it.detail.contains(q, ignoreCase = true)
        }
        // v0.9.2: the persisted sort is a VIEW sort over the filtered
        // list — stable, so equal keys keep the stored order, and the
        // stored order itself is never rewritten. All card actions
        // (select / Details / Ping / delete) capture the Profile
        // object itself and are id-based, so a reordered view cannot
        // make them act on the wrong profile.
        // v0.9.4: the WireGuard page uses its effective mode (By ping
        // degrades to the stored order — no ping there).
        val mode = effectiveSortMode(page)
        val sorted = when (mode) {
            SORT_PING -> if (suppressPingResort && page.adapter.items.isNotEmpty()) {
                val byId = filtered.associateBy { it.id }
                page.adapter.items.mapNotNull { byId[it.id] } +
                    filtered.filter { f -> page.adapter.items.none { it.id == f.id } }
            } else {
                filtered.sortedWith(pingOrder())
            }
            SORT_NAME -> filtered.sortedWith(
                compareBy(String.CASE_INSENSITIVE_ORDER) { it.name }
            )
            // v3.2.0: default order suggests configs that worked
            // well on this network first (local history only);
            // selected/pinned rules below still win.
            else -> ConnectionHistory.suggestedOrder(
                filtered, ConnectionHistory.load(this),
                physicalNetworkKey()
            )
        }
        // v0.9.4: the ✓ marker follows THIS page's family selection.
        // v1.1: MASQUE is the third family.
        val pageSelectionId = when {
            page.isMasque -> selectedIdMasque
            page.isWG -> selectedIdWg
            else -> selectedIdV2
        }
        // v1.3.5: the selected config is pinned at the TOP of
        // the list; the rest keep the active sort order. The pin
        // applies within the visible (filtered) list only — a
        // selection hidden by the search/group filter is not
        // pulled into view (ProfileOrdering).
        val pinned = ProfileOrdering.pinnedFirst(sorted, pageSelectionId)
        // v0.8: reset the entrance-animation cursor only when the
        // visible data actually changed (query/group/items/order) — a
        // plain refresh (ping result, timer) must not replay animations.
        // v3.0.9: the key is ORDER-insensitive (sorted ids). A
        // selection or pin/unpin only reorders the same set —
        // keying on order reset the entrance animation and the
        // whole list faded out/in for ~1 s on every tap (field
        // report). Only a genuinely different list (query /
        // group / sort / membership) replays the stagger.
        val key = q + "|" + page.groupFilter + "|" + mode + "|" +
            pinned.map { it.id }.sorted().joinToString(",")
        if (key != page.animKey) {
            page.animKey = key
            page.adapter.lastAnimatedPos = -1
        }
        // v3.0.9: preserve scroll across the rebind — selection
        // and pin reorder rows, the viewport must not jump.
        val sameCount = page.adapter.items.size == pinned.size
        val firstVisible = page.list.firstVisiblePosition
        val firstTop = page.list.getChildAt(0)?.top
        page.adapter.items = pinned
        page.adapter.selectionId = pageSelectionId
        page.adapter.notifyDataSetChanged()
        if (sameCount && pinned.isNotEmpty() && firstTop != null) {
            page.list.setSelectionFromTop(firstVisible, firstTop)
        }
        // The count pill reflects the active group filter.
        page.countText.text = grouped.size.toString()
        if (filtered.isEmpty()) {
            page.list.visibility = View.GONE
            page.emptyView.visibility = View.VISIBLE
            if (page.fullItems.isEmpty()) {
                page.emptyTitle.text = when {
                    page.isMasque -> S.noMasqueYet
                    page.isWG -> S.noWgYet
                    else -> S.noV2RayYet
                }
                page.emptySub.text = when {
                    page.isMasque -> S.emptyMasqueSub
                    page.isWG -> S.emptyWgSub
                    else -> S.emptyV2RaySub
                }
            } else if (!page.isWG && !page.isMasque && page.query.isEmpty() && grouped.isEmpty()) {
                page.emptyTitle.text = S.groupEmptyTitle
                page.emptySub.text = S.groupEmptySub
            } else {
                page.emptyTitle.text = S.noMatches
                page.emptySub.text = S.noMatchesFor(page.query)
            }
        } else {
            page.list.visibility = View.VISIBLE
            page.emptyView.visibility = View.GONE
        }
    }

    private fun showPage(idx: Int) {
        val switching = ::pages.isInitialized && idx != currentPage
        if (switching) {
            val old = pages[currentPage]
            old.scrollPos = old.list.firstVisiblePosition
            old.scrollTop = old.list.getChildAt(0)?.let { old.list.paddingTop - it.top } ?: 0
        }
        currentPage = idx
        ExternalState.savePage(this, idx)
        // v1.3.5: the disconnected PING-card override belongs to
        // the section it was measured in — a section switch
        // drops it (an in-flight run keeps its pending flag and
        // still lands its result on the profile).
        if (switching && !pingTapPending) pingTapId = -1L
        if (!::pages.isInitialized) return
        pages.forEachIndexed { i, page ->
            page.container.visibility = if (i == idx) View.VISIBLE else View.GONE
        }
        val target = pages[idx]
        target.list.post { target.list.setSelectionFromTop(target.scrollPos, target.scrollTop) }
        if (switching) {
            // v0.8: tab-switch crossfade + a slight slide.
            val rtl = target.container.layoutDirection == View.LAYOUT_DIRECTION_RTL
            target.container.alpha = 0f
            target.container.translationX = (if (rtl) -1 else 1) * dp(14).toFloat()
            target.container.animate().alpha(1f).translationX(0f)
                .setDuration(230).setInterpolator(DecelerateInterpolator()).start()
        }
        syncProfilesTitle()
        updateNavHighlight()
        // v1.3.3: the drawer menu is section-dynamic — re-apply
        // its visibility matrix on every section switch so no
        // stale item from the previous section survives.
        applyDrawerSection()
    }

    // v3.0.9: recycled profile-row views (see ProfileAdapter).
    private class RowHolder(
        val wrap: FrameLayout,
        val card: LinearLayout,
        val icon: TextView,
        val name: TextView,
        val detail: TextView,
        val metaDot: TextView,
        val metaText: TextView,
        val detailsBtn: Button,
        val pingBtn: Button,
        val selectedLabel: TextView,
        val pinBtn: PinIconView
    )

    inner class ProfileAdapter : BaseAdapter() {
        var items: List<Profile> = emptyList()
        /** v0.8: highest position that already played its entrance animation. */
        var lastAnimatedPos = -1
        /** v0.9.4: this page's family selection (set by applyFilter). */
        var selectionId: Long = -1L
        override fun getCount() = items.size
        override fun getItem(pos: Int) = items[pos]
        override fun getItemId(pos: Int) = items[pos].id
        override fun hasStableIds() = true

        // v3.0.9: rows are RECYCLED. getView used to ignore
        // convertView and build a fresh view tree on every
        // notifyDataSetChanged; combined with the entrance
        // stagger replaying on reorder, selecting a config made
        // the whole list vanish for ~1 s (field report). Now a
        // rebind only rewrites the fields of the existing row
        // views — no flash, scroll untouched.
        private fun createRow(): RowHolder {
            val wrap = FrameLayout(this@MainActivity).apply {
                setPadding(dp(10), dp(5), dp(10), dp(5))
            }
            val card = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
            }
            // v1.3.4: list cards get the light theme's soft
            // shadow too (same treatment as the hero cards).
            Ui.applyCardShadow(this@MainActivity, card, 2)
            val icon = TextView(this@MainActivity).apply {
                textSize = 13f
                setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER
            }
            card.addView(icon, LinearLayout.LayoutParams(dp(46), dp(46)))
            val texts = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), 0, dp(8), 0)
            }
            val name = TextView(this@MainActivity).apply {
                textSize = 15f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(Ui.TEXT)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            texts.addView(name)
            val detail = TextView(this@MainActivity).apply {
                textSize = 12.5f
                typeface = Typeface.MONOSPACE
                setTextColor(Ui.TEXT_SECONDARY)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(2), 0, 0)
            }
            texts.addView(detail)
            val meta = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(5), 0, 0)
            }
            val metaDot = TextView(this@MainActivity).apply {
                text = "●"
                textSize = 9f
            }
            meta.addView(metaDot)
            val metaText = TextView(this@MainActivity).apply {
                textSize = 11.5f
                Ui.tabular(this) // v1.3.4: the ping figure
            }
            meta.addView(metaText)
            texts.addView(meta)
            card.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
            // Right column: Details, Ping (V2Ray only) and the
            // "✓ Selected" marker. v3.0.9: an in-flow spacer
            // reserves the pin corner — the old topMargin on this
            // column let the Selected label overflow the card's
            // bottom edge (field screenshot); a spacer is measured
            // into the card height, so nothing is ever clipped.
            // Spacer 26 + card top padding 10 = Details starts
            // 36 dp below the card top, exactly where the pin
            // touch target (36 dp tall) ends: no overlap, and
            // Details/Ping keep their place.
            val rightCol = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
            }
            rightCol.addView(
                View(this@MainActivity),
                LinearLayout.LayoutParams(dp(1), dp(26))
            )
            val detailsBtn = Button(this@MainActivity).apply {
                textSize = 11f
                Ui.styleOutline(this, this@MainActivity)
                setPadding(dp(10), 0, dp(10), 0)
                isFocusable = false
                isFocusableInTouchMode = false
            }
            rightCol.addView(detailsBtn, LinearLayout.LayoutParams(-2, dp(34)))
            val pingBtn = Button(this@MainActivity).apply {
                textSize = 11f
                Ui.styleOutline(this, this@MainActivity)
                setPadding(dp(10), 0, dp(10), 0)
                isFocusable = false
                isFocusableInTouchMode = false
            }
            rightCol.addView(pingBtn, LinearLayout.LayoutParams(-2, dp(30)).apply {
                topMargin = dp(6)
            })
            val selectedLabel = TextView(this@MainActivity).apply {
                textSize = 10.5f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(Ui.NEON)
                gravity = Gravity.CENTER
                setPadding(0, dp(6), 0, 0)
            }
            rightCol.addView(selectedLabel)
            card.addView(rightCol, LinearLayout.LayoutParams(-2, -2))
            wrap.addView(card, FrameLayout.LayoutParams(-1, -2))
            // v3.0.8/9: small pushpin, top-right corner of the
            // card. Drawn pin ~19 dp; touch target 44x36 dp,
            // clear of Details below it.
            val pinBtn = PinIconView(this@MainActivity)
            wrap.addView(pinBtn, FrameLayout.LayoutParams(dp(44), dp(36)).apply {
                gravity = Gravity.TOP or Gravity.END
                marginEnd = dp(6)
            })
            return RowHolder(
                wrap, card, icon, name, detail, metaDot, metaText,
                detailsBtn, pingBtn, selectedLabel, pinBtn
            )
        }

        override fun getView(pos: Int, convertView: View?, parent: ViewGroup?): View {
            val p = items[pos]
            val isSel = p.id == selectionId
            val tint = Ui.tintFor(p.badge)
            val holder = (convertView?.tag as? RowHolder) ?: createRow().also {
                it.wrap.tag = it
            }
            val wrap = holder.wrap
            // A recycled row must never carry a previous row's
            // entrance animation state.
            wrap.animate().cancel()
            wrap.alpha = 1f
            wrap.translationY = 0f
            // v3.0.8: pinned card border glows stronger.
            holder.card.background = Ui.cardBgState(
                this@MainActivity, isSel, pinned = p.pinned
            )
            holder.icon.text = Ui.glyphFor(p.badge)
            holder.icon.setTextColor(tint)
            holder.icon.background = Ui.iconBg(this@MainActivity, p.badge)
            holder.name.text = p.name
            holder.detail.text = p.detail.ifBlank { "—" }
            // Meta row: latency dot + type + REAL ping state.
            // WireGuard/MASQUE cards show no ping state (v0.9.4).
            val isWgCard = p.badge in WG_BADGES || p.badge == MasqueProfile.BADGE
            val testing = p.id in pingTestingIds
            val (dotColor, pingText) = when {
                isWgCard -> Ui.IDLE_DOT to null
                testing -> Ui.NEON to S.testing
                p.lastPingMs >= 0 -> Ui.pingColor(p.lastPingMs) to "${p.lastPingMs} ms"
                p.lastPingMs == -2 -> Ui.PING_BAD to S.testFailed
                else -> Ui.IDLE_DOT to S.notTested
            }
            holder.metaDot.setTextColor(dotColor)
            holder.metaText.text =
                if (pingText != null) "  ${p.badge} · $pingText" else "  ${p.badge}"
            holder.metaText.setTextColor(
                if (pingText != null && p.lastPingMs >= 0 && !testing) dotColor
                else Ui.TEXT_MUTED
            )
            holder.detailsBtn.text = S.details + " ›"
            holder.detailsBtn.setOnClickListener {
                cancelManualPingTest()
                startActivity(Intent(this@MainActivity, ProfileDetailActivity::class.java)
                    .putExtra(ProfileDetailActivity.EXTRA_ID, p.id))
            }
            // Per-card real ping — V2Ray cards only (v0.9.4).
            holder.pingBtn.visibility = if (isWgCard) View.GONE else View.VISIBLE
            holder.pingBtn.text = if (testing) "…" else S.pingBtn
            holder.pingBtn.isEnabled = !testing && !PingTester.isRunning
            holder.pingBtn.setOnClickListener { runPingTest(listOf(p)) }
            holder.selectedLabel.text = S.selectedMark
            holder.selectedLabel.visibility = if (isSel) View.VISIBLE else View.GONE
            // Card tap = SELECT; long-press = delete.
            val tapSelect = View.OnClickListener { selectWithReplacePrompt(p) }
            holder.card.setOnClickListener(tapSelect)
            wrap.setOnClickListener(tapSelect)
            val longDelete = View.OnLongClickListener { confirmDelete(p); true }
            holder.card.setOnLongClickListener(longDelete)
            wrap.setOnLongClickListener(longDelete)
            // Tap pin toggles pin; pinned configs sort right
            // after the selected one.
            holder.pinBtn.pinned = p.pinned
            holder.pinBtn.contentDescription =
                if (p.pinned) S.unpinConfig else S.pinConfig
            holder.pinBtn.setOnClickListener { togglePin(p) }
            // v0.8: cheap entrance stagger for freshly-shown rows
            // (first screenful only; reset by applyFilter only on
            // a genuinely different list — see Page.animKey).
            if (pos > lastAnimatedPos && pos < 14) {
                lastAnimatedPos = pos
                wrap.alpha = 0f
                wrap.translationY = dp(14).toFloat()
                wrap.animate().alpha(1f).translationY(0f)
                    .setStartDelay((pos * 35).toLong())
                    .setDuration(240)
                    .setInterpolator(DecelerateInterpolator())
                    .start()
            }
            return wrap
        }
    }

    // ---------------- state ----------------

    private fun v2rayProfiles() = profiles.filter { it.badge in V2RAY_BADGES }
    private fun wgProfiles() = profiles.filter { it.badge in WG_BADGES }
    private fun masqueProfiles() = profiles.filter { it.badge == MasqueProfile.BADGE }

    /**
     * The hero's state colour: blue idle; connected is red while
     * the Download card is still under 10 KB after 10 s or
     * frozen for 15 s mid-session, and green
     * while download moves (user rule 2026-12-09 — no ping);
     * red on a genuine connection failure.
     */
    /** v3.0.7: a scan is running (connect-time or recovery). */
    private fun scanningNow(): Boolean =
        // v3.0.9: orange only while actually scanning
        // (endpoint/SNI). Post-scan validation reads Connecting
        // (blue) until real traffic proves Connected — never a
        // second Scanning/Endpoint label after the SNI scan.
        autoScanStage == AutoScanStage.ENDPOINT ||
            autoScanStage == AutoScanStage.SNI

    private fun heroAccent(): Int = when {
        // v3.0.6/7: orange while any WG/MASQUE scan runs
        // (connect-time endpoint/SNI scan or recovery rescan);
        // red when a recovery scan found nothing.
        scanningNow() -> Ui.STATE_ORANGE
        // v3.0.9: dialling/validating after the scans = blue
        // Connecting (not red from the download rule, not
        // orange Scanning).
        autoScanStage == AutoScanStage.CONNECTING -> Ui.NEON
        // v3.0.8: red as soon as the scan verdict is failed,
        // even while the dead tunnel is still stopping.
        scanFailed -> Ui.STATE_RED
        CoreState.status == CoreState.Status.ERROR -> Ui.STATE_RED
        connected && healthSessionKey == downloadSessionKey &&
            (healthChecking || healthFailReason == "no_internet") ->
            Ui.STATE_YELLOW
        connected && !downloadHealthy() -> Ui.STATE_RED
        connected -> Ui.STATE_GREEN
        else -> Ui.NEON
    }

    /** v3.0.6: Checking/Scanning/Failed colours snap, never animate. */
    private fun heroAccentSnaps(): Boolean =
        scanningNow() || scanFailed ||
            autoScanStage == AutoScanStage.CONNECTING ||
            (connected && (healthChecking ||
                healthFailReason.isNotEmpty()))

    /**
     * v0.9.11: paint the stat/info card chrome from the current
     * animated colours. Scope is the user's explicit one: card
     * BORDERS (stat cards, info card, its dividers), the arrow
     * discs + glyphs, and the LABEL texts — the big values and
     * the speed lines are never touched here.
     */
    private fun applyCardChrome() {
        if (!::statCardBgs.isInitialized) return
        statCardBgs.forEach { it.setStroke(dp(1), cardBorder) }
        infoCardBg.setStroke(dp(1), cardBorder)
        infoDividers.forEach { it.setBackgroundColor(cardBorder) }
        val tint = Color.argb(
            0x14, Color.red(cardAccent), Color.green(cardAccent), Color.blue(cardAccent)
        )
        discBgs.forEach { it.setColor(tint); it.setStroke(dp(1), cardAccent) }
        arrowGlyphs.forEach { it.color = cardAccent }
        statLabels.forEach { it.setTextColor(statLabelColor) }
        infoLabels.forEach { it.setTextColor(infoLabelColor) }
        // Info icons follow the card accent — except column 0
        // while connected: its colour is semantic (ping quality)
        // and owned by updateLiveStats().
        infoIcons.forEachIndexed { i, g ->
            if (!(connected && i == 0)) g.color = cardAccent
        }
    }

    /**
     * v0.9.11: animate the card chrome to the state target —
     * [accent] (= heroAccent()) while connected, today's
     * blue/neutral chrome while not. One 450 ms Argb animator,
     * the same duration as the connect rings' colour transition;
     * borders and label colours interpolate alongside via the
     * animator's fraction, and everything reverts cleanly on
     * disconnect. On a failed CONNECT (ERROR, not connected) the
     * cards stay neutral, as before.
     */
    private fun retargetCardChrome(accent: Int) {
        val coloured = connected || scanningNow() || scanFailed
        val target = if (coloured) accent else Ui.NEON
        val borderTo = if (coloured) target else Ui.CARD_BORDER
        val statTo = if (coloured) target else Ui.TEXT_SECONDARY
        val infoTo = if (coloured) target else Ui.TEXT_MUTED
        cardAnimator?.cancel()
        if (heroAccentSnaps()) {
            // v3.0.6: Checking yellow / Scanning orange / Failed
            // red apply to the cards immediately (field report:
            // ring yellow while cards stayed green).
            cardAccent = target; cardBorder = borderTo
            statLabelColor = statTo; infoLabelColor = infoTo
            applyCardChrome()
            return
        }
        if (cardAccent == target && cardBorder == borderTo) {
            applyCardChrome()
            return
        }
        val aFrom = cardAccent; val bFrom = cardBorder
        val sFrom = statLabelColor; val iFrom = infoLabelColor
        cardAnimator = ValueAnimator.ofArgb(aFrom, target).apply {
            duration = 450
            addUpdateListener { anim ->
                cardAccent = anim.animatedValue as Int
                val f = anim.animatedFraction
                cardBorder = argbEval.evaluate(f, bFrom, borderTo) as Int
                statLabelColor = argbEval.evaluate(f, sFrom, statTo) as Int
                infoLabelColor = argbEval.evaluate(f, iFrom, infoTo) as Int
                applyCardChrome()
            }
            start()
        }
    }

    /**
     * v0.9.11: the status headline ("Connected" / …) animates to
     * the state accent with the SAME 450 ms Argb transition as
     * the connect rings, and glows in it like the title does.
     * Audit note: refresh() already assigned heroAccent() to this
     * TextView, so the colour source resolved to STATE_GREEN
     * while connected — but as an instant snap, and the
     * connect-error path in toggleConnect() wrote the colour
     * directly, bypassing any tracked state. The headline now
     * has its own animator over [statusTitleColor], fed from the
     * single accent in refresh(), so it lands on green with the
     * rings and cards, every time.
     */
    private fun animateStatusTitle(target: Int) {
        statusTitle.setShadowLayer(14f, 0f, 0f, target)
        statusAnimator?.cancel()
        if (heroAccentSnaps()) {
            // v3.0.6: Checking text itself is yellow, Scanning
            // orange — snap, do not animate through green.
            statusTitleColor = target
            statusTitle.setTextColor(target)
            return
        }
        if (statusTitleColor == target) {
            statusTitle.setTextColor(target)
            return
        }
        val from = statusTitleColor
        statusAnimator = ValueAnimator.ofArgb(from, target).apply {
            duration = 450
            addUpdateListener {
                statusTitleColor = it.animatedValue as Int
                statusTitle.setTextColor(statusTitleColor)
            }
            start()
        }
    }

    private fun refresh() {
        if (!::pages.isInitialized) return
        recordConnectionHistory()
        pages[0].fullItems = v2rayProfiles()
        pages[1].fullItems = wgProfiles()
        pages[2].fullItems = masqueProfiles()
        buildGroupChips(pages[0])
        applyFilter(pages[0]); applyFilter(pages[1]); applyFilter(pages[2])
        for ((index, pg) in pages.withIndex()) {
            val on = if (index == 0) FeatureStore.smartConnect(this)
            else FeatureStore.autoScan(this)
            pg.autoSelectValue?.text = if (on) S.onWord else S.offWord
            pg.autoSelectValue?.setTextColor(
                if (on) Ui.STATE_GREEN else Ui.TEXT_MUTED
            )
            pg.autoSelectRow?.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(14).toFloat()
                setColor(Ui.CARD)
                setStroke(dp(1), if (on) Ui.STATE_GREEN else Ui.CARD_BORDER)
            }
        }
        // v0.9.4: the hero's target is the ACTIVE family's selection.
        val sel = heroSel()
        val accent = heroAccent()
        lastDownloadHealthy = downloadHealthy()

        // --- hero state ---
        // v2.1.4: effective mode ONCE — smart/auto-scan phases
        // included, so refresh never toggles IDLE->CONNECTING
        // and restarts the chase animation.
        connectBtn.mode = when {
            CoreState.status == CoreState.Status.STARTED ->
                ConnectButtonView.Mode.CONNECTED
            smartPhase != SmartPhase.IDLE ||
                autoScanPhase != AutoScanPhase.IDLE ->
                ConnectButtonView.Mode.CONNECTING
            CoreState.status == CoreState.Status.STARTING ->
                ConnectButtonView.Mode.CONNECTING
            CoreState.status == CoreState.Status.ERROR ->
                ConnectButtonView.Mode.ERROR
            else -> ConnectButtonView.Mode.IDLE
        }
        val switchTarget = heroSwitchTarget()
        connectBtn.setAccent(if (switchTarget != null) Ui.STATE_PURPLE else accent)
        // v0.9.11: the stat/info card chrome follows the same
        // accent from the same state (green while connected).
        retargetCardChrome(accent)
        connectBtn.label = when (CoreState.status) {
            CoreState.Status.STARTING -> S.connectingWord
            CoreState.Status.STARTED -> if (switchTarget != null) S.switchWord else S.disconnect
            else -> S.connect
        }
        connectBtn.contentDescription = connectBtn.label
        val titleAccent = if (switchTarget != null) Ui.STATE_PURPLE else accent
        heroTitle.setTextColor(titleAccent)
        applyTitleGradient(titleAccent)
        // v0.9.11: the headline animates to the accent (green
        // while connected) instead of snapping to it.
        animateStatusTitle(accent)
        statusTitle.text = when (CoreState.status) {
            CoreState.Status.STARTING -> S.statusConnecting
            CoreState.Status.STARTED -> when {
                healthChecking || healthFailReason == "no_internet" ->
                    S.statusChecking
                downloadHealthy() -> S.statusConnected
                else -> S.statusFailed
            }
            CoreState.Status.STOPPING -> S.statusDisconnecting
            CoreState.Status.ERROR -> S.statusFailed
            CoreState.Status.STOPPED -> S.statusDisconnected
        }
        val retrySec = ((healthRetryAt - System.currentTimeMillis() + 999) / 1000)
            .toInt().coerceAtLeast(0)
        statusSub.text = when (CoreState.status) {
            CoreState.Status.STARTING -> CoreState.profileName
            CoreState.Status.STARTED -> when {
                healthFailReason == "no_internet" ->
                    S.failNoInternet + " · " + S.retryIn(retrySec)
                healthChecking -> S.statusChecking
                healthFailReason == "config" ->
                    S.failConfigDead + " · " + S.retryIn(retrySec)
                // v3.0.7: red Connection failed must never carry
                // the "Your connection is secure" subtitle
                // (field screenshot 2026-12-14).
                !downloadHealthy() -> S.failConfigDead
                else -> sessionLine()
            }
            CoreState.Status.STOPPING -> ""
            CoreState.Status.ERROR -> CoreState.lastError ?: ""
            CoreState.Status.STOPPED ->
                if (sel != null) S.tapHintLine else S.importToBegin
        }
        // v1.2: during an auto-scan flow's SCAN phase the tunnel
        // state is still STOPPED, but the hero must say what is
        // actually happening — scanning, with the button in its
        // connecting mode (a tap cancels the flow).
        if (autoScanStage == AutoScanStage.ENDPOINT ||
            autoScanStage == AutoScanStage.SNI
        ) {
            // v3.0.7 (user rule): while scanning during a
            // connect, the button reads SCANNING in orange
            // (heroAccent/cards follow); when the scan ends
            // the normal blue CONNECTING returns via refresh.
            connectBtn.label = S.scanningWord
            // v3.0.8 (user rule): subtitle under the button says
            // WHAT is being scanned — WireGuard: Scanning
            // Endpoints; MASQUE: Scanning Endpoint or
            // Scanning SNI, by scan type.
            val scanProfile = profiles.firstOrNull { it.id == autoScanProfileId }
            // v3.0.9: label from the explicit stage only —
            // Endpoint first, then SNI, never back again.
            val scanLabel = when {
                autoScanStage == AutoScanStage.SNI -> S.scanningSniLabel
                scanProfile?.badge == "MASQUE" -> S.scanningEndpointLabel
                else -> S.scanningEndpointsLabel
            }
            connectBtn.contentDescription = scanLabel
            statusTitle.text = S.statusScanning
            statusSub.text = scanLabel
        }
        // v3.0.9: after both scans the hero reads Connecting
        // (blue) while dialling and while real traffic is
        // validated; Connected only on proof.
        if (autoScanStage == AutoScanStage.CONNECTING) {
            connectBtn.label = S.connectingWord
            statusTitle.text = S.statusConnecting
            statusSub.text = profiles.firstOrNull {
                it.id == autoScanProfileId
            }?.name ?: statusSub.text
        }
        // v3.0.6: recovery rescan found nothing -> red
        // Connection failed (until the next connect attempt).
        if (scanFailed &&
            autoScanPhase == AutoScanPhase.IDLE) {
            statusTitle.text = S.statusFailed
            statusSub.text = S.failConfigDead
        }
        // v1.9.0: same honest hero state while Smart Connect
        // ping-tests the group (a tap cancels the flow).
        if (smartPhase == SmartPhase.TESTING) {
            connectBtn.label = S.connectingWord
            connectBtn.contentDescription = S.smartTesting
            statusTitle.text = S.smartTesting
            statusSub.text = smartStatusDetail.ifEmpty {
                heroSel()?.name ?: ""
            }
        }
        retryBtn.visibility =
            if (connected && (healthFailReason.isNotEmpty() || healthChecking))
                View.VISIBLE else View.GONE
        retryBtn.text = S.retryNow
        selDot.setTextColor(accent)
        selName.setTextColor(accent)
        selName.text = sel?.name ?: S.noProfileSelected
        selChevron.visibility = if (sel != null) View.VISIBLE else View.INVISIBLE
        particleWave.accent = accent

        // v1.3.4: the session timer beside the headline —
        // visible only while connected, coloured with the state
        // accent (green), and reset to 00:00 the moment the
        // session ends so a stale duration never lingers.
        sessionTimer.setTextColor(accent)
        sessionTimer.visibility = if (connected) View.VISIBLE else View.GONE
        if (connected) {
            sessionTimer.text = SessionTimer.formatElapsed(
                CoreState.startedAtMillis, System.currentTimeMillis()
            )
        } else {
            sessionTimer.text = "00:00"
        }

        handler.removeCallbacks(timerRunnable)
        if (connected) handler.post(timerRunnable)

        // --- live stats lifecycle (v0.8) ---
        if (connected) {
            // v1.3.5: the monitor is reconciled against the LIVE
            // session on every refresh, not only started when
            // stopped. The v1.3.4 field regression (hero
            // Download/Upload dead for a whole session) came
            // from this block's old shape: the Xray loop
            // captured the metrics port ONCE at start and the
            // `if (!isRunning)` guard meant a loop polling a
            // dead/stale port — or one that had died silently —
            // was never corrected. Now: an Xray loop retargets
            // to the session's current port (healing service
            // restarts), and a loop running in the WRONG engine's
            // mode is restarted in the right one.
            // v1.0: Xray sessions read the core's metrics
            // endpoint instead of the libbox status feed.
            // v1.1: MASQUE sessions read the :masque service's
            // bridge stats file (real TUN byte counters).
            when (CoreState.engine) {
                CoreEngine.XRAY -> {
                    if (!TrafficMonitor.retargetXray(CoreState.metricsPort)) {
                        TrafficMonitor.startXray(CoreState.metricsPort)
                    }
                }
                CoreEngine.MASQUE -> {
                    if (TrafficMonitor.currentMode != TrafficMonitor.Mode.MASQUE) {
                        if (TrafficMonitor.isRunning) TrafficMonitor.stop()
                        TrafficMonitor.startMasque()
                    }
                }
                else -> {
                    if (TrafficMonitor.currentMode != TrafficMonitor.Mode.SINGBOX) {
                        if (TrafficMonitor.isRunning) TrafficMonitor.stop()
                        TrafficMonitor.start()
                    }
                }
            }
            // v1.3.3: Xray sessions hand ExitInfo the session's
            // SOCKS port — the exit lookup must ride the tunnel
            // (the app is UID-excluded from the Xray TUN, so a
            // plain fetch would report the DIRECT country).
            // sing-box / MASQUE sessions pass 0 and keep the
            // plain fetch that already described their exit.
            ExitInfo.onConnected(
                CoreState.profileName + "@" + CoreState.startedAtMillis,
                if (CoreState.engine == CoreEngine.XRAY) CoreState.socksPort else 0,
                // MASQUE excludes our package from its TUN, so
                // the exit lookup must bind to the VPN network
                // or it reports the direct (Iran) location.
                // v2.0.2: MASQUE keeps our package in the TUN
                // (endpoint route-excluded), plain fetch exits
                // through the tunnel.
                viaVpnNetwork = false
            )
            pushNotificationLocation()
        } else if (CoreState.status == CoreState.Status.STOPPED ||
            CoreState.status == CoreState.Status.ERROR
        ) {
            if (TrafficMonitor.isRunning) TrafficMonitor.stop()
            ExitInfo.onDisconnected()
            // v1.3.3: the hero now shows the DIRECT network's
            // IP + country — after a session the network may
            // differ from the cached read, so drop the cache's
            // freshness and re-read (refreshIfStale self-guards
            // against hammering the endpoints).
            DirectInfo.invalidate()
            DirectInfo.refreshIfStale()
        }
        updateLiveStats()
        // The nav highlight follows the active family (v0.9.2).
        updateNavHighlight()

        // "Test all" buttons mirror the batch state (v0.6; v1.0:
        // a batch may run on either engine's tester).
        if (::testAllButtons.isInitialized) {
            testAllButtons.forEach { btn ->
                btn.text = if (PingTester.isRunning || XrayPing.isRunning) {
                    "Stop $pingDoneCount/$pingTotalCount"
                } else {
                    S.testAll
                }
            }
        }
    }

    /** Gradient title (accent → light → accent), like the reference hero. */
    private fun applyTitleGradient(accent: Int) {
        if (::titleUnderline.isInitialized) {
            titleUnderline.background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.TRANSPARENT, accent, Color.TRANSPARENT)
            )
        }
        heroTitle.post {
            val w = heroTitle.width.takeIf { it > 0 } ?: return@post
            val mid = if (Ui.light) {
                // Lighten the state colour itself — a fixed blue
                // midpoint turned green/purple titles teal.
                Color.rgb(
                    Color.red(accent) + ((255 - Color.red(accent)) * 0.45f).toInt(),
                    Color.green(accent) + ((255 - Color.green(accent)) * 0.45f).toInt(),
                    Color.blue(accent) + ((255 - Color.blue(accent)) * 0.45f).toInt()
                )
            } else Color.WHITE
            heroTitle.paint.shader = android.graphics.LinearGradient(
                0f, 0f, w.toFloat(), 0f,
                intArrayOf(accent, mid, accent),
                floatArrayOf(0f, 0.5f, 1f),
                android.graphics.Shader.TileMode.CLAMP
            )
            heroTitle.setShadowLayer(16f, 0f, 0f, accent)
            heroTitle.invalidate()
        }
    }

    /**
     * v1.3.3 — the location column's two-line value: line 1 is
     * flag + country, line 2 the IP at a smaller size in the
     * muted colour. "…" while a lookup is in flight, "—" when
     * it failed or has not run. Used for BOTH location states:
     * connected = the tunnel EXIT (ExitInfo), disconnected =
     * the direct network (DirectInfo).
     */
    /** v1.9.3: send the resolved exit location to the live
     *  service so its notification shows it (flag + country
     *  + IP). Deduped; re-sent when the session/line changes. */
    private fun pushNotificationLocation() {
        if (CoreState.status != CoreState.Status.STARTED) return
        val line = VpnNotification.locationLine(
            ExitInfo.flagEmoji(ExitInfo.countryCode),
            ExitInfo.country, ExitInfo.exitIp
        ) ?: return
        val key = CoreState.engine.name + "@" +
            CoreState.startedAtMillis + "|" + line
        if (key == notifLocationPushed) return
        notifLocationPushed = key
        val intent = when (CoreState.engine) {
            CoreEngine.XRAY -> Intent(this, XrayVpnService::class.java)
                .setAction(XrayVpnService.ACTION_LOCATION)
            CoreEngine.MASQUE -> Intent(this, MasqueVpnService::class.java)
                .setAction(MasqueVpnService.ACTION_LOCATION)
            else -> Intent(this, Cyber6VpnService::class.java)
                .setAction(Cyber6VpnService.ACTION_LOCATION)
        }
        intent.putExtra(VpnNotification.EXTRA_LOCATION, line)
        runCatching { startService(intent) }
    }

    private fun locationText(
        country: String?,
        code: String?,
        ip: String?,
        loading: Boolean,
        clean: IpClean.Result? = null,
        cleanState: ExitInfo.CleanState = ExitInfo.CleanState.NONE
    ): CharSequence {
        if (country == null) return if (loading) "…" else S.dash
        val flag = ExitInfo.flagEmoji(code)
        val line1 = if (flag.isNotEmpty()) "$flag $country" else country
        if (ip.isNullOrBlank() && clean == null) return line1
        val sb = android.text.SpannableStringBuilder(line1)
        if (!ip.isNullOrBlank()) {
            sb.append("\n")
            val start = sb.length
            // v3.0.8: long IPv6 shortened (first/last groups)
            // so the IP Point line below never clips.
            sb.append(IpClean.shortenIp(ip))
            sb.setSpan(
                android.text.style.RelativeSizeSpan(0.78f),
                start, sb.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            sb.setSpan(
                android.text.style.ForegroundColorSpan(Ui.TEXT_MUTED),
                start, sb.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        // v3.0.5/6: IP cleanliness under the IP, same card.
        // CHECKING/FAILED are shown too — never silent.
        val cleanLine: Pair<String, Int>? = when {
            clean != null -> {
                // v3.0.7: "IP Point: N" only, coloured by band.
                S.ipCleanLine(clean.score) to when (
                    IpClean.pointBand(clean.score)
                ) {
                    "green" -> Ui.STATE_GREEN
                    "yellow" -> Ui.STATE_YELLOW
                    "orange" -> Ui.STATE_ORANGE
                    else -> Ui.STATE_RED
                }
            }
            cleanState == ExitInfo.CleanState.CHECKING ->
                S.ipCleanChecking to Ui.TEXT_MUTED
            cleanState == ExitInfo.CleanState.FAILED ->
                S.ipCleanFailed to Ui.TEXT_MUTED
            else -> null
        }
        if (cleanLine != null) {
            sb.append("\n")
            val start = sb.length
            sb.append(cleanLine.first)
            sb.setSpan(
                android.text.style.RelativeSizeSpan(0.72f),
                start, sb.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            sb.setSpan(
                android.text.style.ForegroundColorSpan(cleanLine.second),
                start, sb.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        return sb
    }

    /** Active-network label for the hero (both states). */
    private fun shortenOperator(name: String): String {
        val n = name.lowercase()
        return when {
            "mobile communication" in n -> "MCI"
            "irancell" in n -> "Irancell"
            "rightel" in n -> "Rightel"
            "shatel" in n -> "Shatel"
            "asiatech" in n -> "Asiatech"
            "pars online" in n -> "Pars Online"
            "mobin" in n -> "MobinNet"
            "afranet" in n -> "Afranet"
            "telecommunication company" in n -> "TCI"
            "data communication" in n -> "DCI"
            name.length > 18 -> name.take(18).trim()
            else -> name
        }
    }

    private fun operatorName(): String = runCatching {
        val tm = getSystemService(android.telephony.TelephonyManager::class.java)
        tm?.networkOperatorName?.trim().orEmpty()
            .ifBlank { tm?.simOperatorName?.trim().orEmpty() }
    }.getOrDefault("")

    private fun physicalNetworkKey(): String =
        currentNetworkLabel().replace("\n", "|")

    private fun checkPhysicalNetworkChange() {
        val key = physicalNetworkKey()
        val last = lastPhysicalKey
        if (last == null) { lastPhysicalKey = key; return }
        if (key == last) { pendingPhysicalKey = null; return }
        if (pendingPhysicalKey != key) { pendingPhysicalKey = key; return }
        // stable for two checks (~8s): a real network/operator change
        lastPhysicalKey = key
        pendingPhysicalKey = null
        refresh()
        if (CoreState.status != CoreState.Status.STARTED) return
        if (autoScanPhase != AutoScanPhase.IDLE) return
        val sel = profiles.firstOrNull { it.id == CoreState.profileId } ?: return
        // v3.0.5: a network/operator change alone never switches
        // or rescans a working config. Restart the idle clocks;
        // the recovery watchdog acts only if traffic actually
        // freezes (V2Ray ping-first, WG/MASQUE both-cards-zero).
        // v3.0.7: for WG/MASQUE scanner profiles with AUTO-SCAN
        // on, arm the network-change rescan: 10 s grace for
        // traffic to move on the new network, then orange
        // Scanning + reconnect instead of red forever.
        val nowMs = System.currentTimeMillis()
        lastTrafficChangeAt = nowMs
        lastDownloadChangeAt = nowMs
        recoveryPingOkUntil = 0L
        // v3.1.0: pulse verdicts from the old network do not
        // carry over; a fresh pulse decides on the new one.
        pulseOkUntil = 0L
        pulseFailures = 0
        pulseLastAttemptAt = 0L
        val isWgMasque = sel.badge in WG_BADGES ||
            sel.badge == MasqueProfile.BADGE
        if (isWgMasque && isScannerProfile(sel) &&
            FeatureStore.autoScan(this)
        ) {
            networkChangeAt = nowMs
            networkChangeSessionKey = downloadSessionKey
            clearHealthState()
            TaskDiag.log(this,
                "network change: WG/MASQUE rescan armed (10s grace)")
        }
        checkRecoveryWatchdog()
    }

    private fun currentNetworkLabel(): String {
        val cm = Cyber6App.connectivity
        // v1.9.2: while the tunnel is up the active network is
        // the VPN itself; aggregate the UNDERLYING transports
        // so the card still reads Wi-Fi / Mobile / Ethernet.
        var wifi = false
        var cellular = false
        var ethernet = false
        var vpn = false
        val networks = runCatching { cm.allNetworks.toList() }
            .getOrDefault(emptyList())
        for (network in networks) {
            val caps = runCatching { cm.getNetworkCapabilities(network) }
                .getOrNull() ?: continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                vpn = true
                continue
            }
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) wifi = true
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) cellular = true
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) ethernet = true
        }
        val mode = when (HeroNetworkLabel.fromTransports(wifi, cellular, ethernet, vpn)) {
            "WIFI" -> "Wi-Fi"
            "MOBILE" -> S.mobileData
            "ETHERNET" -> S.ethernet
            "VPN" -> "VPN"
            else -> S.offline
        }
        val operator = if (wifi) shortenOperator(DirectInfo.isp.orEmpty())
            else if (cellular) operatorName() else ""
        return if (operator.isNotBlank()) "$mode\n$operator" else mode
    }

    /** Traffic totals/speeds + the 3-column info card (TrafficMonitor / ExitInfo pushes). */
    private fun updateLiveStats() {
        if (!::downValue.isInitialized) return
        // v1.8.3: Download/Upload cards exist only in the
        // connected state (not while connecting either).
        if (::statsRow.isInitialized) {
            statsRow.visibility = if (connected) View.VISIBLE else View.GONE
        }
        // v1.3.6: the PING column exists only when the LIVE
        // session has a ping concept (InfoCardPolicy — the
        // user's rule: no ping card at all while connected to
        // a WireGuard or MASQUE config). The decision follows
        // the live session (CoreState.engine + the live
        // profile's badge), never the selected tab, and the
        // disconnected rendering always keeps the column.
        // Column 0 and the divider after it go GONE together,
        // so the surviving COUNTRY | LOG pair reflows across
        // the card with exactly one divider between them.
        if (::infoCols.isInitialized) {
            val pingVisible = InfoCardPolicy.pingColumnVisible(
                connected,
                CoreState.engine,
                if (connected) liveProfile()?.badge else null
            )
            val pingVis = if (pingVisible) View.VISIBLE else View.GONE
            infoCols[1].visibility = pingVis
            // v1.9.5 (user clarification): NETWORK is removed
            // ONLY from the connected V2Ray card
            // (PING | COUNTRY | LOG). Disconnected keeps
            // NETWORK | COUNTRY | toggle and connected
            // WireGuard/MASQUE keep NETWORK | COUNTRY | LOG.
            val networkVisible = !(connected && pingVisible)
            infoCols[0].visibility =
                if (networkVisible) View.VISIBLE else View.GONE
            infoDividers[0].visibility =
                if (!connected) View.VISIBLE else View.GONE
            val logVis = if (connected) View.VISIBLE else View.GONE
            infoCols[3].visibility = logVis
            infoDividers[2].visibility = logVis
        }
        val snap = TrafficMonitor.snapshot
        if (!connected) {
            downValue.text = "0 B"; downSpeed.text = "0 B/s"
            upValue.text = "0 B"; upSpeed.text = "0 B/s"
        } else if (!snap.hasData || !snap.trafficAvailable) {
            downValue.text = S.dash; downSpeed.text = S.dash
            upValue.text = S.dash; upSpeed.text = S.dash
        } else {
            downValue.text = formatBytes(snap.downTotal)
            downSpeed.text = formatBytes(snap.downRate) + "/s"
            upValue.text = formatBytes(snap.upTotal)
            upSpeed.text = formatBytes(snap.upRate) + "/s"
        }

        // v0.9.4: the info card describes the LIVE connection, so the
        // PING column reads the actually-connected profile (after a
        // family switch mid-connection that may differ from the
        // hero's target). A WireGuard connection has no ping concept
        // — the column shows "—" for it, via the explicit WG branch
        // below (its lastPingMs is always -1 anyway).
        val sel = if (connected) (liveProfile() ?: heroSel()) else heroSel()
        if (connected) {
            // NETWORK — stays after connecting (v1.9.2).
            infoIcons[0].kind = GlyphView.SIGNAL
            infoIcons[0].color = cardAccent
            infoLabels[0].text = S.networkLabel
            infoValues[0].setTextColor(Ui.TEXT)
            infoValues[0].text = currentNetworkLabel()
            // PING — the connected profile's real ping.
            infoIcons[1].kind = GlyphView.GAUGE
            infoLabels[1].text = S.pingLabel
            when {
                sel == null -> {
                    infoValues[1].text = S.dash
                    infoValues[1].setTextColor(Ui.TEXT)
                    infoIcons[1].color = cardAccent
                }
                sel.badge in WG_BADGES || sel.badge == MasqueProfile.BADGE -> {
                    // v0.9.4: no ping for the WireGuard family.
                    // v1.1: MASQUE likewise (scanner probe instead).
                    infoValues[1].text = S.dash
                    infoValues[1].setTextColor(Ui.TEXT)
                    infoIcons[1].color = cardAccent
                }
                pingTapPending && pingTapId == sel.id -> {
                    // v1.3.5: a PING-card tap measurement is in
                    // flight for this profile — pending state.
                    infoValues[1].text = "…"
                    infoValues[1].setTextColor(Ui.TEXT_MUTED)
                    infoIcons[1].color = cardAccent
                }
                sel.id in pingTestingIds -> {
                    infoValues[1].text = S.testing
                    infoValues[1].setTextColor(Ui.TEXT_MUTED)
                    infoIcons[1].color = cardAccent
                }
                sel.lastPingMs >= 0 -> {
                    infoValues[1].text = "${sel.lastPingMs} ms"
                    infoValues[1].setTextColor(Ui.pingColor(sel.lastPingMs))
                    infoIcons[1].color = Ui.pingColor(sel.lastPingMs)
                }
                sel.lastPingMs == -2 -> {
                    // The "-1" case: a failed ping renders RED.
                    infoValues[1].text = S.testFailed
                    infoValues[1].setTextColor(Ui.STATE_RED)
                    infoIcons[1].color = Ui.STATE_RED
                }
                else -> {
                    infoValues[1].text = S.dash
                    infoValues[1].setTextColor(Ui.TEXT)
                    infoIcons[1].color = Ui.NEON
                }
            }
            // LOCATION — the connected config's EXIT IP +
            // country (ExitInfo; v1.3.3: two lines, and for
            // Xray sessions the lookup rode the tunnel via the
            // session's SOCKS port — see refresh()).
            infoIcons[2].kind = GlyphView.GLOBE
            infoLabels[2].text = S.countryLabel
            infoIcons[2].color = cardAccent
            infoValues[2].setTextColor(Ui.TEXT)
            infoValues[2].text = locationText(
                ExitInfo.country, ExitInfo.countryCode,
                ExitInfo.exitIp, ExitInfo.loading, ExitInfo.clean,
                ExitInfo.cleanState
            )
            // LOG — core log lines counted via the status client.
            // v1.0: MASQUE sessions expose no log feed
            // (logAvailable is false) — the column shows "—",
            // never a fake 0. v1.2.9: Xray sessions count their
            // file-log lines instead (TrafficMonitor.startXray).
            infoIcons[3].kind = GlyphView.LIST
            infoLabels[3].text = "LOG"
            infoIcons[3].color = cardAccent
            infoValues[3].setTextColor(Ui.TEXT)
            infoValues[3].text =
                if (snap.hasData && snap.logAvailable) snap.logLines.toString() else S.dash
        } else {
            // v1.9.0 disconnected card:
            // NETWORK | COUNTRY | SMART (V2Ray) or AUTO-SCAN
            // (WireGuard/MASQUE). The third column is a toggle
            // only — the main Connect button still connects.
            infoIcons[0].kind = GlyphView.SIGNAL
            infoIcons[0].color = cardAccent
            infoLabels[0].text = S.networkLabel
            infoValues[0].setTextColor(Ui.TEXT)
            infoValues[0].text = currentNetworkLabel()

            infoIcons[1].kind = GlyphView.GLOBE
            infoIcons[1].color = cardAccent
            infoLabels[1].text = S.countryLabel
            infoValues[1].setTextColor(Ui.TEXT)
            infoValues[1].text = locationText(
                DirectInfo.country, DirectInfo.countryCode,
                DirectInfo.ip, DirectInfo.loading
            )

            val smartSection = currentPage == 0
            val featureOn = if (smartSection) {
                FeatureStore.smartConnect(this)
            } else {
                FeatureStore.autoScan(this)
            }
            infoIcons[2].kind = if (smartSection) GlyphView.BOLT else GlyphView.SIGNAL
            infoIcons[2].color = if (featureOn) Ui.STATE_GREEN else Ui.TEXT_MUTED
            infoLabels[2].text = if (smartSection) S.smartConnect else S.autoScanShort
            infoValues[2].text = if (featureOn) S.onWord else S.offWord
            infoValues[2].setTextColor(
                if (featureOn) Ui.STATE_GREEN else Ui.TEXT_MUTED
            )
        }    }

    /**
     * v1.2.2: the core-log view behind the hero LOG card — the
     * sing-box session lines (CoreLog), selectable, with a Copy
     * button so a field failure can be pasted into a report.
     * v1.2.3: an All / Errors-only toggle (CoreLog keeps a separate
     * WARN/ERROR ring); Copy copies the buffer currently shown.
     * v1.2.9: the source switches by the live (or last) engine —
     * Xray sessions read their file logs through [XrayLog] (the
     * :xray core writes them under filesDir; there is no in-memory
     * feed), every other engine keeps the CoreLog ring. The
     * toggle and Copy behave identically for both sources.
     */
    private fun showCoreLog() {
        var errorsOnly = false
        val textView = TextView(this).apply {
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextColor(Ui.TEXT)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            setTextIsSelectable(true)
        }
        val xraySource = CoreState.engine == CoreEngine.XRAY
        val masqueSource = CoreState.engine == CoreEngine.MASQUE
        fun currentLines(): List<String> = when {
            xraySource -> XrayLog.readLines(filesDir, errorsOnly)
            masqueSource -> MasqueBridge.readLogLines(this)
            errorsOnly -> CoreLog.snapshotErrors()
            else -> CoreLog.snapshot()
        }
        fun render() {
            val lines = currentLines()
            textView.text = when {
                lines.isNotEmpty() -> lines.joinToString("\n")
                errorsOnly -> S.noCoreErrorsYet
                else -> S.noCoreLogYet
            }
        }
        lateinit var allChip: TextView
        lateinit var errorsChip: TextView
        fun styleChips() {
            for ((chip, active) in listOf(allChip to !errorsOnly, errorsChip to errorsOnly)) {
                chip.setTextColor(if (active) Ui.NEON else Ui.TEXT_SECONDARY)
                chip.background = Ui.chipBg(this, active)
            }
        }
        fun toggleChip(label: String, selectErrors: Boolean): TextView =
            TextView(this).apply {
                text = label
                textSize = 12.5f
                setTypeface(typeface, Typeface.BOLD)
                setPadding(dp(12), dp(5), dp(12), dp(5))
                setOnClickListener {
                    errorsOnly = selectErrors
                    styleChips()
                    render()
                }
            }
        allChip = toggleChip(S.logShowAll, selectErrors = false)
        errorsChip = toggleChip(S.logShowErrors, selectErrors = true)
        val chipRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(16), dp(12), dp(16), dp(4))
            addView(allChip, LinearLayout.LayoutParams(-2, -2).apply {
                setMargins(0, 0, dp(8), 0)
            })
            addView(errorsChip, LinearLayout.LayoutParams(-2, -2))
        }
        val scroll = ScrollView(this).apply { addView(textView) }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(chipRow)
            addView(scroll)
        }
        styleChips()
        render()
        val dialog = CyberDialog.builder(this)
            .setTitle(S.coreLogTitle)
            .setView(container)
            .setPositiveButton(S.copyLog) { _, _ ->
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(
                    ClipData.newPlainText("cyber6-core-log", currentLines().joinToString("\n"))
                )
                toast(S.logCopied)
            }
            .setNegativeButton(S.close, null)
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(Ui.NEON)
    }

    // ---------------- subscriptions / groups (v0.5) ----------------

    /** Rebuild the V2Ray page's group chip row + info line from scratch. */
    private fun buildGroupChips(page: Page) {
        val row = page.chipRow ?: return
        // v3.0.9: refresh() runs on every selection/pin; tearing
        // down and rebuilding the chip row each time is part of
        // the list flash. Skip when nothing chip-visible changed
        // (minute bucket keeps the relative-time note honest).
        val chipKey = page.groupFilter.toString() + "|" +
            S.allProfiles + "|" +
            (System.currentTimeMillis() / 60_000L) + "|" +
            subscriptions.joinToString(",") { sub ->
                sub.id.toString() + ":" + sub.name + ":" +
                    sub.lastUpdated + ":" +
                    profiles.count { it.group == sub.id }
            }
        if (chipKey == page.chipKey && row.childCount > 0) return
        page.chipKey = chipKey
        row.removeAllViews()
        // If the selected subscription was deleted, fall back to All.
        if (page.groupFilter != GROUP_ALL && page.groupFilter != GROUP_MANUAL &&
            subscriptions.none { it.id == page.groupFilter }
        ) {
            page.groupFilter = GROUP_ALL
        }
        fun chip(label: String, filter: Long) {
            val active = page.groupFilter == filter
            val tv = TextView(this).apply {
                text = label
                textSize = 12.5f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(if (active) Ui.NEON else Ui.TEXT_SECONDARY)
                background = Ui.chipBg(this@MainActivity, active)
                setPadding(dp(12), dp(5), dp(12), dp(5))
                setOnClickListener {
                    page.groupFilter = filter
                    buildGroupChips(page)
                    applyFilter(page)
                }
            }
            row.addView(tv, LinearLayout.LayoutParams(-2, -2).apply {
                setMargins(0, 0, dp(8), 0)
            })
        }
        chip(S.allProfiles, GROUP_ALL)
        chip(S.defaultGroup, GROUP_MANUAL)
        for (sub in subscriptions) {
            // Name and ⋮ share one chip background (no separate box).
            val chipBox = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = Ui.chipBg(this@MainActivity, page.groupFilter == sub.id)
                setPadding(dp(12), 0, dp(4), 0)
            }
            val tv = TextView(this).apply {
                text = sub.name
                textSize = 12.5f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(if (page.groupFilter == sub.id) Ui.NEON else Ui.TEXT_SECONDARY)
                setPadding(0, dp(5), dp(2), dp(5))
                setOnClickListener {
                    page.groupFilter = sub.id
                    buildGroupChips(page)
                    applyFilter(page)
                }
                setOnLongClickListener { showSubscriptionMenu(sub); true }
            }
            chipBox.addView(tv, LinearLayout.LayoutParams(-2, -2))
            val dots = TextView(this).apply {
                text = "⋮"
                textSize = 14f
                setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER
                setTextColor(
                    if (page.groupFilter == sub.id) Ui.NEON else Ui.TEXT_SECONDARY
                )
                setPadding(dp(6), dp(5), dp(6), dp(5))
                contentDescription = sub.name
                setOnClickListener { showSubscriptionMenu(sub) }
            }
            chipBox.addView(dots, LinearLayout.LayoutParams(-2, -2))
            row.addView(chipBox, LinearLayout.LayoutParams(-2, -2).apply {
                setMargins(0, 0, dp(8), 0)
            })
        }
        // Trailing "+ Sub" chip — the add entry in the group row area.
        val addTv = TextView(this).apply {
            text = S.addSubChip
            textSize = 12.5f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Ui.NEON)
            background = Ui.chipBg(this@MainActivity, false)
            setPadding(dp(12), dp(5), dp(12), dp(5))
            setOnClickListener { showAddSubscriptionDialog() }
        }
        row.addView(addTv, LinearLayout.LayoutParams(-2, -2))
        // Info line: last-updated / counts for the active filter.
        page.subNote?.text = when {
            page.groupFilter == GROUP_ALL ->
                if (subscriptions.isEmpty()) S.noSubsYet
                else S.subsSummary(subscriptions.size)
            page.groupFilter == GROUP_MANUAL -> S.manualGroupNote
            else -> subscriptions.firstOrNull { it.id == page.groupFilter }?.let { sub ->
                S.updatedAgo(relativeTime(sub.lastUpdated), profiles.count { it.group == sub.id })
            } ?: ""
        }
    }

    private fun relativeTime(epochMs: Long): String {
        if (epochMs <= 0L) return S.relNever
        val diffMin = (System.currentTimeMillis() - epochMs) / 60_000L
        return when {
            diffMin < 1 -> S.relJustNow
            diffMin < 60 -> S.relMin(diffMin)
            diffMin < 60 * 24 -> S.relHours(diffMin / 60)
            diffMin < 60 * 24 * 7 -> S.relDays(diffMin / (60 * 24))
            else -> java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
                .format(java.util.Date(epochMs))
        }
    }

    private fun showAddSubscriptionDialog(prefillUrl: String = "") {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        val nameInput = EditText(this).apply {
            hint = S.subNameHint
            setSingleLine(true)
            Ui.styleInput(this, this@MainActivity)
        }
        layout.addView(nameInput)
        val urlInput = EditText(this).apply {
            hint = S.subUrlHint
            setSingleLine(true)
            if (prefillUrl.isNotBlank()) setText(prefillUrl)
            Ui.styleInput(this, this@MainActivity)
        }
        layout.addView(urlInput, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        CyberDialog.builder(this)
            .setTitle(S.addSubTitle)
            .setView(layout)
            .setPositiveButton(S.add) { _, _ ->
                val url = urlInput.text.toString().trim()
                val name = nameInput.text.toString().trim()
                addSubscription(name, url)
            }
            .setNegativeButton(S.cancel, null)
            .show()
    }

    private fun addSubscription(nameIn: String, url: String) {
        if (url == BuiltInSubscription.urlFor(
                Subscription(BuiltInSubscription.ID, BuiltInSubscription.NAME, "", locked = true)
            )) {
            toast("This subscription is already included")
            return
        }
        if (url.isBlank()) {
            if (nameIn.isBlank()) {
                toast("Enter a group name")
                return
            }
            val group = Subscription(
                id = System.nanoTime(), name = nameIn.trim(), url = ""
            )
            subscriptions.add(group)
            SubscriptionStore.save(this, subscriptions)
            pages[0].groupFilter = group.id
            refresh()
            toast("Group added — ${group.name}")
            return
        }
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            toast("Subscription URL must start with http:// or https://")
            return
        }
        val host = try { java.net.URL(url).host } catch (_: Exception) { null }
        val name = nameIn.ifBlank { host?.ifBlank { null } ?: "Subscription" }
        toast("Fetching subscription…")
        SubscriptionFetcher.fetchAndParse(url) { fetch, parsed ->
            runOnUiThread {
                when {
                    fetch is SubscriptionFetcher.FetchResult.Err ->
                        toast("Subscription failed: ${fetch.message}")
                    parsed == null || parsed.profiles.isEmpty() ->
                        toast("Subscription failed: no profiles recognised in the response" +
                            if (parsed != null && parsed.skipped > 0) " (${parsed.skipped} lines skipped)" else "")
                    else -> {
                        val sub = Subscription(
                            id = System.nanoTime(), name = name, url = url,
                            lastUpdated = System.currentTimeMillis(),
                            profileCount = parsed.profiles.size
                        )
                        subscriptions.add(sub)
                        SubscriptionStore.save(this, subscriptions)
                        profiles = SubscriptionParser
                            .applyImport(profiles, sub.id, parsed.profiles).toMutableList()
                        ProfileStore.save(this, profiles)
                        // v0.9.4: if the V2Ray family had no valid
                        // selection, its first profile (possibly one
                        // of the new sub's) becomes the selection.
                        normalizeSelections()
                        pages[0].groupFilter = sub.id
                        refresh()
                        toast("Subscription added — ${sub.name} · ${parsed.profiles.size} profiles" +
                            if (parsed.skipped > 0) " (${parsed.skipped} skipped)" else "")
                    }
                }
            }
        }
    }

    /** The refresh button: update the selected subscription, or all of them. */
    private fun updateCurrentSubscriptions() {
        if (subscriptions.isEmpty()) {
            toast("No subscriptions yet — add one with + Sub or Import")
            return
        }
        val page = pages[0]
        val targets = when {
            page.groupFilter == GROUP_MANUAL -> {
                toast("Default group holds manual profiles — nothing to update")
                return
            }
            page.groupFilter == GROUP_ALL ->
                subscriptions.filter { it.url.isNotBlank() || BuiltInSubscription.isBuiltIn(it) }
            else -> subscriptions.filter {
                it.id == page.groupFilter &&
                    (it.url.isNotBlank() || BuiltInSubscription.isBuiltIn(it))
            }
        }
        if (targets.isEmpty()) {
            toast("This group has no subscription link")
            return
        }
        toast(if (targets.size == 1) "Updating ${targets[0].name}…" else "Updating ${targets.size} subscriptions…")
        Thread {
            data class Outcome(val sub: Subscription, val error: String?, val parsed: SubscriptionParser.ParseResult?)
            val outcomes = targets.map { sub ->
                when (val r = SubscriptionFetcher.fetchSync(BuiltInSubscription.urlFor(sub))) {
                    is SubscriptionFetcher.FetchResult.Err -> Outcome(sub, r.message, null)
                    is SubscriptionFetcher.FetchResult.Ok -> {
                        val p = SubscriptionParser.parseBody(r.body)
                        if (p.profiles.isEmpty())
                            Outcome(sub, "no profiles recognised in the response", null)
                        else Outcome(sub, null, p)
                    }
                }
            }
            runOnUiThread {
                var updated = 0
                var lastError: String? = null
                for (o in outcomes) {
                    if (o.error != null || o.parsed == null) {
                        // Failure: the old profiles stay untouched.
                        lastError = "${o.sub.name}: ${o.error}"
                        continue
                    }
                    val fresh = o.parsed
                    profiles = SubscriptionParser
                        .applyImport(profiles, o.sub.id, fresh.profiles).toMutableList()
                    val idx = subscriptions.indexOfFirst { it.id == o.sub.id }
                    if (idx >= 0) {
                        subscriptions[idx] = subscriptions[idx].copy(
                            lastUpdated = System.currentTimeMillis(),
                            profileCount = fresh.profiles.size
                        )
                    }
                    updated++
                }
                if (updated > 0) {
                    ProfileStore.save(this, profiles)
                    SubscriptionStore.save(this, subscriptions)
                    // If the V2Ray selection was replaced away, fall
                    // back to the family's first remaining profile
                    // (v0.9.4 per-family fallback, as on delete).
                    normalizeSelections()
                }
                refresh()
                when {
                    updated == outcomes.size && outcomes.size == 1 ->
                        toast("Updated ${outcomes[0].sub.name} — ${outcomes[0].parsed!!.profiles.size} profiles")
                    updated == outcomes.size ->
                        toast("Updated $updated subscriptions")
                    updated > 0 ->
                        toast("Updated $updated of ${outcomes.size} subscriptions — $lastError")
                    else ->
                        toast("Update failed: $lastError")
                }
            }
        }.start()
    }

    private fun showSubscriptionMenu(sub: Subscription) {
        // v1.5.0: the menu carries the subscription's own
        // «آپدیت خودکار» toggle (item 1, labelled with its
        // current state). Toggling flips the flag, re-syncs the
        // hourly alarm, and re-opens the menu so the new state
        // is visible in place.
        if (sub.url.isBlank() && !BuiltInSubscription.isBuiltIn(sub)) {
            CyberDialog.showMenu(
                this, sub.name, listOf(S.rename, S.delete),
                destructiveIndex = 1
            ) { which ->
                when (which) {
                    0 -> showRenameSubscriptionDialog(sub)
                    1 -> confirmDeleteSubscription(sub)
                }
            }
            return
        }
        if (BuiltInSubscription.isBuiltIn(sub)) {
            CyberDialog.showMenu(
                this, sub.name,
                listOf(S.updateNow, S.autoUpdateSubState(sub.autoUpdate))
            ) { which ->
                when (which) {
                    0 -> {
                        pages[0].groupFilter = sub.id
                        buildGroupChips(pages[0])
                        applyFilter(pages[0])
                        updateCurrentSubscriptions()
                    }
                    1 -> toggleSubscriptionAutoUpdate(sub)
                }
            }
            return
        }
        CyberDialog.showMenu(
            this, sub.name,
            listOf(
                S.updateNow,
                S.autoUpdateSubState(sub.autoUpdate),
                S.exportSubscription,
                S.rename,
                S.delete
            ),
            destructiveIndex = 4
        ) { which ->
                when (which) {
                    0 -> {
                        pages[0].groupFilter = sub.id
                        buildGroupChips(pages[0])
                        applyFilter(pages[0])
                        updateCurrentSubscriptions()
                    }
                    1 -> toggleSubscriptionAutoUpdate(sub)
                    // v1.7.0 (ROADMAP item 9): copy the exact
                    // subscription URL or show it as a QR code.
                    2 -> ConfigExport.forSubscription(sub)?.let { payload ->
                        ConfigExportUi.show(this, payload)
                    }
                    3 -> showRenameSubscriptionDialog(sub)
                    4 -> confirmDeleteSubscription(sub)
                }
        }
    }

    /** v1.5.0: flip one subscription's auto-update toggle. */
    private fun toggleSubscriptionAutoUpdate(sub: Subscription) {
        val idx = subscriptions.indexOfFirst { it.id == sub.id }
        if (idx < 0) return
        val nowOn = !subscriptions[idx].autoUpdate
        subscriptions[idx] = subscriptions[idx].copy(autoUpdate = nowOn)
        SubscriptionStore.save(this, subscriptions)
        SubAutoUpdateScheduler.sync(this)
        toast(S.autoUpdateToast(sub.name, nowOn))
        showSubscriptionMenu(subscriptions[idx])
    }

    private fun showRenameSubscriptionDialog(sub: Subscription) {
        if (BuiltInSubscription.isBuiltIn(sub)) return
        val input = EditText(this).apply {
            setText(sub.name)
            setSingleLine(true)
            Ui.styleInput(this, this@MainActivity)
        }
        CyberDialog.builder(this)
            .setTitle(S.renameSubTitle)
            .setView(input)
            .setPositiveButton(S.save) { _, _ ->
                val newName = input.text.toString().trim()
                if (newName.isNotBlank()) {
                    val idx = subscriptions.indexOfFirst { it.id == sub.id }
                    if (idx >= 0) {
                        subscriptions[idx] = subscriptions[idx].copy(name = newName)
                        SubscriptionStore.save(this, subscriptions)
                    }
                    refresh()
                    toast("Renamed to $newName")
                }
            }
            .setNegativeButton(S.cancel, null)
            .show()
    }

    private fun confirmDeleteSubscription(sub: Subscription) {
        if (BuiltInSubscription.isBuiltIn(sub)) return
        CyberDialog.builder(this)
            .setTitle(S.deleteSubTitle)
            .setMessage(S.deleteSubMsg(sub.name, sub.profileCount))
            .setPositiveButton(S.delete) { _, _ ->
                subscriptions.removeAll { it.id == sub.id }
                SubscriptionStore.save(this, subscriptions)
                profiles.removeAll { it.group == sub.id }
                // v0.9.4: a vanished selection falls back to the
                // family's first remaining profile.
                normalizeSelections()
                ProfileStore.save(this, profiles)
                if (pages[0].groupFilter == sub.id) pages[0].groupFilter = GROUP_ALL
                refresh()
                toast("Subscription deleted — ${sub.name}")
            }
            .setNegativeButton(S.cancel, null)
            .show()
    }

    // ---------------- per-family selection (v0.9.4) ----------------

    /**
     * Read the per-family selections, migrating the pre-v0.9.4 global
     * "selected_id" exactly once: it becomes the selection of the
     * family its profile belongs to (the user's current selection is
     * never lost); the other family starts unset and is then given
     * its first profile by [normalizeSelections]. The legacy key is
     * removed so the migration cannot run twice.
     */
    private fun loadSelections() {
        val ui = getSharedPreferences("ui", Context.MODE_PRIVATE)
        if (ui.contains(SEL_KEY_V2RAY) || ui.contains(SEL_KEY_WG) ||
            ui.contains(SEL_KEY_MASQUE)
        ) {
            selectedIdV2 = ui.getLong(SEL_KEY_V2RAY, -1L)
            selectedIdWg = ui.getLong(SEL_KEY_WG, -1L)
            selectedIdMasque = ui.getLong(SEL_KEY_MASQUE, -1L)
            return
        }
        selectedIdV2 = -1L
        selectedIdWg = -1L
        selectedIdMasque = -1L
        val legacy = ui.getLong("selected_id", -1L)
        if (legacy != -1L) {
            profiles.firstOrNull { it.id == legacy }?.let { p ->
                when {
                    p.badge == MasqueProfile.BADGE -> selectedIdMasque = p.id
                    p.badge in WG_BADGES -> selectedIdWg = p.id
                    else -> selectedIdV2 = p.id
                }
            }
        }
        ui.edit().remove("selected_id").apply()
        persistSelections()
    }

    private fun persistSelections() {
        getSharedPreferences("ui", Context.MODE_PRIVATE).edit()
            .putLong(SEL_KEY_V2RAY, selectedIdV2)
            .putLong(SEL_KEY_WG, selectedIdWg)
            .putLong(SEL_KEY_MASQUE, selectedIdMasque)
            .apply()
    }

    private fun selectionFor(wg: Boolean): Long = if (wg) selectedIdWg else selectedIdV2

    private fun setSelectionFor(wg: Boolean, id: Long) {
        if (wg) selectedIdWg = id else selectedIdV2 = id
    }

    /**
     * Keep each family's selection valid: if it points at a profile
     * that no longer exists (deleted, replaced by a subscription
     * update) or was never set, the family's FIRST profile in stored
     * order becomes the selection; an empty family has none. Called
     * after every profile-list mutation; persists when it changed
     * anything.
     */
    private fun normalizeSelections() {
        var changed = false
        for (wg in listOf(false, true)) {
            val fam = if (wg) wgProfiles() else v2rayProfiles()
            val cur = selectionFor(wg)
            val next = when {
                fam.isEmpty() -> -1L
                fam.any { it.id == cur } -> cur
                else -> fam.first().id
            }
            if (next != cur) {
                setSelectionFor(wg, next)
                changed = true
            }
        }
        // v1.1: the MASQUE family normalises the same way.
        val mFam = masqueProfiles()
        val mNext = when {
            mFam.isEmpty() -> -1L
            mFam.any { it.id == selectedIdMasque } -> selectedIdMasque
            else -> mFam.first().id
        }
        if (mNext != selectedIdMasque) {
            selectedIdMasque = mNext
            changed = true
        }
        if (changed) persistSelections()
    }

    /**
     * The ACTIVE family's effective selection — what the hero shows
     * as its target and what Connect dials. (After
     * [normalizeSelections] this is null only when the active family
     * has no profiles at all.)
     */
    private fun heroSel(): Profile? {
        return when (currentPage) {
            1 -> wgProfiles().firstOrNull { it.id == selectedIdWg }
                ?: wgProfiles().firstOrNull()
            2 -> masqueProfiles().firstOrNull { it.id == selectedIdMasque }
                ?: masqueProfiles().firstOrNull()
            else -> v2rayProfiles().firstOrNull { it.id == selectedIdV2 }
                ?: v2rayProfiles().firstOrNull()
        }
    }

    /**
     * The profile the RUNNING tunnel was actually built from (the
     * service records its id + name in CoreState), or null when no
     * tunnel is up. While connected this — not the hero's target —
     * is the truth for the status line, the PING column and the red
     * rule: switching families mid-connection retargets the hero but
     * must never misrepresent the live connection.
     */
    private fun liveProfile(): Profile? {
        if (!CoreState.isActive) return null
        // v0.9.10: match by id first — the Details page can rename
        // the connected profile, and a name-only match would lose
        // the live profile the moment it is renamed. The name match
        // stays as the fallback for a tunnel started before the id
        // was persisted alongside the name.
        val id = CoreState.profileId
        if (id >= 0) profiles.firstOrNull { it.id == id }?.let { return it }
        return profiles.firstOrNull { it.name == CoreState.profileName }
    }

    private fun familyIndex(p: Profile): Int = when {
        p.badge == MasqueProfile.BADGE -> 2
        p.badge in WG_BADGES -> 1
        else -> 0
    }

    /** Connected via another section: hero button switches to this section's selection. */
    private fun heroSwitchTarget(): Profile? {
        if (CoreState.status != CoreState.Status.STARTED) return null
        val live = liveProfile() ?: return null
        if (familyIndex(live) == currentPage) return null
        return heroSel()
    }

    private fun stopLiveTunnel() {
        CoreState.markUserStop()
        endAutoScanFlow()
        endSmartFlow()
        when (CoreState.engine) {
            CoreEngine.XRAY -> startService(
                Intent(this, XrayVpnService::class.java)
                    .setAction(XrayVpnService.ACTION_STOP))
            CoreEngine.MASQUE -> startService(
                Intent(this, MasqueVpnService::class.java)
                    .setAction(MasqueVpnService.ACTION_STOP))
            else -> startService(
                Intent(this, Cyber6VpnService::class.java)
                    .setAction(Cyber6VpnService.ACTION_STOP))
        }
    }

    private fun switchConnectionTo(target: Profile) {
        select(target)
        if (CoreState.status != CoreState.Status.STARTED &&
            CoreState.status != CoreState.Status.STARTING
        ) {
            toggleConnect(target)
            return
        }
        stopLiveTunnel()
        var waited = 0
        val poll = object : Runnable {
            override fun run() {
                val stopped = CoreState.status == CoreState.Status.STOPPED ||
                    CoreState.status == CoreState.Status.ERROR
                if (!stopped && waited < 6000) {
                    waited += 400
                    handler.postDelayed(this, 400)
                    return
                }
                // Connect exactly the chosen profile (auto-scan rules still apply).
                toggleConnect(target)
            }
        }
        handler.postDelayed(poll, 400)
    }

    private fun selectWithReplacePrompt(p: Profile) {
        val live = liveProfile()
        if (CoreState.status == CoreState.Status.STARTED && live != null && live.id != p.id) {
            CyberDialog.builder(this)
                .setTitle(S.switchWord)
                .setMessage(S.replaceConnectionMsg(p.name))
                .setPositiveButton(S.yes) { _, _ -> switchConnectionTo(p) }
                .setNegativeButton(S.no) { _, _ ->
                    manualExactProfileId = p.id
                    select(p)
                }
                .show()
        } else {
            manualExactProfileId = p.id
            select(p)
        }
    }

    // ---------------- real ping (v0.6) ----------------

    /**
     * v1.3.5: tap on the hero PING card — re-measure ping on
     * demand. [PingTapGate] decides by state and family:
     * connected Xray session → the live-path measurement (the
     * v1.3.3 [LivePing] mechanism, same settle/retry/store
     * discipline as the automatic post-connect measurement);
     * disconnected on the V2Ray section → the existing batch
     * machinery run for the single selected profile;
     * WireGuard / MASQUE → inert with a subtle pulse (no ping
     * UI for those families by the v0.9.4 standing order;
     * MASQUE's delay check is its endpoint scanner — a
     * connect-time per-endpoint probe — not a profile ping, so
     * there is no honest single-profile run to trigger here).
     * Repeated taps while any measurement is in flight are
     * ignored — runs never stack.
     */
    private fun onPingCardTapped() {
        val isConnected = CoreState.status == CoreState.Status.STARTED
        val target = if (isConnected) liveProfile() else heroSel()
        // v1.6.0: pingable also describes the LIVE profile (a
        // connected HY2/TUIC session re-measures through the
        // live sing-box core; WG/MASQUE stay inert).
        val targetPingable = target != null &&
            ConfigBuilder.isPingTestable(target.badge)
        val inFlight = pingTapPending || PingTester.isRunning || XrayPing.isRunning
        when (PingTapGate.decide(
            inFlight, isConnected,
            if (isConnected) CoreState.engine else null, targetPingable
        )) {
            PingTapGate.Action.IGNORE -> Unit // dedupe: a run is already in flight
            PingTapGate.Action.INERT -> pulsePingColumn()
            PingTapGate.Action.LIVE -> {
                val live = target ?: return
                val socksPort = CoreState.socksPort
                if (socksPort <= 0) {
                    pulsePingColumn()
                    return
                }
                val key = LivePingGate.sessionKey(
                    CoreState.profileId, CoreState.startedAtMillis
                )
                pingTapId = live.id
                pingTapPending = true
                refresh()
                Thread {
                    var ms = LivePing.measure(socksPort)
                    if (ms < 0) {
                        Thread.sleep(2500)
                        if (CoreState.status == CoreState.Status.STARTED &&
                            LivePingGate.sessionKey(
                                CoreState.profileId, CoreState.startedAtMillis
                            ) == key
                        ) {
                            ms = LivePing.measure(socksPort)
                        }
                    }
                    val measured = ms
                    handler.post {
                        pingTapPending = false
                        // Discard the result if the session it
                        // measured is gone (same rule as the
                        // automatic measurement).
                        if (CoreState.status == CoreState.Status.STARTED &&
                            LivePingGate.sessionKey(
                                CoreState.profileId, CoreState.startedAtMillis
                            ) == key
                        ) {
                            val idx = profiles.indexOfFirst { it.id == live.id }
                            if (idx >= 0) {
                                profiles[idx] = profiles[idx].copy(
                                    lastPingMs = if (measured >= 0) measured else -2,
                                    pingAt = System.currentTimeMillis()
                                )
                                ProfileStore.save(this@MainActivity, profiles)
                            }
                        }
                        refresh()
                    }
                }.start()
            }
            PingTapGate.Action.LIVE_SINGBOX -> {
                // v1.6.0: connected HY2/TUIC — re-measure through
                // the live sing-box core, same settle/retry/store
                // discipline as the Xray LIVE branch.
                val live = target ?: return
                val key = LivePingGate.sessionKey(
                    CoreState.profileId, CoreState.startedAtMillis
                )
                pingTapId = live.id
                pingTapPending = true
                refresh()
                measureLiveSingbox(live, key) { measured ->
                    pingTapPending = false
                    if (measured != null &&
                        CoreState.status == CoreState.Status.STARTED &&
                        LivePingGate.sessionKey(
                            CoreState.profileId, CoreState.startedAtMillis
                        ) == key
                    ) {
                        storePingResult(live.id, measured)
                    }
                    refresh()
                }
            }
            PingTapGate.Action.BATCH -> {
                val sel = target ?: return
                pingTapId = sel.id
                pingTapPending = true
                refresh()
                // The batch's finishRun clears pingTapPending and
                // refreshes onto the fresh stored value.
                runPingTest(listOf(sel))
            }
        }
    }

    /** Persist a live measurement onto its profile (ms, or -2). */
    private fun storePingResult(profileId: Long, measuredMs: Int) {
        val idx = profiles.indexOfFirst { it.id == profileId }
        if (idx < 0) return
        profiles[idx] = profiles[idx].copy(
            lastPingMs = if (measuredMs >= 0) measuredMs else -2,
            pingAt = System.currentTimeMillis()
        )
        ProfileStore.save(this, profiles)
    }

    /**
     * v1.6.0 — live ping for a connected sing-box HY2/TUIC
     * session: URL-test the live profile through the RUNNING
     * core ([PingTester] live mode, tag "proxy"), with one
     * retry after a short pause, mirroring the Xray [LivePing]
     * discipline. Every step re-checks the session key; a
     * disconnect/replacement discards the result. [onDone]
     * receives the delay in ms, -1 when both attempts failed,
     * or null when no measurement ran at all (another ping run
     * owns the tester, or the session ended first) — null
     * stores nothing. Each attempt is hard-bounded: the probe
     * itself times out at [PingTester.TIMEOUT_MS], and a
     * watchdog cancels the run (disconnecting its command
     * client) if the native connect/test has not returned in
     * 8 s, so this can never hang the hero.
     */
    private fun measureLiveSingbox(
        live: Profile,
        key: String,
        onDone: (Int?) -> Unit
    ) {
        fun sessionAlive() = CoreState.status == CoreState.Status.STARTED &&
            CoreState.engine == CoreEngine.SINGBOX &&
            LivePingGate.sessionKey(CoreState.profileId, CoreState.startedAtMillis) == key
        if (!sessionAlive() || PingTester.isRunning) {
            onDone(null)
            return
        }
        fun attempt(retriesLeft: Int) {
            if (!sessionAlive()) {
                onDone(null)
                return
            }
            var outcome: PingOutcome? = null
            var finished = false
            val watchdog = Runnable {
                if (!finished) PingTester.cancel()
            }
            handler.postDelayed(watchdog, 8_000)
            PingTester.testAll(
                context = this,
                targets = listOf(live),
                liveProfileId = live.id,
                onResult = { _, o -> outcome = o },
                onDone = {
                    handler.post {
                        finished = true
                        handler.removeCallbacks(watchdog)
                        val ms = (outcome as? PingOutcome.Delay)?.ms ?: -1
                        when {
                            // Skipped = no measurement ran (e.g.
                            // another run owns the tester): store
                            // nothing, never a fabricated -2.
                            outcome is PingOutcome.Skipped -> onDone(null)
                            ms >= 0 -> onDone(ms)
                            retriesLeft > 0 && sessionAlive() ->
                                handler.postDelayed({ attempt(retriesLeft - 1) }, 2_500)
                            sessionAlive() -> onDone(-1)
                            else -> onDone(null)
                        }
                    }
                }
            )
        }
        attempt(1)
    }

    /** v1.3.5: the inert tap's feedback — a soft alpha pulse
     * on the PING column. No toast, no state change. */
    private fun pulsePingColumn() {
        if (!::infoValues.isInitialized) return
        // PING is column 1 while connected.
        val col = infoValues[1].parent as? View ?: return
        col.animate().cancel()
        col.animate().alpha(0.3f).setDuration(130).withEndAction {
            col.animate().alpha(1f).setDuration(190).start()
        }.start()
    }

    private fun cancelManualPingTest() {
        if (!manualPingTestRunning) return
        manualPingTestCancelled = true
        // A deliberate stop is not an error: say so instead of
        // surfacing the in-flight probe's failure ("head
        // failed") as a popup.
        toast(S.testStopped)
        // Engine cancels run OFF the UI thread: XrayPing.cancel
        // synchronously reports every unmeasured profile (up to
        // hundreds) and PingTester.cancel disconnects pool
        // clients — doing that inline made Back from the
        // profiles screen hang ~1 s. The cancelled flag above
        // already suppresses error popups; cleanup finishes in
        // the background and finishRun refreshes once at the end.
        val appCtx = applicationContext
        Thread {
            if (PingTester.isRunning) PingTester.cancel()
            if (XrayPing.isRunning) XrayPing.cancel(appCtx)
        }.start()
    }

    private fun onTestAllClicked(page: Page) {
        if (PingTester.isRunning || XrayPing.isRunning) {
            cancelManualPingTest()
            return
        }
        val targets = when {
            page.isWG || page.isMasque -> page.fullItems
            page.groupFilter == GROUP_ALL -> page.fullItems
            page.groupFilter == GROUP_MANUAL ->
                page.fullItems.filter { it.group == 0L }
            else -> page.fullItems.filter { it.group == page.groupFilter }
        }
        if (targets.isEmpty()) {
            toast("No profiles on this page to test")
            return
        }
        runPingTest(targets)
    }

    /**
     * Run a ping batch (one profile, or a whole page via Test all).
     * Results land one by one: each is persisted onto its profile and
     * the UI refreshes, so cards light up as their delay arrives.
     *
     * v1.0: the batch is PARTITIONED by engine — sing-box profiles
     * go to [PingTester] exactly as before; Xray-only profiles go to
     * [XrayPing] (libXray pingBatch in the `:xray` process). The two
     * share the result handling and the completion summary below.
     * While a tunnel is up, Xray profiles are honestly skipped:
     * pingBatch cannot run beside a managed Xray instance, and with
     * a sing-box tunnel up its sockets would be measured through
     * the wrong tunnel. v1.6.0: HY2/TUIC are the sing-box side of
     * the partition; connected, only the live HY2/TUIC profile is
     * measured (through the live core) — see [PingPartition].
     */
    private fun runPingTest(
        requested: List<Profile>,
        busyRetries: Int = 0,
        onComplete: ((Map<Long, PingOutcome>) -> Unit)? = null
    ) {
        if (PingTester.isRunning || XrayPing.isRunning) {
            if (onComplete != null) {
                // v3.1.1: Smart Connect's own test must never
                // refuse with "A ping test is already running"
                // (field screenshot 2026-12-15) — the busy run
                // is the one just cancelled/preempted, winding
                // down. Wait for the engines to go idle, then
                // test; if the user cancelled Smart meanwhile,
                // drop out silently. Bounded (~30 s) so a wedged
                // engine still resolves the flow honestly.
                if (smartPhase != SmartPhase.TESTING) return
                if (busyRetries >= 100) {
                    onComplete(emptyMap())
                    return
                }
                handler.postDelayed(
                    { runPingTest(requested, busyRetries + 1, onComplete) },
                    300L
                )
                return
            }
            toast("A ping test is already running")
            return
        }
        // v0.9.4: defence in depth — only V2Ray-family profiles are
        // ever measured (the WG page has no Ping / Test-all UI, and
        // the batch engine excludes WG too).
        val targets = requested.filter { ConfigBuilder.isPingTestable(it.badge) }
        if (targets.isEmpty()) {
            onComplete?.invoke(emptyMap())
            return
        }
        manualPingTestRunning = onComplete == null
        manualPingTestCancelled = false
        pingTestingIds.addAll(targets.map { it.id })
        pingDoneCount = 0
        pingTotalCount = targets.size
        refresh()
        // The profile the live tunnel (if any) was started with:
        // PingTester measures it through the running core and honestly
        // skips the rest while connected.
        val liveId = if (CoreState.status == CoreState.Status.STARTED) {
            liveProfile()?.id ?: -1L
        } else -1L
        var firstError: String? = null
        var delayCount = 0
        var remaining = targets.size
        var finished = false
        val outcomes = mutableMapOf<Long, PingOutcome>()

        fun finishRun() {
            if (finished) return
            finished = true
            runOnUiThread {
                manualPingTestRunning = false
                pingTestingIds.clear()
                // v1.3.5: a hero PING-card tap run (single-profile
                // batch) ends here too — clear its pending state
                // so the card settles on the fresh value.
                pingTapPending = false
                refresh()
                if (onComplete != null) {
                    // v1.9.0 Smart Connect consumes the outcomes
                    // itself — no summary toast over its flow.
                    onComplete(synchronized(outcomes) { outcomes.toMap() })
                    return@runOnUiThread
                }
                val summary = when {
                    manualPingTestCancelled -> null
                    targets.size == 1 && delayCount == 1 -> null // card already shows the ms
                    delayCount > 0 -> "Ping test done — $delayCount of ${targets.size} answered"
                    else -> "Ping test done — no profile answered"
                }
                if (manualPingTestCancelled) {
                    // Already announced as Test stopped; the
                    // cancelled probes' failures are not errors.
                } else if (summary != null) {
                    toast(if (firstError != null) "$summary · first issue: $firstError" else summary)
                } else if (firstError != null) {
                    toast(firstError!!)
                }
            }
        }

        fun handleResult(profile: Profile, outcome: PingOutcome) {
            // After a deliberate cancel, in-flight probes report
            // failures caused by the cancel itself (e.g. "head
            // failed"): treat them as skipped — no error popup,
            // no fabricated -2 stamp on the profile.
            val effective = if (manualPingTestCancelled &&
                outcome is PingOutcome.Failed
            ) PingOutcome.Skipped("Ping test stopped") else outcome
            synchronized(outcomes) { outcomes[profile.id] = effective }
            synchronized(this) {
                when (effective) {
                    is PingOutcome.Delay -> delayCount++
                    is PingOutcome.Failed -> {
                        if (firstError == null) firstError = effective.reason
                    }
                    is PingOutcome.Skipped -> {
                        if (!manualPingTestCancelled && firstError == null) {
                            firstError = effective.reason
                        }
                    }
                }
                Unit
            }
            runOnUiThread {
                pingTestingIds.remove(profile.id)
                pingDoneCount++
                if (manualPingTestCancelled && effective is PingOutcome.Skipped) {
                    // Cancel flood fast path: hundreds of skipped
                    // results land at once — no per-item save or
                    // refresh (that was the ~1 s Back hang);
                    // finishRun does the single final refresh.
                    remaining--
                    if (remaining <= 0) finishRun()
                    return@runOnUiThread
                }
                val idx = profiles.indexOfFirst { it.id == profile.id }
                if (idx >= 0) {
                    profiles[idx] = profiles[idx].copy(
                        lastPingMs = when (effective) {
                            is PingOutcome.Delay -> effective.ms
                            is PingOutcome.Failed -> -2
                            // A skipped test is not a measurement:
                            // keep whatever result was there before.
                            is PingOutcome.Skipped -> profiles[idx].lastPingMs
                        },
                        pingAt = if (effective is PingOutcome.Skipped) profiles[idx].pingAt
                        else System.currentTimeMillis()
                    )
                    ProfileStore.save(this, profiles)
                }
                suppressPingResort = manualPingTestRunning &&
                    sortMode == SORT_PING && pingDoneCount % 5 != 0
                refresh()
                suppressPingResort = false
                remaining--
                if (remaining <= 0) finishRun()
            }
        }

        // The ping partition follows the same routing as the
        // connect path (PingPartition, pure/JVM-tested):
        // disconnected, HY2/TUIC go to the sing-box batch and
        // the four Xray-only protocols to libXray pingBatch,
        // streaming side by side; connected, only the live
        // sing-box profile is measured through the live core
        // and everything else is honestly skipped — never a
        // wrong-engine/wrong-tunnel measurement.
        val connected = CoreState.status == CoreState.Status.STARTED
        val plan = PingPartition.plan(
            targets = targets.map {
                PingPartition.Target(
                    it.id,
                    EngineRouter.engineFor(
                        it.badge, it.raw, EngineOverride.fromStored(it.engine)
                    )
                )
            },
            connected = connected,
            liveEngine = if (connected) CoreState.engine else null,
            liveProfileId = liveId
        )
        val byId = targets.associateBy { it.id }
        plan.skipped.forEach { skipped ->
            byId[skipped.id]?.let { handleResult(it, PingOutcome.Skipped(skipped.reason)) }
        }
        val xrTargets = plan.xrayIds.mapNotNull { byId[it] }
        if (xrTargets.isNotEmpty()) {
            XrayPing.testAll(
                context = this,
                targets = xrTargets,
                onResult = ::handleResult,
                onDone = { runOnUiThread { refresh() } }
            )
        }
        val sbTargets = plan.singboxIds.mapNotNull { byId[it] }
        if (sbTargets.isNotEmpty()) {
            PingTester.testAll(
                context = this,
                targets = sbTargets,
                liveProfileId = liveId,
                onResult = ::handleResult,
                onDone = { runOnUiThread { refresh() } }
            )
        }
    }

    /** Select [p] — for ITS family only (v0.9.4 per-family selection;
     *  v1.1 adds the MASQUE family). */
    private fun select(p: Profile) {
        if (p.badge == MasqueProfile.BADGE) {
            selectedIdMasque = p.id
        } else {
            setSelectionFor(p.badge in WG_BADGES, p.id)
        }
        persistSelections()
        refresh()
    }

    /** The connect-error headline + toast (shared by both engines). */
    private fun showConnectError(message: String) {
        statusTitle.text = S.statusFailed
        statusTitle.setTextColor(Ui.STATE_RED)
        // v0.9.11: keep the headline's tracked colour in sync — this
        // direct write bypasses refresh(), and animateStatusTitle()
        // animates FROM this field.
        statusTitleColor = Ui.STATE_RED
        statusTitle.setShadowLayer(14f, 0f, 0f, Ui.STATE_RED)
        statusSub.text = S.cannotConnectLine(message)
        toast(S.cannotConnect(message))
    }

    /**
     * v1.2: every CoreState transition lands here (the listener
     * used to call refresh() directly). After the redraw, the
     * auto-scan flow reacts to the transition: STARTED ends the
     * flow (success), a fresh ERROR retries with the next-best
     * scanned endpoint, and a STOPPED during the flow's connect
     * phase (an external stop) ends it.
     */
    private fun onCoreStateChanged() {
        refresh()
        val st = CoreState.status
        val prev = prevCoreStatus
        prevCoreStatus = st
        // v1.3.3: post-connect ping refresh for Xray sessions
        // (v1.6.0: and sing-box HY2/TUIC sessions), independent
        // of the auto-scan flow below.
        maybeLivePing(prev, st)
        // v1.3.5: a new session supersedes any disconnected
        // PING-card override — after this session ends, the
        // column returns to the placeholders, not a stale
        // pre-connect measurement.
        if (prev != CoreState.Status.STARTED && st == CoreState.Status.STARTED &&
            !pingTapPending
        ) {
            pingTapId = -1L
        }
        // v1.3.4: a subtle haptic tick on a SUCCESSFUL connect —
        // view haptics only (no VIBRATE permission, honours the
        // system haptics setting), fired once per transition
        // into STARTED, on the connect button itself.
        if (prev != CoreState.Status.STARTED && st == CoreState.Status.STARTED) {
            runCatching {
                val feedback = if (Build.VERSION.SDK_INT >= 30)
                    HapticFeedbackConstants.CONFIRM
                else HapticFeedbackConstants.CONTEXT_CLICK
                connectBtn.performHapticFeedback(feedback)
            }
        }
        // v1.9.0 Smart Connect reactions: STARTED ends the
        // flow, ERROR falls back to the next-fastest candidate,
        // STOPPED from STARTING (external stop / denied VPN
        // consent) ends it without retrying.
        if (smartPhase == SmartPhase.CONNECTING && st != prev) {
            when (st) {
                CoreState.Status.STARTED -> endSmartFlow()
                CoreState.Status.ERROR -> maybeSmartRetry()
                CoreState.Status.STOPPED ->
                    if (prev == CoreState.Status.STARTING) endSmartFlow()
                else -> Unit
            }
        }
        if (autoScanPhase == AutoScanPhase.IDLE || st == prev) return
        when (st) {
            CoreState.Status.STARTED -> when (autoScanPhase) {
                AutoScanPhase.DIRECT -> onDirectAutoScanStarted()
                // v3.0.8: validate real traffic before showing
                // Connected/green after a scan reconnect.
                AutoScanPhase.CONNECTING -> onScanConnectStarted()
                else -> Unit
            }
            CoreState.Status.ERROR -> {
                if (autoScanPhase == AutoScanPhase.DIRECT) {
                    scheduleAutoScanAfterDirectFailure()
                } else {
                    maybeAutoScanRetry()
                }
            }
            CoreState.Status.STOPPED -> when (autoScanPhase) {
                AutoScanPhase.CONNECTING ->
                    if (!scanValidationRetrying) endAutoScanFlow()
                AutoScanPhase.STOPPING_FOR_SCAN -> {
                    val sel = profiles.firstOrNull { it.id == autoScanProfileId }
                    if (sel == null) endAutoScanFlow() else beginAutoScanFlow(sel)
                }
                else -> Unit
            }
            else -> Unit
        }
    }

    /**
     * v1.3.3 — post-connect ping refresh: when an XRAY session
     * (v1.6.0: or a sing-box HY2/TUIC session) reaches STARTED,
     * re-measure the CONNECTED profile's ping and store it like
     * a batch result (ms, or -2 on failure). The sing-box side
     * measures through the live core ([measureLiveSingbox]).
     *
     * The measurement rides the LIVE tunnel: [LivePing] times a
     * generate_204 fetch through the session's own SOCKS port.
     * The batch testers cannot do this job — they measure by
     * spinning a core instance, and a second Xray core in the
     * :xray process alongside the live one is exactly what the
     * batch partition avoids while connected (it skips Xray
     * profiles then). Fires ONCE per successful connect
     * ([LivePingGate]), after a short settle, with one retry;
     * every step re-checks the session key so a disconnect or
     * a replacement session mid-measurement discards the
     * result instead of stamping it onto the wrong state.
     */
    private fun maybeLivePing(prev: CoreState.Status, st: CoreState.Status) {
        val key = LivePingGate.sessionKey(CoreState.profileId, CoreState.startedAtMillis)
        // v1.6.0: eligible = Xray session, or sing-box session
        // whose live profile has a ping concept (HY2/TUIC).
        // WG/MASQUE sessions never fire.
        val live = liveProfile()
        val eligible = CoreState.engine == CoreEngine.XRAY ||
            (CoreState.engine == CoreEngine.SINGBOX && live != null &&
                ConfigBuilder.isPingTestable(live.badge))
        if (!LivePingGate.shouldFire(
                wasStarted = prev == CoreState.Status.STARTED,
                isStarted = st == CoreState.Status.STARTED,
                eligible = eligible,
                key = key,
                lastFiredKey = lastLivePingKey
            )
        ) return
        val profileId = CoreState.profileId
        if (profileId < 0) return
        if (CoreState.engine == CoreEngine.SINGBOX) {
            val profile = live ?: return
            lastLivePingKey = key
            handler.postDelayed({
                measureLiveSingbox(profile, key) { measured ->
                    if (measured != null &&
                        CoreState.status == CoreState.Status.STARTED &&
                        LivePingGate.sessionKey(
                            CoreState.profileId, CoreState.startedAtMillis
                        ) == key
                    ) {
                        storePingResult(profileId, measured)
                        refresh()
                        // v3.0.5: a failed post-connect ping alone
                        // never switches; the watchdog decides
                        // only on a real download stall.
                    }
                }
            }, 1500)
            return
        }
        val socksPort = CoreState.socksPort
        if (socksPort <= 0) return
        lastLivePingKey = key
        handler.postDelayed({
            if (CoreState.status != CoreState.Status.STARTED ||
                LivePingGate.sessionKey(CoreState.profileId, CoreState.startedAtMillis) != key
            ) return@postDelayed
            Thread {
                var ms = LivePing.measure(socksPort)
                if (ms < 0) {
                    Thread.sleep(2500)
                    if (CoreState.status == CoreState.Status.STARTED &&
                        LivePingGate.sessionKey(
                            CoreState.profileId, CoreState.startedAtMillis
                        ) == key
                    ) {
                        ms = LivePing.measure(socksPort)
                    }
                }
                val measured = ms
                handler.post {
                    if (CoreState.status != CoreState.Status.STARTED ||
                        LivePingGate.sessionKey(
                            CoreState.profileId, CoreState.startedAtMillis
                        ) != key
                    ) return@post
                    val idx = profiles.indexOfFirst { it.id == profileId }
                    if (idx < 0) return@post
                    profiles[idx] = profiles[idx].copy(
                        lastPingMs = if (measured >= 0) measured else -2,
                        pingAt = System.currentTimeMillis()
                    )
                    ProfileStore.save(this@MainActivity, profiles)
                    refresh()
                    // v3.0.5: see above — no ping-only switch.
                }
            }.start()
        }, 1500)
    }

    /** Scanner-bearing profiles: the only ones auto-scan touches. */
    private fun isScannerProfile(p: Profile): Boolean =
        p.badge == "WARP" || p.badge == "MASQUE"

    /**
     * v1.2.1: the v1.2 sing-box Iran delivery (copy the bundled
     * .srs rule-sets out of res/raw and reference them by path)
     * is GONE. On the user's device the bypass never matched
     * while the identical config routed correctly on the desktop
     * core, and this function was the one silent link in that
     * chain: any copy failure was swallowed into a null and the
     * connect proceeded WITHOUT the bypass, with no signal
     * anywhere. The bypass data is now inlined into the
     * generated config by [ConfigBuilder] (IranData CIDRs +
     * GeositeIrData suffixes), so the sing-box connect path
     * takes the FeatureStore boolean directly — nothing to
     * copy, nothing to swallow. The res/raw .srs files remain
     * in the APK as the canonical artifacts the data lists were
     * generated from.
     */

    // ---------------- v1.2 auto-scan flow ----------------

    /**
     * v1.8.1: inside the profile's 24-hour scan window, connect
     * with the current endpoint first. MASQUE's start only
     * reports STARTED after its real handshake, so an ERROR is
     * the failure signal there. WireGuard's core reports STARTED
     * when the TUN/core are up even if the peer handshake is
     * dead, so a direct WARP start is traffic-validated below
     * before the flow is allowed to finish.
     */
    private fun beginDirectAutoScanFlow(sel: Profile) {
        autoScanPhase = AutoScanPhase.DIRECT
        autoScanProfileId = sel.id
        autoScanHits = emptyList()
        autoScanIndex = -1
        autoScanDirectValidationToken++
        startConnect(sel)
        refresh()
    }

    private fun onDirectAutoScanStarted() {
        val sel = profiles.firstOrNull { it.id == autoScanProfileId }
        if (sel == null) {
            endAutoScanFlow()
            return
        }
        // MASQUE STARTED already proves the CONNECT-IP handshake.
        // For WARP, own-package traffic only describes the tunnel
        // when Cyber6 itself is routed into it: in ONLY_SELECTED
        // per-app mode it is deliberately outside, and an active
        // custom-routing rule could divert/block the probe. In
        // those cases accept the direct start rather than risk a
        // false failure and an unnecessary scan.
        if ((sel.badge != "WARP" && sel.badge != "MASQUE") ||
            PerAppStore.selection(this).includePackages() != null ||
            FeatureStore.customRouting(this).hasActiveRules
        ) {
            endAutoScanFlow()
            return
        }
        val token = ++autoScanDirectValidationToken
        val profileId = sel.id
        Thread {
            val ok = directTunnelTrafficOk()
            handler.post {
                if (token != autoScanDirectValidationToken ||
                    autoScanPhase != AutoScanPhase.DIRECT ||
                    autoScanProfileId != profileId ||
                    CoreState.status != CoreState.Status.STARTED
                ) return@post
                if (ok) {
                    endAutoScanFlow()
                } else {
                    failDirectAutoScanAndScan(profileId)
                }
            }
        }.start()
    }

    /** Real HTTPS traffic through the just-started direct tunnel. */
    private fun directTunnelTrafficOk(): Boolean {
        val urls = listOf(
            "https://www.gstatic.com/generate_204",
            "https://cp.cloudflare.com/generate_204"
        )
        for (url in urls) {
            var conn: HttpURLConnection? = null
            try {
                conn = URL(url).openConnection() as HttpURLConnection
                conn.connectTimeout = 2_500
                conn.readTimeout = 2_500
                conn.instanceFollowRedirects = false
                conn.setRequestProperty("User-Agent", "Cyber6/1.8.1 Android")
                if (conn.responseCode == 204) return true
            } catch (_: Exception) {
                // Try the second endpoint; both failing is the
                // direct-attempt failure signal.
            } finally {
                conn?.disconnect()
            }
        }
        return false
    }

    private fun failDirectAutoScanAndScan(profileId: Long) {
        if (autoScanPhase != AutoScanPhase.DIRECT ||
            autoScanProfileId != profileId
        ) return
        autoScanPhase = AutoScanPhase.STOPPING_FOR_SCAN
        autoScanStage = AutoScanStage.ENDPOINT
        toast(S.autoScanDirectFailedNote)
        val sel = profiles.firstOrNull { it.id == profileId }
        if (sel?.badge == "MASQUE") {
            startService(
                Intent(this, MasqueVpnService::class.java)
                    .setAction(MasqueVpnService.ACTION_STOP)
            )
        } else {
            startService(
                Intent(this, Cyber6VpnService::class.java)
                    .setAction(Cyber6VpnService.ACTION_STOP)
            )
        }
        // Safety net if the STOPPED transition was already
        // consumed before this phase was armed.
        handler.postDelayed({
            if (autoScanPhase != AutoScanPhase.STOPPING_FOR_SCAN ||
                autoScanProfileId != profileId ||
                CoreState.status == CoreState.Status.STARTED
            ) return@postDelayed
            val sel = profiles.firstOrNull { it.id == profileId }
            if (sel == null) endAutoScanFlow() else beginAutoScanFlow(sel)
        }, 4_000L)
        refresh()
    }

    private fun scheduleAutoScanAfterDirectFailure() {
        val profileId = autoScanProfileId
        toast(S.autoScanDirectFailedNote)
        // Let the failed engine finish teardown before scanning.
        handler.postDelayed({
            if (autoScanPhase != AutoScanPhase.DIRECT ||
                autoScanProfileId != profileId
            ) return@postDelayed
            val sel = profiles.firstOrNull { it.id == profileId }
            if (sel == null) endAutoScanFlow() else beginAutoScanFlow(sel)
        }, 700L)
    }

    private fun beginAutoScanFlow(sel: Profile) {
        autoScanPhase = AutoScanPhase.SCANNING
        // v3.0.9: endpoint scan FIRST, always.
        autoScanStage = AutoScanStage.ENDPOINT
        autoScanProfileId = sel.id
        autoScanHits = emptyList()
        autoScanIndex = -1
        autoScanWave = 0
        autoScanStartedAt = System.currentTimeMillis()
        autoScanPlanned.clear()
        synchronized(autoScanHitsByCandidate) { autoScanHitsByCandidate.clear() }
        synchronized(autoScanWaveOutcomes) { autoScanWaveOutcomes.clear() }
        synchronized(autoScanRetestOutcomes) { autoScanRetestOutcomes.clear() }
        autoScanRetesting = false
        autoSniScanning = false
        autoSniDone = false
        synchronized(autoSniResults) { autoSniResults.clear() }
        autoScanDeadlineReached = false
        autoScanEarlyStop = false
        if (sel.badge == "MASQUE") {
            autoScanCustomText = ScanPrefs.loadMasqueCustomRanges(this)
            autoScanHistory = ScanPrefs.loadMasqueHistory(this)
            registerMasqueAutoProbeReceiver(sel.id)
        } else {
            autoScanCustomText = ScanPrefs.loadCustomRanges(this)
            autoScanHistory = ScanPrefs.loadWarpHistory(this)
        }
        refresh() // hero shows the scanning state (refresh checks the phase)
        armAutoScanCap()
        startAutoScanWave(sel, 1)
    }

    private fun armAutoScanCap() {
        disarmAutoScanCap()
        val r = Runnable {
            if (autoScanPhase != AutoScanPhase.SCANNING) return@Runnable
            autoScanDeadlineReached = true
            val sel = profiles.firstOrNull { it.id == autoScanProfileId }
            if (sel?.badge == "MASQUE") {
                cancelMasqueAutoProbe()
                // The cancel broadcast normally finishes the wave;
                // this fallback prevents a stuck connect if it is lost.
                handler.postDelayed({
                    if (autoScanPhase == AutoScanPhase.SCANNING &&
                        autoScanDeadlineReached
                    ) {
                        finishAutoScan()
                    }
                }, 1_000L)
            } else {
                ScanTester.cancel()
            }
        }
        autoScanCapRunnable = r
        handler.postDelayed(r, AUTO_SCAN_CAP_MS)
    }

    private fun disarmAutoScanCap() {
        autoScanCapRunnable?.let { handler.removeCallbacks(it) }
        autoScanCapRunnable = null
    }

    private fun autoScanCurrentCandidate(sel: Profile): ScanCandidate? {
        if (sel.badge == "MASQUE") {
            val info = MasqueProfile.parse(sel.raw) ?: return null
            return ScanCandidate(info.activeEndpoint, info.activePort)
        }
        val endpoint = sel.detail.substringBefore("  ·  ").trim()
        val colon = endpoint.lastIndexOf(':')
        if (colon <= 0) return null
        val host = endpoint.substring(0, colon).trim().removeSurrounding("[", "]")
        val port = endpoint.substring(colon + 1).trim().toIntOrNull() ?: return null
        return if (host.isNotEmpty() && port in 1..65535) ScanCandidate(host, port) else null
    }

    private fun startAutoScanWave(sel: Profile, wave: Int, busyRetries: Int = 0) {
        if (autoScanPhase != AutoScanPhase.SCANNING || sel.id != autoScanProfileId) return
        // v3.1.1: reconnecting right after cancelling a scan —
        // the old ScanTester run is still winding down. Wait
        // for it instead of eating its "Another scan is
        // already running" refusal as an empty wave.
        if (sel.badge != "MASQUE" && ScanTester.isRunning) {
            if (busyRetries >= 100) {
                finishAutoScan()
                return
            }
            handler.postDelayed(
                { startAutoScanWave(sel, wave, busyRetries + 1) }, 300L
            )
            return
        }
        autoScanWave = wave
        autoScanRetesting = false
        autoScanEarlyStop = false
        synchronized(autoScanWaveOutcomes) { autoScanWaveOutcomes.clear() }
        val responders = synchronized(autoScanHitsByCandidate) {
            autoScanHitsByCandidate.keys.toList()
        }
        val pinned = listOfNotNull(autoScanCurrentCandidate(sel)) + autoScanHistory.pinned()
        val candidates = if (sel.badge == "MASQUE") {
            ScanCandidates.masqueWave(
                wave = wave,
                count = AdaptiveScanPolicy.autoWaveCount(wave),
                customText = autoScanCustomText,
                exclude = autoScanPlanned,
                pinned = pinned,
                responders = responders,
                history = autoScanHistory
            )
        } else {
            ScanCandidates.warpWave(
                wave = wave,
                count = AdaptiveScanPolicy.autoWaveCount(wave),
                customText = autoScanCustomText,
                exclude = autoScanPlanned,
                pinned = pinned,
                responders = responders,
                history = autoScanHistory
            )
        }
        if (candidates.isEmpty()) {
            finishAutoScan()
            return
        }
        autoScanPlanned.addAll(candidates)
        if (sel.badge == "MASQUE") {
            sendMasqueAutoProbe(
                sel,
                candidates,
                AdaptiveScanPolicy.masqueTimeoutSec(wave, auto = true)
            )
        } else {
            ScanTester.scan(
                context = this,
                badge = sel.badge,
                raw = sel.raw,
                candidates = candidates,
                timeoutMs = AdaptiveScanPolicy.wireGuardTimeoutMs(wave, auto = true),
                poolSize = 8,
                onResult = { cand, outcome ->
                    recordAutoScanOutcome(cand, outcome, retest = false)
                },
                onDone = {
                    handler.post { onAutoScanWaveDone(sel.id) }
                }
            )
        }
    }

    private fun recordAutoScanOutcome(
        candidate: ScanCandidate,
        outcome: ScanOutcome,
        retest: Boolean
    ) {
        if (outcome !is ScanOutcome.Delay && outcome !is ScanOutcome.Failed) return
        val delay = (outcome as? ScanOutcome.Delay)?.ms
        if (retest) {
            synchronized(autoScanRetestOutcomes) {
                autoScanRetestOutcomes.add(candidate to delay)
            }
            return
        }
        synchronized(autoScanWaveOutcomes) {
            autoScanWaveOutcomes.add(candidate to delay)
        }
        if (delay != null) {
            val shouldEarlyStop = synchronized(autoScanHitsByCandidate) {
                if (candidate !in autoScanHitsByCandidate) {
                    autoScanHitsByCandidate[candidate] =
                        AutoHit(candidate.ip, candidate.port, delay.toLong())
                }
                autoScanHitsByCandidate.size >=
                    AdaptiveScanPolicy.AUTO_EARLY_STOP_RESPONDERS &&
                    !autoScanEarlyStop
            }
            if (shouldEarlyStop) {
                autoScanEarlyStop = true
                val sel = profiles.firstOrNull { it.id == autoScanProfileId }
                if (sel?.badge == "MASQUE") {
                    handler.post { cancelMasqueAutoProbe() }
                } else {
                    ScanTester.cancel()
                }
            }
        }
    }

    private fun onAutoScanWaveDone(profileId: Long) {
        if (autoScanPhase != AutoScanPhase.SCANNING || profileId != autoScanProfileId) return
        val sel = profiles.firstOrNull { it.id == profileId } ?: run {
            endAutoScanFlow()
            return
        }
        if (autoScanRetesting) {
            val outcomes = synchronized(autoScanRetestOutcomes) {
                autoScanRetestOutcomes.toList()
            }
            if (outcomes.isNotEmpty()) {
                val byCandidate = outcomes.toMap()
                synchronized(autoScanHitsByCandidate) {
                    autoScanHitsByCandidate.keys.toList().forEach { candidate ->
                        val hit = autoScanHitsByCandidate[candidate]
                        if (hit != null && candidate in byCandidate) {
                            autoScanHitsByCandidate[candidate] = hit.copy(
                                scoreMs = AdaptiveScanPolicy.retestScore(
                                    hit.ms.toInt(),
                                    byCandidate[candidate]
                                ).toLong()
                            )
                        }
                    }
                }
                autoScanHistory = ScanHistory.recordRetest(autoScanHistory, outcomes)
                saveAutoScanHistory(sel)
            }
            finishAutoScan()
            return
        }

        val outcomes = synchronized(autoScanWaveOutcomes) {
            autoScanWaveOutcomes.toList()
        }
        if (outcomes.isNotEmpty()) {
            autoScanHistory = ScanHistory.record(autoScanHistory, outcomes)
            saveAutoScanHistory(sel)
        }
        if (autoScanDeadlineReached) {
            finishAutoScan()
            return
        }
        val responders = synchronized(autoScanHitsByCandidate) {
            autoScanHitsByCandidate.size
        }
        val elapsed = System.currentTimeMillis() - autoScanStartedAt
        when {
            AdaptiveScanPolicy.shouldRunNextWave(
                wave = autoScanWave,
                responders = responders,
                elapsedMs = elapsed,
                budgetMs = AdaptiveScanPolicy.AUTO_BUDGET_MS
            ) -> startAutoScanWave(sel, autoScanWave + 1)
            AdaptiveScanPolicy.shouldRetest(
                responders = responders,
                elapsedMs = elapsed,
                budgetMs = AdaptiveScanPolicy.AUTO_BUDGET_MS
            ) -> startAutoScanRetest(sel)
            else -> finishAutoScan()
        }
    }

    private fun saveAutoScanHistory(sel: Profile) {
        if (sel.badge == "MASQUE") {
            ScanPrefs.saveMasqueHistory(this, autoScanHistory)
        } else {
            ScanPrefs.saveWarpHistory(this, autoScanHistory)
        }
    }

    private fun startAutoScanRetest(sel: Profile, busyRetries: Int = 0) {
        if (autoScanPhase != AutoScanPhase.SCANNING || sel.id != autoScanProfileId) return
        if (sel.badge != "MASQUE" && ScanTester.isRunning) {
            if (busyRetries >= 100) {
                finishAutoScan()
                return
            }
            handler.postDelayed(
                { startAutoScanRetest(sel, busyRetries + 1) }, 300L
            )
            return
        }
        val top = synchronized(autoScanHitsByCandidate) {
            autoScanHitsByCandidate.values.sortedBy { it.scoreMs }.take(3)
        }
        if (top.isEmpty()) {
            finishAutoScan()
            return
        }
        autoScanRetesting = true
        synchronized(autoScanRetestOutcomes) { autoScanRetestOutcomes.clear() }
        val candidates = top.map { it.candidate }
        if (sel.badge == "MASQUE") {
            sendMasqueAutoProbe(
                sel,
                candidates,
                AdaptiveScanPolicy.masqueTimeoutSec(1, auto = true)
            )
        } else {
            ScanTester.scan(
                context = this,
                badge = sel.badge,
                raw = sel.raw,
                candidates = candidates,
                timeoutMs = AdaptiveScanPolicy.wireGuardTimeoutMs(1, auto = true),
                poolSize = 8,
                onResult = { cand, outcome ->
                    recordAutoScanOutcome(cand, outcome, retest = true)
                },
                onDone = {
                    handler.post { onAutoScanWaveDone(sel.id) }
                }
            )
        }
    }

    private fun finishAutoScan() {
        if (autoScanPhase != AutoScanPhase.SCANNING) return
        val hits = synchronized(autoScanHitsByCandidate) {
            autoScanHitsByCandidate.values.sortedBy { it.scoreMs }
        }
        val sel = profiles.firstOrNull { it.id == autoScanProfileId }
        if (sel?.badge == "MASQUE" && !autoSniDone && !autoSniScanning && !autoScanDeadlineReached) {
            startAutoSniScan(sel, hits.firstOrNull())
            return
        }
        onAutoScanResults(autoScanProfileId, hits)
    }

    private fun startAutoSniScan(sel: Profile, best: AutoHit?) {
        val info = MasqueProfile.parse(sel.raw) ?: run {
            autoSniDone = true; finishAutoScan(); return
        }
        autoSniScanning = true
        // v3.0.9: SNI scan SECOND, after the endpoint scan.
        autoScanStage = AutoScanStage.SNI
        refresh() // orange SCANNING hero (v3.0.7)
        synchronized(autoSniResults) { autoSniResults.clear() }
        val endpoint = if (best != null) {
            MasqueProfile.formatEndpointPort(best.ip, best.port)
        } else info.activeEndpointPort
        val snis = (listOf(info.effectiveSni) + MasqueProfile.SNI_CANDIDATES).distinct()
        masqueProbeRequestId = ++nextMasqueProbeRequestId
        val req = org.json.JSONObject()
            .put("profile", sel.raw)
            .put("requestId", masqueProbeRequestId)
            .put("timeoutSec", 6)
            .put("poolSize", 4)
            .put("sniMode", true)
            .put("endpoint", endpoint)
            .put("candidates", org.json.JSONArray(snis))
        try {
            File(filesDir, MasqueBridge.PROBE_REQUEST_FILE).writeText(req.toString())
        } catch (e: Exception) {
            autoSniScanning = false; autoSniDone = true; finishAutoScan(); return
        }
        startService(
            Intent(this, MasqueFetchService::class.java)
                .setAction(MasqueFetchService.ACTION_PROBE)
        )
    }

    private fun onAutoSniDone(profileId: Long) {
        if (!autoSniScanning) return
        autoSniScanning = false
        autoSniDone = true
        // v3.0.9: NO refresh here — it re-labelled the hero
        // Scanning Endpoint between the SNI scan and Connecting.
        // finishAutoScan -> onAutoScanResults sets the
        // CONNECTING stage and refreshes once, blue.
        val bestSni = synchronized(autoSniResults) {
            autoSniResults.entries.filter { it.value >= 0 }
                .minByOrNull { it.value }?.key
        }
        val sel = profiles.firstOrNull { it.id == profileId }
        if (sel != null && bestSni != null) {
            val newRaw = MasqueProfile.withSni(
                sel.raw,
                if (bestSni == MasqueProfile.DEFAULT_SNI) "" else bestSni
            )
            val updated = sel.copy(raw = newRaw)
            val idx = profiles.indexOfFirst { it.id == sel.id }
            if (idx >= 0) profiles[idx] = updated
            ProfileStore.save(this, profiles)
        }
        finishAutoScan()
    }

    private fun registerMasqueAutoProbeReceiver(profileId: Long) {
        unregisterMasqueProbeReceiver()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                intent ?: return
                val requestId = intent.getLongExtra(
                    MasqueFetchService.EXTRA_REQUEST_ID, 0L
                )
                if (requestId != masqueProbeRequestId) return
                when (intent.action) {
                    MasqueBridge.ACTION_PROBE_PROGRESS -> {
                        val endpoint = intent.getStringExtra("ip") ?: return
                        val ms = intent.getIntExtra("ms", -1)
                        if (autoSniScanning) {
                            synchronized(autoSniResults) {
                                autoSniResults[endpoint] = ms
                            }
                            return
                        }
                        parseEndpointPort(endpoint)?.let { (ip, port) ->
                            recordAutoScanOutcome(
                                ScanCandidate(ip, port),
                                if (ms >= 0) ScanOutcome.Delay(ms)
                                else ScanOutcome.Failed("probe failed"),
                                retest = autoScanRetesting
                            )
                        }
                    }
                    MasqueBridge.ACTION_PROBE_DONE ->
                        if (autoSniScanning) onAutoSniDone(profileId)
                        else onAutoScanWaveDone(profileId)
                }
            }
        }
        masqueProbeReceiver = receiver
        val filter = IntentFilter().apply {
            addAction(MasqueBridge.ACTION_PROBE_PROGRESS)
            addAction(MasqueBridge.ACTION_PROBE_DONE)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(receiver, filter)
        }
    }

    private fun sendMasqueAutoProbe(
        sel: Profile,
        candidates: List<ScanCandidate>,
        timeoutSec: Int
    ) {
        val endpoints = candidates.map {
            MasqueProfile.formatEndpointPort(it.ip, it.port)
        }
        masqueProbeRequestId = ++nextMasqueProbeRequestId
        val req = org.json.JSONObject()
            .put("profile", sel.raw)
            .put("requestId", masqueProbeRequestId)
            .put("timeoutSec", timeoutSec)
            .put("poolSize", 8)
            .put("candidates", org.json.JSONArray(endpoints))
        try {
            File(filesDir, MasqueBridge.PROBE_REQUEST_FILE).writeText(req.toString())
        } catch (e: Exception) {
            finishAutoScan()
            return
        }
        startService(
            Intent(this, MasqueFetchService::class.java)
                .setAction(MasqueFetchService.ACTION_PROBE)
        )
    }

    private fun cancelMasqueAutoProbe() {
        if (masqueProbeRequestId == 0L) return
        startService(
            Intent(this, MasqueFetchService::class.java)
                .setAction(MasqueFetchService.ACTION_PROBE_CANCEL)
                .putExtra(MasqueFetchService.EXTRA_REQUEST_ID, masqueProbeRequestId)
        )
    }

    /** Split an "ip:port" probe endpoint (IPv6 bracketed) apart. */
    private fun parseEndpointPort(endpoint: String): Pair<String, Int>? {
        return try {
            if (endpoint.startsWith("[")) {
                val close = endpoint.indexOf(']')
                val ip = endpoint.substring(1, close)
                val port = endpoint.substring(close + 2).toInt()
                ip to port
            } else {
                val ip = endpoint.substringBeforeLast(':')
                val port = endpoint.substringAfterLast(':').toInt()
                ip to port
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun unregisterMasqueProbeReceiver() {
        masqueProbeReceiver?.let {
            try { unregisterReceiver(it) } catch (e: Exception) { /* already gone */ }
        }
        masqueProbeReceiver = null
    }

    private fun onAutoScanResults(profileId: Long, hits: List<AutoHit>) {
        if (autoScanPhase != AutoScanPhase.SCANNING || profileId != autoScanProfileId) return
        disarmAutoScanCap()
        unregisterMasqueProbeReceiver()
        val sel = profiles.firstOrNull { it.id == profileId }
        if (sel == null) {
            endAutoScanFlow()
            return
        }
        // v1.8.1: this completed scan starts the profile's next
        // 24-hour direct-connect window, whether it was the
        // scheduled refresh or a direct-failure fallback and
        // whether or not any endpoint answered.
        ScanPrefs.saveLastScanAt(this, sel.badge, sel.id)
        autoScanPhase = AutoScanPhase.CONNECTING
        // v3.0.9: both scans done -> blue Connecting, then
        // Connected on real-traffic proof. Recovery orange ends
        // here too.
        autoScanStage = AutoScanStage.CONNECTING
        if (hits.isEmpty() && recoveryScanning) {
            // v3.0.6: recovery rescan found nothing -> red
            // Connection failed; do not redial the dead endpoint.
            recoveryScanning = false
            scanFailed = true
            endAutoScanFlow()
            refresh()
            return
        }
        recoveryScanning = false
        refresh() // blue Connecting
        if (hits.isEmpty()) {
            // Honest fallback: no responder — connect with the
            // current endpoint anyway, and say so.
            toast(S.autoScanNoneNote)
            startConnect(sel)
        } else {
            autoScanHits = hits.take(AUTO_SCAN_MAX_ENDPOINTS)
            autoScanIndex = 0
            startConnect(applyAutoEndpoint(sel, hits[0]))
        }
    }

    /**
     * Persist a scanned endpoint into the profile — the exact
     * write-backs the scanner screens perform on a manual apply
     * (ScannerActivity.applyEndpoint's Endpoint-line rewrite and
     * detail rebuild / MasqueProfile.withEndpoint).
     */
    private fun applyAutoEndpoint(sel: Profile, hit: AutoHit): Profile {
        val updated = if (sel.badge == "MASQUE") {
            val newRaw = MasqueProfile.withEndpoint(sel.raw, hit.ip, hit.port)
            val newDetail = MasqueProfile.parse(newRaw)
                ?.let { MasqueProfile.detailLine(it) } ?: sel.detail
            sel.copy(raw = newRaw, detail = newDetail)
        } else {
            val newEndpoint = "${hit.ip}:${hit.port}"
            val newRaw = if (WG_ENDPOINT_LINE.containsMatchIn(sel.raw)) {
                sel.raw.replace(WG_ENDPOINT_LINE, "$1 $newEndpoint")
            } else sel.raw
            val suffix = sel.detail.substringAfter("  ·  ", "")
                .let { if (it.isEmpty()) "" else "  ·  $it" }
            sel.copy(raw = newRaw, detail = newEndpoint + suffix)
        }
        val idx = profiles.indexOfFirst { it.id == sel.id }
        if (idx >= 0) profiles[idx] = updated
        ProfileStore.save(this, profiles)
        refresh()
        return updated
    }

    /**
     * v3.0.8: a scan (connect-time or recovery) just reconnected.
     * The core reporting STARTED is not proof the tunnel carries
     * traffic (WireGuard reports up with a dead peer), so probe
     * real HTTPS through the tunnel while the hero stays orange
     * Scanning. Only a passing probe ends the flow and shows
     * Connected/green; a failing probe tries the next scanned
     * endpoint, and red Connection failed appears only when no
     * endpoint validates. Skipped when our own traffic does not
     * ride the tunnel (ONLY_SELECTED per-app / custom routing),
     * same exemption as the direct-attempt validation.
     */
    private fun onScanConnectStarted() {
        val sel = profiles.firstOrNull { it.id == autoScanProfileId }
        if (sel == null ||
            PerAppStore.selection(this).includePackages() != null ||
            FeatureStore.customRouting(this).hasActiveRules
        ) {
            scanValidationPending = false
            endAutoScanFlow()
            refresh()
            return
        }
        scanValidationPending = true
        val token = ++scanValidationToken
        val profileId = sel.id
        val sessionKey = CoreState.profileId.toString() + "@" +
            CoreState.startedAtMillis
        refresh() // orange Scanning, never false Connected
        Thread {
            val ok = directTunnelTrafficOk()
            handler.post {
                if (token != scanValidationToken ||
                    autoScanPhase != AutoScanPhase.CONNECTING ||
                    autoScanProfileId != profileId ||
                    CoreState.status != CoreState.Status.STARTED ||
                    CoreState.profileId.toString() + "@" +
                        CoreState.startedAtMillis != sessionKey
                ) return@post
                if (ok) {
                    scanValidationPending = false
                    scanFailed = false
                    endAutoScanFlow()
                    refresh()
                } else {
                    // Dead endpoint: next scanned candidate, or
                    // honest red when none is left. Keep the
                    // orange Scanning state across the retry.
                    maybeAutoScanRetry(fromValidation = true)
                    refresh()
                }
            }
        }.start()
    }

    /** Engine ERROR during the flow: retry with the next-best endpoint. */
    private fun maybeAutoScanRetry(fromValidation: Boolean = false) {
        if (autoScanPhase != AutoScanPhase.CONNECTING) return
        val next = autoScanIndex + 1
        if (next >= autoScanHits.size) {
            // v3.0.8: red only now — the scan ran and no
            // endpoint validated. A validation failure stops
            // the dead tunnel so red never sits on a live-but-
            // dead session claiming DISCONNECT.
            if (recoveryScanning || fromValidation) {
                recoveryScanning = false
                scanFailed = true
            }
            scanValidationPending = false
            if (fromValidation) {
                val sel = profiles.firstOrNull { it.id == autoScanProfileId }
                if (sel?.badge == "MASQUE") {
                    startService(
                        Intent(this, MasqueVpnService::class.java)
                            .setAction(MasqueVpnService.ACTION_STOP)
                    )
                } else if (sel != null) {
                    startService(
                        Intent(this, Cyber6VpnService::class.java)
                            .setAction(Cyber6VpnService.ACTION_STOP)
                    )
                }
            }
            endAutoScanFlow()
            refresh()
            return
        }
        // Keep orange Scanning across the endpoint retry.
        if (fromValidation) scanValidationPending = true
        autoScanIndex = next
        toast(S.autoScanRetryNote)
        if (fromValidation) {
            // The dead tunnel is still STARTED: stop it first
            // and dial the next endpoint only once it is down,
            // so the STARTED transition (and its validation)
            // fires for the new endpoint too.
            scanValidationRetrying = true
            val sel0 = profiles.firstOrNull { it.id == autoScanProfileId }
            if (sel0?.badge == "MASQUE") {
                startService(
                    Intent(this, MasqueVpnService::class.java)
                        .setAction(MasqueVpnService.ACTION_STOP)
                )
            } else if (sel0 != null) {
                startService(
                    Intent(this, Cyber6VpnService::class.java)
                        .setAction(Cyber6VpnService.ACTION_STOP)
                )
            }
            var waitedMs = 0L
            fun poll() {
                if (autoScanPhase != AutoScanPhase.CONNECTING ||
                    !scanValidationRetrying
                ) return
                if (CoreState.status != CoreState.Status.STARTED &&
                    CoreState.status != CoreState.Status.STOPPING
                ) {
                    scanValidationRetrying = false
                    val sel = profiles.firstOrNull { it.id == autoScanProfileId }
                    if (sel == null) {
                        endAutoScanFlow(); refresh()
                    } else {
                        startConnect(applyAutoEndpoint(sel, autoScanHits[next]))
                        refresh()
                    }
                    return
                }
                waitedMs += 500L
                if (waitedMs >= 15_000L) {
                    scanValidationRetrying = false
                    scanValidationPending = false
                    recoveryScanning = false
                    scanFailed = true
                    endAutoScanFlow()
                    refresh()
                    return
                }
                handler.postDelayed({ poll() }, 500L)
            }
            handler.postDelayed({ poll() }, 500L)
            return
        }
        // A short beat lets the failed engine's service finish
        // its teardown before the fresh attempt starts.
        handler.postDelayed({
            if (autoScanPhase != AutoScanPhase.CONNECTING) return@postDelayed
            val sel = profiles.firstOrNull { it.id == autoScanProfileId }
            if (sel == null) {
                endAutoScanFlow()
                return@postDelayed
            }
            startConnect(applyAutoEndpoint(sel, autoScanHits[next]))
        }, 700)
    }

    private fun endAutoScanFlow() {
        if (connected) recoveryScanning = false
        scanValidationPending = false
        scanValidationRetrying = false
        scanValidationToken++
        autoScanDirectValidationToken++
        autoScanPhase = AutoScanPhase.IDLE
        autoScanStage = AutoScanStage.NONE
        autoScanProfileId = -1L
        autoScanHits = emptyList()
        autoScanIndex = -1
        disarmAutoScanCap()
        unregisterMasqueProbeReceiver()
    }

    /** v1.9.0: hero feature-card tap (disconnected only). */
    private fun toggleHeroFeature() {
        if (currentPage == 0) {
            FeatureStore.setSmartConnect(this, !FeatureStore.smartConnect(this))
        } else {
            FeatureStore.setAutoScan(this, !FeatureStore.autoScan(this))
        }
        runCatching {
            infoCols[2].performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
        }
        refresh()
    }

    /**
     * v3.1.0 Smart Connect (user design): if no config in the
     * group has a stored ping, test the WHOLE group once;
     * then sort by stored ping and re-test in batches of 20,
     * connecting the fastest responder of the first batch
     * that answers (next batch when none answers). Stored
     * pings present = no initial full test. Manual Switch
     * ([nextRank]) instead goes to the next config in ping
     * rank after the current one. Testing status is visible
     * and a tap cancels (toggleConnect).
     */
    private fun beginSmartConnect(
        sel: Profile,
        excludeCurrent: Boolean = false,
        nextRank: Boolean = false
    ) {
        val group = v2rayProfiles().filter { it.group == sel.group }
        if (group.isEmpty()) {
            toast(S.smartNoneNote)
            refresh()
            return
        }
        if (group.size == 1 && !excludeCurrent && !nextRank) {
            startConnect(sel)
            return
        }
        smartPhase = SmartPhase.TESTING
        smartCandidates = emptyList()
        smartBatches = emptyList()
        smartBatchIndex = 0
        smartIndex = -1
        // Eligible set for best-pick flows; Switch ranks the
        // whole group so the current config has a rank.
        val eligible = if (excludeCurrent) group.filter {
            it.id != sel.id &&
                SmartConnectPolicy.identityKey(it) !=
                    SmartConnectPolicy.identityKey(sel)
        } else group
        if (eligible.isEmpty()) {
            // Nothing else in the group: reconnect the current
            // config rather than staying disconnected.
            endSmartFlow()
            startConnect(sel)
            return
        }
        val rankSet = if (nextRank) group else eligible
        if (SmartConnectPolicy.needsInitialFullTest(rankSet)) {
            smartStatusDetail = S.smartTestingAll(rankSet.size)
            refresh()
            // No 15 s budget on the one-time full test:
            // accuracy first (user rule); tap cancels.
            runPingTest(rankSet) { _ ->
                if (smartPhase != SmartPhase.TESTING) return@runPingTest
                val fresh = profiles.filter { p ->
                    rankSet.any { it.id == p.id }
                }
                if (nextRank) {
                    connectSmartSwitchOrder(sel, fresh)
                } else {
                    val freshEligible = fresh.filter { p ->
                        eligible.any { it.id == p.id }
                    }
                    beginSmartBatches(sel, freshEligible, excludeCurrent)
                }
            }
            return
        }
        if (nextRank) {
            connectSmartSwitchOrder(sel, group)
        } else {
            beginSmartBatches(sel, eligible, excludeCurrent)
        }
    }

    /** Re-test ranked batches of 20 until one answers. */
    private fun beginSmartBatches(
        sel: Profile,
        eligible: List<Profile>,
        excludeCurrent: Boolean
    ) {
        smartBatches = SmartConnectPolicy.batches(eligible)
        smartBatchIndex = 0
        smartBatchRetriedFor = -1
        if (smartBatches.isEmpty()) {
            endSmartFlow()
            startConnect(sel)
            return
        }
        runSmartBatch(sel, excludeCurrent)
    }

    private fun runSmartBatch(sel: Profile, excludeCurrent: Boolean) {
        val batch = smartBatches.getOrNull(smartBatchIndex)
        if (batch == null) {
            // No batch answered: fall back to the selected
            // config (or the best-ranked other config when the
            // current one is excluded, e.g. recovery switch).
            // v3.2.0: no "no config answered" toast here — the
            // fallback connect usually succeeds, and an error
            // message over a successful connection is wrong.
            smartPhase = SmartPhase.CONNECTING
            smartCandidates = listOf(
                if (excludeCurrent) {
                    smartBatches.first().first()
                } else sel
            )
            smartIndex = 0
            attemptSmartCandidate()
            return
        }
        smartPhase = SmartPhase.TESTING
        smartStatusDetail =
            S.smartTestingBatch(smartBatchIndex + 1, smartBatches.size)
        refresh()
        // Budget cap per batch: cancel and rank what answered.
        val budget = Runnable {
            if (smartPhase != SmartPhase.TESTING) return@Runnable
            // Cancel-caused failures are skipped, never stored
            // as a fabricated -2 ping.
            manualPingTestCancelled = true
            if (PingTester.isRunning) PingTester.cancel()
            if (XrayPing.isRunning) XrayPing.cancel(this)
        }
        smartBudgetRunnable = budget
        handler.postDelayed(budget, SmartConnectPolicy.BUDGET_MS)
        runPingTest(batch) { outcomes ->
            if (smartPhase != SmartPhase.TESTING) return@runPingTest
            smartBudgetRunnable?.let { handler.removeCallbacks(it) }
            smartBudgetRunnable = null
            val ranked = SmartConnectPolicy.ranked(batch, outcomes)
                .distinctBy { SmartConnectPolicy.identityKey(it) }
            if (ranked.isEmpty()) {
                // v3.2.0: a whole batch failing at once is
                // usually transient (radio wake, DNS hiccup),
                // not 20 dead configs — retest the same batch
                // once before moving on, so a healthy config
                // is not counted unanswered.
                if (smartBatchRetriedFor != smartBatchIndex &&
                    hasUnderlyingInternet()
                ) {
                    smartBatchRetriedFor = smartBatchIndex
                    runSmartBatch(sel, excludeCurrent)
                    return@runPingTest
                }
                smartBatchIndex++
                runSmartBatch(sel, excludeCurrent)
                return@runPingTest
            }
            smartPhase = SmartPhase.CONNECTING
            smartCandidates = ranked
            smartIndex = 0
            attemptSmartCandidate()
        }
    }

    /** Switch: dial the next ping rank (fallback down the order). */
    private fun connectSmartSwitchOrder(sel: Profile, group: List<Profile>) {
        val order = SmartConnectPolicy.switchOrder(sel, group)
        if (order.isEmpty()) {
            endSmartFlow()
            startConnect(sel)
            return
        }
        smartPhase = SmartPhase.CONNECTING
        smartCandidates = order
        smartIndex = 0
        attemptSmartCandidate()
    }

    private fun attemptSmartCandidate() {
        if (smartPhase != SmartPhase.CONNECTING) return
        val candidate = smartCandidates.getOrNull(smartIndex)
        if (candidate == null) {
            endSmartFlow()
            refresh()
            return
        }
        val profile = profiles.firstOrNull { it.id == candidate.id }
        if (profile == null) {
            maybeSmartRetry()
            return
        }
        // The winner becomes the visible selection.
        select(profile)
        val token = ++smartAttemptToken
        startConnect(profile)
        // Synchronous config errors never reach CoreState;
        // settle-check and fall back if nothing started and no
        // VPN-consent detour is pending.
        handler.postDelayed({
            if (smartPhase == SmartPhase.CONNECTING &&
                token == smartAttemptToken &&
                !pendingStart &&
                (CoreState.status == CoreState.Status.STOPPED ||
                    CoreState.status == CoreState.Status.ERROR)
            ) {
                maybeSmartRetry()
            }
        }, 1_500L)
    }

    private fun maybeSmartRetry() {
        if (smartPhase != SmartPhase.CONNECTING) return
        val maxAttempts = minOf(
            smartCandidates.size, SmartConnectPolicy.MAX_ATTEMPTS
        )
        if (smartIndex + 1 >= maxAttempts) {
            endSmartFlow()
            refresh()
            return
        }
        smartIndex++
        smartAttemptToken++
        toast(S.smartRetryNote)
        val token = smartAttemptToken
        handler.postDelayed({
            if (smartPhase == SmartPhase.CONNECTING &&
                token == smartAttemptToken
            ) {
                attemptSmartCandidate()
            }
        }, 700L)
    }

    private fun endSmartFlow() {
        smartBudgetRunnable?.let { handler.removeCallbacks(it) }
        smartBudgetRunnable = null
        smartPhase = SmartPhase.IDLE
        smartCandidates = emptyList()
        smartBatches = emptyList()
        smartBatchIndex = 0
        smartStatusDetail = ""
        smartIndex = -1
        smartAttemptToken++
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleSwitchIntent(intent)
        handleExternalToggleIntent(intent)
        handleOpenProfilesIntent(intent)
        handleShareLinkIntent(intent)
    }

    /** v3.2.0: cyber6://import?data=... one-tap import. */
    private fun handleShareLinkIntent(intent: Intent?) {
        val data = intent?.data ?: return
        if (data.scheme != "cyber6" || data.host != "import") return
        intent.data = null
        val text = data.toString()
        val found = ProfileParser.parse(text)
        if (found.isEmpty()) { toast(S.nothingRecognised); return }
        val name = found.first().name
        CyberDialog.builder(this)
            .setTitle(S.importSharedTitle)
            .setMessage(S.importSharedBody(name))
            .setPositiveButton(S.importLabel2) { _, _ ->
                val clean = BuiltInSubscription.sanitizeManualImport(found)
                val (fresh, _) = ProfileDuplicates.partitionNew(profiles, clean)
                if (fresh.isEmpty()) {
                    toast(S.duplicateConfigError)
                } else {
                    profiles = (profiles + fresh).toMutableList()
                    ProfileStore.save(this, profiles)
                    normalizeSelections()
                    refresh()
                    toast(S.importedCount(fresh.size))
                }
            }
            .setNegativeButton(S.cancel, null)
            .show()
    }

    /** v3.2.0: record success/failure/drop locally, once per session. */
    private fun recordConnectionHistory() {
        val status = CoreState.status
        val pid = CoreState.profileId
        val prev = histPrevStatus
        if (status == CoreState.Status.STARTED &&
            histSessionRecorded != pid && pid > 0
        ) {
            profiles.firstOrNull { it.id == pid }?.let { prof ->
                ConnectionHistory.recordAndSave(
                    this, prof, physicalNetworkKey(),
                    success = true, pingMs = prof.lastPingMs
                )
            }
            histSessionRecorded = pid
        }
        if (status == CoreState.Status.ERROR &&
            prev != CoreState.Status.ERROR && histPrevProfileId > 0
        ) {
            profiles.firstOrNull { it.id == histPrevProfileId }?.let { prof ->
                ConnectionHistory.recordAndSave(
                    this, prof, physicalNetworkKey(),
                    success = false,
                    drop = prev == CoreState.Status.STARTED,
                    pingMs = prof.lastPingMs
                )
            }
            histSessionRecorded = -1L
        }
        if (status == CoreState.Status.STOPPED) histSessionRecorded = -1L
        histPrevStatus = status
        if (pid > 0) histPrevProfileId = pid
    }

    private fun handleOpenProfilesIntent(intent: Intent?) {
        val page = intent?.getIntExtra(EXTRA_OPEN_PROFILES_PAGE, -1) ?: -1
        if (page !in 0..2) return
        intent?.removeExtra(EXTRA_OPEN_PROFILES_PAGE)
        handler.post {
            showPage(page)
            showScreen(profiles = true)
        }
    }

    /** v2.7.0: QS tile / widget toggle (cold-start path). */
    private fun handleExternalToggleIntent(intent: Intent?) {
        if (intent?.action != ACTION_EXTERNAL_TOGGLE) return
        intent.action = null
        handler.post {
            externalToggle()
            // The toggle is issued; return to wherever the tap
            // came from instead of leaving the app in front.
            handler.postDelayed({ moveTaskToBack(true) }, 700)
        }
    }

    /**
     * v2.7.0: tile/widget toggle through the normal connect
     * path — Smart Connect and auto-scan rules included. When
     * disconnected it dials the last used profile's section.
     */
    internal fun externalToggle() {
        reconcileXrayState()
        reconcileMasqueState()
        if (CoreState.isActive || smartPhase != SmartPhase.IDLE ||
            autoScanPhase != AutoScanPhase.IDLE
        ) {
            toggleConnect()
            return
        }
        val target = ExternalState.targetProfile(this, profiles)
        if (target == null) {
            toast(S.selectAProfileFirst)
            return
        }
        val page = familyIndex(target)
        when (page) {
            1 -> selectedIdWg = target.id
            2 -> selectedIdMasque = target.id
            else -> selectedIdV2 = target.id
        }
        persistSelections()
        showPage(page)
        // Widget/QS/boot auto-connect keeps Smart Connect: a
        // stale manual-exact tap from an earlier list visit must
        // not bypass it on this path.
        manualExactProfileId = -1L
        toggleConnect()
    }

    /** v2.1.3: notification Switch — stop, then smart re-pick. */
    private fun handleSwitchIntent(intent: Intent?) {
        if (intent?.action != "com.cyber6.client.action.SMART_SWITCH") return
        intent.action = null
        handler.post { smartSwitchFromNotification() }
    }

    internal fun smartSwitchFromNotification(
        excludeCurrent: Boolean = true,
        // v3.1.0: manual Switch with Smart on goes to the
        // next ping rank; recovery re-pick stays best-other.
        nextRank: Boolean = FeatureStore.smartConnect(this)
    ) {
        val sel = profiles.firstOrNull { it.id == CoreState.profileId }
            ?: heroSel() ?: return
        val v2ray = sel.badge !in WG_BADGES && sel.badge != MasqueProfile.BADGE
        if (CoreState.status == CoreState.Status.STARTED ||
            CoreState.status == CoreState.Status.STARTING
        ) {
            endAutoScanFlow(); endSmartFlow()
            when (CoreState.engine) {
                CoreEngine.XRAY -> startService(
                    Intent(this, XrayVpnService::class.java)
                        .setAction(XrayVpnService.ACTION_STOP))
                CoreEngine.MASQUE -> startService(
                    Intent(this, MasqueVpnService::class.java)
                        .setAction(MasqueVpnService.ACTION_STOP))
                else -> startService(
                    Intent(this, Cyber6VpnService::class.java)
                        .setAction(Cyber6VpnService.ACTION_STOP))
            }
        }
        var waited = 0
        val poll = object : Runnable {
            override fun run() {
                val stopped = CoreState.status == CoreState.Status.STOPPED ||
                    CoreState.status == CoreState.Status.ERROR
                if (!stopped && waited < 6000) {
                    waited += 400
                    handler.postDelayed(this, 400)
                    return
                }
                if (v2ray) {
                    beginSmartConnect(sel, excludeCurrent, nextRank)
                } else toggleConnect()
            }
        }
        handler.postDelayed(poll, 400)
    }

    /**
     * v3.1.1: tap-to-cancel, cleanly. While Smart is testing,
     * WireGuard/MASQUE is scanning, or any engine is still
     * Connecting, a tap on the hero button cancels the whole
     * flow and lands on blue Disconnected — never a red
     * failure, never a "ping test is already running" toast.
     * Testers/probes are stopped, no half-open tunnel is left
     * behind, and the next Connect starts from a clean slate.
     */
    private fun cancelConnectingFlow() {
        val wasStarted = CoreState.status == CoreState.Status.STARTED
        val wasActive = CoreState.isActive
        val engine = CoreState.engine
        // Stop the preparation work first, while the phases
        // still say what is running.
        if (smartPhase == SmartPhase.TESTING ||
            (!wasStarted && (PingTester.isRunning || XrayPing.isRunning))
        ) {
            // Cancel-caused probe failures are skipped, never
            // stored as a fabricated -2 ping or shown as errors.
            manualPingTestCancelled = true
            val appCtx = applicationContext
            Thread {
                if (PingTester.isRunning) PingTester.cancel()
                if (XrayPing.isRunning) XrayPing.cancel(appCtx)
            }.start()
        }
        if (autoScanPhase == AutoScanPhase.SCANNING) {
            val sel = profiles.firstOrNull { it.id == autoScanProfileId }
            if (sel?.badge == "MASQUE") cancelMasqueAutoProbe()
            else ScanTester.cancel()
        }
        // A pending VPN-consent result must not start the
        // tunnel the user just cancelled.
        pendingStart = false
        recoveryScanning = false
        scanFailed = false
        // Ends both flows: late scan/ping/connect callbacks
        // check their phase/token and drop out, so nothing
        // retries or reconnects behind the user's back.
        endAutoScanFlow()
        endSmartFlow()
        stopMasqueWatchdog()
        stopXrayWatchdog()
        clearPersistedMasqueAttempt()
        clearPersistedXrayAttempt()
        masqueAttemptAt = 0L
        xrayAttemptAt = 0L
        CoreState.markUserStop()
        if (wasActive) {
            // Stop whichever engine hosts the attempt — the
            // other engine is never started over it.
            when (engine) {
                CoreEngine.XRAY -> startService(
                    Intent(this, XrayVpnService::class.java)
                        .setAction(XrayVpnService.ACTION_STOP)
                )
                CoreEngine.MASQUE -> startService(
                    Intent(this, MasqueVpnService::class.java)
                        .setAction(MasqueVpnService.ACTION_STOP)
                )
                else -> startService(
                    Intent(this, Cyber6VpnService::class.java)
                        .setAction(Cyber6VpnService.ACTION_STOP)
                )
            }
        }
        if (!wasStarted) {
            // The tunnel never came up: blue Disconnected NOW,
            // not after the engine finishes tearing down. Late
            // STARTING/STARTED reports from the cancelled
            // attempt are ignored (applyXray/MasqueState +
            // CoreState.setStarted user-stop guards), and the
            // notification/widget follow the stopped state.
            CoreState.setStopped()
            VpnNotification.cancel(this)
            ExternalState.onCoreStateChanged(this)
        }
        refresh()
    }

    private fun toggleConnect(exactProfile: Profile? = null) {
        scanFailed = false
        // v3.1.1: ONE decision for what this tap means, made
        // BEFORE any connect work can start a competing ping
        // test or scan (the old order let a tap during Smart
        // testing fall through to a fresh connect attempt,
        // which then refused with "A ping test is already
        // running" instead of cancelling).
        when (ConnectCancelPolicy.decide(
            started = CoreState.status == CoreState.Status.STARTED,
            starting = CoreState.status == CoreState.Status.STARTING,
            stopping = CoreState.status == CoreState.Status.STOPPING,
            flowTestingOrScanning =
                smartPhase == SmartPhase.TESTING ||
                    autoScanPhase == AutoScanPhase.SCANNING,
            flowConnecting =
                smartPhase == SmartPhase.CONNECTING ||
                    autoScanPhase == AutoScanPhase.CONNECTING ||
                    autoScanPhase == AutoScanPhase.DIRECT ||
                    autoScanPhase == AutoScanPhase.STOPPING_FOR_SCAN
        )) {
            ConnectCancelPolicy.Action.CANCEL_CONNECTING -> {
                cancelConnectingFlow()
                return
            }
            ConnectCancelPolicy.Action.DISCONNECT -> {
                // Live tunnel (incl. recovery rescan over it):
                // stop testers/flows too, then disconnect.
                cancelConnectingFlow()
                return
            }
            ConnectCancelPolicy.Action.IGNORE -> return
            ConnectCancelPolicy.Action.CONNECT -> Unit
        }
        // v0.9.4: Connect dials the ACTIVE family's selection.
        val sel = exactProfile ?: heroSel()
        if (sel == null) {
            toast(S.selectAProfileFirst)
            return
        }
        // v1.5.1 (Bug 3): a running ping batch no longer makes
        // Connect a dead end. Before the timeout-unit fix, an
        // Xray batch on a long subscription list stayed
        // "running" effectively forever (and the in-flight waves
        // held libXray's core mutex in the :xray process), so a
        // tap on a subscription profile's Connect was refused /
        // wedged — while short manual lists finished their batch
        // quickly and escaped notice. [ConnectPingGate] decides:
        // cancel the ping and proceed, EXCEPT a sing-box target
        // while PingTester owns the main process's single libbox
        // service slot — that one combination still waits,
        // honestly, because the two really would fight over the
        // slot. (An Xray ping being cancelled finishes its
        // current wave inside the 2 s probe bound; the service
        // abandons the rest at the wave boundary.)
        val targetEngine = EngineRouter.engineFor(
            sel.badge, sel.raw, EngineOverride.fromStored(sel.engine)
        )
        when (ConnectPingGate.decide(PingTester.isRunning, XrayPing.isRunning, targetEngine)) {
            ConnectPingGate.Action.REFUSE_SINGBOX_BUSY -> {
                toast(S.pingRunningWait)
                return
            }
            ConnectPingGate.Action.PREEMPT_AND_PROCEED -> {
                if (PingTester.isRunning) PingTester.cancel()
                if (XrayPing.isRunning) XrayPing.cancel(this)
            }
            ConnectPingGate.Action.PROCEED -> Unit
        }
        // v1.9.0 Smart Connect: V2Ray section + SMART toggle on
        // -> ping-test the selected group, connect to the
        // fastest responder (fallback on failure). The toggle
        // card only enables/disables; this button connects.
        val manualExact = exactProfile == null && sel.id == manualExactProfileId
        if (manualExact) manualExactProfileId = -1L
        if (exactProfile == null && !manualExact && currentPage == 0 &&
            FeatureStore.smartConnect(this)) {
            // v3.1.1: a ping run still winding down from a
            // cancel/preempt no longer refuses the connect
            // with a toast — runPingTest waits for the engines
            // to go idle and then tests (see its busy branch).
            beginSmartConnect(sel)
            return
        }
        // v1.8.1 auto-scan cadence: scan first only when this
        // profile's last completed scan is at least 24 hours
        // old; otherwise connect directly and scan only after a
        // direct failure. Every other profile (and every profile
        // with the toggle OFF) takes the ordinary direct path.
        if (FeatureStore.autoScan(this) && isScannerProfile(sel)) {
            val lastScanAt = ScanPrefs.loadLastScanAt(this, sel.badge, sel.id)
            // v3.0.9 (user order): MASQUE with AUTO-SCAN on
            // ALWAYS scans first — Scanning Endpoint, then
            // Scanning SNI, then Connecting, then Connected.
            // The 24-hour direct-first cadence remains for WARP
            // only; a direct MASQUE attempt put Connecting
            // before/between the scans.
            if (sel.badge == "MASQUE" ||
                AutoScanPolicy.shouldScanBeforeConnect(
                    lastScanAt,
                    System.currentTimeMillis()
                )
            ) {
                beginAutoScanFlow(sel)
            } else {
                beginDirectAutoScanFlow(sel)
            }
            return
        }
        startConnect(sel)
    }

    /**
     * One connect attempt for [sel] — the v1.1.3 connect path,
     * extracted from toggleConnect in v1.2 so the auto-scan flow
     * can re-run it per endpoint. v1.2 Feature A (Iran mode) is
     * consumed HERE, per engine: sing-box gets the bundled
     * rule-sets in its generated config, Xray gets the raw-CIDR
     * routing rule, and MASQUE gets the flag as an intent extra
     * (its Builder applies complement routes in its own process).
     */
    private fun startConnect(sel: Profile) {
        ExternalState.saveProfile(this, sel)
        ExternalState.savePage(this, familyIndex(sel))
        // v1.9.3: a fresh connect supersedes a notification-
        // paused session on any engine (no-op when not paused).
        runCatching {
            startService(Intent(this, Cyber6VpnService::class.java)
                .setAction(Cyber6VpnService.ACTION_DISMISS_PAUSED))
            startService(Intent(this, XrayVpnService::class.java)
                .setAction(XrayVpnService.ACTION_DISMISS_PAUSED))
            startService(Intent(this, MasqueVpnService::class.java)
                .setAction(MasqueVpnService.ACTION_DISMISS_PAUSED))
        }
        // The engine is DERIVED from the profile (EngineRouter).
        // v1.3.0: VLESS/VMess/Trojan/SS are Xray-only (a stored
        // legacy "singbox" override is ignored — see
        // EngineRouter), the WireGuard family is sing-box-only,
        // MASQUE is its own engine. v1.6.0: HY2/TUIC join the
        // SINGBOX branch as the V2Ray section's narrow
        // exception; an Xray-only profile the Xray converter
        // cannot represent still fails in the XRAY branch with
        // the converter's own error — there is no fallback.
        val engine = EngineRouter.engineFor(sel.badge, sel.raw, EngineOverride.fromStored(sel.engine))
        pendingEngine = engine
        pendingProxyOnly = FeatureStore.proxyMode(this) &&
            engine != CoreEngine.MASQUE
        pendingXrayProfile = null
        pendingMasqueProfile = null
        when (engine) {
            CoreEngine.MASQUE -> {
                // MASQUE has no core-log feed; clear any previous
                // sing-box session so LOG cannot show stale lines
                // as if they belonged to this MASQUE session.
                CoreLog.clear()
                // v1.1: the profile's registration JSON is the whole
                // config — the :masque service reads it from its
                // config file (same pattern as the Xray config).
                File(filesDir, MasqueVpnService.CONFIG_FILE).writeText(sel.raw)
                pendingMasqueProfile = sel
                // v1.1.1: optimistic CONNECTING + watchdog, so this
                // tap can never be the v1.1 silent no-op.
                armMasqueAttempt(sel)
            }
            CoreEngine.XRAY -> {
                // v1.3.1: open the attempt trail FIRST, in THIS
                // process — its first entries (connect_requested,
                // the hev probe, service_start_issued) are written
                // before the :xray service exists, so an engine
                // process that dies before its first report still
                // leaves a diagnosis the Details page renders.
                XrayBridge.resetTrail(this, sel.id, sel.name)
                when (val result = XrayConfigBuilder.buildConnect(
                    sel.badge, sel.raw,
                    iranMode = !pendingProxyOnly && FeatureStore.iranMode(this),
                    tlsFragment = sel.tlsFragment,
                    socksPort = if (pendingProxyOnly) 10808
                        else XrayConfigBuilder.SOCKS_PORT,
                    customRouting = if (pendingProxyOnly)
                        CustomRoutingSettings()
                        else FeatureStore.customRouting(this),
                    blockQuic = FeatureStore.blockQuic(this),
                    shareLan = FeatureStore.shareLan(this),
                    shareHttp = FeatureStore.shareHttp(this),
                    blockAds = FeatureStore.blockAds(this),
                    preventWebRtc = FeatureStore.preventWebRtc(this),
                    preventIpv6 = FeatureStore.preventIpv6(this),
                    proxyOnly = pendingProxyOnly,
                    // v1.2.9: the session's file logs live under
                    // filesDir (same path in both processes) — the
                    // config's log block points there so the LOG
                    // card can read the Xray session back.
                    logDir = filesDir.absolutePath
                )) {
                    is XrayConfigBuilder.BuildResult.Err -> {
                        XrayBridge.appendTrail(
                            this, XrayBridge.TRAIL_CONFIG_ERROR, sel.id, result.message
                        )
                        showConnectError(result.message)
                        return
                    }
                    is XrayConfigBuilder.BuildResult.Ok -> {
                        // v1.3.1: probe the tun2socks library's
                        // LINKABILITY here, in the main process —
                        // the same APK and Android link it in every
                        // process, so if libhev-socks5-tunnel.so
                        // cannot load at all, it fails HERE, loudly
                        // and on the record, instead of (possibly)
                        // killing the :xray process silently inside
                        // onCreate. The natives are never CALLED in
                        // this process — load only. (The .so itself
                        // was forensically cleared for v1.3.1 —
                        // NEEDED libc/libm/libdl only, symbol
                        // versions ≤ LIBC_N/API 24, JNI_OnLoad
                        // present, registration class string
                        // exactly com/cyber6/client/HevTunnel —
                        // so this probe is the tripwire, not the
                        // expected failure.)
                        val probeError = if (pendingProxyOnly) null else HevTunnel.load()
                        if (probeError != null) {
                            XrayBridge.appendTrail(
                                this, XrayBridge.TRAIL_HEV_PROBE_FAILED, sel.id, probeError
                            )
                            XrayBridge.recordFailure(
                                this,
                                XrayBridge.LastFailure(
                                    profileId = sel.id,
                                    profileName = sel.name,
                                    stage = XrayBridge.TRAIL_HEV_PROBE_FAILED,
                                    error = probeError,
                                    atMillis = System.currentTimeMillis()
                                )
                            )
                            showConnectError(probeError)
                            return
                        }
                        XrayBridge.appendTrail(this, XrayBridge.TRAIL_HEV_PROBE_OK, sel.id)
                        File(filesDir, XrayVpnService.CONFIG_FILE).writeText(result.json)
                        pendingXrayProfile = sel
                        // v1.2.9: optimistic CONNECTING, the
                        // armMasqueAttempt precedent — the hero (and
                        // the log view's engine switch) tracks the
                        // attempt from the tap instead of waiting
                        // for the :xray service's first broadcast;
                        // the service's reports refine it as they
                        // arrive, exactly as applyXrayState already
                        // handles. v1.3.1: the watchdog is armed in
                        // startVpnService, where the start is
                        // actually issued.
                        CoreState.setStarting(sel.name, sel.id, CoreEngine.XRAY, 0)
                    }
                }
            }
            CoreEngine.SINGBOX -> {
                // v0.7: the per-app tunnel settings are global and
                // baked into the tun inbound here, at connect time —
                // so they apply to V2Ray and WireGuard profiles
                // alike, and changes made in PerAppActivity take
                // effect on this (the next) connect. (The Xray path
                // receives the same selection as intent extras —
                // its Builder applies them in its own process.)
                val iranOn = !pendingProxyOnly && FeatureStore.iranMode(this)
                if (iranOn) {
                    // v1.2.1: the bypass is inlined into the
                    // config by the builder — log its size so a
                    // device log shows the Iran rules were really
                    // generated for this connect (the v1.2 path
                    // could drop them silently; see the note at
                    // the former iranRuleSetsOrNull site).
                    Log.i(
                        "Cyber6Connect",
                        "iran mode ON: inlining ${IranData.CIDRS_V4.size + IranData.CIDRS_V6.size} CIDRs + ${GeositeIrData.SUFFIXES.size} domain suffixes"
                    )
                }
                when (val result = ConfigBuilder.build(
                    sel.badge, sel.raw, PerAppStore.selection(this),
                    iranMode = iranOn,
                    customRouting = if (pendingProxyOnly)
                        CustomRoutingSettings()
                        else FeatureStore.customRouting(this),
                    blockQuic = FeatureStore.blockQuic(this),
                    shareLan = FeatureStore.shareLan(this),
                    shareHttp = FeatureStore.shareHttp(this),
                    blockAds = FeatureStore.blockAds(this),
                    preventWebRtc = FeatureStore.preventWebRtc(this),
                    preventIpv6 = FeatureStore.preventIpv6(this),
                    proxyOnly = pendingProxyOnly
                )) {
                    is ConfigBuilder.BuildResult.Err -> {
                        showConnectError(result.message)
                        return
                    }
                    is ConfigBuilder.BuildResult.Ok -> {
                        File(filesDir, BoxRunner.CONFIG_FILE).writeText(result.json)
                        BoxRunner.saveProfileName(this, sel.name)
                        BoxRunner.saveProfileId(this, sel.id)
                    }
                }
            }
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            @Suppress("DEPRECATION")
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIFICATIONS)
        }
        val prepareIntent = if (pendingProxyOnly) null
            else VpnService.prepare(this)
        if (prepareIntent != null) {
            pendingStart = true
            @Suppress("DEPRECATION")
            startActivityForResult(prepareIntent, REQ_VPN)
        } else {
            startVpnService()
        }
    }

    /**
     * v1.1.1 — arm one MASQUE connect attempt: the hero enters
     * CONNECTING in the same frame as the tap (optimistic state —
     * the real reports refine it as they arrive), and a two-stage
     * watchdog guarantees a visible outcome:
     *
     *  - stage 1 (5 s): no FRESH MasqueBridge report for this
     *    attempt at all → the :masque service did not respond
     *    (never started / died before reporting) → ERROR
     *    [S.masqueServiceSilent]. This is the exact v1.1 failure
     *    (connect = literal no-op) turned loud.
     *  - stage 2 (45 s): reports arrived but the attempt is STILL
     *    STARTING (masquelib's own connect timeout is 30 s, so a
     *    healthy attempt has resolved by now) → ERROR. v1.1.3:
     *    the message names the attempt's surviving stage marker
     *    ([S.masqueDiedAtStage]) — the service's own 35 s deadline
     *    resolves live-process attempts first, so this firing
     *    means the :masque process died/wedged mid-step; the
     *    failure is also recorded in MasqueBridge's last-failure
     *    file for the Details page.
     *
     * v1.1.2 — both stages are measured from the ATTEMPT START
     * ([masqueAttemptAt]) by a self-reposting 1 s tick, never
     * from any report's stamp: a stream of STARTING reports can
     * ack stage 1 but can NEVER postpone stage 2. (In v1.1.1 the
     * stages were two one-shot postDelayed runnables; on the
     * user's device the 45 s one never produced an error — any
     * activity recreation in between drops posted callbacks in
     * onDestroy, and nothing re-armed them. The tick is re-armed
     * from the PERSISTED attempt start in onResume — see
     * [restoreMasqueWatchdog] — so the deadline now survives
     * recreation with its original start time.) A late STARTED
     * report still wins over a fired watchdog (applyMasqueState
     * recovers from ERROR). The :masque service ALSO enforces
     * its own 35 s connect deadline (MasqueVpnService), so this
     * watchdog is the second, UI-side net.
     */
    private fun armMasqueAttempt(sel: Profile) {
        masqueAttemptAt = System.currentTimeMillis()
        masqueAttemptAcked = false
        masqueLastStage = MasqueBridge.STAGE_NONE
        getSharedPreferences("ui", Context.MODE_PRIVATE).edit()
            .putLong(KEY_MASQUE_ATTEMPT_AT, masqueAttemptAt).apply()
        CoreState.setStarting(sel.name, sel.id, CoreEngine.MASQUE, 0)
        startMasqueWatchdog()
    }

    /** (Re)post the 1 s watchdog tick for the live attempt. */
    private fun startMasqueWatchdog() {
        stopMasqueWatchdog()
        if (masqueAttemptAt <= 0L) return
        val tick = object : Runnable {
            override fun run() {
                if (masqueWatchdogRunnable !== this) return
                // Resolved (or superseded): the attempt is over.
                if (CoreState.engine != CoreEngine.MASQUE ||
                    CoreState.status != CoreState.Status.STARTING
                ) {
                    stopMasqueWatchdog()
                    clearPersistedMasqueAttempt()
                    return
                }
                // BOTH stages from the attempt start — report
                // stamps play no part in this arithmetic.
                val elapsed = System.currentTimeMillis() - masqueAttemptAt
                when {
                    elapsed >= 45_000L -> {
                        stopMasqueWatchdog()
                        clearPersistedMasqueAttempt()
                        // v1.1.3: name the stage the attempt died
                        // at. The service's own 35 s deadline
                        // resolves every attempt whose process is
                        // ALIVE well before this fires, so reaching
                        // stage 2 means the :masque process is dead
                        // or wedged — and the stage marker in the
                        // bridge state file (written synchronously
                        // at each step) survived it. Prefer the
                        // on-disk marker (freshest) over the
                        // in-memory one.
                        val stage = MasqueBridge.readState(this@MainActivity)?.stage
                            ?.ifEmpty { null } ?: masqueLastStage.ifEmpty { null }
                        val msg = if (stage != null) S.masqueDiedAtStage(stage)
                            else S.masqueConnectTimeout
                        // Record it durably too: the service never
                        // reported this failure (it died), so
                        // without this the Details page would have
                        // nothing to show for the attempt.
                        pendingMasqueProfile?.let { sel ->
                            MasqueBridge.recordFailure(
                                this@MainActivity,
                                MasqueBridge.LastFailure(
                                    profileId = sel.id,
                                    profileName = sel.name,
                                    stage = stage ?: MasqueBridge.STAGE_NONE,
                                    error = msg,
                                    atMillis = System.currentTimeMillis()
                                )
                            )
                        }
                        CoreState.setError(msg)
                        showConnectError(msg)
                    }
                    elapsed >= 5_000L && !masqueAttemptAcked -> {
                        stopMasqueWatchdog()
                        clearPersistedMasqueAttempt()
                        CoreState.setError(S.masqueServiceSilent)
                        showConnectError(S.masqueServiceSilent)
                    }
                    else -> handler.postDelayed(this, 1_000L)
                }
            }
        }
        masqueWatchdogRunnable = tick
        handler.postDelayed(tick, 1_000L)
    }

    private fun stopMasqueWatchdog() {
        masqueWatchdogRunnable?.let { handler.removeCallbacks(it) }
        masqueWatchdogRunnable = null
    }

    private fun clearPersistedMasqueAttempt() {
        getSharedPreferences("ui", Context.MODE_PRIVATE).edit()
            .remove(KEY_MASQUE_ATTEMPT_AT).apply()
    }

    /**
     * v1.1.2: after an activity recreation, recover a live
     * attempt's ORIGINAL start time from prefs and re-arm the
     * tick. Only a STARTING MASQUE session with a recent stamp
     * (< 60 s) counts — anything older resolved (or its service
     * deadline already fired) while no UI was watching.
     */
    private fun restoreMasqueWatchdog() {
        if (masqueAttemptAt > 0L) {
            startMasqueWatchdog()
            return
        }
        if (CoreState.engine != CoreEngine.MASQUE ||
            CoreState.status != CoreState.Status.STARTING
        ) return
        val saved = getSharedPreferences("ui", Context.MODE_PRIVATE)
            .getLong(KEY_MASQUE_ATTEMPT_AT, 0L)
        if (saved > 0L && System.currentTimeMillis() - saved < 60_000L) {
            masqueAttemptAt = saved
            // The service's STARTING report predates this
            // activity instance; treat the attempt as acked so
            // only the (attempt-start-based) stage 2 can fire.
            masqueAttemptAcked = true
            startMasqueWatchdog()
        }
    }

    /**
     * v1.3.1 — arm the Xray connect watchdog (the armMasqueAttempt
     * discipline, which the Xray path never had). Called from
     * startVpnService at the moment the service start is ISSUED —
     * after any VPN-consent detour — so both stages measure the
     * SERVICE's silence from the issue, not the tap:
     *
     *  - stage 1 (12 s): no FRESH XrayBridge report for this
     *    attempt at all → the :xray service never reported (it
     *    died before its first report — the v1.3.0 field failure:
     *    CONNECTING forever, no VPN icon, no record anywhere) →
     *    ERROR [S.xrayServiceSilent], recorded durably with the
     *    trail's last stage. 12 s (MASQUE uses 5 s) because the
     *    :xray onCreate loads two large native runtimes before
     *    onStartCommand can report; a live process still reports
     *    well inside it.
     *  - stage 2 (40 s): reports arrived but the attempt is
     *    STILL STARTING → the service's own 30 s deadline
     *    resolves live-process attempts first, so reaching 40 s
     *    means the process died/wedged mid-step → ERROR naming
     *    the surviving stage marker.
     *
     * A late STARTED report still wins over a fired watchdog
     * (applyXrayState recovers from ERROR), exactly as MASQUE's.
     */
    private fun armXrayAttempt() {
        xrayAttemptAt = System.currentTimeMillis()
        xrayAttemptAcked = false
        getSharedPreferences("ui", Context.MODE_PRIVATE).edit()
            .putLong(KEY_XRAY_ATTEMPT_AT, xrayAttemptAt).apply()
        startXrayWatchdog()
    }

    /** (Re)post the 1 s watchdog tick for the live attempt. */
    private fun startXrayWatchdog() {
        stopXrayWatchdog()
        if (xrayAttemptAt <= 0L) return
        val tick = object : Runnable {
            override fun run() {
                if (xrayWatchdogRunnable !== this) return
                // Resolved (or superseded): the attempt is over.
                if (CoreState.engine != CoreEngine.XRAY ||
                    CoreState.status != CoreState.Status.STARTING
                ) {
                    stopXrayWatchdog()
                    clearPersistedXrayAttempt()
                    return
                }
                // BOTH stages from the attempt (issue) start —
                // report stamps play no part in this arithmetic.
                val elapsed = System.currentTimeMillis() - xrayAttemptAt
                when {
                    elapsed >= 40_000L -> {
                        stopXrayWatchdog()
                        clearPersistedXrayAttempt()
                        // v1.3.2: snapshot this UID's logcat
                        // BEFORE recording the failure — a native
                        // death (the v1.3.1 trail's class) leaves
                        // its only evidence there.
                        captureXrayLogcatAsync()
                        // Name the stage the attempt died at:
                        // prefer the on-disk state marker, then
                        // the trail's last stage.
                        val trail = XrayBridge.readTrail(this@MainActivity)
                        val stage = XrayBridge.readState(this@MainActivity)?.stage
                            ?.ifEmpty { null }
                            ?: XrayBridge.lastTrailStage(trail)
                        val msg = if (stage != null) S.xrayDiedAtStage(stage)
                            else S.xrayConnectTimeout
                        pendingXrayProfile?.let { sel ->
                            XrayBridge.recordFailure(
                                this@MainActivity,
                                XrayBridge.LastFailure(
                                    profileId = sel.id,
                                    profileName = sel.name,
                                    stage = stage ?: XrayBridge.STAGE_NONE,
                                    error = msg,
                                    atMillis = System.currentTimeMillis()
                                )
                            )
                        }
                        CoreState.setError(msg)
                        showConnectError(msg)
                    }
                    elapsed >= 12_000L && !xrayAttemptAcked -> {
                        stopXrayWatchdog()
                        clearPersistedXrayAttempt()
                        captureXrayLogcatAsync()
                        val trail = XrayBridge.readTrail(this@MainActivity)
                        pendingXrayProfile?.let { sel ->
                            XrayBridge.recordFailure(
                                this@MainActivity,
                                XrayBridge.LastFailure(
                                    profileId = sel.id,
                                    profileName = sel.name,
                                    stage = XrayBridge.lastTrailStage(trail)
                                        ?: XrayBridge.TRAIL_SERVICE_START_ISSUED,
                                    error = S.xrayServiceSilent,
                                    atMillis = System.currentTimeMillis()
                                )
                            )
                        }
                        CoreState.setError(S.xrayServiceSilent)
                        showConnectError(S.xrayServiceSilent)
                    }
                    else -> handler.postDelayed(this, 1_000L)
                }
            }
        }
        xrayWatchdogRunnable = tick
        handler.postDelayed(tick, 1_000L)
    }

    private fun stopXrayWatchdog() {
        xrayWatchdogRunnable?.let { handler.removeCallbacks(it) }
        xrayWatchdogRunnable = null
    }

    /**
     * v1.3.2: snapshot this UID's logcat tail to
     * [XrayBridge.LOGCAT_FILE] on a background thread (the
     * Details "Last failure" card surfaces it). Called when an
     * Xray attempt ends abnormally — the watchdog fired, or the
     * service reported an ERROR — because a native death in the
     * :xray process (the class the v1.3.1 trail convicted)
     * prints its evidence ONLY to logcat (gomobile's "go/Seq"
     * aborts, libc tombstones), and the logd ring buffer is
     * short: capture first, diagnose later.
     */
    private fun captureXrayLogcatAsync() {
        Thread {
            runCatching { XrayBridge.captureLogcat(this) }
        }.start()
    }

    private fun clearPersistedXrayAttempt() {
        getSharedPreferences("ui", Context.MODE_PRIVATE).edit()
            .remove(KEY_XRAY_ATTEMPT_AT).apply()
    }

    /**
     * v1.3.1: after an activity recreation, recover a live Xray
     * attempt's ORIGINAL start (issue) time from prefs and
     * re-arm the tick — the restoreMasqueWatchdog pattern. Only
     * a STARTING XRAY session with a recent stamp (< 60 s)
     * counts.
     */
    private fun restoreXrayWatchdog() {
        if (xrayAttemptAt > 0L) {
            startXrayWatchdog()
            return
        }
        if (CoreState.engine != CoreEngine.XRAY ||
            CoreState.status != CoreState.Status.STARTING
        ) return
        val saved = getSharedPreferences("ui", Context.MODE_PRIVATE)
            .getLong(KEY_XRAY_ATTEMPT_AT, 0L)
        if (saved > 0L && System.currentTimeMillis() - saved < 60_000L) {
            xrayAttemptAt = saved
            // The service's STARTING report predates this
            // activity instance; treat the attempt as acked so
            // only the (issue-based) stage 2 can fire.
            xrayAttemptAcked = true
            startXrayWatchdog()
        }
    }

    private fun startVpnService() {
        if (pendingEngine == CoreEngine.MASQUE) {
            val sel = pendingMasqueProfile ?: return
            val perApp = PerAppStore.selection(this)
            val intent = Intent(this, MasqueVpnService::class.java)
                .setAction(MasqueVpnService.ACTION_START)
                .putExtra(MasqueVpnService.EXTRA_NAME, sel.name)
                .putExtra(MasqueVpnService.EXTRA_ID, sel.id)
                // v1.2 Iran mode: read HERE, in the main process —
                // the :masque process must not trust its own
                // SharedPreferences cache (same rule as per-app).
                .putExtra(MasqueVpnService.EXTRA_IRAN_MODE, FeatureStore.iranMode(this))
                // v1.7.0 custom routing, same main-process rule.
                .putExtra(
                    MasqueVpnService.EXTRA_CUSTOM_ROUTING,
                    CustomRouting.encodeToString(FeatureStore.customRouting(this))
                )
            perApp.includePackages()?.let {
                intent.putExtra(MasqueVpnService.EXTRA_INCLUDE, it.toTypedArray())
            }
            perApp.excludePackages()?.let {
                intent.putExtra(MasqueVpnService.EXTRA_EXCLUDE, it.toTypedArray())
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent)
            else startService(intent)
            return
        }
        if (pendingEngine == CoreEngine.XRAY) {
            val sel = pendingXrayProfile ?: return
            val perApp = PerAppStore.selection(this)
            val intent = Intent(this, XrayVpnService::class.java)
                .setAction(XrayVpnService.ACTION_START)
                .putExtra(XrayVpnService.EXTRA_NAME, sel.name)
                .putExtra(XrayVpnService.EXTRA_ID, sel.id)
                .putExtra(XrayVpnService.EXTRA_PROXY_ONLY, pendingProxyOnly)
            perApp.includePackages()?.let {
                intent.putExtra(XrayVpnService.EXTRA_INCLUDE, it.toTypedArray())
            }
            perApp.excludePackages()?.let {
                intent.putExtra(XrayVpnService.EXTRA_EXCLUDE, it.toTypedArray())
            }
            // v1.3.1: the start call is GUARDED and RECORDED.
            // Before v1.3.1 a throw here (or a service process
            // that died before reporting) left no trace anywhere;
            // now the trail gains service_start_issued — or the
            // failure itself, as a durable last-failure record —
            // and the watchdog is armed to settle the attempt if
            // the service never reports.
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent)
                else startService(intent)
            } catch (e: Throwable) {
                val msg = "Could not start the Xray service: ${e.message}"
                XrayBridge.appendTrail(
                    this, XrayBridge.TRAIL_SERVICE_START_FAILED, sel.id, msg
                )
                XrayBridge.recordFailure(
                    this,
                    XrayBridge.LastFailure(
                        profileId = sel.id,
                        profileName = sel.name,
                        stage = XrayBridge.TRAIL_SERVICE_START_FAILED,
                        error = msg,
                        atMillis = System.currentTimeMillis()
                    )
                )
                CoreState.setError(msg)
                showConnectError(msg)
                return
            }
            XrayBridge.appendTrail(this, XrayBridge.TRAIL_SERVICE_START_ISSUED, sel.id)
            armXrayAttempt()
            return
        }
        val intent = Intent(this, Cyber6VpnService::class.java)
            .setAction(Cyber6VpnService.ACTION_START)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent)
        else startService(intent)
    }

    private fun confirmDelete(p: Profile) {
        val dialog = CyberDialog.builder(this)
            .setTitle(S.deleteProfileTitle)
            .setMessage(p.name)
            .setPositiveButton(S.delete) { _, _ ->
                profiles.removeAll { it.id == p.id }
                // v0.9.4: if the deleted profile was its family's
                // selection, the family's first remaining profile
                // becomes the selection (persisted by normalize);
                // an emptied family simply has none.
                normalizeSelections()
                ProfileStore.save(this, profiles)
                refresh()
                toast(S.profileDeleted(p.name))
            }
            .setNegativeButton(S.cancel, null)
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(Ui.NEON)
    }

    // ---------------- backup & restore (v1.5.0) ----------------

    private fun showBackupDialog() {
        CyberDialog.showMenu(
            this, S.backupRestore, listOf(S.backupExport, S.backupImport)
        ) { which ->
            when (which) {
                0 -> exportBackup()
                1 -> importBackup()
            }
        }
    }

    /** Export via the system save flow (SAF create-document). */
    private fun exportBackup() {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/json"
            putExtra(Intent.EXTRA_TITLE, "cyber6-backup.json")
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQ_BACKUP_EXPORT)
    }

    /** Import via the system file picker (SAF open-document). */
    private fun importBackup() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/json"
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQ_BACKUP_IMPORT)
    }

    /**
     * The restore confirmation: importing REPLACES all profiles,
     * subscriptions and settings (Backup.kt documents why), so
     * nothing is applied until the user confirms here, with the
     * file's counts in front of them.
     */
    private fun confirmRestoreBackup(data: BackupData) {
        CyberDialog.builder(this)
            .setTitle(S.backupConfirmTitle)
            .setMessage(S.backupConfirmMsg(data.profiles.size, data.subscriptions.size))
            .setPositiveButton(S.backupRestoreBtn) { _, _ ->
                BackupManager.apply(this, data)
                profiles = ProfileStore.load(this)
                subscriptions = SubscriptionStore.load(this)
                normalizeSelections()
                toast(S.backupDoneMsg(data.profiles.size, data.subscriptions.size))
                // Theme / language may have been restored too —
                // the app-wide pattern for those is a recreate.
                recreate()
            }
            .setNegativeButton(S.cancel, null)
            .show()
    }

    // ---------------- import ----------------

    private fun importFromClipboard() {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip: ClipData? = cm.primaryClip
        val text = if (clip != null && clip.itemCount > 0) clip.getItemAt(0).coerceToText(this)?.toString() else null
        if (text.isNullOrBlank()) {
            toast(S.clipboardEmpty)
            return
        }
        val found = ProfileParser.parse(text)
        if (found.isNotEmpty()) {
            addImported(found)
            return
        }
        val subscriptionUrl = text.lines()
            .map { it.trim() }
            .firstOrNull {
                (it.startsWith("http://", ignoreCase = true) ||
                    it.startsWith("https://", ignoreCase = true)) &&
                    it.none(Char::isWhitespace)
            }
        if (subscriptionUrl != null) {
            showPage(0)
            showScreen(profiles = true)
            showAddSubscriptionDialog(subscriptionUrl)
        } else {
            addImported(found)
        }
    }

    private fun importFromFile() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQ_FILE)
    }

    private fun showAbout() {
        CyberDialog.builder(this)
            .setTitle(S.about)
            .setMessage(S.aboutBody)
            .setPositiveButton(S.ok, null)
            .show()
    }

    private fun showPasteDialog() {
        val input = EditText(this).apply {
            hint = S.pasteHint
            minLines = 5
            gravity = Gravity.TOP
            Ui.styleInput(this, this@MainActivity)
        }
        CyberDialog.builder(this)
            .setTitle(S.pasteDialogTitle)
            .setView(input)
            .setPositiveButton(S.importLabel) { _, _ -> addImported(ProfileParser.parse(input.text.toString())) }
            .setNegativeButton(S.cancel, null)
            .show()
    }

    // ---------------- QR import (v0.8; image source v2.4.1) ----------------

    private fun showQrImportChoices() {
        CyberDialog.showMenu(
            this,
            S.qrCode,
            listOf(S.qrScanCamera, S.qrImportImage)
        ) { which ->
            when (which) {
                0 -> ensureCameraThenScan()
                1 -> importQrFromImage()
            }
        }
    }

    private fun importQrFromImage() {
        val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQ_QR_IMAGE)
    }

    private fun ensureCameraThenScan() {
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            launchQrScanner()
        } else {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_CAMERA)
        }
    }

    private fun launchQrScanner() {
        @Suppress("DEPRECATION")
        startActivityForResult(Intent(this, QrScanActivity::class.java), REQ_QR)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_CAMERA) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                launchQrScanner()
            } else {
                toast(S.qrCameraPermission)
            }
        }
    }

    /**
     * Route scanned QR content: a share link, a .conf or a MASQUE
     * export goes through the normal profile parser; an http(s)
     * URL is offered as a subscription (V2Ray page only —
     * subscriptions live there).
     */
    private fun handleQrText(raw: String) {
        val text = raw.trim()
        val lower = text.lowercase()
        if (lower.startsWith("http://") || lower.startsWith("https://")) {
            if (currentPage == 0) {
                CyberDialog.builder(this)
                    .setTitle(S.qrAddSubTitle)
                    .setMessage("${S.qrAddSubMsg}\n\n$text")
                    .setPositiveButton(S.add) { _, _ -> showAddSubscriptionDialog(text) }
                    .setNegativeButton(S.cancel, null)
                    .show()
            } else {
                toast(S.qrUrlOnWgPage)
            }
            return
        }
        val found = ProfileParser.parse(text)
        if (found.isEmpty()) toast(S.qrNotRecognised) else addImported(found)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_VPN) {
            if (resultCode == RESULT_OK && pendingStart) {
                startVpnService()
            } else if (pendingStart) {
                toast(S.vpnPermissionDenied)
                // v1.1.1: a denied consent must also unwind the
                // MASQUE attempt's optimistic CONNECTING (nothing
                // was ever started, so nothing will report it).
                if (pendingEngine == CoreEngine.MASQUE &&
                    CoreState.engine == CoreEngine.MASQUE &&
                    CoreState.status == CoreState.Status.STARTING
                ) {
                    masqueAttemptAt = 0L
                    stopMasqueWatchdog()
                    clearPersistedMasqueAttempt()
                    CoreState.setStopped()
                }
                // v1.3.1: the same unwind for Xray — before this,
                // a denied consent left the Xray attempt's
                // optimistic CONNECTING up forever (nothing was
                // started, so nothing could ever report it). The
                // watchdog was never armed (it arms at issue), so
                // this is purely the state + trail unwind.
                if (pendingEngine == CoreEngine.XRAY &&
                    CoreState.engine == CoreEngine.XRAY &&
                    CoreState.status == CoreState.Status.STARTING
                ) {
                    pendingXrayProfile?.let { sel ->
                        XrayBridge.appendTrail(
                            this, XrayBridge.TRAIL_VPN_PERMISSION_DENIED, sel.id
                        )
                    }
                    CoreState.setStopped()
                }
            }
            pendingStart = false
            return
        }
        if (requestCode == REQ_QR && resultCode == RESULT_OK) {
            val text = data?.getStringExtra(QrScanActivity.EXTRA_TEXT) ?: return
            handleQrText(text)
            return
        }
        if (requestCode == REQ_QR_IMAGE && resultCode == RESULT_OK) {
            val uri: Uri = data?.data ?: return
            Thread {
                val result = runCatching { QrImageDecoder.decode(this, uri) }
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    result.onSuccess { text ->
                        if (text.isNullOrBlank()) toast(S.qrImageNotFound)
                        else handleQrText(text)
                    }.onFailure { error ->
                        toast(S.couldNotReadFile(error.message))
                    }
                }
            }.start()
            return
        }
        if (requestCode == REQ_FILE && resultCode == RESULT_OK) {
            val uri: Uri = data?.data ?: return
            try {
                val name = uri.lastPathSegment?.substringAfterLast('/') ?: "imported"
                val text = contentResolver.openInputStream(uri)?.bufferedReader()?.readText() ?: ""
                addImported(ProfileParser.parse(text, name))
            } catch (e: Exception) {
                toast(S.couldNotReadFile(e.message))
            }
        }
        // v1.5.0: backup export — write the encoded snapshot to
        // the document the user picked in the save flow.
        if (requestCode == REQ_BACKUP_EXPORT && resultCode == RESULT_OK) {
            val uri: Uri = data?.data ?: return
            try {
                val text = BackupJson.encode(BackupManager.build(this))
                contentResolver.openOutputStream(uri)?.use {
                    it.write(text.toByteArray(Charsets.UTF_8))
                }
                toast(S.backupExported)
            } catch (e: Exception) {
                toast(S.couldNotReadFile(e.message))
            }
            return
        }
        // v1.5.0: backup import — parse strictly, then confirm
        // (replace-all) before anything is applied.
        if (requestCode == REQ_BACKUP_IMPORT && resultCode == RESULT_OK) {
            val uri: Uri = data?.data ?: return
            try {
                val text = contentResolver.openInputStream(uri)?.bufferedReader()?.readText() ?: ""
                val parsed = BackupJson.decode(text)
                if (parsed == null) toast(S.backupInvalid) else confirmRestoreBackup(parsed)
            } catch (e: Exception) {
                toast(S.couldNotReadFile(e.message))
            }
            return
        }
    }

    private fun addImported(found: List<Profile>) {
        if (found.isEmpty()) {
            toast(S.nothingRecognised)
            return
        }
        val (fresh, duplicates) = ProfileDuplicates.partitionNew(profiles, found)
        if (fresh.isEmpty()) {
            toast(S.duplicateConfigError)
            return
        }
        // Manual imports never land in the built-in Cyber6 group
        // (its contents come only from its own update): while it
        // is the selected group they go to the manual group, and
        // the list follows them there so the import is visible
        // instead of silently hiding behind the Cyber6 filter.
        // Every manual source funnels through here — clipboard,
        // paste, file, QR (camera + image) and the WARP fetch.
        val builtInSelected = pages[0].groupFilter == BuiltInSubscription.ID
        val targetGroup = BuiltInSubscription.manualImportGroup(
            pages[0].groupFilter, subscriptions
        )
        profiles.addAll(
            BuiltInSubscription.sanitizeManualImport(fresh).map {
                if (it.badge in WG_BADGES || it.badge == MasqueProfile.BADGE)
                    it.copy(group = 0L)
                else it.copy(group = targetGroup)
            }
        )
        if (builtInSelected) pages[0].groupFilter = GROUP_MANUAL
        ProfileStore.save(this, profiles)
        syncSubscriptionCounts()
        // v0.9.4: a family that had no selection (e.g. it was empty)
        // gains its first profile as the selection; an existing
        // family selection is never stolen by an import.
        normalizeSelections()
        // v1.7.0: a MASQUE export imported from any source lands
        // on the MASQUE page, like WG/V2Ray imports land on theirs.
        showPage(
            when {
                fresh.first().badge == MasqueProfile.BADGE -> 2
                fresh.first().badge in WG_BADGES -> 1
                else -> 0
            }
        )
        // v0.9.1: land on the profiles screen so the new config is
        // immediately visible (import is also reachable from HOME
        // via the drawer / hero, where there is no list anymore).
        showScreen(profiles = true)
        refresh()
        toast(
            when {
                duplicates.isNotEmpty() ->
                    S.profilesAdded(fresh.size, fresh.joinToString { it.badge }) +
                        " — " + S.duplicateConfigsSkipped(duplicates.size)
                fresh.size == 1 ->
                    S.profileAdded(fresh.first().name, fresh.first().badge)
                else -> S.profilesAdded(fresh.size, fresh.joinToString { it.badge })
            } + if (builtInSelected) " — " + S.importedToManualGroupNote else ""
        )
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    companion object {
        // v2.1.4: lets the no-display SwitchActivity trigger a
        // smart switch without bringing the app to front.
        var instanceRef: java.lang.ref.WeakReference<MainActivity>? = null
        private const val REQ_FILE = 1001
        private const val REQ_VPN = 1002
        private const val REQ_NOTIFICATIONS = 1003
        private const val REQ_QR = 1004
        private const val REQ_CAMERA = 1005
        // v1.5.0: backup save / open flows (SAF).
        private const val REQ_BACKUP_EXPORT = 1006
        private const val REQ_BACKUP_IMPORT = 1007
        private const val REQ_QR_IMAGE = 1008
        // Group filter sentinels (v0.5): all groups / manual group.
        // A positive value is a Subscription.id. (Profile.group == 0
        // means manual, matching GROUP_MANUAL's filter semantics.)
        const val GROUP_ALL = -1L
        const val GROUP_MANUAL = -2L
        // Per-family selection prefs keys (v0.9.4), in the "ui"
        // prefs. ProfileDetailActivity writes SEL_KEY_WG /
        // SEL_KEY_V2RAY from its "Use this profile" action.
        const val EXTRA_OPEN_PROFILES_PAGE = "open_profiles_page"
        const val ACTION_EXTERNAL_TOGGLE =
            "com.cyber6.client.action.EXTERNAL_TOGGLE"
        const val SEL_KEY_V2RAY = "selected_id_v2ray"
        const val SEL_KEY_WG = "selected_id_wg"
        const val SEL_KEY_MASQUE = "selected_id_masque"
        // v1.1.2: the live MASQUE connect attempt's start time,
        // persisted so the connect watchdog survives an activity
        // recreation with its ORIGINAL start (see armMasqueAttempt).
        const val KEY_MASQUE_ATTEMPT_AT = "masque_attempt_at"
        // v1.3.1: the same persistence for the Xray connect
        // watchdog (see armXrayAttempt).
        const val KEY_XRAY_ATTEMPT_AT = "xray_attempt_at"
        // v1.3.4: the cold-start splash shows once per PROCESS
        // (companion state survives rotation/recreate; a new
        // process is a true cold start and shows it again).
        private var splashShown = false
        // v1.2 auto-scan: one Connect tap tries at most this many
        // endpoints (the best responders, fastest first), and a
        // connect-time scan phase is capped at this long before
        // it falls back to whatever responders were collected.
        const val AUTO_SCAN_MAX_ENDPOINTS = 3
        const val AUTO_SCAN_CAP_MS = AdaptiveScanPolicy.AUTO_BUDGET_MS
        // The WG Endpoint line rewrite shared with the scanner
        // screen's manual apply (same regex, same replacement:
        // group 1 keeps the line's own "Endpoint =" prefix).
        val WG_ENDPOINT_LINE = Regex("""(?im)^(\s*Endpoint\s*=).*$""")
        // Profiles-screen sort modes (v0.9.2), persisted as "sort_mode".
        const val SORT_DEFAULT = 0
        const val SORT_PING = 1
        const val SORT_NAME = 2
        /**
         * By-ping view order: measured delays first (fastest first),
         * then never-tested profiles, and failed tests (-2) LAST.
         * Equal ranks compare 0 — the sort is stable, so the stored
         * order survives inside each rank.
         */
        val PING_ORDER: Comparator<Profile> = Comparator { a, b ->
            fun rank(p: Profile) = when {
                p.lastPingMs >= 0 -> 0
                p.lastPingMs == -2 -> 2
                else -> 1 // -1: never tested
            }
            val ra = rank(a)
            val rb = rank(b)
            when {
                ra != rb -> ra - rb
                ra == 0 -> a.lastPingMs - b.lastPingMs
                else -> 0
            }
        }
        // v1.6.0: delegated to ProfileBadges (the one shared
        // classification) — the V2Ray section now includes
        // HY2/TUIC beside the four Xray-only protocols.
        val V2RAY_BADGES = ProfileBadges.V2RAY_SECTION
        val WG_BADGES = ProfileBadges.WG
    }
}
