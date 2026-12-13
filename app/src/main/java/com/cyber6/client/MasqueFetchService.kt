package com.cyber6.client

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.util.Log
import masque.masquelib.Masquelib
import org.json.JSONObject
import java.io.File

/**
 * Cyber6 v1.1 — MASQUE registration fetches and endpoint probes.
 *
 * Runs in the `:masque` process (same process as
 * [MasqueVpnService]) because both need the masquelib Go runtime,
 * which the main process must never load (core/MASQUE.md §5).
 * The UI drives it with intents and collects results through
 * [MasqueBridge] files + broadcasts — the XrayPingService
 * pattern from v1.0:
 *
 *  - ACTION_FETCH (extra EXTRA_TRANSPORT = "h3"/"h2"): runs one
 *    anonymous MASQUE registration in masquelib and writes the
 *    profile JSON (or the real error) to the fetch-result file,
 *    then broadcasts ACTION_FETCH_DONE.
 *  - ACTION_PROBE: reads the probe-request file
 *    ({"profile": <raw>, "candidates": ["ip:port", …],
 *    "timeoutSec": n}) written by MasqueScannerActivity, runs
 *    masquelib's real handshake probe per candidate on a small
 *    worker pool (each probe is an independent TLS + CONNECT-IP
 *    exchange with its own transports — safe to overlap, and 48
 *    sequential handshakes would take minutes), writes the
 *    results file (keyed by the "ip:port" candidate string) and
 *    broadcasts ACTION_PROBE_DONE. Probes need no socket
 *    protection (v1.1.3: there is no protect hook anywhere in
 *    the MASQUE path — the VPN service excludes the app's own
 *    UID from its TUN instead): the scanner refuses to run
 *    while any VPN is up, so probe sockets correctly take the
 *    direct path.
 */
class MasqueFetchService : Service() {

    companion object {
        private const val TAG = "MasqueFetchService"
        const val ACTION_FETCH = "com.cyber6.client.action.MASQUE_FETCH"
        const val ACTION_PROBE = "com.cyber6.client.action.MASQUE_PROBE"
        const val ACTION_PROBE_CANCEL = "com.cyber6.client.action.MASQUE_PROBE_CANCEL"
        const val EXTRA_TRANSPORT = "transport"
        const val EXTRA_REQUEST_ID = "request_id"

        // Adaptive waves can supersede/cancel a probe run. Native
        // calls already in flight cannot be interrupted, but their
        // late results are suppressed by request ID.
        @Volatile private var activeProbeId: Long = 0L
        @Volatile private var cancelledProbeId: Long = 0L
    }

    @Volatile private var loadError: String? = null

    override fun onCreate() {
        super.onCreate()
        try {
            EngineProcess.loadMasqueRuntime()
        } catch (e: Throwable) {
            loadError = "MASQUE engine failed to load: ${e.message}"
            Log.e(TAG, "runtime load failed", e)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_FETCH -> {
                val transport = intent.getStringExtra(EXTRA_TRANSPORT) ?: MasqueProfile.TRANSPORT_H3
                Thread { runFetch(transport, startId) }.start()
            }
            ACTION_PROBE -> {
                Thread { runProbe(startId) }.start()
            }
            ACTION_PROBE_CANCEL -> {
                val requestId = intent.getLongExtra(EXTRA_REQUEST_ID, 0L)
                if (requestId != 0L && requestId == activeProbeId) {
                    cancelledProbeId = requestId
                    sendBroadcast(
                        Intent(MasqueBridge.ACTION_PROBE_DONE).setPackage(packageName)
                            .putExtra(EXTRA_REQUEST_ID, requestId)
                    )
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun runFetch(transport: String, startId: Int) {
        val result = JSONObject()
        try {
            loadError?.let { throw IllegalStateException(it) }
            val profileJson = Masquelib.register(transport)
            result.put("ok", true).put("profile", profileJson)
        } catch (e: Exception) {
            Log.w(TAG, "fetch failed: ${e.message}")
            result.put("ok", false).put("error", e.message ?: e.javaClass.simpleName)
        }
        runCatching {
            File(filesDir, MasqueBridge.FETCH_RESULT_FILE).writeText(result.toString())
        }
        sendBroadcast(
            Intent(MasqueBridge.ACTION_FETCH_DONE).setPackage(packageName)
        )
        stopSelf(startId)
    }

    private fun runProbe(startId: Int) {
        val results = JSONObject()
        var requestId = 0L
        try {
            loadError?.let { throw IllegalStateException(it) }
            val reqFile = File(filesDir, MasqueBridge.PROBE_REQUEST_FILE)
            val req = JSONObject(reqFile.readText())
            requestId = req.optLong("requestId", 0L)
            activeProbeId = requestId
            if (cancelledProbeId == requestId) cancelledProbeId = 0L
            val profileRaw = req.getString("profile")
            val timeoutSec = req.optInt("timeoutSec", 6).coerceIn(1, 15)
            val poolSize = req.optInt("poolSize", 4).coerceIn(1, 12)
            val candidates = req.getJSONArray("candidates")
            val endpoints = (0 until candidates.length()).map { candidates.getString(it) }
            val sniMode = req.optBoolean("sniMode", false)
            val probeEndpoint = req.optString("endpoint", "")
            // Each masquelib Probe builds its own TLS config and
            // transports, so concurrent probes do not share mutable
            // state. Adaptive waves request a wider pool; queued
            // probes check cancellation before starting.
            val pool = java.util.concurrent.Executors.newFixedThreadPool(poolSize)
            try {
                val futures = endpoints.map { endpoint ->
                    pool.submit(java.lang.Runnable {
                        if (requestId != activeProbeId || requestId == cancelledProbeId) {
                            return@Runnable
                        }
                        val ms = try {
                            if (sniMode) {
                                Masquelib.probe(
                                    MasqueProfile.withSni(profileRaw, endpoint),
                                    probeEndpoint, timeoutSec.toLong()
                                ).toInt()
                            } else {
                                Masquelib.probe(profileRaw, endpoint, timeoutSec.toLong()).toInt()
                            }
                        } catch (e: Exception) {
                            Log.w(TAG, "probe $endpoint failed: ${e.message}")
                            -1
                        }
                        if (requestId != activeProbeId || requestId == cancelledProbeId) {
                            return@Runnable
                        }
                        synchronized(results) { results.put(endpoint, ms) }
                        sendBroadcast(
                            Intent(MasqueBridge.ACTION_PROBE_PROGRESS).setPackage(packageName)
                                .putExtra(EXTRA_REQUEST_ID, requestId)
                                .putExtra("ip", endpoint).putExtra("ms", ms)
                        )
                    })
                }
                futures.forEach { runCatching { it.get() } }
            } finally {
                pool.shutdown()
            }
        } catch (e: Exception) {
            Log.w(TAG, "probe run failed: ${e.message}")
        }
        if (requestId == activeProbeId && requestId != cancelledProbeId) {
            runCatching {
                File(filesDir, MasqueBridge.PROBE_RESULT_FILE).writeText(results.toString())
            }
            sendBroadcast(
                Intent(MasqueBridge.ACTION_PROBE_DONE).setPackage(packageName)
                    .putExtra(EXTRA_REQUEST_ID, requestId)
            )
        }
        stopSelf(startId)
    }
}
