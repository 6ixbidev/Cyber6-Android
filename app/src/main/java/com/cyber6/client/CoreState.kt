package com.cyber6.client

import android.os.Handler
import android.os.Looper

/**
 * Shared, observable state of the running tunnel (v0.4; v1.0: the
 * state is engine-aware — the tunnel may be hosted by the sing-box
 * service in this process or by the Xray service in the `:xray`
 * process, whose transitions arrive via XrayBridge broadcasts and
 * are mirrored into this object by MainActivity).
 */
object CoreState {
    enum class Status { STOPPED, STARTING, STARTED, STOPPING, ERROR }

    @Volatile var status: Status = Status.STOPPED
        private set
    /** Which engine hosts the (starting/running) tunnel. */
    @Volatile var engine: CoreEngine = CoreEngine.SINGBOX
        private set
    /** Xray sessions only: the metrics loopback port (0 = none). */
    @Volatile var metricsPort: Int = 0
        private set
    /**
     * v1.3.3 — Xray sessions only: the session's loopback SOCKS
     * port (0 = none). The hero's exit-IP lookup and the
     * post-connect ping ride the live tunnel through this port,
     * because the app process is UID-excluded from the TUN.
     */
    @Volatile var socksPort: Int = 0
        private set
    @Volatile var profileName: String = ""
        private set
    // v0.9.10: the id of the profile the running tunnel was built
    // from, recorded alongside the name at connect time. The live
    // profile is matched by id FIRST (MainActivity.liveProfile) so
    // renaming the connected profile from its Details page cannot
    // break the live status line; the name match remains as the
    // fallback for tunnels started before the id was persisted.
    @Volatile var profileId: Long = -1L
        private set
    @Volatile var lastError: String? = null
        private set
    @Volatile var startedAtMillis: Long = 0L
        private set
    /** When the user manually stopped/cancelled the attempt. */
    @Volatile private var userStopAtMillis: Long = 0L

    private val mainHandler = Handler(Looper.getMainLooper())
    private val listeners = mutableListOf<() -> Unit>()

    fun addListener(l: () -> Unit) { synchronized(listeners) { listeners.add(l) } }
    fun removeListener(l: () -> Unit) { synchronized(listeners) { listeners.remove(l) } }

    private fun notifyListeners() {
        // v2.7.0: tile + widget mirror every transition.
        runCatching {
            ExternalState.onCoreStateChanged(Cyber6App.instance)
            KillSwitch.onCoreStateChanged(Cyber6App.instance)
        }
        val snapshot = synchronized(listeners) { listeners.toList() }
        if (Looper.myLooper() == Looper.getMainLooper()) snapshot.forEach { it() }
        else mainHandler.post { snapshot.forEach { it() } }
    }

    fun setStarting(
        name: String,
        id: Long = -1L,
        engine: CoreEngine = CoreEngine.SINGBOX,
        metricsPort: Int = 0
    ) {
        status = Status.STARTING
        profileName = name
        profileId = id
        this.engine = engine
        this.metricsPort = metricsPort
        socksPort = 0
        lastError = null
        userStopAtMillis = 0L
        notifyListeners()
    }

    /** When the user last cancelled/disconnected (0 = never). */
    fun userStopAtMillis(): Long = userStopAtMillis

    fun setStarted(startedAt: Long = System.currentTimeMillis()) {
        // v3.1.1: a start thread that finishes AFTER the user
        // cancelled Connecting must not resurrect the tunnel
        // state. A genuine new attempt clears the user-stop
        // stamp in setStarting before it can reach STARTED.
        if (userStopAtMillis > 0L &&
            System.currentTimeMillis() - userStopAtMillis < 15_000L &&
            status != Status.STARTING
        ) return
        status = Status.STARTED
        startedAtMillis = startedAt
        notifyListeners()
    }

    /** Xray only: the metrics port arrives with the STARTED report. */
    fun setMetricsPort(port: Int) {
        metricsPort = port
    }

    /** v1.3.3 — Xray only: the SOCKS port arrives with the STARTED report. */
    fun setSocksPort(port: Int) {
        socksPort = port
    }

    /**
     * The user cancelled Connecting (or disconnected): teardown
     * errors from that attempt are not a Connection Failed and
     * must land on blue Disconnected, never red.
     */
    fun markUserStop() {
        userStopAtMillis = System.currentTimeMillis()
        runCatching { ExternalState.markIntentionalStop(Cyber6App.instance) }
        if (status == Status.ERROR) {
            setStopped()
            return
        }
        if (isActive) {
            status = Status.STOPPING
            notifyListeners()
        }
    }

    fun setStopping() {
        status = Status.STOPPING
        notifyListeners()
    }

    fun setStopped() {
        status = Status.STOPPED
        profileId = -1L
        startedAtMillis = 0L
        metricsPort = 0
        socksPort = 0
        notifyListeners()
    }

    fun setError(message: String?) {
        if (userStopAtMillis > 0L &&
            System.currentTimeMillis() - userStopAtMillis < 15_000L
        ) {
            setStopped()
            return
        }
        status = Status.ERROR
        lastError = message?.ifBlank { "Unknown core error" } ?: "Unknown core error"
        profileId = -1L
        startedAtMillis = 0L
        metricsPort = 0
        socksPort = 0
        notifyListeners()
    }

    val isActive: Boolean
        get() = status == Status.STARTING || status == Status.STARTED || status == Status.STOPPING
}
