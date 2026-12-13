package com.cyber6.client

import android.app.Activity
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Endpoint & IP scanner — launched from a WireGuard profile's detail
 * page and bound to that profile (EXTRA_PROFILE_ID). Mode is preselected
 * from the profile type (WARP profile -> WARP mode, otherwise Generic).
 * Tapping a result writes that endpoint back into the same profile.
 *
 * v0.9.6 — REAL TESTS ONLY. This screen used to run a UDP
 * reachability probe (a 148-byte initiation-shaped packet, "any
 * reply wins"). That could essentially never succeed: a real
 * WireGuard server is stealthy by design and silently drops every
 * packet that fails its cryptographic checks, so it never replies
 * to anything but a genuine handshake from the profile's own keys.
 * The scan is now performed by [ScanTester]: one throwaway core
 * holds every candidate as a WireGuard endpoint built from THIS
 * profile's own parameters, and a candidate is listed ONLY if the
 * real handshake completes and traffic flows through it (the
 * core's URL test). Results are responders only, ranked by delay,
 * appearing live; failures are counted in the progress line, never
 * listed.
 *
 * Port rules (user directives): WARP candidates are tested on
 * ports 2408 AND 500 (round-robin across range × port); Generic
 * mode keeps an endpoint's own typed ":port", bare IPs get :2408
 * (see [ScanCandidates]).
 *
 * v1.1.1: the scan starts ONLY when the user taps «Start scan»
 * (previously it auto-started on open — user directive). If a
 * refusal applies (VPN connected / core busy) it is shown in the
 * status line on open and again on tap, but nothing runs until
 * the tap. "Rescan" re-runs it.
 *
 * v0.9.7: WARP candidates are sampled round-robin across the
 * twelve built-in ranges (the /24s covering the user's 26
 * verified WARP endpoints: eight 8.* ranges + 188.114.96–99)
 * × ports {2408, 500} — 48 candidates per test, exactly 2 per
 * (range × port) combination — plus an optional custom-ranges
 * field whose content is persisted globally (see [ScanPrefs])
 * and merged into every WARP scan.
 *
 * v0.9.9: the whole page below the top bar scrolls as ONE surface
 * (user request — previously only the results list scrolled, the
 * rest of the page was pinned). All blocks live in a single
 * ScrollView; result rows are rendered into a container inside it
 * (at most 48 rows, so manual rendering is fine) and the scroll
 * offset is preserved across live re-renders.
 */
class ScannerActivity : Activity() {

    data class Result(
        val ip: String,
        val port: Int,
        val rttMs: Long,
        val scoreMs: Long = rttMs
    ) {
        val candidate: ScanCandidate get() = ScanCandidate(ip, port)
    }

    private var profileId: Long = -1L
    private var profile: Profile? = null

    private lateinit var modeGroup: RadioGroup
    private lateinit var warpRadio: RadioButton
    private lateinit var genericInput: EditText
    private lateinit var countInput: EditText
    private lateinit var customRangesInput: EditText
    private lateinit var statusText: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var progressText: TextView
    private lateinit var scanButton: Button
    private lateinit var scrollView: ScrollView
    private lateinit var resultsContainer: LinearLayout

    /** Responders only, kept sorted by delay (see ScanTester results). */
    private val results = mutableListOf<Result>()
    /** Endpoint ("ip:port") most recently applied from this screen. */
    @Volatile private var appliedEndpoint: String? = null
    private val scanning = AtomicBoolean(false)
    @Volatile private var stopRequested = false
    private val testedCount = AtomicInteger(0)
    @Volatile private var totalCount = 0

    // v1.8.0 adaptive WARP scan state. Generic mode remains one
    // explicit candidate wave; WARP mode escalates only when the
    // responder count is thin and always inside the manual budget.
    private val handler = Handler(Looper.getMainLooper())
    private var adaptiveWarp = false
    private var scanWave = 0
    private var baseCount = ScanCandidates.MAX_CANDIDATES
    private var customText = ""
    private var scanStartedAt = 0L
    private var history = ScanHistoryState()
    private val plannedCandidates = mutableSetOf<ScanCandidate>()
    private val waveOutcomes = mutableListOf<Pair<ScanCandidate, Int?>>()
    @Volatile private var timeLimitReached = false
    @Volatile private var earlyStopWave = false
    private val deadlineRunnable = Runnable {
        if (scanning.get()) {
            timeLimitReached = true
            ScanTester.cancel()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        AppSettings.applyTo(this)
        super.onCreate(savedInstanceState)
        profileId = intent.getLongExtra(EXTRA_PROFILE_ID, -1L)
        profile = ProfileStore.load(this).firstOrNull { it.id == profileId }
        buildUi()
        // v1.1.1: NO auto-scan on open (user directive) — the page
        // opens idle on the «Start scan» button. A standing refusal
        // (no profile / VPN connected / core busy) is still shown
        // up-front so the user knows before tapping.
        when {
            profile == null -> statusText.text = S.scanNoProfile
            else -> coreRefusal()?.let { statusText.text = it }
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun label(text: String, size: Float = 13f, color: Int = Ui.TEXT_SECONDARY) = TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        setPadding(dp(16), dp(8), dp(16), dp(2))
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Ui.BG) }
        // v0.8: custom top bar (drawn back arrow + title).
        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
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
            text = S.scannerTitle
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Ui.TEXT)
            setPadding(dp(6), 0, 0, 0)
        })
        root.addView(toolbar, LinearLayout.LayoutParams(-1, dp(56)))

        // v0.9.9: everything below the top bar scrolls together in
        // ONE ScrollView (previously only the results list scrolled).
        scrollView = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(Ui.BG)
        }
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scrollView.addView(content, LinearLayout.LayoutParams(-1, -2))
        root.addView(scrollView, LinearLayout.LayoutParams(-1, 0, 1f))

        val p = profile
        content.addView(label(
            if (p != null) "Profile: [${p.badge}] ${p.name}\nCurrent endpoint: ${currentEndpoint() ?: "(none)"}"
            else S.scanNoProfile,
            13f, Ui.TEXT))

        content.addView(label(S.scanModeLabel))
        modeGroup = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        warpRadio = RadioButton(this).apply { text = "WARP"; Ui.styleRadio(this) }
        val genericRadio = RadioButton(this).apply { text = "Generic WireGuard"; Ui.styleRadio(this) }
        // Programmatic RadioButtons have NO_ID (-1) for both, which made
        // RadioGroup.check()/checkedRadioButtonId meaningless in v0.1 —
        // assign real ids so the preselected mode actually takes effect.
        warpRadio.id = android.view.View.generateViewId()
        genericRadio.id = android.view.View.generateViewId()
        modeGroup.addView(warpRadio); modeGroup.addView(genericRadio)
        modeGroup.check(if (p?.badge == "WARP") warpRadio.id else genericRadio.id)
        content.addView(modeGroup, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(12), 0, dp(12), 0) })

        content.addView(label(S.scanGenericLabel))
        genericInput = EditText(this).apply {
            hint = "e.g. 203.0.113.0/24\nor 198.51.100.7\nor 198.51.100.7:51820"
            textSize = 13f; minLines = 2
            Ui.styleInput(this, this@ScannerActivity)
        }
        content.addView(genericInput, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(12), 0, dp(12), 0) })

        content.addView(label(S.scanWarpCountLabel))
        countInput = EditText(this).apply {
            setText(ScanCandidates.MAX_CANDIDATES.toString()); textSize = 14f; setSingleLine(true)
            Ui.styleInput(this, this@ScannerActivity)
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        content.addView(countInput, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(12), 0, dp(12), 0) })

        content.addView(label(S.scanWarpCustomLabel))
        customRangesInput = EditText(this).apply {
            hint = "e.g. 8.6.112.0/24\nor 203.0.113.7"
            textSize = 13f; minLines = 2
            setText(ScanPrefs.loadCustomRanges(this@ScannerActivity))
            Ui.styleInput(this, this@ScannerActivity)
        }
        content.addView(customRangesInput, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(12), 0, dp(12), 0) })

        content.addView(label(S.scanHonestNote, 11f, Ui.WARNING))

        scanButton = Button(this).apply {
            // v1.1.1: idle label is «Start scan»; it becomes Stop
            // while scanning and Rescan after a run (finishScan).
            text = S.scanStart
            Ui.stylePrimary(this, this@ScannerActivity)
            setOnClickListener { if (scanning.get()) stopScan() else startScan() }
        }
        content.addView(scanButton, LinearLayout.LayoutParams(-1, dp(52)).apply {
            setMargins(dp(16), dp(8), dp(16), dp(4))
        })

        statusText = label(S.scanIdle, 13f, Ui.TEXT)
        content.addView(statusText)

        // overall scan progress: neon bar + "tested X/Y · found Z" counter
        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            progressTintList = android.content.res.ColorStateList.valueOf(Ui.NEON)
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(Ui.CARD_BORDER)
            visibility = android.view.View.GONE
        }
        content.addView(progressBar, LinearLayout.LayoutParams(-1, dp(6)).apply {
            setMargins(dp(16), dp(6), dp(16), 0)
        })
        progressText = label(S.scanProgress(0, 0, 0), 12f, Ui.NEON).apply {
            visibility = android.view.View.GONE
        }
        content.addView(progressText)

        // v0.9.9: results are rows rendered into this container,
        // inside the page's single ScrollView (was a ListView with
        // its own independent scrolling). At most 48 rows, so
        // manual rendering is cheap.
        resultsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(6), dp(2), dp(6), dp(8))
            clipToPadding = false
        }
        content.addView(resultsContainer, LinearLayout.LayoutParams(-1, -2))

        setContentView(root)
        AppSettings.styleWindow(this, root)
    }

    /** One result row — identical look to the pre-v0.9.9 list rows. */
    private fun buildResultRow(pos: Int, r: Result): android.view.View {
        val ep = "${r.ip}:${r.port}"
        val isApplied = ep == appliedEndpoint
        val isCurrent = !isApplied && ep == currentEndpoint()
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(5), dp(10), dp(5))
        }
        val card = TextView(this).apply {
            text = "#${pos + 1}   $ep   —   ${r.scoreMs} ms" +
                when {
                    isApplied -> "   ✓ ${S.scanAppliedTag}"
                    isCurrent -> "   ● ${S.scanCurrentTag}"
                    else -> ""
                }
            textSize = 14f
            setTextColor(if (isApplied || isCurrent) Ui.NEON else Ui.TEXT)
            typeface = Typeface.MONOSPACE
            setPadding(dp(14), dp(11), dp(14), dp(11))
            background = Ui.cardBg(this@ScannerActivity, isApplied || isCurrent)
            // Tap a responder = apply it to the profile immediately.
            isClickable = true
            setOnClickListener { applyEndpoint(r) }
        }
        wrap.addView(card)
        return wrap
    }

    /**
     * Re-renders all result rows from [results] (kept sorted by
     * delay). The page's scroll offset is saved first and restored
     * after layout, so live results arriving while the user has
     * scrolled down never yank the page.
     */
    private fun renderResults() {
        if (!::resultsContainer.isInitialized) return
        val savedY = if (::scrollView.isInitialized) scrollView.scrollY else 0
        resultsContainer.removeAllViews()
        results.forEachIndexed { pos, r -> resultsContainer.addView(buildResultRow(pos, r)) }
        if (::scrollView.isInitialized && savedY != 0) {
            scrollView.post { scrollView.scrollTo(0, savedY) }
        }
    }

    // ---------------- scanning ----------------

    /** The profile's current endpoint ("ip:port") from its detail line. */
    private fun currentEndpoint(): String? =
        profile?.detail?.substringBefore("  ·  ")?.trim()?.takeIf { it.isNotEmpty() }

    private fun currentCandidate(): ScanCandidate? {
        val endpoint = currentEndpoint() ?: return null
        val colon = endpoint.lastIndexOf(':')
        if (colon <= 0) return null
        val host = endpoint.substring(0, colon).trim().removeSurrounding("[", "]")
        val port = endpoint.substring(colon + 1).trim().toIntOrNull() ?: return null
        return if (host.isNotEmpty() && port in 1..65535) ScanCandidate(host, port) else null
    }

    /** Persists the WARP custom-ranges field (global — see [ScanPrefs]). */
    private fun persistCustomRanges() {
        if (::customRangesInput.isInitialized) {
            ScanPrefs.saveCustomRanges(this, customRangesInput.text.toString())
        }
    }

    /**
     * The core-busy refusal that applies right now, or null when a
     * scan may start. The scanner runs its own throwaway test core,
     * which cannot coexist with a live VPN (libbox hosts one
     * service per process).
     */
    private fun coreRefusal(): String? = when (CoreState.status) {
        CoreState.Status.STARTED -> S.scanRefuseConnected
        CoreState.Status.STARTING, CoreState.Status.STOPPING -> S.scanCoreBusy
        else -> null
    }

    private fun startScan() {
        persistCustomRanges()
        val p = profile ?: run {
            statusText.text = S.scanNoProfile
            return
        }
        coreRefusal()?.let {
            statusText.text = it
            toast(it)
            return
        }

        adaptiveWarp = modeGroup.checkedRadioButtonId == warpRadio.id
        baseCount = countInput.text.toString().toIntOrNull()
            ?.coerceIn(1, ScanCandidates.MAX_CANDIDATES)
            ?: ScanCandidates.MAX_CANDIDATES
        customText = customRangesInput.text.toString()
        history = if (adaptiveWarp) ScanPrefs.loadWarpHistory(this) else ScanHistoryState()
        results.clear(); renderResults()
        appliedEndpoint = null
        totalCount = 0
        testedCount.set(0)
        plannedCandidates.clear()
        synchronized(waveOutcomes) { waveOutcomes.clear() }
        scanWave = 0
        stopRequested = false
        timeLimitReached = false
        earlyStopWave = false
        scanStartedAt = System.currentTimeMillis()
        scanning.set(true)
        scanButton.text = S.scanStop
        progressBar.visibility = android.view.View.VISIBLE
        progressText.visibility = android.view.View.VISIBLE
        progressBar.max = 1
        progressBar.progress = 0
        progressText.text = S.scanProgress(0, 0, 0)
        handler.removeCallbacks(deadlineRunnable)
        if (adaptiveWarp) {
            handler.postDelayed(deadlineRunnable, AdaptiveScanPolicy.MANUAL_BUDGET_MS)
            startWarpWave(1)
        } else {
            val candidates = ScanCandidates.generic(genericInput.text.toString())
            if (candidates.isEmpty()) {
                scanning.set(false)
                scanButton.text = S.scanStart
                toast("No candidates — in Generic mode, enter at least one IP or CIDR")
                return
            }
            startCandidateWave(candidates, wave = 1)
        }
    }

    private fun startWarpWave(wave: Int) {
        scanWave = wave
        val pinned = listOfNotNull(currentCandidate()) + history.pinned()
        val candidates = ScanCandidates.warpWave(
            wave = wave,
            count = AdaptiveScanPolicy.manualWaveCount(baseCount, wave),
            customText = customText,
            exclude = plannedCandidates,
            pinned = pinned,
            responders = results.map { it.candidate },
            history = history
        )
        if (candidates.isEmpty()) {
            finishScan(null)
            return
        }
        startCandidateWave(candidates, wave)
    }

    private fun startCandidateWave(candidates: List<ScanCandidate>, wave: Int) {
        val p = profile ?: run {
            finishScan(S.scanNoProfile)
            return
        }
        scanWave = wave
        plannedCandidates.addAll(candidates)
        totalCount += candidates.size
        synchronized(waveOutcomes) { waveOutcomes.clear() }
        earlyStopWave = false
        progressBar.max = totalCount.coerceAtLeast(1)
        progressBar.progress = testedCount.get()
        statusText.text = if (adaptiveWarp) {
            S.scanWave(wave, testedCount.get(), totalCount, results.size)
        } else {
            "Testing ${candidates.size} endpoints with this profile's keys…"
        }
        progressText.text = if (adaptiveWarp) {
            S.scanWave(wave, testedCount.get(), totalCount, results.size)
        } else {
            S.scanProgress(testedCount.get(), totalCount, results.size)
        }

        ScanTester.scan(
            context = this,
            badge = p.badge,
            raw = p.raw,
            candidates = candidates,
            timeoutMs = if (adaptiveWarp) {
                AdaptiveScanPolicy.wireGuardTimeoutMs(wave, auto = false)
            } else {
                ScanTester.TIMEOUT_MS
            },
            poolSize = if (adaptiveWarp) 8 else 4,
            onResult = { cand, outcome ->
                val measured = outcome is ScanOutcome.Delay || outcome is ScanOutcome.Failed
                if (measured) {
                    testedCount.incrementAndGet()
                    synchronized(waveOutcomes) {
                        waveOutcomes.add(
                            cand to (outcome as? ScanOutcome.Delay)?.ms
                        )
                    }
                }
                runOnUiThread {
                    if (outcome is ScanOutcome.Delay &&
                        results.none { it.candidate == cand }
                    ) {
                        results.add(Result(cand.ip, cand.port, outcome.ms.toLong()))
                        results.sortBy { it.scoreMs }
                        renderResults()
                        if (adaptiveWarp &&
                            results.size >= AdaptiveScanPolicy.MANUAL_EARLY_STOP_RESPONDERS &&
                            !earlyStopWave
                        ) {
                            earlyStopWave = true
                            ScanTester.cancel()
                        }
                    }
                    progressBar.progress = testedCount.get()
                    progressText.text = if (adaptiveWarp) {
                        S.scanWave(scanWave, testedCount.get(), totalCount, results.size)
                    } else {
                        S.scanProgress(testedCount.get(), totalCount, results.size)
                    }
                }
            },
            onDone = { startError ->
                runOnUiThread { onWaveDone(startError) }
            }
        )
    }

    private fun onWaveDone(startError: String?) {
        if (!scanning.get()) return
        if (adaptiveWarp) {
            val outcomes = synchronized(waveOutcomes) { waveOutcomes.toList() }
            if (outcomes.isNotEmpty()) {
                history = ScanHistory.record(history, outcomes)
                ScanPrefs.saveWarpHistory(this, history)
            }
        }
        if (startError != null || stopRequested || !adaptiveWarp) {
            finishScan(startError)
            return
        }
        val elapsed = System.currentTimeMillis() - scanStartedAt
        when {
            AdaptiveScanPolicy.shouldRunNextWave(
                wave = scanWave,
                responders = results.size,
                elapsedMs = elapsed,
                budgetMs = AdaptiveScanPolicy.MANUAL_BUDGET_MS
            ) -> startWarpWave(scanWave + 1)
            AdaptiveScanPolicy.shouldRetest(
                responders = results.size,
                elapsedMs = elapsed,
                budgetMs = AdaptiveScanPolicy.MANUAL_BUDGET_MS
            ) -> startRetest()
            else -> finishScan(null)
        }
    }

    private fun startRetest() {
        val p = profile ?: run {
            finishScan(null)
            return
        }
        val top = results.sortedBy { it.scoreMs }.take(5)
        if (top.isEmpty()) {
            finishScan(null)
            return
        }
        statusText.text = S.scanRetesting
        progressText.text = S.scanRetesting
        val outcomes = mutableListOf<Pair<ScanCandidate, Int?>>()
        ScanTester.scan(
            context = this,
            badge = p.badge,
            raw = p.raw,
            candidates = top.map { it.candidate },
            timeoutMs = AdaptiveScanPolicy.wireGuardTimeoutMs(1, auto = false),
            poolSize = 8,
            onResult = { cand, outcome ->
                if (outcome is ScanOutcome.Delay || outcome is ScanOutcome.Failed) {
                    synchronized(outcomes) {
                        outcomes.add(cand to (outcome as? ScanOutcome.Delay)?.ms)
                    }
                }
            },
            onDone = {
                runOnUiThread {
                    if (!scanning.get()) return@runOnUiThread
                    val measured = synchronized(outcomes) { outcomes.toList() }
                    if (measured.isNotEmpty() && !stopRequested) {
                        val byCandidate = measured.toMap()
                        for (i in results.indices) {
                            val result = results[i]
                            if (result.candidate in byCandidate) {
                                results[i] = result.copy(
                                    scoreMs = AdaptiveScanPolicy.retestScore(
                                        result.rttMs.toInt(),
                                        byCandidate[result.candidate]
                                    ).toLong()
                                )
                            }
                        }
                        results.sortBy { it.scoreMs }
                        renderResults()
                        history = ScanHistory.recordRetest(history, measured)
                        ScanPrefs.saveWarpHistory(this, history)
                    }
                    finishScan(null)
                }
            }
        )
    }

    private fun stopScan() {
        stopRequested = true
        ScanTester.cancel()
    }

    private fun finishScan(startError: String?) {
        if (!scanning.getAndSet(false)) return
        // v1.8.1: a completed manual WARP scan also satisfies the
        // profile's 24-hour auto-scan refresh. A user-stopped or
        // failed-to-start scan does not.
        if (startError == null && !stopRequested && adaptiveWarp &&
            profile?.badge == "WARP"
        ) {
            ScanPrefs.saveLastScanAt(this, "WARP", profileId)
        }
        handler.removeCallbacks(deadlineRunnable)
        scanButton.text = S.scanRescan
        val tested = testedCount.get()
        statusText.text = when {
            startError != null -> startError
            stopRequested ->
                "Stopped. ${S.scanProgress(tested, totalCount, results.size)}"
            timeLimitReached && results.isNotEmpty() ->
                "${S.scanTimeLimit} ${S.scanDone(tested, results.size)}"
            timeLimitReached ->
                "${S.scanTimeLimit} ${S.scanNoneFound(tested)}"
            results.isNotEmpty() -> S.scanDone(tested, results.size)
            else -> S.scanNoneFound(tested)
        }
        progressBar.max = totalCount.coerceAtLeast(1)
        progressBar.progress = tested
        progressText.text = S.scanProgress(tested, totalCount, results.size)
    }

    // ---------------- apply ----------------

    /**
     * Tap-to-apply: writes [r]'s endpoint into the bound profile's
     * .conf (the same write-back the pre-v0.9.6 Apply button used)
     * and marks the row as applied.
     */
    private fun applyEndpoint(r: Result) {
        val p = profile ?: return
        val newEndpoint = "${r.ip}:${r.port}"
        val newRaw = if (Regex("(?im)^\\s*Endpoint\\s*=.*$").containsMatchIn(p.raw)) {
            p.raw.replace(Regex("(?im)^(\\s*Endpoint\\s*=).*$"), "$1 $newEndpoint")
        } else p.raw
        val suffix = p.detail.substringAfter("  ·  ", "").let { if (it.isEmpty()) "" else "  ·  $it" }
        val updated = p.copy(raw = newRaw, detail = newEndpoint + suffix)
        val all = ProfileStore.load(this).map { if (it.id == p.id) updated else it }
        ProfileStore.save(this, all)
        profile = updated
        appliedEndpoint = newEndpoint
        renderResults()
        toast(S.scanAppliedMsg(newEndpoint, p.name))
        statusText.text = S.scanAppliedMsg(newEndpoint, p.name)
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    override fun onPause() {
        // Catch custom-range edits even if the user leaves without scanning.
        persistCustomRanges()
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacks(deadlineRunnable)
        if (scanning.get()) ScanTester.cancel()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_PROFILE_ID = "profile_id"
    }
}

