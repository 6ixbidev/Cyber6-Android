package com.cyber6.client

import android.content.Context
import android.content.Intent
import org.json.JSONObject
import java.io.File

/**
 * Cyber6 v1.0 — the bridge between the main process and the
 * `:xray` process that hosts the Xray engine.
 *
 * Why a separate process at all: libXray's own documentation is
 * explicit — "Use only one Go runtime per process" (every gomobile
 * artifact embeds one; loading libbox.so and libgojni.so into the
 * same process can crash during runtime initialisation). The
 * library's sanctioned answer is process isolation: "Separate OS
 * processes may each load one Go runtime." So the sing-box service
 * stays in the main process, XrayVpnService runs in `:xray`, and
 * the two sides coordinate through this bridge:
 *
 *  - a STATE FILE (filesDir/xray-state.json) written on every
 *    transition by the :xray side — the durable record the UI
 *    reconciles from when it (re)starts, and
 *  - a package-scoped BROADCAST mirroring the same fields for
 *    live updates.
 *
 * Nothing in this file touches either core's classes, so it is
 * safe to load in both processes.
 *
 * v1.2.9 — the bridge grows the MASQUE bridge's durability
 * discipline (core/MASQUE.md §8/§9, MasqueBridge v1.1.3), because
 * the Xray engine's first real on-device exercise (v1.2.8 field
 * report: profiles connect on sing-box but not on Xray, with NO
 * log and NO error anywhere) proved the plain version too quiet:
 *
 *  - state writes are SYNCHRONOUS (write + fsync) under a lock,
 *    so a marker written by a process that dies natively a
 *    millisecond later is still on disk;
 *  - the state carries a STAGE MARKER (STAGE_* below) per connect
 *    step and a reportedAt stamp;
 *  - an ERROR report also lands in a LAST-FAILURE FILE
 *    (filesDir/xray-last-failure.json) that later transitions
 *    never overwrite — the Details page reads it long after the
 *    state file moved on, exactly like MasqueBridge's.
 */
object XrayBridge {

    const val ACTION_STATE = "com.cyber6.client.action.XRAY_STATE"
    const val ACTION_PING_DONE = "com.cyber6.client.action.XRAY_PING_DONE"
    // v1.5.1: the ping service broadcasts this after EVERY wave
    // (the result file already holds all results so far), so the
    // list fills progressively instead of in one all-at-end jump.
    const val ACTION_PING_PARTIAL = "com.cyber6.client.action.XRAY_PING_PARTIAL"

    const val STATE_FILE = "xray-state.json"
    const val PING_REQUEST_FILE = "xray-ping-request.json"
    const val PING_RESULT_FILE = "xray-ping-result.json"
    // v1.5.1: the coordinator drops this file to ask the ping
    // service to abandon the batch BETWEEN waves (a wave inside
    // libXray cannot be interrupted; it is bounded by the
    // 2-second probe timeout). The coordinator deletes any stale
    // flag before starting a new batch.
    const val PING_CANCEL_FILE = "xray-ping-cancel.flag"
    const val FAILURE_FILE = "xray-last-failure.json"
    // v1.3.1: the ATTEMPT TRAIL — an append-only JSON-lines file
    // (filesDir/xray-trail.jsonl) recording one connect attempt
    // end to end across BOTH processes. It exists because of the
    // v1.3.0 field report: the :xray service died before its
    // first report() (no state file update, no failure record,
    // hero spinning forever, Details showing nothing). Every
    // durable record before v1.3.1 was written by the :xray
    // process itself, so a death inside onCreate's native loads
    // (gojni runtime, then libhev) left literally zero evidence.
    // The trail's first entries are written by the MAIN process
    // BEFORE the service is started (connect_requested → hev
    // probe → service_start_issued), so "start requested, the
    // service never reported" is itself a recorded diagnosis.
    const val TRAIL_FILE = "xray-trail.jsonl"

