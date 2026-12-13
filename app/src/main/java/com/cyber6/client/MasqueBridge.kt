package com.cyber6.client

import android.content.Context
import android.content.Intent
import org.json.JSONObject
import java.io.File

/**
 * Cyber6 v1.1 — the bridge between the main process and the
 * `:masque` process (MASQUE engine), modelled exactly on
 * [XrayBridge]: masquelib embeds its own Go runtime and the
 * one-runtime-per-process rule (core/MASQUE.md §5) keeps it out
 * of the main process, so the two sides coordinate through:
 *
 *  - a STATE FILE (filesDir/masque-state.json) written on every
 *    transition by the :masque side + a package-scoped broadcast
 *    mirroring it for live updates (v1.1.3: the state carries a
 *    stage marker per connect step, written synchronously with
 *    fsync so a native death mid-step leaves the marker behind),
 *  - a LAST-FAILURE FILE (filesDir/masque-last-failure.json,
 *    v1.1.3) recording the most recent failed attempt's stage +
 *    error durably — never overwritten by later transitions,
 *  - a STATS FILE (filesDir/masque-stats.json) the VPN service
 *    rewrites ~1/s while connected with the core's TUN byte
 *    counters (the main process's TrafficMonitor polls it),
 *  - FETCH / PROBE request+result files for the import sheet's
 *    registration calls and the endpoint scanner's handshake
 *    probes (both run in MasqueFetchService, :masque process),
 *    with completion broadcasts.
 *
 * Nothing in this file touches any core's classes, so it is safe
 * to load in both processes.
 */
object MasqueBridge {

    const val ACTION_STATE = "com.cyber6.client.action.MASQUE_STATE"
    const val ACTION_FETCH_DONE = "com.cyber6.client.action.MASQUE_FETCH_DONE"
    const val ACTION_PROBE_DONE = "com.cyber6.client.action.MASQUE_PROBE_DONE"
    const val ACTION_PROBE_PROGRESS = "com.cyber6.client.action.MASQUE_PROBE_PROGRESS"

    const val STATE_FILE = "masque-state.json"
    const val STATS_FILE = "masque-stats.json"
    const val FETCH_RESULT_FILE = "masque-fetch-result.json"
    const val PROBE_REQUEST_FILE = "masque-probe-request.json"
    const val PROBE_RESULT_FILE = "masque-probe-result.json"
    const val FAILURE_FILE = "masque-last-failure.json"
    // v1.9.7: session log (service stages + system-VPN check),
    // read by the hero LOG card in the main process.
    const val LOG_FILE = "masque-session.log"

    fun clearLog(ctx: Context) {
        runCatching { File(ctx.filesDir, LOG_FILE).writeText("") }
    }

    fun appendLog(ctx: Context, line: String) {
        runCatching {
            val stamp = java.text.SimpleDateFormat(
                "HH:mm:ss", java.util.Locale.US
            ).format(java.util.Date())
            File(ctx.filesDir, LOG_FILE).appendText("$stamp $line\n")
        }
    }

    fun readLogLines(ctx: Context): List<String> = runCatching {
        File(ctx.filesDir, LOG_FILE).readLines().filter { it.isNotBlank() }
    }.getOrDefault(emptyList())

    // Status values (the MasqueVpnService lifecycle, mirroring
    // CoreState's names so the UI mapping is one-to-one).
    const val ST_STARTING = "starting"
    const val ST_STARTED = "started"
    const val ST_STOPPING = "stopping"
    const val ST_STOPPED = "stopped"
    const val ST_ERROR = "error"

    // v1.1.3: STAGE MARKERS — the connect attempt's progress
    // through MasqueVpnService, written SYNCHRONOUSLY (write +
    // fsync) to the state file at each step. If the :masque
    // process dies natively mid-step, the last marker survives
    // and the main process can name the exact step the attempt
    // died at ("MASQUE died at stage: go_start_called") instead
    // of guessing from symptoms — the v1.1/v1.1.1/v1.1.2 failure
    // reports were all symptom archaeology for lack of this.
    const val STAGE_NONE = ""
    const val STAGE_SERVICE_STARTED = "service_started"
    const val STAGE_TUN_ESTABLISHED = "tun_established"
    const val STAGE_GO_START_CALLED = "go_start_called"
    const val STAGE_GO_START_RETURNED = "go_start_returned"
    const val STAGE_TUNNEL_UP = "tunnel_up"

    data class State(
        val status: String,
        val profileName: String = "",
        val profileId: Long = -1L,
        val error: String? = null,
        val startedAtMillis: Long = 0L,
        // v1.1.1: when this report was WRITTEN (stamped inside
        // report()). The main process's connect watchdog uses it
        // to tell a FRESH sign of life for the current attempt
        // from a stale state file left by an earlier session.
        val reportedAtMillis: Long = 0L,
        // v1.1.3: the attempt's stage marker (STAGE_* above) —
        // the last step the :masque side provably reached.
        val stage: String = STAGE_NONE
    )

