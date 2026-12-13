package com.cyber6.client

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * MASQUE endpoint scanner (v1.1) — launched from a MASQUE
 * profile's detail page and bound to that profile
 * (EXTRA_PROFILE_ID), in the same spirit as the WireGuard
 * scanner: candidates are tested with a REAL protocol test and
 * tapping a responder writes it back into the same profile.
 *
 * The test is a real MASQUE handshake: masquelib's Probe runs
 * the full TLS + CONNECT-IP exchange against the candidate IP
 * with THIS profile's own credentials, and a candidate is
 * listed only when Cloudflare answers HTTP 200. Probes run in
 * the `:masque` process (MasqueFetchService); results stream
 * back live, responders only, ranked by delay.
 *
 * Candidates (v1.1.2 — RANGE-BASED, the WireGuard scanner's
 * model; see [ScanCandidates.masque] and core/MASQUE.md §9):
 * 48 ip:port candidates sampled strict round-robin across
 * (range × port) — the built-in ranges 162.159.198.0/24 +
 * 162.159.199.0/24 (the /24s the user's 42-endpoint evidence
 * set reduces to) × the 7 observed MASQUE ports (443, 500,
 * 1701, 4443, 4500, 8095, 8443) — with the profile's current
 * endpoint pinned first. A custom-ranges field (persisted via
 * [ScanPrefs], masque key) replaces the built-ins when filled;
 * a typed ip:port entry is honoured on its stated port. The
 * candidate count is shown on screen ("Candidates: N") and the
 * progress line reads "tested X/48 · found Y", like the WG
 * scanner. (v1.1.1's fixed set — stored fields + anycast pair +
 * DNS answers — is superseded: the user's evidence showed
 * dozens of healthy endpoints across both /24s and 7 ports,
 * which a fixed list can never cover.)
 *
 * Like the WG scanner, the scan is REFUSED while any VPN is
 * connected: probe sockets are unprotected and would measure
 * through the live tunnel instead of the direct path.
 *
 * v1.1.1: the scan starts ONLY when the user taps «Start scan»
 * (previously it auto-started on open — user directive).
 */
class MasqueScannerActivity : Activity() {

    private var profileId: Long = -1L
    // v3.0.4: Endpoint and SNI scans are separate pages (like
    // Windows), selected by EXTRA_MODE at launch.
    private var pageMode: String = MODE_ENDPOINT
    private var profile: Profile? = null
    private var info: MasqueProfile.Info? = null

    private lateinit var statusText: TextView
    private lateinit var candidatesText: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var progressText: TextView
    private lateinit var scanButton: Button
    private lateinit var sniScanButton: Button
    private var sniMode = false
    private lateinit var resultsContainer: LinearLayout
    private lateinit var headerText: TextView
    private lateinit var customRangesInput: EditText

    /** Responders only: "ip:port" -> confirmed score ms. */
    private val responders = LinkedHashMap<String, Int>()
    private val firstDelays = LinkedHashMap<String, Int>()
    @Volatile private var appliedEndpoint: String? = null
    private val scanning = AtomicBoolean(false)
    private var testedCount = 0
    private var totalCount = 0

    // v1.8.0 adaptive wave state.
    private val handler = Handler(Looper.getMainLooper())
    private var scanWave = 0
    private var scanStartedAt = 0L
    private var customText = ""
    private var history = ScanHistoryState()
    private val plannedCandidates = mutableSetOf<ScanCandidate>()
    private val waveOutcomes = mutableListOf<Pair<ScanCandidate, Int?>>()
    private val retestOutcomes = mutableListOf<Pair<ScanCandidate, Int?>>()
    private var activeRequestId = 0L
    private var nextRequestId = System.currentTimeMillis()
    private var retesting = false
    private var stopRequested = false
    private var timeLimitReached = false
    private var earlyStopWave = false
    private val deadlineRunnable = Runnable {
        if (scanning.get()) {
            timeLimitReached = true
            cancelProbe()
            handler.postDelayed({
                if (scanning.get() && timeLimitReached) finishScan()
            }, 1_000L)
        }
    }