    // v1.3.1: trail stages written by the MAIN process (the
    // service appends its own STAGE_* markers + report entries —
    // see report()/markStage()).
    const val TRAIL_CONNECT_REQUESTED = "connect_requested"
    const val TRAIL_CONFIG_ERROR = "config_error"
    const val TRAIL_HEV_PROBE_OK = "hev_probe_ok"
    const val TRAIL_HEV_PROBE_FAILED = "hev_probe_failed"
    const val TRAIL_SERVICE_START_ISSUED = "service_start_issued"
    const val TRAIL_SERVICE_START_FAILED = "service_start_failed"
    const val TRAIL_VPN_PERMISSION_DENIED = "vpn_permission_denied"

    // Status values (the XrayVpnService lifecycle, mirroring
    // CoreState's names so the UI mapping is one-to-one).
    const val ST_STARTING = "starting"
    const val ST_STARTED = "started"
    const val ST_STOPPING = "stopping"
    const val ST_STOPPED = "stopped"
    const val ST_ERROR = "error"

    // v1.2.9: STAGE MARKERS — the connect attempt's progress
    // through XrayVpnService, written synchronously (write +
    // fsync) to the state file at each step. If the :xray process
    // dies natively mid-step, the last marker survives and the
    // main process can name the exact step the attempt died at
    // instead of guessing from symptoms — the MASQUE v1.1–v1.1.2
    // failure reports were all symptom archaeology for lack of
    // this, and the v1.2.8 Xray field report repeated the pattern.
    const val STAGE_NONE = ""
    const val STAGE_SERVICE_STARTED = "service_started"
    const val STAGE_TUN_ESTABLISHED = "tun_established"
    const val STAGE_CORE_START_CALLED = "core_start_called"
    // v1.3.2: SUB-STEP markers for every native call between
    // TUN_ESTABLISHED and CORE_STARTED. The v1.3.1 field trail
    // ended at tun_established — the attempt died inside one of
    // the FOUR libXray calls that sat between establish() and
    // the old core_start_called position (getXrayState,
    // getFreePorts, the controller registrations, setDNS), and
    // the trail could not say which. core_start_called itself
    // moved to BEFORE the first of those calls; each call now
    // also carries its own before/after pair, so the next death
    // in this window names the exact call.
    const val STAGE_PRE_STALE_CHECK = "pre_stale_check"
    const val STAGE_POST_STALE_CHECK = "post_stale_check"
    const val STAGE_PRE_FREE_PORTS = "pre_free_ports"
    const val STAGE_POST_FREE_PORTS = "post_free_ports"
    const val STAGE_PRE_RUN_XRAY = "pre_run_xray"
    const val STAGE_PRE_TUN2SOCKS = "pre_tun2socks"
    const val STAGE_CORE_STARTED = "core_started"
    // v1.3.0: the tun2socks layer (hev-socks5-tunnel) was started
    // against the established TUN fd and reported itself running;
    // TUN_READY follows immediately after.
    const val STAGE_TUN2SOCKS_STARTED = "tun2socks_started"
    const val STAGE_TUN_READY = "tun_ready"

