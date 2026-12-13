package com.cyber6.client

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Log
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.SetupOptions
import java.io.File
import java.util.Locale

/**
 * Cyber6 application: owns the one-time libbox setup (SFA pattern —
 * Libbox.setup with base/working/temp paths before any CommandServer
 * is created).
 */
class Cyber6App : Application() {

    override fun onCreate() {
        super.onCreate()
        instance = this
        filesDir.mkdirs()
        cacheDir.mkdirs()
        // v1.0: this Application object is created in EVERY process,
        // including the `:xray` process — which must never load the
        // sing-box core (one Go runtime per process; see
        // XrayVpnService). libbox is only ever touched in the main
        // process. v1.1: the same holds for the `:masque` process.
        if (isAuxEngineProcess()) return
        runCatching { Libbox.setLocale(Locale.getDefault().toLanguageTag()) }
            .onFailure { Log.d(TAG, "set locale: ${it.message}") }
    }

    /** True in an engine process (`:xray` or `:masque`) — never the main process. */
    private fun isAuxEngineProcess(): Boolean {
        val name = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            getProcessName()
        } else {
            try {
                File("/proc/self/cmdline").readText().trim('\u0000', '\n', ' ')
            } catch (e: Exception) {
                ""
            }
        }
        return name.endsWith(":xray") || name.endsWith(":masque")
    }

    companion object {
        private const val TAG = "Cyber6App"
        lateinit var instance: Cyber6App
            private set

        val connectivity: ConnectivityManager
            get() = instance.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val wifiManager: WifiManager
            @Suppress("DEPRECATION")
            get() = instance.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager

        @Volatile private var setupDone = false
        @Volatile private var setupError: String? = null
        private val setupLock = Object()

        /** Idempotent; blocks until libbox is set up. Throws on failure. */
        fun ensureSetup() {
            if (setupDone) return
            synchronized(setupLock) {
                if (setupDone) return
                setupError?.let { throw IllegalStateException(it) }
                try {
                    val app = instance
                    val workingDir = app.getExternalFilesDir(null) ?: File(app.filesDir, "work")
                    workingDir.mkdirs()
                    val options = SetupOptions().apply {
                        basePath = app.filesDir.path
                        workingPath = workingDir.path
                        tempPath = app.cacheDir.path
                        logMaxLines = 3000
                        debug = true
                    }
                    Libbox.setup(options)
                    setupDone = true
                    Log.i(TAG, "libbox setup complete, core version: ${runCatching { Libbox.version() }.getOrNull()}")
                } catch (e: Exception) {
                    setupError = "libbox setup failed: ${e.message}"
                    throw IllegalStateException(setupError, e)
                }
            }
        }
    }
}