/**
 * Scanner-screen persistence (v0.9.7): the WARP custom-ranges field
 * is stored GLOBALLY (its own "scanner" SharedPreferences file),
 * not per profile — the extra ranges describe the user's network /
 * known WARP space, not any one profile's keys, so the same extras
 * should greet every profile's WARP scan.
 */
object ScanPrefs {
    private const val PREFS = "scanner"
    private const val KEY_CUSTOM_RANGES = "warp_custom_ranges"
    // v1.1.2: the MASQUE scanner's own custom-ranges field, same
    // global-persistence contract as the WARP one.
    private const val KEY_MASQUE_CUSTOM_RANGES = "masque_custom_ranges"
    private const val KEY_WARP_HISTORY = "warp_scan_history_v1"
    private const val KEY_MASQUE_HISTORY = "masque_scan_history_v1"
    // v1.8.1: last completed endpoint scan per profile. The
    // connect-time auto-scan refreshes at most once per 24 hours
    // for that profile; inside the window it connects directly
    // and scans only if the direct attempt fails.
    private const val KEY_LAST_SCAN_PREFIX = "last_endpoint_scan_"

    fun loadCustomRanges(ctx: android.content.Context): String =
        ctx.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
            .getString(KEY_CUSTOM_RANGES, "") ?: ""

