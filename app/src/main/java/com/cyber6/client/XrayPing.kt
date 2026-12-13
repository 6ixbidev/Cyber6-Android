package com.cyber6.client

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Cyber6 v1.0 — main-process coordinator for Xray-engine ping
 * tests. Mirrors [PingTester]'s contract (testAll / cancel /
 * isRunning, [PingOutcome] results) but the measurement itself
 * happens in the `:xray` process (XrayPingService + libXray
 * pingBatch): this object writes the request file, starts the
 * service, and reports results as the service publishes them.
 *
 * v1.5.1 — the slow-ping fix, three parts:
 *
 *  - **The timeout unit bug (the headline).** libXray's
 *    pingBatch timeout is in SECONDS (nodep/measure.go: "timeout
 *    means how long the http request will be cancelled … in
 *    units of seconds"; the library's own test passes 1). The
 *    v1.0–v1.5.0 coordinator sent 4000 — a millisecond value in
 *    a seconds field — so every dead/slow probe could hang a
 *    wave for up to ~66 minutes, and a long subscription list
 *    made the batch effectively endless. [TIMEOUT_SEC] is 2:
 *    a node slower than 2 s is recorded failed, honestly.
 *  - **Progressive delivery.** The service rewrites the result
 *    file and broadcasts [XrayBridge.ACTION_PING_PARTIAL] after
 *    EVERY wave (libXray's hard cap is 5 configs per pingBatch
 *    call, and the library holds its core mutex for the whole
 *    call, so waves are 5-wide and serial — the cap is hit, not
 *    hidden). A [PingResultLedger] keeps reporting exactly-once
 *    across the overlapping partial snapshots.
 *  - **Real cancellation.** [cancel] finishes the coordinator
 *    run IMMEDIATELY (the unmeasured remainder is reported
 *    Skipped, the receiver is unregistered, isRunning clears)
 *    and drops [XrayBridge.PING_CANCEL_FILE], which the service
 *    checks between waves so it abandons the batch instead of
 *    grinding through it unseen. A wave already inside libXray
 *    cannot be interrupted, but it is now bounded by the
 *    2-second probe timeout. This is also what un-wedges
 *    Bug 3: Connect cancels a running ping and proceeds instead
 *    of refusing for as long as the batch would have run.
 */
object XrayPing {
    private const val TAG = "XrayPing"
    const val TEST_LINK = "https://www.gstatic.com/generate_204"

    /** Per-probe timeout in SECONDS — libXray's unit (see doc). */
    const val TIMEOUT_SEC = 2

    private data class ParsedResult(
        val id: Long,
        val success: Boolean,
        val delay: Long,
        val error: String
    )

    private class ActiveRun(
        val allTargets: List<Profile>,
        val onResult: (Profile, PingOutcome) -> Unit,
        val onDone: () -> Unit
    ) {
        val byId: Map<Long, Profile> = allTargets.associateBy { it.id }
        val ledger = PingResultLedger()

        /** Profiles actually handed to the service (set once
         * conversion finishes; empty until then). */
        @Volatile var servicePending: List<Profile> = emptyList()
        @Volatile var receiver: BroadcastReceiver? = null
        @Volatile var finished: Boolean = false
    }

    private val running = AtomicBoolean(false)
    @Volatile private var cancelled = false
    @Volatile private var activeRun: ActiveRun? = null

    val isRunning: Boolean get() = running.get()

    /**
     * Stop the current run NOW (see class doc): the coordinator
     * side finishes synchronously; the service side abandons
     * the batch at the next wave boundary via the cancel flag.
     */
    fun cancel(context: Context) {
        cancelled = true
        val appCtx = context.applicationContext
        runCatching {
            File(appCtx.filesDir, XrayBridge.PING_CANCEL_FILE)
                .writeText(System.currentTimeMillis().toString())
        }
        val run = activeRun ?: return
        val candidates =
            if (run.servicePending.isNotEmpty()) run.servicePending else run.allTargets
        reportRemaining(run, candidates) { PingOutcome.Skipped("Ping test stopped") }
        finish(run, appCtx)
    }

    fun testAll(
        context: Context,
        targets: List<Profile>,
        onResult: (Profile, PingOutcome) -> Unit,
        onDone: () -> Unit
    ) {
        if (!running.compareAndSet(false, true)) {
            targets.forEach { onResult(it, PingOutcome.Skipped("Another ping test is already running")) }
            onDone()
            return
        }
        cancelled = false
        val appCtx = context.applicationContext
        // A cancel flag belongs to the run that dropped it; a
        // stale one must never abort a fresh batch. (A cancel of
        // THIS run lands after this point and is honoured.)
        runCatching { File(appCtx.filesDir, XrayBridge.PING_CANCEL_FILE).delete() }
        val run = ActiveRun(targets, onResult, onDone)
        activeRun = run
        Thread {
            try {
                // Convert first: profiles the Xray converter rejects
                // report their conversion error without involving the
                // service at all.
                val items = JSONArray()
                val pending = mutableListOf<Profile>()
                for (p in targets) {
                    if (run.finished) return@Thread
                    when (val r = XrayConfigBuilder.buildPingConfig(
                        p.badge, p.raw, p.tlsFragment
                    )) {
                        is XrayConfigBuilder.BuildResult.Err ->
                            reportOutcome(run, p, PingOutcome.Failed(r.message))
                        is XrayConfigBuilder.BuildResult.Ok -> {
                            items.put(JSONObject().put("id", p.id).put("xrayJson", r.json))
                            pending.add(p)
                        }
                    }
                }
                run.servicePending = pending
                if (run.finished) return@Thread
                if (pending.isEmpty() || cancelled) {
                    // Every target must be reported exactly once or the
                    // caller's counters never complete: on cancel, the
                    // unmeasured remainder is a skip, not a disappearance.
                    if (cancelled) {
                        reportRemaining(run, pending) { PingOutcome.Skipped("Ping test stopped") }
                    }
                    finish(run, appCtx)
                    return@Thread
                }
                val receiver = object : BroadcastReceiver() {
                    override fun onReceive(ctx: Context, intent: Intent) {
                        handleBroadcast(run, appCtx, intent.action)
                    }
                }
                run.receiver = receiver
                if (run.finished) return@Thread
                val filter = IntentFilter().apply {
                    addAction(XrayBridge.ACTION_PING_PARTIAL)
                    addAction(XrayBridge.ACTION_PING_DONE)
                }
                if (Build.VERSION.SDK_INT >= 33) {
                    appCtx.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
                } else {
                    @Suppress("DEPRECATION")
                    appCtx.registerReceiver(receiver, filter)
                }
                // Watchdog: a last-resort net (waves of 5, each
                // bounded by TIMEOUT_SEC of probing plus a spin-up
                // allowance — see PingWaves). Normal completion is
                // the DONE broadcast; if it never arrives, fail the
                // run honestly instead of spinning forever.
                val watchdogMs = PingWaves.watchdogMs(pending.size, TIMEOUT_SEC)
                Handler(Looper.getMainLooper()).postDelayed({
                    if (activeRun === run && !run.finished) {
                        Log.w(TAG, "ping watchdog fired after ${watchdogMs}ms")
                        reportRemaining(run, run.servicePending) {
                            if (cancelled) PingOutcome.Skipped("Ping test stopped")
                            else PingOutcome.Failed("Xray ping timed out")
                        }
                        finish(run, appCtx)
                    }
                }, watchdogMs)
                if (run.finished) return@Thread
                try {
                    val request = JSONObject()
                        .put("timeout", TIMEOUT_SEC)
                        .put("url", TEST_LINK)
                        .put("items", items)
                    File(appCtx.filesDir, XrayBridge.PING_REQUEST_FILE).writeText(request.toString())
                    appCtx.startService(
                        Intent(appCtx, XrayPingService::class.java)
                            .setAction(XrayPingService.ACTION_PING)
                    )
                } catch (e: Exception) {
                    Log.e(TAG, "starting Xray ping service failed", e)
                    reportRemaining(run, pending) {
                        if (cancelled) PingOutcome.Skipped("Ping test stopped")
                        else PingOutcome.Failed("Xray ping failed: ${e.message}")
                    }
                    finish(run, appCtx)
                }
            } catch (e: Exception) {
                Log.e(TAG, "ping run failed", e)
                if (!run.finished) {
                    reportRemaining(run, targets) {
                        if (cancelled) PingOutcome.Skipped("Ping test stopped")
                        else PingOutcome.Failed("Xray ping failed: ${e.message}")
                    }
                    finish(run, appCtx)
                }
            }
        }.start()
    }

    // ---------- result reporting (exactly-once via the ledger) ----------

    private fun reportOutcome(run: ActiveRun, p: Profile, outcome: PingOutcome) {
        if (run.ledger.drain(listOf(p.id)).isNotEmpty()) {
            run.onResult(p, outcome)
        }
    }

    private fun reportParsed(run: ActiveRun, parsed: List<ParsedResult>) {
        val byId = parsed.associateBy { it.id }
        val fresh = run.ledger.drain(parsed.map { it.id })
        for (id in fresh) {
            val p = run.byId[id] ?: continue
            val r = byId[id] ?: continue
            val outcome = when {
                cancelled -> PingOutcome.Skipped("Ping test stopped")
                r.success -> PingOutcome.Delay(r.delay.toInt())
                else -> PingOutcome.Failed(r.error.ifBlank { "Xray ping failed" })
            }
            run.onResult(p, outcome)
        }
    }

    private fun reportRemaining(
        run: ActiveRun,
        candidates: List<Profile>,
        outcomeFor: (Profile) -> PingOutcome
    ) {
        val remainingIds = run.ledger.remaining(candidates.map { it.id })
        if (remainingIds.isEmpty()) return
        val fresh = run.ledger.drain(remainingIds)
        val byId = candidates.associateBy { it.id }
        for (id in fresh) {
            val p = byId[id] ?: continue
            run.onResult(p, outcomeFor(p))
        }
    }

    // ---------- service broadcasts ----------

    private fun handleBroadcast(run: ActiveRun, appCtx: Context, action: String?) {
        if (activeRun !== run || run.finished) return
        val parsed = parseResultsFile(appCtx)
        if (parsed == null) {
            // A torn read of a partial snapshot is unremarkable
            // (the next broadcast carries a fuller file); only a
            // DONE with nothing readable is a failed run.
            if (action == XrayBridge.ACTION_PING_DONE) {
                reportRemaining(run, run.servicePending) {
                    if (cancelled) PingOutcome.Skipped("Ping test stopped")
                    else PingOutcome.Failed("Xray ping failed: unreadable result file")
                }
                finish(run, appCtx)
            }
            return
        }
        reportParsed(run, parsed)
        if (action == XrayBridge.ACTION_PING_DONE) {
            reportRemaining(run, run.servicePending) {
                if (cancelled) PingOutcome.Skipped("Ping test stopped")
                else PingOutcome.Failed("Xray ping returned no result")
            }
            finish(run, appCtx)
        }
    }

    private fun parseResultsFile(appCtx: Context): List<ParsedResult>? {
        return try {
            val results = JSONObject(
                File(appCtx.filesDir, XrayBridge.PING_RESULT_FILE).readText()
            ).optJSONArray("results") ?: return null
            val out = ArrayList<ParsedResult>(results.length())
            for (i in 0 until results.length()) {
                val r = results.getJSONObject(i)
                out.add(
                    ParsedResult(
                        id = r.getLong("id"),
                        success = r.optBoolean("success", false),
                        delay = r.optLong("delay", 0),
                        error = r.optString("error", "")
                    )
                )
            }
            out
        } catch (e: Exception) {
            null
        }
    }

    private fun finish(run: ActiveRun, ctx: Context) {
        synchronized(run) {
            if (run.finished) return
            run.finished = true
        }
        if (activeRun === run) activeRun = null
        run.receiver?.let { runCatching { ctx.unregisterReceiver(it) } }
        run.receiver = null
        running.set(false)
        run.onDone()
    }
}
