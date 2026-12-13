package com.cyber6.client

import android.os.ParcelFileDescriptor
import android.util.Log
import io.nekohasekai.libbox.CommandServer
import io.nekohasekai.libbox.CommandServerHandler
import io.nekohasekai.libbox.OverrideOptions
import io.nekohasekai.libbox.PlatformInterface
import io.nekohasekai.libbox.SystemProxyStatus
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Owns the libbox CommandServer lifecycle for [Cyber6VpnService] —
 * the role SFA's BoxService plays, minus AndroidX/coroutines (plain
 * threads). The active config is read from filesDir/active-config.json
 * (written by MainActivity before the service is started).
 */
class BoxRunner(
    private val service: Cyber6VpnService,
    private val platformInterface: PlatformInterface
) : CommandServerHandler {

    @Volatile private var commandServer: CommandServer? = null
    @Volatile var tunFd: ParcelFileDescriptor? = null
    private val cleaning = AtomicBoolean(false)

    companion object {
        private const val TAG = "BoxRunner"
        const val CONFIG_FILE = "active-config.json"
        private const val PREFS = "core"
        private const val KEY_PROFILE_NAME = "profile_name"
        private const val KEY_PROFILE_ID = "profile_id"

        fun profileName(service: android.content.Context): String =
            service.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
                .getString(KEY_PROFILE_NAME, "") ?: ""

        fun saveProfileName(service: android.content.Context, name: String) {
            service.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
                .edit().putString(KEY_PROFILE_NAME, name).apply()
        }

        // v0.9.10: the profile's id, persisted next to its name so
        // the live tunnel can be matched by id (rename-proof).
        fun profileId(service: android.content.Context): Long =
            service.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
                .getLong(KEY_PROFILE_ID, -1L)

        fun saveProfileId(service: android.content.Context, id: Long) {
            service.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
                .edit().putLong(KEY_PROFILE_ID, id).apply()
        }
    }

    fun onStartCommand() {
        val name = profileName(service)
        CoreState.setStarting(name, profileId(service))
        service.updateNotification("Connecting to $name…")
        Thread {
            try {
                Cyber6App.ensureSetup()
                val content = File(service.filesDir, CONFIG_FILE).readText()
                if (content.isBlank()) throw IllegalStateException("Empty configuration")
                DefaultNetworkMonitor.start()
                val server = commandServer ?: CommandServer(this, platformInterface).also {
                    it.start()
                    commandServer = it
                }
                server.startOrReloadService(content, OverrideOptions())
                CoreState.setStarted()
                service.updateNotification("Connected — $name")
            } catch (e: Exception) {
                Log.e(TAG, "start failed", e)
                CoreState.setError(e.message)
                cleanup(closeServer = true)
                service.stopSelf()
            }
        }.start()
    }

    fun stop(pause: Boolean = false) {
        if (CoreState.status == CoreState.Status.STOPPED) {
            if (!pause) service.stopSelf()
            return
        }
        CoreState.setStopping()
        Thread {
            cleanup(closeServer = true)
            CoreState.setStopped()
            if (pause) {
                service.onPaused()
            } else {
                service.stopSelf()
            }
        }.start()
    }

    fun onDestroy() {
        cleanup(closeServer = true)
    }

    private fun cleanup(closeServer: Boolean) {
        if (!cleaning.compareAndSet(false, true)) return
        try {
            if (closeServer) {
                runCatching { commandServer?.closeService() }
            }
            runCatching { tunFd?.close() }
            tunFd = null
            DefaultNetworkMonitor.stop()
            if (closeServer) {
                runCatching { commandServer?.close() }
                commandServer = null
            }
        } finally {
            cleaning.set(false)
        }
    }

    private fun reloadFromFile() {
        val server = commandServer ?: return
        val content = File(service.filesDir, CONFIG_FILE).readText()
        if (content.isBlank()) throw IllegalStateException("Empty configuration")
        server.startOrReloadService(content, OverrideOptions())
    }

    // ---------- CommandServerHandler ----------

    override fun serviceStop() {
        // The core asks us to stop (e.g. after onRevoke or a fatal error).
        Thread {
            cleanup(closeServer = false)
            runCatching { commandServer?.close() }
            commandServer = null
            CoreState.setStopped()
            service.stopSelf()
        }.start()
    }

    override fun serviceReload() {
        reloadFromFile()
    }

    override fun getSystemProxyStatus(): SystemProxyStatus {
        val status = SystemProxyStatus()
        status.available = service.systemProxyAvailable
        status.enabled = service.systemProxyEnabled
        return status
    }

    override fun setSystemProxyEnabled(isEnabled: Boolean) {
        // We never enable the system proxy; SFA reloads the service here.
        runCatching { reloadFromFile() }
    }

    override fun writeDebugMessage(message: String?) {
        Log.d("sing-box", message ?: "")
        // v1.2.2: core lifecycle/debug messages join the session log
        // buffer behind the hero LOG card (see CoreLog).
        CoreLog.add(message)
    }

    // lx 1.14 core: CommandServerHandler gained connectSSHAgent and
    // triggerNativeCrash. -1 = no SSH agent (same as SFA).
    override fun connectSSHAgent(): Int = -1

    // Debug crash hook the core can invoke on request (same as SFA) —
    // never called in normal operation.
    override fun triggerNativeCrash() {
        Thread {
            Thread.sleep(200)
            throw RuntimeException("debug native crash")
        }.start()
    }
}
