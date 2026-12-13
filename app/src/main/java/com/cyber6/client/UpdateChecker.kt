package com.cyber6.client

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/** Checks GitHub Releases for a newer Cyber6 and offers the APK. */
object UpdateChecker {
    private const val API =
        "https://api.github.com/repos/6ixbidev/Cyber6-Android/releases/latest"
    // v3.0.3: check on every entry (cold start + return to
    // foreground), not once per process. Guards: one check in
    // flight at a time, one dialog at a time, and silent checks
    // throttled so rotation / quick in-out cannot spam dialogs —
    // a later real entry checks again.
    private val checking = java.util.concurrent.atomic.AtomicBoolean(false)
    private var dialogRef: java.lang.ref.WeakReference<android.app.AlertDialog>? = null
    private var lastSilentCheckMs = 0L
    private const val SILENT_MIN_INTERVAL_MS = 30_000L

    fun checkOnLaunch(activity: Activity) {
        check(activity, silent = true)
    }

    fun check(activity: Activity, silent: Boolean = false) {
        if (silent) {
            val now = android.os.SystemClock.elapsedRealtime()
            if (now - lastSilentCheckMs < SILENT_MIN_INTERVAL_MS) return
            lastSilentCheckMs = now
        }
        if (!checking.compareAndSet(false, true)) return
        thread {
            val result = runCatching {
                val conn = URL(API).openConnection() as HttpURLConnection
                conn.connectTimeout = 8000
                conn.readTimeout = 8000
                conn.setRequestProperty("Accept", "application/vnd.github+json")
                val body = conn.inputStream.bufferedReader().readText()
                val json = JSONObject(body)
                val tag = json.optString("tag_name").removePrefix("v")
                var apkUrl = ""
                val assets = json.optJSONArray("assets")
                if (assets != null) {
                    val apks = (0 until assets.length()).mapNotNull { i ->
                        assets.optJSONObject(i)?.takeIf {
                            it.optString("name").endsWith(".apk")
                        }
                    }
                    val abi = Build.SUPPORTED_ABIS.firstOrNull() ?: ""
                    val chosen = apks.firstOrNull {
                        abi.isNotEmpty() && it.optString("name").contains(abi)
                    } ?: apks.firstOrNull {
                        it.optString("name").contains("universal")
                    } ?: apks.firstOrNull()
                    apkUrl = chosen?.optString("browser_download_url") ?: ""
                }
                if (apkUrl.isEmpty()) {
                    apkUrl = json.optString("html_url")
                }
                tag to apkUrl
            }.getOrNull()
            activity.runOnUiThread {
                checking.set(false)
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                val current = runCatching {
                    activity.packageManager
                        .getPackageInfo(activity.packageName, 0).versionName
                }.getOrNull() ?: ""
                if (result == null || result.first.isEmpty()) {
                    if (!silent) Toast.makeText(
                        activity, S.updateCheckFailed, Toast.LENGTH_SHORT
                    ).show()
                    return@runOnUiThread
                }
                if (isNewer(result.first, current)) {
                    if (dialogRef?.get()?.isShowing != true) {
                        dialogRef = java.lang.ref.WeakReference(
                            CyberDialog.builder(activity)
                                .setTitle(S.updateAvailableTitle)
                                .setMessage(S.updateAvailableBody(result.first))
                                .setPositiveButton(S.downloadLabel) { _, _ ->
                                    activity.startActivity(
                                        Intent(
                                            Intent.ACTION_VIEW,
                                            Uri.parse(result.second)
                                        )
                                    )
                                }
                                .setNegativeButton(S.laterLabel, null)
                                .show()
                        )
                    }
                } else if (!silent) {
                    Toast.makeText(
                        activity, S.upToDate, Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    private fun isNewer(latest: String, current: String): Boolean {
        val a = latest.split(".").map { it.toIntOrNull() ?: 0 }
        val b = current.split(".").map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }
}
