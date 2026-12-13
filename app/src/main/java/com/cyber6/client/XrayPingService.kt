package com.cyber6.client

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.util.Log
import libXray.LibXray
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Cyber6 v1.0 — REAL ping for Xray-engine profiles, serviced from
 * the `:xray` process (the only place libXray may be loaded — see
 * XrayVpnService's class doc for the one-Go-runtime rule).
 *
 * The main process writes a request file (XrayBridge
 * .PING_REQUEST_FILE): {"timeout": s, "url": ..., "items":
 * [{"id": <profile id>, "xrayJson": <outbounds-only config>}]} and
 * starts this service. The batch runs here through libXray's
 * `pingBatch` — which measures a real HTTP round trip THROUGH each
 * outbound (the same generate_204 semantics as the sing-box URL
 * test) — in chunks of at most 5 configs (the library's hard
 * limit), and the results land in XrayBridge.PING_RESULT_FILE:
 * {"results": [{"id":…, "success":…, "delay":…, "error":…}]},
 * followed by an ACTION_PING_DONE broadcast.
 *
 * v1.5.1:
 *  - the request's timeout is in SECONDS (libXray's unit — the
 *    coordinator now sends 2; the old 4000 was read by the core
 *    as 4000 seconds and made batches effectively endless);
 *  - after EVERY chunk the result file is rewritten (atomically)
 *    with all results so far and ACTION_PING_PARTIAL is
 *    broadcast, so the UI fills progressively, wave by wave;
 *  - the coordinator's cancel flag (XrayBridge.PING_CANCEL_FILE)
 *    is checked between chunks: a cancelled batch is abandoned
 *    instead of grinding through every remaining wave unseen.
 *    A chunk already inside pingBatch cannot be interrupted,
 *    but the 2-second probe timeout bounds it.
 *
 * pingBatch refuses to run while a managed Xray instance is up
 * (the library enforces an isolated process state for probes);
 * the top-level error is then written as every item's error, and
 * the UI reports it honestly. No socket protect is registered
 * here: a standalone probe runs with NO tunnel up (the UI only
 * offers it while disconnected), so outbound sockets take the
 * physical route directly.
 */
class XrayPingService : Service() {

    companion object {
        private const val TAG = "XrayPingService"
        const val ACTION_PING = "com.cyber6.client.action.XRAY_PING"
        private const val CHUNK = 5
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        // v1.1: load the Xray runtime in the EngineProcess order
        // BEFORE any libXray class is touched (core/MASQUE.md §5 —
        // the shared go.Seq in the dex is libbox's; without the
        // explicit libgojni load + Seq rebind, the first libXray
        // call in this process hits UnsatisfiedLinkError).
        runCatching { EngineProcess.loadXrayRuntime() }
            .onFailure { Log.e(TAG, "runtime load failed", it) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Thread {
            try {
                runBatch()
            } catch (e: Exception) {
                Log.e(TAG, "ping batch crashed", e)
                runCatching { writeFailureForAll(e.message ?: "Xray ping failed") }
            } finally {
                runCatching {
                    sendBroadcast(
                        Intent(XrayBridge.ACTION_PING_DONE).setPackage(packageName)
                    )
                }
                stopSelf()
            }
        }.start()
        return START_NOT_STICKY
    }

    private fun runBatch() {
        val requestFile = File(filesDir, XrayBridge.PING_REQUEST_FILE)
        val request = JSONObject(requestFile.readText())
        // SECONDS (libXray's unit), not milliseconds — see doc.
        val timeout = request.optInt("timeout", XrayPing.TIMEOUT_SEC)
        val url = request.optString("url", "https://www.gstatic.com/generate_204")
        val items = request.optJSONArray("items") ?: JSONArray()
        val cancelFile = File(filesDir, XrayBridge.PING_CANCEL_FILE)

        val results = JSONArray()
        var index = 0
        while (index < items.length()) {
            // v1.5.1: abandon a cancelled batch between waves.
            if (cancelFile.exists()) {
                Log.i(TAG, "ping batch abandoned at item $index/${items.length()} (cancelled)")
                break
            }
            val chunk = JSONArray()
            val chunkIds = mutableListOf<Long>()
            while (chunk.length() < CHUNK && index < items.length()) {
                val item = items.getJSONObject(index)
                chunk.put(
                    JSONObject()
                        .put("xrayJson", item.getString("xrayJson"))
                        .put("outboundTag", XrayConfigBuilder.PROXY_TAG)
                )
                chunkIds.add(item.getLong("id"))
                index++
            }
            val payload = JSONObject()
                .put("configs", chunk)
                .put("timeout", timeout)
                .put("url", url)
            val response = JSONObject(invokeRaw("pingBatch", payload))
            if (!response.optBoolean("success", false)) {
                // Top-level failure (e.g. a managed instance is
                // running): every item in this chunk gets the
                // library's own error text.
                val error = response.optString("error").ifBlank { "pingBatch failed" }
                for (id in chunkIds) {
                    results.put(result(id, false, 0, error))
                }
            } else {
                val data = response.optJSONObject("data")
                val arr = data?.optJSONArray("results") ?: JSONArray()
                for (i in chunkIds.indices) {
                    val r = arr.optJSONObject(i)
                    if (r == null) {
                        results.put(result(chunkIds[i], false, 0, "missing result from pingBatch"))
                    } else {
                        results.put(
                            result(
                                chunkIds[i],
                                r.optBoolean("success", false),
                                r.optLong("delay", 0),
                                r.optString("error", "")
                            )
                        )
                    }
                }
            }
            // v1.5.1: publish this wave before starting the next —
            // the coordinator reports the new rows at once.
            writeResults(results)
            runCatching {
                sendBroadcast(
                    Intent(XrayBridge.ACTION_PING_PARTIAL).setPackage(packageName)
                )
            }
        }
        writeResults(results)
    }

    /**
     * Write the result file atomically (tmp + rename): the main
     * process reads it on every partial broadcast, and a torn
     * read must never be possible mid-write.
     */
    private fun writeResults(results: JSONArray) {
        val target = File(filesDir, XrayBridge.PING_RESULT_FILE)
        val text = JSONObject().put("results", results).toString()
        val tmp = File(filesDir, XrayBridge.PING_RESULT_FILE + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(target)) {
            target.writeText(text)
            runCatching { tmp.delete() }
        }
    }

    private fun writeFailureForAll(message: String) {
        val request = JSONObject(File(filesDir, XrayBridge.PING_REQUEST_FILE).readText())
        val items = request.optJSONArray("items") ?: JSONArray()
        val results = JSONArray()
        for (i in 0 until items.length()) {
            results.put(result(items.getJSONObject(i).getLong("id"), false, 0, message))
        }
        writeResults(results)
    }

    private fun result(id: Long, success: Boolean, delay: Long, error: String): JSONObject =
        JSONObject()
            .put("id", id)
            .put("success", success)
            .put("delay", delay)
            .put("error", error)

    private fun invokeRaw(method: String, payload: JSONObject): String {
        val request = JSONObject()
            .put("apiVersion", 3)
            .put("method", method)
            .put("payload", payload)
        return LibXray.invoke(request.toString())
    }
}