    private var receiver: BroadcastReceiver? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        AppSettings.applyTo(this)
        super.onCreate(savedInstanceState)
        profileId = intent.getLongExtra(EXTRA_PROFILE_ID, -1L)
        pageMode = intent.getStringExtra(EXTRA_MODE) ?: MODE_ENDPOINT
        sniMode = pageMode == MODE_SNI
        profile = ProfileStore.load(this).firstOrNull { it.id == profileId }
        info = profile?.let { MasqueProfile.parse(it.raw) }
        buildUi()
        registerReceiver()
        // v1.1.1: NO auto-scan on open (user directive) — the page
        // opens idle on the «Start scan» button. A standing refusal
        // is still shown up-front so the user knows before tapping.
        when {
            profile == null || info == null -> statusText.text = S.scanNoProfile
            CoreState.isActive -> statusText.text = S.scanRefuseConnected
            else -> Unit
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        if (scanning.get()) cancelProbe()
        receiver?.let { runCatching { unregisterReceiver(it) } }
        receiver = null
        super.onDestroy()
    }

    override fun onPause() {
        // Same persistence points as the WG scanner: scan start
        // and onPause.
        if (::customRangesInput.isInitialized) {
            ScanPrefs.saveMasqueCustomRanges(this, customRangesInput.text.toString())
        }
        super.onPause()
    }

    private fun dp(v: Int) = Ui.dp(this, v)