    fun saveCustomRanges(ctx: android.content.Context, value: String) {
        ctx.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
            .edit().putString(KEY_CUSTOM_RANGES, value).apply()
    }

    fun loadMasqueCustomRanges(ctx: android.content.Context): String =
        ctx.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
            .getString(KEY_MASQUE_CUSTOM_RANGES, "") ?: ""

    fun saveMasqueCustomRanges(ctx: android.content.Context, value: String) {
        ctx.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
            .edit().putString(KEY_MASQUE_CUSTOM_RANGES, value).apply()
    }

    fun loadWarpHistory(ctx: android.content.Context): ScanHistoryState =
        ScanHistory.decode(
            ctx.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
                .getString(KEY_WARP_HISTORY, null)
        )

    fun saveWarpHistory(ctx: android.content.Context, state: ScanHistoryState) {
        ctx.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
            .edit().putString(KEY_WARP_HISTORY, ScanHistory.encode(state)).apply()
    }

    fun loadMasqueHistory(ctx: android.content.Context): ScanHistoryState =
        ScanHistory.decode(
            ctx.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
                .getString(KEY_MASQUE_HISTORY, null)
        )

    fun saveMasqueHistory(ctx: android.content.Context, state: ScanHistoryState) {
        ctx.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
            .edit().putString(KEY_MASQUE_HISTORY, ScanHistory.encode(state)).apply()
    }

    fun loadLastScanAt(
        ctx: android.content.Context,
        badge: String,
        profileId: Long
    ): Long = ctx.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
        .getLong(KEY_LAST_SCAN_PREFIX + badge + "_" + profileId, 0L)

    fun saveLastScanAt(
        ctx: android.content.Context,
        badge: String,
        profileId: Long,
        atMillis: Long = System.currentTimeMillis()
    ) {
        if (profileId < 0L) return
        ctx.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
            .edit()
            .putLong(KEY_LAST_SCAN_PREFIX + badge + "_" + profileId, atMillis)
            .apply()
    }
}