    // Serialises state/failure file writes: the service's worker,
    // its deadline thread and markStage can race, and a torn file
    // would read as "no state" — the exact silence this bridge
    // exists to prevent.
    private val fileLock = Any()

    /**
     * Synchronous, durable write: the bytes are fsync'd before
     * returning, so a marker written by a process that dies a
     * millisecond later is still on disk for the main process.
     */
    private fun writeSync(file: File, text: String) {
        java.io.FileOutputStream(file).use { fos ->
            fos.write(text.toByteArray(Charsets.UTF_8))
            fos.fd.sync()
        }
    }

    /** Pure encode (JVM-tested in MasqueTestMain). */
    fun encodeState(state: State, reportedAt: Long): String = JSONObject()
        .put("status", state.status)
        .put("name", state.profileName)
        .put("id", state.profileId)
        .put("error", state.error ?: "")
        .put("startedAt", state.startedAtMillis)
        .put("reportedAt", reportedAt)
        .put("stage", state.stage)
        .toString()

    /** Pure decode (JVM-tested in MasqueTestMain). */
    fun decodeState(text: String): State? = try {
        val j = JSONObject(text)
        State(
            status = j.optString("status", ST_STOPPED),
            profileName = j.optString("name", ""),
            profileId = j.optLong("id", -1L),
            error = j.optString("error", "").ifBlank { null },
            startedAtMillis = j.optLong("startedAt", 0L),
            reportedAtMillis = j.optLong("reportedAt", 0L),
            stage = j.optString("stage", STAGE_NONE)
        )
    } catch (e: Exception) {
        null
    }

    /** Called from the :masque process on every transition. */
    fun report(ctx: Context, state: State) {
        val reportedAt = System.currentTimeMillis()
        synchronized(fileLock) {
            runCatching {
                writeSync(File(ctx.filesDir, STATE_FILE), encodeState(state, reportedAt))
            }
            // v1.1.3: an ERROR report also lands in the durable
            // last-failure record, which later state transitions
            // (and later attempts) never overwrite — the Details
            // page reads it long after the state file moved on.
            if (state.status == ST_ERROR) {
                runCatching {
                    writeSync(
                        File(ctx.filesDir, FAILURE_FILE),
                        encodeFailure(
                            LastFailure(
                                profileId = state.profileId,
                                profileName = state.profileName,
                                stage = state.stage,
                                error = state.error ?: "",
                                atMillis = reportedAt
                            )
                        )
                    )
                }
            }
        }
        val intent = Intent(ACTION_STATE)
            .setPackage(ctx.packageName)
            .putExtra("status", state.status)
            .putExtra("name", state.profileName)
            .putExtra("id", state.profileId)
            .putExtra("error", state.error)
            .putExtra("startedAt", state.startedAtMillis)
            .putExtra("reportedAt", reportedAt)
            .putExtra("stage", state.stage)
        runCatching { ctx.sendBroadcast(intent) }
    }

    /**
     * v1.1.3: advance ONLY the stage marker of the current state
     * (status/name/id preserved, reportedAt refreshed — a marker
     * IS a sign of life). Called from the :masque process between
     * full reports, at each connect step. No-op when no state
     * file exists yet.
     */
    fun markStage(ctx: Context, stage: String) {
        synchronized(fileLock) {
            val f = File(ctx.filesDir, STATE_FILE)
            if (!f.exists()) return
            val cur = runCatching { decodeState(f.readText()) }.getOrNull() ?: return
            val reportedAt = System.currentTimeMillis()
            runCatching { writeSync(f, encodeState(cur.copy(stage = stage), reportedAt)) }
            val intent = Intent(ACTION_STATE)
                .setPackage(ctx.packageName)
                .putExtra("status", cur.status)
                .putExtra("name", cur.profileName)
                .putExtra("id", cur.profileId)
                .putExtra("error", cur.error)
                .putExtra("startedAt", cur.startedAtMillis)
                .putExtra("reportedAt", reportedAt)
                .putExtra("stage", stage)
            runCatching { ctx.sendBroadcast(intent) }
        }
    }

    /** The last reported state, or null when MASQUE never ran. */
    fun readState(ctx: Context): State? {
        val f = File(ctx.filesDir, STATE_FILE)
        if (!f.exists()) return null
        return try {
            decodeState(f.readText())
        } catch (e: Exception) {
            null
        }
    }