    private fun label(text: String, size: Float = 13f, color: Int = Ui.TEXT_SECONDARY) =
        TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(color)
            setPadding(dp(16), dp(8), dp(16), dp(2))
        }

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
            text = if (pageMode == MODE_SNI) S.sniScannerTitle
                else S.scannerTitle
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Ui.TEXT)
            setPadding(dp(6), 0, 0, 0)
        })
        root.addView(toolbar, LinearLayout.LayoutParams(-1, dp(56)))

        val scrollView = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(Ui.BG)
        }
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scrollView.addView(content, LinearLayout.LayoutParams(-1, -2))
        root.addView(scrollView, LinearLayout.LayoutParams(-1, 0, 1f))

        headerText = label("", 13f, Ui.TEXT)
        content.addView(headerText)
        content.addView(label(S.masqueScanHonestNote, 11f, Ui.WARNING))

        // v1.1.2: custom ranges — the WG scanner's UX/persistence
        // pattern (ScanPrefs, masque-prefixed key). Non-empty
        // content REPLACES the built-in 162.159.198–199 ranges.
        if (pageMode != MODE_SNI) {
            content.addView(label(S.masqueCustomRangesLabel))
        }
        customRangesInput = EditText(this).apply {
            hint = "e.g. 162.159.198.0/24\nor 203.0.113.7\nor 203.0.113.7:8443"
            textSize = 13f; minLines = 2
            setText(ScanPrefs.loadMasqueCustomRanges(this@MasqueScannerActivity))
            Ui.styleInput(this, this@MasqueScannerActivity)
        }
        if (pageMode != MODE_SNI) {
            content.addView(customRangesInput, LinearLayout.LayoutParams(-1, -2).apply {
                setMargins(dp(12), 0, dp(12), 0)
            })
        }

        scanButton = Button(this).apply {
            // v1.1.1: idle label is «Start scan» (manual start);
            // onProbeDone switches it to Rescan.
            text = S.scanEndpoints
            Ui.stylePrimary(this, this@MasqueScannerActivity)
            setOnClickListener { if (scanning.get()) stopScan() else startScan() }
        }
        if (pageMode != MODE_SNI) {
            content.addView(scanButton, LinearLayout.LayoutParams(-1, dp(52)).apply {
                setMargins(dp(16), dp(8), dp(16), dp(4))
            })
        }
        sniScanButton = Button(this).apply {
            text = S.sniScanStart
            Ui.stylePrimary(this, this@MasqueScannerActivity)
            setOnClickListener { if (scanning.get()) stopScan() else startSniScan() }
        }
        if (pageMode == MODE_SNI) {
            content.addView(sniScanButton, LinearLayout.LayoutParams(-1, dp(52)).apply {
                setMargins(dp(16), dp(8), dp(16), dp(4))
            })
        }

        statusText = label(S.scanIdle, 13f, Ui.TEXT)
        content.addView(statusText)
        // v1.1.1 (Fix 3): the candidate count, shown once a scan
        // builds its set — the tested universe stays transparent.
        candidatesText = label("", 12f, Ui.NEON).apply { visibility = View.GONE }
        content.addView(candidatesText)
        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            progressTintList = android.content.res.ColorStateList.valueOf(Ui.NEON)
            progressBackgroundTintList =
                android.content.res.ColorStateList.valueOf(Ui.CARD_BORDER)
            visibility = View.GONE
        }
        content.addView(progressBar, LinearLayout.LayoutParams(-1, dp(6)).apply {
            setMargins(dp(16), dp(6), dp(16), 0)
        })
        progressText = label("", 12f, Ui.NEON).apply { visibility = View.GONE }
        content.addView(progressText)

        resultsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(6), dp(2), dp(6), dp(8))
            clipToPadding = false
        }
        content.addView(resultsContainer, LinearLayout.LayoutParams(-1, -2))

        setContentView(root)
        AppSettings.styleWindow(this, root)
        refreshHeader()
    }

    private fun refreshHeader() {
        val p = profile
        val i = info
        headerText.text = when {
            p == null || i == null -> S.scanNoProfile
            else -> "Profile: [MASQUE] ${p.name}\n" +
                "Transport: ${if (i.isH2) "H2 (HTTP/2 · TCP ${i.activePort})" else "H3 (QUIC · UDP ${i.activePort})"}\n" +
                "Current endpoint: ${i.activeEndpointPort}" +
                if (pageMode == MODE_SNI) "\nCurrent SNI: ${i.effectiveSni}" else ""
        }
    }

    // ---------------- scan orchestration ----------------

    private fun registerReceiver() {
        val r = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val requestId = intent.getLongExtra(MasqueFetchService.EXTRA_REQUEST_ID, 0L)
                if (requestId != activeRequestId) return
                when (intent.action) {
                    MasqueBridge.ACTION_PROBE_PROGRESS -> {
                        val ip = intent.getStringExtra("ip") ?: return
                        val ms = intent.getIntExtra("ms", -1)
                        onProbeResult(ip, ms)
                    }
                    MasqueBridge.ACTION_PROBE_DONE -> onProbeDone()
                }
            }
        }
        receiver = r
        val filter = IntentFilter().apply {
            addAction(MasqueBridge.ACTION_PROBE_PROGRESS)
            addAction(MasqueBridge.ACTION_PROBE_DONE)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(r, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(r, filter)
        }
    }

    private fun startScan() {
        sniMode = false
        val p = profile
        val i = info
        if (p == null || i == null) {
            statusText.text = S.scanNoProfile
            return
        }
        if (CoreState.isActive) {
            // Probe sockets are unprotected — with a tunnel up they
            // would measure through it. Same refusal as the WG scanner.
            statusText.text = S.scanRefuseConnected
            return
        }
        if (!scanning.compareAndSet(false, true)) return
        responders.clear()
        firstDelays.clear()
        resultsContainer.removeAllViews()
        testedCount = 0
        totalCount = 0
        scanWave = 0
        plannedCandidates.clear()
        waveOutcomes.clear()
        retestOutcomes.clear()
        retesting = false
        stopRequested = false
        timeLimitReached = false
        earlyStopWave = false
        scanStartedAt = System.currentTimeMillis()
        customText = customRangesInput.text.toString()
        ScanPrefs.saveMasqueCustomRanges(this, customText)
        history = ScanPrefs.loadMasqueHistory(this)
        scanButton.text = S.scanStop
        progressBar.visibility = View.VISIBLE
        progressBar.progress = 0
        progressText.visibility = View.VISIBLE
        progressText.text = S.scanProgress(0, 0, 0)
        handler.removeCallbacks(deadlineRunnable)
        handler.postDelayed(deadlineRunnable, AdaptiveScanPolicy.MANUAL_BUDGET_MS)
        startWave(1)
    }

    private fun startSniScan() {
        val p = profile ?: return
        val i = info ?: return
        sniMode = true
        responders.clear(); firstDelays.clear()
        appliedEndpoint = null
        testedCount = 0
        val snis = (listOf(i.effectiveSni) + MasqueProfile.SNI_CANDIDATES).distinct()
        totalCount = snis.size
        scanning.set(true)
        stopRequested = false; timeLimitReached = false; retesting = false
        scanButton.text = S.scanStop
        sniScanButton.text = S.scanStop
        progressBar.visibility = View.VISIBLE
        progressText.visibility = View.VISIBLE
        progressBar.max = totalCount; progressBar.progress = 0
        statusText.text = S.scanProgress(0, totalCount, 0)
        renderResults()
        activeRequestId = ++nextRequestId
        val req = JSONObject()
            .put("profile", p.raw)
            .put("requestId", activeRequestId)
            .put("timeoutSec", 6)
            .put("poolSize", 4)
            .put("sniMode", true)
            .put("endpoint", i.activeEndpointPort)
            .put("candidates", JSONArray(snis))
        try {
            File(filesDir, MasqueBridge.PROBE_REQUEST_FILE).writeText(req.toString())
        } catch (e: Exception) {
            statusText.text = S.masqueScanFailed(e.message ?: "io")
            finishScan(keepStatus = true)
            return
        }
        startService(
            Intent(this, MasqueFetchService::class.java)
                .setAction(MasqueFetchService.ACTION_PROBE)
        )
    }

    private fun startWave(wave: Int) {
        val i = info ?: run {
            finishScan()
            return
        }
        scanWave = wave
        retesting = false
        earlyStopWave = false
        waveOutcomes.clear()
        val pinned = listOf(ScanCandidate(i.activeEndpoint, i.activePort)) + history.pinned()
        val candidates = ScanCandidates.masqueWave(
            wave = wave,
            count = AdaptiveScanPolicy.manualWaveCount(ScanCandidates.MAX_CANDIDATES, wave),
            customText = customText,
            exclude = plannedCandidates,
            pinned = pinned,
            responders = responders.keys.mapNotNull { endpointCandidate(it) },
            history = history
        )
        if (candidates.isEmpty()) {
            finishScan()
            return
        }
        plannedCandidates.addAll(candidates)
        totalCount += candidates.size
        candidatesText.text = S.scanCandidates(totalCount)
        candidatesText.visibility = View.VISIBLE
        statusText.text = S.scanWave(wave, testedCount, totalCount, responders.size)
        progressText.text = S.scanWave(wave, testedCount, totalCount, responders.size)
        progressBar.max = totalCount.coerceAtLeast(1)
        progressBar.progress = testedCount
        sendProbe(
            candidates,
            AdaptiveScanPolicy.masqueTimeoutSec(wave, auto = false)
        )
    }

    private fun startRetest() {
        val top = responders.entries.sortedBy { it.value }.take(5)
        if (top.isEmpty()) {
            finishScan()
            return
        }
        retesting = true
        retestOutcomes.clear()
        statusText.text = S.scanRetesting
        progressText.text = S.scanRetesting
        sendProbe(
            top.mapNotNull { endpointCandidate(it.key) },
            AdaptiveScanPolicy.masqueTimeoutSec(1, auto = false)
        )
    }

    private fun sendProbe(candidates: List<ScanCandidate>, timeoutSec: Int) {
        val p = profile ?: run {
            finishScan()
            return
        }
        val endpoints = candidates.map { MasqueProfile.formatEndpointPort(it.ip, it.port) }
        activeRequestId = ++nextRequestId
        val req = JSONObject()
            .put("profile", p.raw)
            .put("requestId", activeRequestId)
            .put("timeoutSec", timeoutSec)
            .put("poolSize", 8)
            .put("candidates", JSONArray(endpoints))
        try {
            File(filesDir, MasqueBridge.PROBE_REQUEST_FILE).writeText(req.toString())
        } catch (e: Exception) {
            statusText.text = S.masqueScanFailed(e.message ?: "io")
            finishScan(keepStatus = true)
            return
        }
        startService(
            Intent(this, MasqueFetchService::class.java)
                .setAction(MasqueFetchService.ACTION_PROBE)
        )
    }

    private fun cancelProbe() {
        if (activeRequestId == 0L) return
        startService(
            Intent(this, MasqueFetchService::class.java)
                .setAction(MasqueFetchService.ACTION_PROBE_CANCEL)
                .putExtra(MasqueFetchService.EXTRA_REQUEST_ID, activeRequestId)
        )
    }

    private fun stopScan() {
        stopRequested = true
        cancelProbe()
        finishScan()
    }

    private fun endpointCandidate(endpoint: String): ScanCandidate? {
        val (ip, port) = splitEndpoint(endpoint)
        val actualPort = port ?: info?.activePort ?: return null
        return ScanCandidate(ip, actualPort)
    }

    /** [endpoint] is the full "ip:port" candidate string. */
    private fun onProbeResult(endpoint: String, ms: Int) {
        if (!scanning.get()) return
        if (sniMode) {
            testedCount++
            if (ms >= 0 && endpoint !in responders) {
                responders[endpoint] = ms; firstDelays[endpoint] = ms
            }
            progressBar.max = totalCount.coerceAtLeast(1)
            progressBar.progress = testedCount
            progressText.text = S.scanProgress(testedCount, totalCount, responders.size)
            statusText.text = S.scanProgress(testedCount, totalCount, responders.size)
            renderResults()
            return
        }
        val candidate = endpointCandidate(endpoint)
        if (retesting) {
            if (candidate != null) {
                retestOutcomes.add(candidate to ms.takeIf { it >= 0 })
            }
            return
        }
        testedCount++
        if (candidate != null) {
            waveOutcomes.add(candidate to ms.takeIf { it >= 0 })
        }
        if (ms >= 0 && endpoint !in responders) {
            responders[endpoint] = ms
            firstDelays[endpoint] = ms
            if (responders.size >= AdaptiveScanPolicy.MANUAL_EARLY_STOP_RESPONDERS &&
                !earlyStopWave
            ) {
                earlyStopWave = true
                cancelProbe()
            }
        }
        progressBar.max = totalCount.coerceAtLeast(1)
        progressBar.progress = testedCount
        progressText.text = S.scanWave(scanWave, testedCount, totalCount, responders.size)
        statusText.text = S.scanWave(scanWave, testedCount, totalCount, responders.size)
        renderResults()
    }

    private fun onProbeDone() {
        if (!scanning.get()) return
        if (sniMode) { finishScan(); return }
        if (retesting) {
            if (retestOutcomes.isNotEmpty() && !stopRequested) {
                val byCandidate = retestOutcomes.toMap()
                responders.keys.toList().forEach { endpoint ->
                    val candidate = endpointCandidate(endpoint)
                    val first = firstDelays[endpoint]
                    if (candidate != null && first != null && candidate in byCandidate) {
                        responders[endpoint] = AdaptiveScanPolicy.retestScore(
                            first,
                            byCandidate[candidate]
                        )
                    }
                }
                history = ScanHistory.recordRetest(history, retestOutcomes)
                ScanPrefs.saveMasqueHistory(this, history)
                renderResults()
            }
            finishScan()
            return
        }

        if (waveOutcomes.isNotEmpty()) {
            history = ScanHistory.record(history, waveOutcomes)
            ScanPrefs.saveMasqueHistory(this, history)
        }
        if (stopRequested || timeLimitReached) {
            finishScan()
            return
        }
        val elapsed = System.currentTimeMillis() - scanStartedAt
        when {
            AdaptiveScanPolicy.shouldRunNextWave(
                wave = scanWave,
                responders = responders.size,
                elapsedMs = elapsed,
                budgetMs = AdaptiveScanPolicy.MANUAL_BUDGET_MS
            ) -> startWave(scanWave + 1)
            AdaptiveScanPolicy.shouldRetest(
                responders = responders.size,
                elapsedMs = elapsed,
                budgetMs = AdaptiveScanPolicy.MANUAL_BUDGET_MS
            ) -> startRetest()
            else -> finishScan()
        }
    }

    private fun finishScan(keepStatus: Boolean = false) {
        if (!scanning.getAndSet(false)) return
        // v1.8.1: a completed manual MASQUE scan also satisfies
        // the profile's 24-hour auto-scan refresh; a user-stopped
        // scan does not.
        if (!stopRequested && !sniMode) {
            ScanPrefs.saveLastScanAt(this, "MASQUE", profileId)
        }
        handler.removeCallbacks(deadlineRunnable)
        scanButton.text = S.scanRescan
        sniScanButton.text = S.sniScanStart
        progressBar.visibility = View.GONE
        progressText.visibility = View.GONE
        if (!keepStatus) {
            statusText.text = when {
                stopRequested ->
                    "Stopped. ${S.scanProgress(testedCount, totalCount, responders.size)}"
                timeLimitReached && responders.isNotEmpty() ->
                    "${S.scanTimeLimit} ${S.masqueScanDone(testedCount, responders.size)}"
                timeLimitReached ->
                    "${S.scanTimeLimit} ${S.masqueScanNoneFound(testedCount)}"
                responders.isNotEmpty() -> S.masqueScanDone(testedCount, responders.size)
                else -> S.masqueScanNoneFound(testedCount)
            }
        }
        renderResults()
    }

    // ---------------- results ----------------

    private fun renderResults() {
        resultsContainer.removeAllViews()
        val sorted = responders.entries.sortedBy { it.value }
        for ((endpoint, ms) in sorted) {
            resultsContainer.addView(buildResultRow(endpoint, ms))
        }
    }

    private fun buildResultRow(endpoint: String, ms: Int): View {
        val isApplied = endpoint == appliedEndpoint
        val isCurrent = !isApplied && endpoint == if (sniMode) info?.effectiveSni else info?.activeEndpointPort
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(5), dp(10), dp(5))
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = Ui.cardBgState(this@MasqueScannerActivity, isApplied || isCurrent)
            isClickable = true
            setOnClickListener { if (sniMode) applySni(endpoint) else applyEndpoint(endpoint) }
        }
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(TextView(this).apply {
            text = endpoint
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Ui.TEXT)
            typeface = Typeface.MONOSPACE
        })
        texts.addView(TextView(this).apply {
            text = when {
                isApplied -> S.scanAppliedTag
                isCurrent -> S.scanCurrentTag
                else -> ""
            }
            textSize = 11.5f
            setTextColor(Ui.NEON)
            visibility = if (isApplied || isCurrent) View.VISIBLE else View.GONE
        })
        card.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
        card.addView(TextView(this).apply {
            text = "$ms ms"
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Ui.pingColor(ms))
        })
        wrap.addView(card)
        return wrap
    }

    /**
     * Split a result endpoint ("ip:port" / "[v6]:port" / bare ip)
     * into ip + port (null port = keep the profile's stored one).
     */
    private fun splitEndpoint(ep: String): Pair<String, Int?> {
        if (ep.startsWith("[")) {
            val close = ep.indexOf(']')
            if (close > 0) {
                return ep.substring(1, close) to
                    ep.substring(close + 1).removePrefix(":").toIntOrNull()
            }
        }
        val idx = ep.lastIndexOf(':')
        if (idx > 0 && ep.indexOf(':') == idx) {
            ep.substring(idx + 1).toIntOrNull()?.let { return ep.substring(0, idx) to it }
        }
        return ep to null
    }

    /** Write the winning ip:port into this profile's transport endpoint. */
    private fun applyEndpoint(endpoint: String) {
        val p = profile ?: return
        val list = ProfileStore.load(this)
        val idx = list.indexOfFirst { it.id == p.id }
        if (idx < 0) return
        val (ip, port) = splitEndpoint(endpoint)
        val newRaw = MasqueProfile.withEndpoint(list[idx].raw, ip, port)
        val newInfo = MasqueProfile.parse(newRaw)
        list[idx] = list[idx].copy(
            raw = newRaw,
            detail = newInfo?.let { MasqueProfile.detailLine(it) } ?: list[idx].detail
        )
        ProfileStore.save(this, list)
        profile = list[idx]
        info = newInfo
        appliedEndpoint = endpoint
        refreshHeader()
        renderResults()
        Toast.makeText(this, S.scanAppliedMsg(endpoint, p.name), Toast.LENGTH_LONG).show()
    }

    private fun applySni(sni: String) {
        val p = profile ?: return
        val list = ProfileStore.load(this)
        val idx = list.indexOfFirst { it.id == p.id }
        if (idx < 0) return
        val newRaw = MasqueProfile.withSni(
            list[idx].raw,
            if (sni == MasqueProfile.DEFAULT_SNI) "" else sni
        )
        list[idx] = list[idx].copy(raw = newRaw)
        ProfileStore.save(this, list)
        profile = list[idx]
        info = MasqueProfile.parse(newRaw)
        appliedEndpoint = sni
        refreshHeader()
        renderResults()
        Toast.makeText(this, S.scanAppliedMsg(sni, p.name), Toast.LENGTH_LONG).show()
    }

    companion object {
        const val EXTRA_PROFILE_ID = "profile_id"
        const val EXTRA_MODE = "scan_mode"
        const val MODE_ENDPOINT = "endpoint"
        const val MODE_SNI = "sni"
    }
}