    data class State(
        val status: String,
        val profileName: String = "",
        val profileId: Long = -1L,
        val error: String? = null,
        val metricsPort: Int = 0,
        // v1.3.3: the session's loopback SOCKS port (STARTED
        // reports only) — the main process needs it to talk
        // THROUGH the live tunnel (exit-IP lookup, post-connect
        // ping), because the app itself is UID-excluded from
        // the TUN and cannot reach the exit by plain routing.
        val socksPort: Int = 0,
        // v1.3.6: the tun2socks layer's TUN byte counters for
        // the live session, sampled ~1/s by the :xray service
        // from HevTunnel.TProxyGetStats and published through
        // reportStats (already direction-mapped: up = bytes
        // the apps handed the tunnel, down = bytes it handed
        // back — see HevStats). -1 = no sample yet / no hev
        // feed for this state (every pre-v1.3.6 payload). This
        // is the traffic source that cannot silently vanish:
        // it rides no HTTP endpoint, no metrics port and no
        // core stats policy — the counters live in the tunnel
        // layer every Xray session already runs (core/XRAY.md
        // §14).
        val hevUpBytes: Long = -1L,
        val hevDownBytes: Long = -1L,
        val startedAtMillis: Long = 0L,
        // v1.2.9: when this report was WRITTEN (stamped inside
        // report()) — tells a fresh sign of life from a stale
        // state file left by an earlier session.
        val reportedAtMillis: Long = 0L,
        // v1.2.9: the attempt's stage marker (STAGE_* above).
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

    /** Pure encode (JVM-tested in XrayTestMain). */
    fun encodeState(state: State, reportedAt: Long): String = JSONObject()
        .put("status", state.status)
        .put("name", state.profileName)
        .put("id", state.profileId)
        .put("error", state.error ?: "")
        .put("metricsPort", state.metricsPort)
        .put("socksPort", state.socksPort)
        .put("hevUp", state.hevUpBytes)
        .put("hevDown", state.hevDownBytes)
        .put("startedAt", state.startedAtMillis)
        .put("reportedAt", reportedAt)
        .put("stage", state.stage)
        .toString()

    /** Pure decode (JVM-tested in XrayTestMain). */
    fun decodeState(text: String): State? = try {
        val j = JSONObject(text)
        State(
            status = j.optString("status", ST_STOPPED),
            profileName = j.optString("name", ""),
            profileId = j.optLong("id", -1L),
            error = j.optString("error", "").ifBlank { null },
            metricsPort = j.optInt("metricsPort", 0),
            socksPort = j.optInt("socksPort", 0),
            hevUpBytes = j.optLong("hevUp", -1L),
            hevDownBytes = j.optLong("hevDown", -1L),
            startedAtMillis = j.optLong("startedAt", 0L),
            reportedAtMillis = j.optLong("reportedAt", 0L),
            stage = j.optString("stage", STAGE_NONE)
        )
    } catch (e: Exception) {
        null
    }

    /** Called from the :xray process on every transition. */
    fun report(ctx: Context, state: State) {
        val reportedAt = System.currentTimeMillis()
        synchronized(fileLock) {
            runCatching {
                writeSync(File(ctx.filesDir, STATE_FILE), encodeState(state, reportedAt))
            }
            // v1.3.1: every report also lands in the attempt
            // trail — the service's side of the story, appended
            // after the main process's connect_requested /
            // service_start_issued entries.
            appendTrailLocked(
                ctx,
                TrailEntry(
                    stage = state.stage.ifEmpty { "report_" + state.status },
                    atMillis = reportedAt,
                    profileId = state.profileId,
                    detail = state.status +
                        (state.error?.let { " — $it" } ?: "")
                )
            )
            // v1.2.9: an ERROR report also lands in the durable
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
            .putExtra("metricsPort", state.metricsPort)
            .putExtra("socksPort", state.socksPort)
            .putExtra("hevUp", state.hevUpBytes)
            .putExtra("hevDown", state.hevDownBytes)
            .putExtra("startedAt", state.startedAtMillis)
            .putExtra("reportedAt", reportedAt)
            .putExtra("stage", state.stage)
        runCatching { ctx.sendBroadcast(intent) }
    }

    /**
     * v1.2.9: advance ONLY the stage marker of the current state
     * (status/name/id preserved, reportedAt refreshed — a marker
     * IS a sign of life). Called from the :xray process between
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
            // v1.3.1: stage markers join the attempt trail too.
            appendTrailLocked(
                ctx,
                TrailEntry(
                    stage = stage,
                    atMillis = reportedAt,
                    profileId = cur.profileId,
                    detail = "stage"
                )
            )
            val intent = Intent(ACTION_STATE)
                .setPackage(ctx.packageName)
                .putExtra("status", cur.status)
                .putExtra("name", cur.profileName)
                .putExtra("id", cur.profileId)
                .putExtra("error", cur.error)
                .putExtra("metricsPort", cur.metricsPort)
                .putExtra("socksPort", cur.socksPort)
                .putExtra("hevUp", cur.hevUpBytes)
                .putExtra("hevDown", cur.hevDownBytes)
                .putExtra("startedAt", cur.startedAtMillis)
                .putExtra("reportedAt", reportedAt)
                .putExtra("stage", stage)
            runCatching { ctx.sendBroadcast(intent) }
        }
    }

    /**
     * v1.3.6: publish the live session's tun2socks byte
     * counters into the current state (the :xray service calls
     * this ~1/s while a session runs — see XrayVpnService's
     * hev stats loop). A read-modify-write of the state file
     * under the same lock as report()/markStage(), preserving
     * every other field. Deliberately NOT a report(): no trail
     * entry (the trail is the attempt record, not a 1 Hz
     * telemetry log) and no broadcast (TrafficMonitor polls
     * the state file each pass, exactly like the MASQUE stats
     * file pattern in MasqueBridge). No-op unless the current
     * state is STARTED — a late sample from a dying session
     * must never resurrect counters into a later state.
     */
    fun reportStats(ctx: Context, upBytes: Long, downBytes: Long) {
        synchronized(fileLock) {
            val f = File(ctx.filesDir, STATE_FILE)
            if (!f.exists()) return
            val cur = runCatching { decodeState(f.readText()) }.getOrNull() ?: return
            if (cur.status != ST_STARTED) return
            runCatching {
                writeSync(
                    f,
                    encodeState(
                        cur.copy(hevUpBytes = upBytes, hevDownBytes = downBytes),
                        System.currentTimeMillis()
                    )
                )
            }
        }
    }

    /** The last reported state, or null when Xray never ran. */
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
        metricsPort = intent.getIntExtra("metricsPort", 0),
        socksPort = intent.getIntExtra("socksPort", 0),
        hevUpBytes = intent.getLongExtra("hevUp", -1L),
        hevDownBytes = intent.getLongExtra("hevDown", -1L),
        startedAtMillis = intent.getLongExtra("startedAt", 0L),
        reportedAtMillis = intent.getLongExtra("reportedAt", 0L),
        stage = intent.getStringExtra("stage") ?: STAGE_NONE
    )

    // ---------- last failure (v1.2.9) ----------

    /**
     * The most recent FAILED Xray connect attempt, recorded
     * durably at the moment of failure (by the service's ERROR
     * report). Unlike the state file it is NOT overwritten by
     * later transitions, so the profile's Details page can keep
     * showing WHERE and WHY the attempt died until the user acts.
     */
    data class LastFailure(
        val profileId: Long = -1L,
        val profileName: String = "",
        val stage: String = STAGE_NONE,
        val error: String = "",
        val atMillis: Long = 0L
    )

    /** Pure encode (JVM-tested in XrayTestMain). */
    fun encodeFailure(f: LastFailure): String = JSONObject()
        .put("id", f.profileId)
        .put("name", f.profileName)
        .put("stage", f.stage)
        .put("error", f.error)
        .put("at", f.atMillis)
        .toString()

    /** Pure decode (JVM-tested in XrayTestMain). */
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

    /** True when the state file says an Xray tunnel is (becoming) up. */
    fun isLive(state: State?): Boolean =
        state != null && (state.status == ST_STARTING || state.status == ST_STARTED ||
            state.status == ST_STOPPING)

    // ---------- attempt trail (v1.3.1) ----------

    /**
     * One entry of the attempt trail ([TRAIL_FILE]). Entries are
     * written by BOTH processes: the main process opens the trail
     * (connect_requested, hev probe, service_start_issued) before
     * the :xray service exists, and the service appends its stage
     * markers and reports. A trail whose last entry is
     * service_start_issued — with no service-side entry after it —
     * is the durable form of the v1.3.0 field failure: the start
     * was issued and the engine process died before its first
     * report (a native crash in onCreate's library loads cannot
     * be caught by any Throwable handler; the trail is how that
     * death becomes visible anyway).
     */
    data class TrailEntry(
        val stage: String = "",
        val atMillis: Long = 0L,
        val profileId: Long = -1L,
        val detail: String = ""
    )

    /** Pure encode (JVM-tested in XrayTestMain). */
    fun encodeTrailEntry(e: TrailEntry): String = JSONObject()
        .put("stage", e.stage)
        .put("at", e.atMillis)
        .put("id", e.profileId)
        .put("detail", e.detail)
        .toString()

    /** Pure decode (JVM-tested in XrayTestMain). */
    fun decodeTrailEntry(line: String): TrailEntry? = try {
        val j = JSONObject(line)
        TrailEntry(
            stage = j.optString("stage", ""),
            atMillis = j.optLong("at", 0L),
            profileId = j.optLong("id", -1L),
            detail = j.optString("detail", "")
        )
    } catch (e: Exception) {
        null
    }

    /**
     * Pure parse of a whole trail file (JVM-tested): blank lines
     * and a torn final line (a writer killed mid-append) are
     * skipped, never fatal.
     */
    fun parseTrail(text: String): List<TrailEntry> =
        text.lineSequence()
            .filter { it.isNotBlank() }
            .mapNotNull { decodeTrailEntry(it) }
            .toList()

    /** The stages only the :xray service itself can write. */
    private val SERVICE_STAGES = setOf(
        STAGE_SERVICE_STARTED, STAGE_TUN_ESTABLISHED,
        STAGE_CORE_START_CALLED,
        STAGE_PRE_STALE_CHECK, STAGE_POST_STALE_CHECK,
        STAGE_PRE_FREE_PORTS, STAGE_POST_FREE_PORTS,
        STAGE_PRE_RUN_XRAY, STAGE_CORE_STARTED,
        STAGE_PRE_TUN2SOCKS,
        STAGE_TUN2SOCKS_STARTED, STAGE_TUN_READY
    )

    /**
     * True when the trail contains at least one entry written by
     * the :xray service (a stage marker or a report) — i.e. the
     * service process demonstrably came alive for this attempt.
     * Pure (JVM-tested in XrayTestMain).
     */
    fun trailServiceReported(trail: List<TrailEntry>): Boolean =
        trail.any { it.stage in SERVICE_STAGES || it.stage.startsWith("report_") }

    /** Trail stages that are, by themselves, a failed attempt. */
    private fun isFailureStage(stage: String): Boolean = when (stage) {
        TRAIL_CONFIG_ERROR, TRAIL_HEV_PROBE_FAILED,
        TRAIL_SERVICE_START_FAILED, TRAIL_VPN_PERMISSION_DENIED,
        TRAIL_LOGCAT_CAPTURED -> true
        else -> false
    }

    /**
     * v1.3.4: does this attempt trail carry anything a user
     * would need the Details diagnostics card for? The card
     * renders only when this is true (or a last-failure record
     * exists for the profile) — a clean attempt's trail (the
     * happy path through tun_ready, a normal stop report) is
     * NOT attention-worthy and the card stays absent, undoing
     * the v1.3.1 always-visible rule now that the engine is
     * field-proven. Attention-worthy means any of:
     *
     *  - a failure stage (config error, hev probe failure,
     *    service start failure, VPN permission denied, or a
     *    logcat capture — captures happen only on abnormal
     *    endings);
     *  - an ERROR report (its stage is "report_error", or its
     *    detail carries the "error" status — report entries
     *    store the status in the detail);
     *  - a start was issued and the service NEVER reported
     *    (the v1.3.0/1.3.1 silent-death shape).
     *
     * Pure (JVM-tested in XrayTestMain).
     */
    fun trailNeedsAttention(trail: List<TrailEntry>): Boolean {
        if (trail.isEmpty()) return false
        if (trail.any { isFailureStage(it.stage) }) return true
        if (trail.any {
                it.stage == "report_" + ST_ERROR ||
                    it.detail == ST_ERROR ||
                    it.detail.startsWith("$ST_ERROR — ")
            }
        ) return true
        if (trail.any { it.stage == TRAIL_SERVICE_START_ISSUED } &&
            !trailServiceReported(trail)
        ) return true
        return false
    }

    /** The last stage recorded in the trail, or null when empty. */
    fun lastTrailStage(trail: List<TrailEntry>): String? =
        trail.lastOrNull { it.stage.isNotEmpty() }?.stage

    /** Append one entry (either process; append + fsync). */
    private fun appendTrailLocked(ctx: Context, entry: TrailEntry) {
        runCatching {
            java.io.FileOutputStream(File(ctx.filesDir, TRAIL_FILE), true).use { fos ->
                fos.write((encodeTrailEntry(entry) + "\n").toByteArray(Charsets.UTF_8))
                fos.fd.sync()
            }
        }
    }

    /** Append one entry (either process; append + fsync). */
    fun appendTrail(ctx: Context, stage: String, profileId: Long = -1L, detail: String = "") {
        synchronized(fileLock) {
            appendTrailLocked(
                ctx,
                TrailEntry(
                    stage = stage,
                    atMillis = System.currentTimeMillis(),
                    profileId = profileId,
                    detail = detail
                )
            )
        }
    }

    /**
     * Start a fresh trail for a new attempt (main process, at
     * the Connect tap — before the hev probe and the service
     * start, so even a death inside the probe leaves the
     * connect_requested entry behind).
     */
    fun resetTrail(ctx: Context, profileId: Long, profileName: String) {
        synchronized(fileLock) {
            runCatching { writeSync(File(ctx.filesDir, TRAIL_FILE), "") }
            appendTrailLocked(
                ctx,
                TrailEntry(
                    stage = TRAIL_CONNECT_REQUESTED,
                    atMillis = System.currentTimeMillis(),
                    profileId = profileId,
                    detail = profileName
                )
            )
        }
    }

    /** The recorded trail of the most recent attempt. */
    fun readTrail(ctx: Context): List<TrailEntry> {
        val f = File(ctx.filesDir, TRAIL_FILE)
        if (!f.exists()) return emptyList()
        return try {
            parseTrail(f.readText())
        } catch (e: Exception) {
            emptyList()
        }
    }

    // ---------- logcat capture (v1.3.2) ----------

    // v1.3.2: when a connect attempt ends abnormally (the
    // main-process watchdog fired, or an ERROR report landed),
    // the main process snapshots THIS UID's logcat into
    // filesDir/xray-logcat.txt for the Details page. Why: the
    // death this build fixes — a gomobile Seq abort inside
    // libgojni — prints its only evidence to logcat (tag
    // "go/Seq": "Unknown reference: %d" / "failed to find
    // method Seq.getRef" / … followed by abort()), and a native
    // crash leaves its tombstone (DEBUG/libc lines) there too.
    // All our processes share one UID, and logd returns an
    // unprivileged caller only its own UID's lines, so a plain
    // `logcat -d` from the main process sees the :xray
    // process's death throes. Capture runs OFF the UI thread
    // (MainActivity starts it on a worker thread).
    const val LOGCAT_FILE = "xray-logcat.txt"
    const val TRAIL_LOGCAT_CAPTURED = "logcat_captured"

    /** Substrings that mark a logcat line as worth keeping. */
    private val LOGCAT_INTEREST = listOf(
        "go/Seq", "gojni", "libgojni", "libhev", "hev-socks5",
        "AndroidRuntime", "FATAL", "DEBUG", "libc",
        "SIGSEGV", "SIGABRT", "signal ", "abort", "Abort",
        "tombstone", "backtrace", "XrayVpnService", "HevTunnel",
        "cyber6", "Cyber6", "Unknown reference"
    )

    /**
     * Pure filter (JVM-tested in XrayTestMain): keep the lines
     * that carry crash/engine evidence; when nothing matches
     * (the death left no marked lines), keep the plain tail —
     * an unfiltered tail beats an empty file. Capped at
     * [maxLines] lines, taken from the END (the death is the
     * most recent event).
     */
    fun filterLogcatTail(raw: String, maxLines: Int = 400): String {
        val lines = raw.lines().filter { it.isNotBlank() }
        if (lines.isEmpty()) return ""
        val interesting = lines.filter { l ->
            LOGCAT_INTEREST.any { l.contains(it) }
        }
        val picked = if (interesting.isNotEmpty()) interesting
            else lines.takeLast(100)
        return picked.takeLast(maxLines).joinToString("\n")
    }

    /**
     * Run logcat for this UID and persist the filtered tail to
     * [LOGCAT_FILE] (fsync'd), plus a trail entry recording the
     * capture. Blocking (process exec + read) — call from a
     * background thread. Best-effort: any failure leaves the
     * previous capture (or none) untouched and returns false.
     */
    fun captureLogcat(ctx: Context): Boolean {
        return try {
            val uid = android.os.Process.myUid()
            val raw = runLogcat(
                arrayOf("/system/bin/logcat", "-d", "-v", "threadtime", "--uid", uid.toString())
            ) ?: runLogcat(
                arrayOf("/system/bin/logcat", "-d", "-v", "threadtime")
            ) ?: return false
            val filtered = filterLogcatTail(raw)
            if (filtered.isBlank()) return false
            synchronized(fileLock) {
                writeSync(File(ctx.filesDir, LOGCAT_FILE), filtered)
                appendTrailLocked(
                    ctx,
                    TrailEntry(
                        stage = TRAIL_LOGCAT_CAPTURED,
                        atMillis = System.currentTimeMillis(),
                        profileId = -1L,
                        detail = "${filtered.lines().size} lines"
                    )
                )
            }
            true
        } catch (e: Throwable) {
            false
        }
    }

    /** The captured logcat tail, or null when none was taken. */
    fun readLogcat(ctx: Context): String? {
        val f = File(ctx.filesDir, LOGCAT_FILE)
        if (!f.exists()) return null
        return try {
            f.readText().ifBlank { null }
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Exec logcat and drain its stdout (capped) without ever
     * blocking forever: the drain runs on a helper thread (a
     * full pipe would otherwise stall the child), the child is
     * given a bounded wait and destroyed past it.
     */
    private fun runLogcat(cmd: Array<String>): String? {
        val proc = try {
            Runtime.getRuntime().exec(cmd)
        } catch (e: Throwable) {
            return null
        }
        val cap = 4 * 1024 * 1024
        val buf = java.io.ByteArrayOutputStream()
        val drain = Thread {
            try {
                proc.inputStream.use { ins ->
                    val chunk = ByteArray(8192)
                    while (true) {
                        val n = ins.read(chunk)
                        if (n < 0) break
                        synchronized(buf) {
                            if (buf.size() < cap) buf.write(chunk, 0, n)
                        }
                    }
                }
            } catch (e: Throwable) {
                // A destroyed child's stream just ends the drain.
            }
        }
        drain.start()
        val done = try {
            proc.waitFor(15, java.util.concurrent.TimeUnit.SECONDS)
        } catch (e: Throwable) {
            false
        }
        if (!done) runCatching { proc.destroyForcibly() }
        runCatching { drain.join(2_000) }
        val text = synchronized(buf) { buf.toString(Charsets.UTF_8.name()) }
        return text.ifBlank { null }
    }
}