    fun stateFromIntent(intent: Intent): State = State(
        status = intent.getStringExtra("status") ?: ST_STOPPED,
        profileName = intent.getStringExtra("name") ?: "",
        profileId = intent.getLongExtra("id", -1L),
        error = intent.getStringExtra("error"),
        startedAtMillis = intent.getLongExtra("startedAt", 0L),
        reportedAtMillis = intent.getLongExtra("reportedAt", 0L),
        stage = intent.getStringExtra("stage") ?: STAGE_NONE
    )

    // ---------- last failure (v1.1.3) ----------

    /**
     * The most recent FAILED MASQUE connect attempt, recorded
     * durably at the moment of failure (by the service's ERROR
     * report, or by the main process's watchdog when the service
     * never reported at all). Unlike the state file it is NOT
     * overwritten by later transitions, so the hero and the
     * profile's Details page can keep showing WHERE and WHY the
     * attempt died until the user acts.
     */
    data class LastFailure(
        val profileId: Long = -1L,
        val profileName: String = "",
        val stage: String = STAGE_NONE,
        val error: String = "",
        val atMillis: Long = 0L
    )

    /** Pure encode (JVM-tested in MasqueTestMain). */
    fun encodeFailure(f: LastFailure): String = JSONObject()
        .put("id", f.profileId)
        .put("name", f.profileName)
        .put("stage", f.stage)
        .put("error", f.error)
        .put("at", f.atMillis)
        .toString()

    /** Pure decode (JVM-tested in MasqueTestMain). */
    fun decodeFailure(text: String): LastFailure? = try {
        val j = JSONObject(text)
        LastFailure(
            profileId = j.optLong("id", -1L),
            profileName = j.optString("name", ""),
            stage = j.optString("stage", STAGE_NONE),
            error = j.optString("error", ""),
            atMillis = j.optLong("at", 0L)
        )
    } catch (e: Exception) {
        null
    }

    /** Record a failed attempt (either process; synchronous). */
    fun recordFailure(ctx: Context, failure: LastFailure) {
        synchronized(fileLock) {
            runCatching {
                writeSync(File(ctx.filesDir, FAILURE_FILE), encodeFailure(failure))
            }
        }
    }

    /** The recorded last failure, or null when none ever happened. */
    fun readLastFailure(ctx: Context): LastFailure? {
        val f = File(ctx.filesDir, FAILURE_FILE)
        if (!f.exists()) return null
        return try {
            decodeFailure(f.readText())
        } catch (e: Exception) {
            null
        }
    }

    /** True when the state file says a MASQUE tunnel is (becoming) up. */
    fun isLive(state: State?): Boolean =
        state != null && (state.status == ST_STARTING || state.status == ST_STARTED ||
            state.status == ST_STOPPING)

    // ---------- stats (written by MasqueVpnService ~1/s) ----------

    data class Stats(val upTotal: Long, val downTotal: Long, val atMillis: Long)

    fun writeStats(ctx: Context, up: Long, down: Long) {
        val json = JSONObject()
            .put("up", up).put("down", down)
            .put("at", System.currentTimeMillis())
        runCatching { File(ctx.filesDir, STATS_FILE).writeText(json.toString()) }
    }

    fun readStats(ctx: Context): Stats? {
        val f = File(ctx.filesDir, STATS_FILE)
        if (!f.exists()) return null
        return try {
            val j = JSONObject(f.readText())
            Stats(j.optLong("up", -1), j.optLong("down", -1), j.optLong("at", 0))
        } catch (e: Exception) {
            null
        }
    }

    fun clearStats(ctx: Context) {
        runCatching { File(ctx.filesDir, STATS_FILE).delete() }
    }

    // ---------- fetch (registration) ----------

    /** MasqueFetchService writes {"ok":true,"profile":<json>} or {"ok":false,"error":…}. */
    fun readFetchResult(ctx: Context): Pair<Boolean, String>? {
        val f = File(ctx.filesDir, FETCH_RESULT_FILE)
        if (!f.exists()) return null
        return try {
            val j = JSONObject(f.readText())
            if (j.optBoolean("ok")) true to j.getString("profile")
            else false to j.optString("error", "unknown error")
        } catch (e: Exception) {
            false to "unreadable fetch result"
        }
    }

    // ---------- probe (endpoint scanner) ----------

    /** One probe outcome: endpoint IP -> delay ms (-1 = no answer). */
    fun readProbeResults(ctx: Context): Map<String, Int> {
        val f = File(ctx.filesDir, PROBE_RESULT_FILE)
        if (!f.exists()) return emptyMap()
        return try {
            val j = JSONObject(f.readText())
            val out = LinkedHashMap<String, Int>()
            val keys = j.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                out[k] = j.optInt(k, -1)
            }
            out
        } catch (e: Exception) {
            emptyMap()
        }
    }
}
