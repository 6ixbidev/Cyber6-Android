package com.cyber6.client

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.Icon
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.RemoteViews
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * v2.7.0 — Quick Settings tile, home-screen widget and
 * boot auto-connect (ROADMAP item 4 + widget).
 *
 * The tile/widget toggle goes through MainActivity's own
 * connect path (Smart Connect / auto-scan included) whenever
 * the activity is alive; a cold tap starts MainActivity with
 * the external-toggle action and it moves itself to the back
 * once the toggle is issued. Boot auto-connect cannot open
 * UI, so it dials the last used profile directly through
 * [DirectConnect] once a network is up.
 */
object ExternalState {
    private const val PREFS = "external"
    @Volatile private var lastLiveSaveAt = 0L
    private const val KEY_PAGE = "last_page"
    private const val KEY_PROFILE = "last_profile_id"
    private const val KEY_STATUS = "status"
    private const val KEY_NAME = "profile_name"
    private const val KEY_INTENTIONAL_STOP = "intentional_stop_at"
    private const val KEY_KILL_ACTIVE = "kill_switch_active"
    private const val KEY_STARTED_AT = "started_at"
    private const val KEY_DOWN_RATE = "down_rate"
    private const val KEY_UP_RATE = "up_rate"
    private const val KEY_DOWN_TOTAL = "down_total"
    private const val KEY_UP_TOTAL = "up_total"
    private const val KEY_IP = "ip"
    private const val KEY_LOCATION = "location"
    private const val KEY_MONTH = "traffic_month"
    private const val KEY_MONTH_BYTES = "traffic_month_bytes"
    private const val KEY_LAST_SESSION_TOTAL = "traffic_last_total"
    private const val KEY_PAUSED = "paused"
    private const val KEY_ENGINE = "engine"

    /** v2.7.1: live speeds/totals for the large widget (1 s cadence). */
    fun saveLive(
        ctx: Context, downRate: Long, upRate: Long,
        downTotal: Long, upTotal: Long
    ) {
        // Battery: background stats refresh every 10 s with
        // the screen off instead of every second.
        if (FeatureStore.batteryBgStats(ctx)) {
            val pm = ctx.getSystemService(Context.POWER_SERVICE)
                as android.os.PowerManager
            if (!pm.isInteractive) {
                val now = System.currentTimeMillis()
                if (now - lastLiveSaveAt < 10_000L) return
                lastLiveSaveAt = now
            }
        }
        // Monthly traffic usage: accumulate positive deltas of
        // the session totals, resetting each calendar month.
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val cal = java.util.Calendar.getInstance()
        val monthKey = cal.get(java.util.Calendar.YEAR) * 100 +
            cal.get(java.util.Calendar.MONTH)
        val sessionTotal = downTotal + upTotal
        val lastTotal = prefs.getLong(KEY_LAST_SESSION_TOTAL, 0L)
        var monthBytes = if (prefs.getInt(KEY_MONTH, 0) == monthKey) {
            prefs.getLong(KEY_MONTH_BYTES, 0L)
        } else 0L
        if (sessionTotal > lastTotal) {
            val delta = sessionTotal - lastTotal
            monthBytes += delta
            // Per-day history for the usage charts.
            val dayKey = java.text.SimpleDateFormat(
                "yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
            val hist = runCatching {
                org.json.JSONObject(
                    prefs.getString("traffic_history", "{}") ?: "{}")
            }.getOrElse { org.json.JSONObject() }
            val proto = when (CoreState.engine) {
                CoreEngine.XRAY -> "v2ray"
                CoreEngine.MASQUE -> "masque"
                CoreEngine.SINGBOX -> {
                    val pid = BoxRunner.profileId(ctx)
                    val badge = ProfileStore.load(ctx)
                        .firstOrNull { it.id == pid }?.badge
                    if (badge in ProfileBadges.WG) "wireguard" else "v2ray"
                }
                else -> "v2ray"
            }
            val dayObj = hist.optJSONObject(dayKey) ?: org.json.JSONObject()
            dayObj.put(proto, dayObj.optLong(proto, 0L) + delta)
            hist.put(dayKey, dayObj)
            // Keep the last 400 days.
            val keys = hist.keys().asSequence().sorted().toList()
            if (keys.size > 400) {
                keys.take(keys.size - 400).forEach { hist.remove(it) }
            }
            prefs.edit().putString("traffic_history", hist.toString()).apply()
        }
        prefs.edit()
            .putInt(KEY_MONTH, monthKey)
            .putLong(KEY_MONTH_BYTES, monthBytes)
            .putLong(KEY_LAST_SESSION_TOTAL, sessionTotal)
            .apply()
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_STATUS, CoreState.Status.STARTED.name)
            .putLong(KEY_DOWN_RATE, downRate)
            .putLong(KEY_UP_RATE, upRate)
            .putLong(KEY_DOWN_TOTAL, downTotal)
            .putLong(KEY_UP_TOTAL, upTotal)
            .apply()
        updateWidget(ctx)
    }

    /** day -> protocol -> bytes */
    fun trafficHistory(ctx: Context): Map<String, Map<String, Long>> {
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val hist = runCatching {
            org.json.JSONObject(prefs.getString("traffic_history", "{}") ?: "{}")
        }.getOrElse { org.json.JSONObject() }
        return hist.keys().asSequence().associateWith { day ->
            val obj = hist.optJSONObject(day)
            if (obj == null) {
                mapOf("v2ray" to hist.optLong(day, 0L))
            } else {
                obj.keys().asSequence()
                    .associateWith { obj.optLong(it, 0L) }
            }
        }
    }

    fun monthlyTrafficBytes(ctx: Context): Long {
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val cal = java.util.Calendar.getInstance()
        val monthKey = cal.get(java.util.Calendar.YEAR) * 100 +
            cal.get(java.util.Calendar.MONTH)
        return if (prefs.getInt(KEY_MONTH, 0) == monthKey) {
            prefs.getLong(KEY_MONTH_BYTES, 0L)
        } else 0L
    }

    /** v2.7.1: exit/direct IP + location for the large widget. */
    fun saveLocation(ctx: Context, ip: String?, location: String?) {
        if (ip.isNullOrEmpty() && location.isNullOrEmpty()) return
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val oldIp = prefs.getString(KEY_IP, null)
        val oldLoc = prefs.getString(KEY_LOCATION, null)
        if (oldIp == ip && oldLoc == location) return
        prefs.edit()
            .putString(KEY_IP, ip)
            .putString(KEY_LOCATION, location)
            .apply()
        updateWidget(ctx)
    }

    fun paused(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_PAUSED, false)

    fun setPaused(ctx: Context, paused: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_PAUSED, paused).apply()
        updateWidget(ctx)
    }

    fun statusName(ctx: Context): String =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_STATUS, "") ?: ""

    fun engine(ctx: Context): String =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_ENGINE, "") ?: ""

    /** Task swiped away: force widget/QS to disconnected. */
    fun markDisconnected(ctx: Context) {
        // Full disconnect (manual/error/switch/session end):
        // the shared VPN notification must never outlive it.
        // Pause never calls this, so its notification stays.
        VpnNotification.cancel(ctx)
        VpnNotification.scheduleCleanup(ctx)
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_STATUS, CoreState.Status.STOPPED.name)
            .putBoolean(KEY_PAUSED, false)
            .putLong(KEY_DOWN_RATE, 0L)
            .putLong(KEY_UP_RATE, 0L)
            .commit()
        updateWidget(ctx)
        if (Build.VERSION.SDK_INT >= 24) {
            runCatching {
                TileService.requestListeningState(
                    ctx, ComponentName(ctx, CyberTileService::class.java)
                )
            }
        }
    }

    fun markIntentionalStop(ctx: Context) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong(KEY_INTENTIONAL_STOP, System.currentTimeMillis())
            .commit()
    }

    fun intentionalStopRecent(ctx: Context): Boolean {
        val at = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getLong(KEY_INTENTIONAL_STOP, 0L)
        return at > 0L && System.currentTimeMillis() - at < 20_000L
    }

    fun killSwitchActive(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_KILL_ACTIVE, false)

    /**
     * v3.0.7: is an engine FGS actually running right now?
     * The persisted status can lie after MIUI clear-all
     * kills the processes (status stays STARTED, tunnel is
     * gone) — that stale STARTED made the notification
     * cleanup receiver believe a live tunnel existed and
     * keep the leftover notification forever.
     */
    fun runningEngineClasses(ctx: Context): Set<String> =
        runCatching {
            val am = ctx.getSystemService(Context.ACTIVITY_SERVICE)
                as android.app.ActivityManager
            @Suppress("DEPRECATION")
            am.getRunningServices(Int.MAX_VALUE)
                .map { it.service.className }
                .filter { it in setOf(
                    Cyber6VpnService::class.java.name,
                    XrayVpnService::class.java.name,
                    MasqueVpnService::class.java.name
                ) }
                .toSet()
        }.getOrDefault(emptySet())

    fun engineServiceRunning(ctx: Context): Boolean =
        runningEngineClasses(ctx).isNotEmpty()

    /**
     * v3.0.7: the USER closed the app (recents swipe /
     * clear-all). User rule: the app never disconnects by
     * itself, but a user close must not leave the VPN
     * notification behind — and an FGS notification cannot
     * be removed while its service runs, so the tunnel
     * stops too. Pause is the exception: callers check
     * [paused] first and keep everything.
     */
    fun stopAllForTaskRemoval(ctx: Context, source: String) {
        // v3.1.0: Samsung/other OEMs — clearing recents must
        // not close the app or drop the VPN. Xiaomi only.
        if (!TaskRemovalPolicy.stopOnTaskRemoval()) {
            TaskDiag.log(ctx,
                "task removal ($source): ignored on this OEM " +
                    "(${Build.MANUFACTURER}/${Build.BRAND}), VPN stays")
            return
        }
        TaskDiag.log(ctx,
            "task removal ($source): stopping engines, " +
                "cancelling notifications")
        markIntentionalStop(ctx)
        // Only stop engines that actually run — starting a
        // dead engine service just to stop it would load its
        // core for nothing.
        val running = runningEngineClasses(ctx)
        TaskDiag.log(ctx, "task removal: running engines=$running")
        if (Cyber6VpnService::class.java.name in running) runCatching {
            ctx.startService(Intent(ctx, Cyber6VpnService::class.java)
                .setAction(Cyber6VpnService.ACTION_STOP))
        }
        if (XrayVpnService::class.java.name in running) runCatching {
            ctx.startService(Intent(ctx, XrayVpnService::class.java)
                .setAction(XrayVpnService.ACTION_STOP))
        }
        if (MasqueVpnService::class.java.name in running) runCatching {
            ctx.startService(Intent(ctx, MasqueVpnService::class.java)
                .setAction(MasqueVpnService.ACTION_STOP))
        }
        // Share VPN turns off on app close (standing rule).
        FeatureStore.setShareHttp(ctx, false)
        FeatureStore.setShareLan(ctx, false)
        runCatching {
            ctx.stopService(Intent(ctx, ShareProxyService::class.java))
        }
        VpnNotification.cancelAllStale(ctx)
        VpnNotification.scheduleCleanup(ctx)
        markDisconnected(ctx)
    }

    fun setKillSwitchActive(ctx: Context, active: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_KILL_ACTIVE, active).apply()
        updateWidget(ctx)
        if (Build.VERSION.SDK_INT >= 24) {
            runCatching {
                TileService.requestListeningState(
                    ctx, ComponentName(ctx, CyberTileService::class.java)
                )
            }
        }
    }

    fun savePage(ctx: Context, page: Int) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putInt(KEY_PAGE, page).apply()
    }

    fun saveProfile(ctx: Context, profile: Profile) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong(KEY_PROFILE, profile.id)
            .putString(KEY_NAME, profile.name)
            .apply()
    }

    fun lastPage(ctx: Context): Int =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_PAGE, 0)

    fun status(ctx: Context): String =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_STATUS, CoreState.Status.STOPPED.name)
            ?: CoreState.Status.STOPPED.name

    fun profileName(ctx: Context): String =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_NAME, "") ?: ""

    /** Persist the live state and refresh tile + widget. */
    fun onCoreStateChanged(ctx: Context) {
        val st = if (CoreState.status == CoreState.Status.STARTING &&
            status(ctx) == CoreState.Status.STARTED.name &&
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getLong(KEY_PROFILE, -1L) == CoreState.profileId
        ) CoreState.Status.STARTED else CoreState.status
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_STATUS, st.name)
            .apply {
                if (CoreState.profileName.isNotEmpty()) {
                    putString(KEY_NAME, CoreState.profileName)
                }
                if (CoreState.profileId >= 0) {
                    putLong(KEY_PROFILE, CoreState.profileId)
                }
                putString(KEY_ENGINE, CoreState.engine.name)
                if (st == CoreState.Status.STARTED) putBoolean(KEY_PAUSED, false)
                putLong(
                    KEY_STARTED_AT,
                    if (st == CoreState.Status.STARTED) {
                        CoreState.startedAtMillis
                    } else 0L
                )
                if (st != CoreState.Status.STARTED) {
                    putLong(KEY_DOWN_RATE, 0L)
                    putLong(KEY_UP_RATE, 0L)
                }
            }
            .apply()
        updateWidget(ctx)
        if (Build.VERSION.SDK_INT >= 24) {
            runCatching {
                TileService.requestListeningState(
                    ctx, ComponentName(ctx, CyberTileService::class.java)
                )
            }
        }
    }

    /**
     * The profile an external toggle dials: the last used one,
     * else the last section's selection, else any selection.
     */
    fun targetProfile(ctx: Context, profiles: List<Profile>): Profile? {
        if (profiles.isEmpty()) return null
        val lastId = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getLong(KEY_PROFILE, -1L)
        profiles.firstOrNull { it.id == lastId }?.let { return it }
        val ui = ctx.getSharedPreferences("ui", Context.MODE_PRIVATE)
        val keys = listOf(
            "selected_id_v2ray", "selected_id_wg", "selected_id_masque"
        )
        val page = lastPage(ctx).coerceIn(0, 2)
        for (key in listOf(keys[page]) + keys) {
            val id = ui.getLong(key, -1L)
            profiles.firstOrNull { it.id == id }?.let { return it }
        }
        return profiles.first()
    }

    fun updateWidget(ctx: Context) {
        val manager = AppWidgetManager.getInstance(ctx)
        val targets = listOf(
            CyberWidgetSmallProvider::class.java to SIZE_SMALL,
            CyberWidgetMediumProvider::class.java to SIZE_MEDIUM,
            CyberWidgetProvider::class.java to SIZE_LARGE
        )
        for ((cls, size) in targets) {
            val ids = manager.getAppWidgetIds(ComponentName(ctx, cls))
            if (ids.isEmpty()) continue
            val views = buildWidgetViews(ctx, size)
            ids.forEach { manager.updateAppWidget(it, views) }
        }
    }

    const val SIZE_SMALL = 1
    const val SIZE_MEDIUM = 2
    const val SIZE_LARGE = 3

    fun buildWidgetViews(ctx: Context, size: Int = SIZE_LARGE): RemoteViews {
        val st = status(ctx)
        val active = st == CoreState.Status.STARTED.name ||
            st == CoreState.Status.STARTING.name
        val statusText = if (killSwitchActive(ctx)) "Blocked — kill switch"
        else when (st) {
            CoreState.Status.STARTED.name -> "Connected"
            CoreState.Status.STARTING.name -> "Connecting…"
            CoreState.Status.STOPPING.name -> "Disconnecting…"
            CoreState.Status.ERROR.name -> "Connection failed"
            else -> "Disconnected"
        }
        val layout = when (size) {
            SIZE_SMALL -> R.layout.widget_cyber6_small
            SIZE_MEDIUM -> R.layout.widget_cyber6_medium
            else -> R.layout.widget_cyber6
        }
        val views = RemoteViews(ctx.packageName, layout)
        views.setTextViewText(
            R.id.widget_status,
            if (size == SIZE_SMALL) "●" else statusText
        )
        views.setTextColor(
            R.id.widget_status,
            when {
                killSwitchActive(ctx) -> Color.parseColor("#EF7D7D")
                st == CoreState.Status.STARTED.name -> Color.parseColor("#34D17B")
                st == CoreState.Status.ERROR.name -> Color.parseColor("#EF7D7D")
                else -> Color.parseColor("#7DD3FC")
            }
        )
        if (size != SIZE_SMALL) {
            val name = profileName(ctx)
            views.setTextViewText(
                R.id.widget_profile,
                if (name.isEmpty()) "Cyber6" else name
            )
            views.setTextViewText(
                R.id.widget_button,
                if (active) "Disconnect" else "Connect"
            )
            views.setTextColor(
                R.id.widget_button,
                if (active) Color.parseColor("#34D17B")
                else Color.parseColor("#38BDF8")
            )
        }
        if (size == SIZE_LARGE) {
            val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val startedAt = prefs.getLong(KEY_STARTED_AT, 0L)
            views.setTextViewText(
                R.id.widget_duration,
                if (startedAt > 0L) {
                    SessionTimer.formatElapsed(
                        startedAt, System.currentTimeMillis()
                    )
                } else "00:00"
            )
            val downRate = prefs.getLong(KEY_DOWN_RATE, 0L)
            val upRate = prefs.getLong(KEY_UP_RATE, 0L)
            val downTotal = prefs.getLong(KEY_DOWN_TOTAL, 0L)
            val upTotal = prefs.getLong(KEY_UP_TOTAL, 0L)
            views.setTextViewText(
                R.id.widget_speeds,
                "↓ ${formatBytes(downRate)}/s · ↑ ${formatBytes(upRate)}/s"
            )
            views.setTextViewText(
                R.id.widget_totals,
                "↓ ${formatBytes(downTotal)} · ↑ ${formatBytes(upTotal)}"
            )
            var loc = prefs.getString(KEY_LOCATION, null).orEmpty()
            var ip = prefs.getString(KEY_IP, null).orEmpty()
            if (loc.isEmpty() || ip.isEmpty()) {
                val memIp = ExitInfo.exitIp ?: DirectInfo.ip
                val memCountry = ExitInfo.country ?: DirectInfo.country
                val memCode = ExitInfo.countryCode ?: DirectInfo.countryCode
                if (ip.isEmpty()) ip = memIp.orEmpty()
                if (loc.isEmpty()) loc = listOf(
                    ExitInfo.flagEmoji(memCode), memCountry.orEmpty()
                ).filter { it.isNotEmpty() }.joinToString(" ")
            }
            val locLine = listOf(loc, ip).filter { it.isNotEmpty() }
                .joinToString(" · ")
            views.setTextViewText(R.id.widget_location, locLine)
            views.setTextViewText(
                R.id.widget_location,
                locLine.ifEmpty { "…" }
            )
            views.setViewVisibility(
                R.id.widget_location, android.view.View.VISIBLE
            )
            views.setViewVisibility(R.id.widget_ip, android.view.View.GONE)
        }
        val intent = Intent(ctx, ExternalToggleActivity::class.java)
            .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val pending = PendingIntent.getActivity(
            ctx, 71, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        views.setOnClickPendingIntent(R.id.widget_root, pending)
        if (size != SIZE_SMALL) {
            views.setOnClickPendingIntent(R.id.widget_button, pending)
            views.setViewVisibility(
                R.id.widget_switch, android.view.View.VISIBLE
            )
            val switchIntent = Intent(ctx, SwitchActivity::class.java)
                .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            views.setOnClickPendingIntent(
                R.id.widget_switch,
                PendingIntent.getActivity(
                    ctx, 73, switchIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or
                        PendingIntent.FLAG_IMMUTABLE
                )
            )
        }
        if (size == SIZE_LARGE) {
            val isPaused = paused(ctx)
            views.setTextViewText(
                R.id.widget_pause, if (isPaused) "Resume" else "Pause"
            )
            views.setViewVisibility(
                R.id.widget_pause, android.view.View.VISIBLE
            )
            val pauseIntent = Intent(ctx, ExternalToggleActivity::class.java)
                .setAction("com.cyber6.client.action.WIDGET_PAUSE")
                .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            views.setOnClickPendingIntent(
                R.id.widget_pause,
                PendingIntent.getActivity(
                    ctx, 74, pauseIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or
                        PendingIntent.FLAG_IMMUTABLE
                )
            )
        }
        return views
    }

    private fun formatBytes(bytes: Long): String {
        if (bytes < 0) return "—"
        val units = arrayOf("B", "KB", "MB", "GB", "TB")
        var value = bytes.toDouble()
        var unit = 0
        while (value >= 1024 && unit < units.size - 1) {
            value /= 1024
            unit++
        }
        return if (unit == 0) "$bytes B"
        else String.format(java.util.Locale.US, "%.1f %s", value, units[unit])
    }
}

/** No-display trampoline for tile/widget taps. */
class ExternalToggleActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent?.action == "com.cyber6.client.action.WIDGET_PAUSE") {
            val isPaused = ExternalState.paused(this)
            if (!isPaused && ExternalState.status(this) !=
                CoreState.Status.STARTED.name) {
                finish(); return
            }
            val svc = when (ExternalState.engine(this)) {
                CoreEngine.XRAY.name -> Intent(this, XrayVpnService::class.java)
                    .setAction(
                        if (isPaused) XrayVpnService.ACTION_RESUME
                        else XrayVpnService.ACTION_PAUSE
                    )
                CoreEngine.MASQUE.name -> Intent(this, MasqueVpnService::class.java)
                    .setAction(
                        if (isPaused) MasqueVpnService.ACTION_RESUME
                        else MasqueVpnService.ACTION_PAUSE
                    )
                else -> Intent(this, Cyber6VpnService::class.java)
                    .setAction(
                        if (isPaused) Cyber6VpnService.ACTION_RESUME
                        else Cyber6VpnService.ACTION_PAUSE
                    )
            }
            ExternalState.setPaused(this, !isPaused)
            startService(svc)
            finish()
            return
        }
        val main = MainActivity.instanceRef?.get()
        if (main != null) {
            main.externalToggle()
        } else {
            startActivity(
                Intent(this, MainActivity::class.java)
                    .setAction(MainActivity.ACTION_EXTERNAL_TOGGLE)
                    .setFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP
                    )
            )
        }
        finish()
    }
}

class CyberTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        val intent = Intent(this, ExternalToggleActivity::class.java)
            .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) {
            val pending = PendingIntent.getActivity(
                this, 72, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            startActivityAndCollapse(pending)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
        // The state flips asynchronously; re-read shortly after.
        Handler(Looper.getMainLooper()).postDelayed({ refreshTile() }, 800)
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val st = ExternalState.status(this)
        tile.label = "Cyber6"
        tile.state = when (st) {
            CoreState.Status.STARTED.name -> Tile.STATE_ACTIVE
            CoreState.Status.STARTING.name,
            CoreState.Status.STOPPING.name -> Tile.STATE_UNAVAILABLE
            else -> Tile.STATE_INACTIVE
        }
        if (Build.VERSION.SDK_INT >= 29) {
            tile.subtitle = if (ExternalState.killSwitchActive(this)) {
                "Blocked — kill switch"
            } else when (st) {
                CoreState.Status.STARTED.name ->
                    ExternalState.profileName(this).ifEmpty { "Connected" }
                CoreState.Status.STARTING.name -> "Connecting…"
                CoreState.Status.STOPPING.name -> "Disconnecting…"
                CoreState.Status.ERROR.name -> "Connection failed"
                else -> "Disconnected"
            }
        }
        tile.icon = Icon.createWithResource(this, R.drawable.ic_tile_cyber6)
        tile.updateTile()
    }
}

/** Large 2×2 widget with duration, speeds, IP and location. */
class CyberWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        val views = ExternalState.buildWidgetViews(
            context, ExternalState.SIZE_LARGE
        )
        appWidgetIds.forEach { appWidgetManager.updateAppWidget(it, views) }
    }
}

/** Small 1×1 widget: status dot + name, tap toggles. */
class CyberWidgetSmallProvider : AppWidgetProvider() {
    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        val views = ExternalState.buildWidgetViews(
            context, ExternalState.SIZE_SMALL
        )
        appWidgetIds.forEach { appWidgetManager.updateAppWidget(it, views) }
    }
}

/** Medium 1×2 widget: status, profile and Connect button. */
class CyberWidgetMediumProvider : AppWidgetProvider() {
    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        val views = ExternalState.buildWidgetViews(
            context, ExternalState.SIZE_MEDIUM
        )
        appWidgetIds.forEach { appWidgetManager.updateAppWidget(it, views) }
    }
}

/**
 * Direct (no-UI) connect of one profile — the boot path.
 * Mirrors MainActivity.startConnect/startVpnService without
 * Smart Connect, auto-scan, watchdogs or toasts; VPN consent
 * must already be granted or this returns false.
 */
object DirectConnect {
    fun connect(ctx: Context, sel: Profile): Boolean {
        if (VpnService.prepare(ctx) != null) return false
        runCatching {
            ctx.startService(Intent(ctx, Cyber6VpnService::class.java)
                .setAction(Cyber6VpnService.ACTION_DISMISS_PAUSED))
            ctx.startService(Intent(ctx, XrayVpnService::class.java)
                .setAction(XrayVpnService.ACTION_DISMISS_PAUSED))
            ctx.startService(Intent(ctx, MasqueVpnService::class.java)
                .setAction(MasqueVpnService.ACTION_DISMISS_PAUSED))
        }
        val engine = EngineRouter.engineFor(
            sel.badge, sel.raw, EngineOverride.fromStored(sel.engine)
        )
        ExternalState.saveProfile(ctx, sel)
        when (engine) {
            CoreEngine.MASQUE -> {
                CoreLog.clear()
                File(ctx.filesDir, MasqueVpnService.CONFIG_FILE).writeText(sel.raw)
                CoreState.setStarting(sel.name, sel.id, CoreEngine.MASQUE, 0)
                val perApp = PerAppStore.selection(ctx)
                val intent = Intent(ctx, MasqueVpnService::class.java)
                    .setAction(MasqueVpnService.ACTION_START)
                    .putExtra(MasqueVpnService.EXTRA_NAME, sel.name)
                    .putExtra(MasqueVpnService.EXTRA_ID, sel.id)
                    .putExtra(
                        MasqueVpnService.EXTRA_IRAN_MODE,
                        FeatureStore.iranMode(ctx)
                    )
                    .putExtra(
                        MasqueVpnService.EXTRA_CUSTOM_ROUTING,
                        CustomRouting.encodeToString(
                            FeatureStore.customRouting(ctx)
                        )
                    )
                perApp.includePackages()?.let {
                    intent.putExtra(MasqueVpnService.EXTRA_INCLUDE, it.toTypedArray())
                }
                perApp.excludePackages()?.let {
                    intent.putExtra(MasqueVpnService.EXTRA_EXCLUDE, it.toTypedArray())
                }
                startForeground(ctx, intent)
            }
            CoreEngine.XRAY -> {
                XrayBridge.resetTrail(ctx, sel.id, sel.name)
                when (val result = XrayConfigBuilder.buildConnect(
                    sel.badge, sel.raw,
                    iranMode = FeatureStore.iranMode(ctx),
                    tlsFragment = sel.tlsFragment,
                    customRouting = FeatureStore.customRouting(ctx),
                    blockQuic = FeatureStore.blockQuic(ctx),
                    shareLan = FeatureStore.shareLan(ctx),
                    shareHttp = FeatureStore.shareHttp(ctx),
                    blockAds = FeatureStore.blockAds(ctx),
                    preventWebRtc = FeatureStore.preventWebRtc(ctx),
                    preventIpv6 = FeatureStore.preventIpv6(ctx),
                    logDir = ctx.filesDir.absolutePath
                )) {
                    is XrayConfigBuilder.BuildResult.Err -> {
                        CoreState.setError(result.message)
                        return false
                    }
                    is XrayConfigBuilder.BuildResult.Ok -> {
                        val probeError = HevTunnel.load()
                        if (probeError != null) {
                            CoreState.setError(probeError)
                            return false
                        }
                        File(ctx.filesDir, XrayVpnService.CONFIG_FILE)
                            .writeText(result.json)
                        CoreState.setStarting(sel.name, sel.id, CoreEngine.XRAY, 0)
                        val perApp = PerAppStore.selection(ctx)
                        val intent = Intent(ctx, XrayVpnService::class.java)
                            .setAction(XrayVpnService.ACTION_START)
                            .putExtra(XrayVpnService.EXTRA_NAME, sel.name)
                            .putExtra(XrayVpnService.EXTRA_ID, sel.id)
                        perApp.includePackages()?.let {
                            intent.putExtra(
                                XrayVpnService.EXTRA_INCLUDE, it.toTypedArray()
                            )
                        }
                        perApp.excludePackages()?.let {
                            intent.putExtra(
                                XrayVpnService.EXTRA_EXCLUDE, it.toTypedArray()
                            )
                        }
                        startForeground(ctx, intent)
                        XrayBridge.appendTrail(
                            ctx, XrayBridge.TRAIL_SERVICE_START_ISSUED, sel.id
                        )
                    }
                }
            }
            CoreEngine.SINGBOX -> {
                when (val result = ConfigBuilder.build(
                    sel.badge, sel.raw, PerAppStore.selection(ctx),
                    iranMode = FeatureStore.iranMode(ctx),
                    customRouting = FeatureStore.customRouting(ctx),
                    blockQuic = FeatureStore.blockQuic(ctx),
                    shareLan = FeatureStore.shareLan(ctx),
                    shareHttp = FeatureStore.shareHttp(ctx),
                    blockAds = FeatureStore.blockAds(ctx),
                    preventWebRtc = FeatureStore.preventWebRtc(ctx),
                    preventIpv6 = FeatureStore.preventIpv6(ctx)
                )) {
                    is ConfigBuilder.BuildResult.Err -> {
                        CoreState.setError(result.message)
                        return false
                    }
                    is ConfigBuilder.BuildResult.Ok -> {
                        File(ctx.filesDir, BoxRunner.CONFIG_FILE)
                            .writeText(result.json)
                        BoxRunner.saveProfileName(ctx, sel.name)
                        BoxRunner.saveProfileId(ctx, sel.id)
                        CoreState.setStarting(
                            sel.name, sel.id, CoreEngine.SINGBOX, 0
                        )
                        startForeground(
                            ctx,
                            Intent(ctx, Cyber6VpnService::class.java)
                                .setAction(Cyber6VpnService.ACTION_START)
                        )
                    }
                }
            }
        }
        return true
    }

    private fun startForeground(ctx: Context, intent: Intent) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            ctx.startForegroundService(intent)
        } else {
            ctx.startService(intent)
        }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        if (!FeatureStore.autoConnectBoot(context)) return
        val service = Intent(context, AutoConnectService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(service)
        } else {
            context.startService(service)
        }
    }
}

/**
 * Waits (up to 60 s) for a usable network after boot, then
 * dials the last used profile directly and stops itself.
 */
class AutoConnectService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var callback: ConnectivityManager.NetworkCallback? = null
    private var done = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIF_ID, buildNotification())
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE)
            as ConnectivityManager
        if (hasUsableNetwork(cm)) {
            handler.postDelayed({ fire() }, 3_000)
        } else {
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    handler.postDelayed({ fire() }, 2_000)
                }
            }
            callback = cb
            runCatching {
                cm.registerNetworkCallback(
                    NetworkRequest.Builder()
                        .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        .build(),
                    cb
                )
            }
            handler.postDelayed({ fire() }, 60_000)
        }
        return START_NOT_STICKY
    }

    private fun hasUsableNetwork(cm: ConnectivityManager): Boolean {
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun fire() {
        if (done) return
        done = true
        callback?.let { cb ->
            runCatching {
                (getSystemService(Context.CONNECTIVITY_SERVICE)
                    as ConnectivityManager).unregisterNetworkCallback(cb)
            }
        }
        if (FeatureStore.autoConnectBoot(this) && !CoreState.isActive) {
            val profiles = ProfileStore.load(this)
            ExternalState.targetProfile(this, profiles)?.let { sel ->
                // v3.0.4: auto-connect must keep Smart Connect /
                // auto-scan — those flows live in MainActivity, so
                // route through the same trampoline the widget/QS
                // tile use instead of dialling directly. Profiles
                // with no smart feature keep the direct path.
                val isV2ray = sel.badge !in ProfileBadges.WG &&
                    sel.badge != MasqueProfile.BADGE
                val smartPath = (isV2ray && FeatureStore.smartConnect(this)) ||
                    ((sel.badge == "WARP" || sel.badge == "MASQUE") &&
                        FeatureStore.autoScan(this))
                if (smartPath) {
                    runCatching {
                        startActivity(
                            Intent(this, ExternalToggleActivity::class.java)
                                .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }.onFailure {
                        runCatching { DirectConnect.connect(this, sel) }
                    }
                } else {
                    runCatching { DirectConnect.connect(this, sel) }
                }
            }
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        runCatching {
            (getSystemService(Context.NOTIFICATION_SERVICE)
                as NotificationManager).cancel(NOTIF_ID)
        }
        super.onDestroy()
    }

    private fun buildNotification(): Notification {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE)
            as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL, "Cyber6 auto-connect",
                    NotificationManager.IMPORTANCE_LOW
                )
            )
        }
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL)
        } else {
            @Suppress("DEPRECATION") Notification.Builder(this)
        }
        return builder
            .setContentTitle("Cyber6")
            .setContentText("Auto-connecting…")
            .setSmallIcon(R.drawable.ic_stat_cyber6)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val CHANNEL = "auto_connect"
        private const val NOTIF_ID = 73
    }
}

/**
 * v2.7.0 — Kill Switch (ROADMAP item 10). When an established
 * tunnel drops unexpectedly, a blocking VPN takes its place:
 * every app's traffic routes into a TUN that forwards nothing,
 * until the user reconnects (the real tunnel replaces it) or
 * releases it from its notification. Cyber6 itself is excluded
 * so reconnect/ping traffic still works. Activation waits 5 s
 * so Smart Connect / auto-scan retries and section switches
 * can re-establish first; a new attempt cancels it.
 */
object KillSwitch {
    private val handler = Handler(Looper.getMainLooper())
    private var wasStarted = false
    private var pending: Runnable? = null

    fun onCoreStateChanged(ctx: Context) {
        when (CoreState.status) {
            CoreState.Status.STARTED -> {
                wasStarted = true
                cancelPending()
            }
            CoreState.Status.STARTING -> cancelPending()
            CoreState.Status.STOPPING -> Unit
            CoreState.Status.STOPPED, CoreState.Status.ERROR -> {
                val dropped = wasStarted
                wasStarted = false
                if (!dropped) return
                if (!FeatureStore.killSwitch(ctx)) return
                if (FeatureStore.proxyMode(ctx) &&
                    CoreState.engine != CoreEngine.MASQUE) return
                if (ExternalState.intentionalStopRecent(ctx)) return
                cancelPending()
                val runnable = Runnable {
                    pending = null
                    if (!FeatureStore.killSwitch(ctx)) return@Runnable
                    if (ExternalState.intentionalStopRecent(ctx)) return@Runnable
                    if (CoreState.isActive) return@Runnable
                    if (VpnService.prepare(ctx) != null) return@Runnable
                    val intent = Intent(ctx, KillSwitchVpnService::class.java)
                        .setAction(KillSwitchVpnService.ACTION_ENGAGE)
                    runCatching {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            ctx.startForegroundService(intent)
                        } else {
                            ctx.startService(intent)
                        }
                    }
                }
                pending = runnable
                handler.postDelayed(runnable, 5_000)
            }
        }
    }

    private fun cancelPending() {
        pending?.let { handler.removeCallbacks(it) }
        pending = null
    }
}

class KillSwitchVpnService : VpnService() {
    private var tun: android.os.ParcelFileDescriptor? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_RELEASE, ACTION_DISMISS -> {
                release()
                return START_NOT_STICKY
            }
            else -> engage()
        }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Diagnostic only: never auto-disconnect/release.
        TaskDiag.log(this, "kill switch onTaskRemoved (not releasing)")
        super.onTaskRemoved(rootIntent)
    }

    private fun engage() {
        if (tun != null) return
        val builder = Builder()
            .setSession("Cyber6 Kill Switch")
            .setMtu(1500)
            .addAddress("10.6.6.1", 32)
            .addRoute("0.0.0.0", 0)
            .addDnsServer("1.1.1.1")
            .setBlocking(false)
        runCatching {
            builder.addAddress("fd00:6::1", 128)
            builder.addRoute("::", 0)
        }
        // Cyber6 itself stays out so reconnect can work.
        runCatching { builder.addDisallowedApplication(packageName) }
        tun = runCatching { builder.establish() }.getOrNull()
        if (tun == null) {
            stopSelf()
            return
        }
        ExternalState.setKillSwitchActive(this, true)
        startForeground(NOTIF_ID, buildNotification())
    }

    private fun release() {
        runCatching { tun?.close() }
        tun = null
        ExternalState.setKillSwitchActive(this, false)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onRevoke() {
        // A real tunnel (or another VPN) replaced us.
        runCatching { tun?.close() }
        tun = null
        ExternalState.setKillSwitchActive(this, false)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        super.onRevoke()
    }

    override fun onDestroy() {
        runCatching { tun?.close() }
        tun = null
        ExternalState.setKillSwitchActive(this, false)
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        runCatching {
            (getSystemService(Context.NOTIFICATION_SERVICE)
                as NotificationManager).cancel(NOTIF_ID)
        }
        super.onDestroy()
    }

    private fun buildNotification(): Notification {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE)
            as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL, "Cyber6 kill switch",
                    NotificationManager.IMPORTANCE_DEFAULT
                )
            )
        }
        val reconnect = PendingIntent.getActivity(
            this, 74,
            Intent(this, ExternalToggleActivity::class.java)
                .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val release = PendingIntent.getService(
            this, 75,
            Intent(this, KillSwitchVpnService::class.java)
                .setAction(ACTION_RELEASE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL)
        } else {
            @Suppress("DEPRECATION") Notification.Builder(this)
        }
        return builder
            .setContentTitle("Cyber6 — Kill switch")
            .setContentText("Tunnel dropped. Traffic is blocked.")
            .setSmallIcon(R.drawable.ic_stat_cyber6)
            .setOngoing(true)
            .addAction(
                Notification.Action.Builder(null, "Reconnect", reconnect).build()
            )
            .addAction(
                Notification.Action.Builder(null, "Release", release).build()
            )
            .build()
    }

    companion object {
        const val ACTION_ENGAGE = "com.cyber6.client.action.KILL_ENGAGE"
        const val ACTION_RELEASE = "com.cyber6.client.action.KILL_RELEASE"
        const val ACTION_DISMISS = "com.cyber6.client.action.KILL_DISMISS"
        private const val CHANNEL = "kill_switch"
        private const val NOTIF_ID = 76
    }
}

/**
 * Cross-process heartbeat, DIAGNOSTIC ONLY since 2026-12-13:
 * TaskGuardService (main process) rewrites this file every
 * 2 s while a tunnel is up and the Logs page shows its age.
 * It no longer triggers a stop — the guard is a plain
 * background service that Android/MIUI kills in the
 * background, and treating that as clear-all disconnected
 * live tunnels. The stop trigger is task removal; see
 * [TaskHeartbeat.watch].
 */
/**
 * Diagnostic trail for the recents clear-all stop, readable
 * from the Logs page after a Xiaomi test: guard starts, task
 * seen/lost, watchdog firings and the last stop reason.
 * A file because the writers live in three processes.
 */
object TaskDiag {
    private const val FILE = "task_diag.log"
    private const val CAP = 40

    @Synchronized
    fun log(ctx: Context, event: String) {
        runCatching {
            val f = File(ctx.filesDir, FILE)
            val lines = if (f.exists()) f.readLines() else emptyList()
            val stamp = java.text.SimpleDateFormat(
                "HH:mm:ss", java.util.Locale.US)
                .format(java.util.Date())
            (lines + "$stamp $event").takeLast(CAP)
                .joinToString("\n")
                .let { f.writeText(it) }
        }
    }

    fun last(ctx: Context): String = runCatching {
        File(ctx.filesDir, FILE).readLines().lastOrNull()
    }.getOrNull() ?: "-"

    fun summary(ctx: Context): String {
        val age = TaskHeartbeat.ageMs(ctx)
        val guard = when {
            age < 0 -> "no heartbeat"
            age <= TaskHeartbeat.STALE_MS -> "alive (${age / 1000}s)"
            else -> "stale (${age / 1000}s)"
        }
        return "TaskGuard: $guard · last: ${last(ctx)}"
    }
}

/**
 * v3.0.7: pure task-removal decision (JVM-tested).
 * Stop only when a MainActivity task was SEEN and then
 * vanished for two consecutive checks while not Paused.
 *  - Never seen (widget/QS/boot connect): never stop.
 *  - Task still in recents (background reclaim): present,
 *    never stop — the v3.0.4 regression cannot return.
 *  - Paused while task gone: disarm until the task is seen
 *    again, so Resume from the Pause notification (no task)
 *    is not instantly stopped.
 */
/**
 * v3.1.0 OEM task-removal policy (user reports 2026-12-15):
 * the Xiaomi notification fix is user-confirmed — on
 * Xiaomi/Redmi/POCO (MIUI/HyperOS) removing the task stops
 * the engines so no FGS notification is left behind. On
 * Samsung (and everywhere else) clearing recents must NOT
 * close the app or drop the VPN; only stopping the app
 * from Active apps / force-stop ends it, which Android
 * itself enforces. Pure/JVM-tested; real OEM behaviour is
 * only provable on the phones.
 */
object TaskRemovalPolicy {
    fun stopOnTaskRemoval(manufacturer: String?, brand: String?): Boolean {
        val m = manufacturer.orEmpty().lowercase()
        val b = brand.orEmpty().lowercase()
        return m.contains("xiaomi") || b.contains("xiaomi") ||
            b.contains("redmi") || b.contains("poco")
    }

    fun stopOnTaskRemoval(): Boolean =
        stopOnTaskRemoval(Build.MANUFACTURER, Build.BRAND)
}

class TaskGoneTracker {
    private var sawTask = false
    private var missingChecks = 0
    private var disarmed = false

    /** True exactly once: the user removed the task. */
    fun onCheck(taskPresent: Boolean, paused: Boolean): Boolean {
        if (taskPresent) {
            sawTask = true
            missingChecks = 0
            disarmed = false
            return false
        }
        if (!sawTask || disarmed) return false
        if (paused) {
            disarmed = true
            missingChecks = 0
            return false
        }
        return ++missingChecks >= 2
    }
}

object TaskHeartbeat {
    private const val FILE = "task_heartbeat"
    const val STALE_MS = 8_000L

    private fun file(ctx: Context) = File(ctx.filesDir, FILE)

    /**
     * Beat format: "<millis> <guardSessionId>", kept for the
     * Logs diagnostic line only.
     */
    fun beat(ctx: Context, session: Long) {
        runCatching {
            file(ctx).writeText(
                "${System.currentTimeMillis()} $session")
        }
    }

    fun clear(ctx: Context) {
        runCatching { file(ctx).delete() }
    }

    private fun read(ctx: Context): Pair<Long, Long>? =
        runCatching {
            val parts = file(ctx).readText().trim().split(" ")
            val at = parts.getOrNull(0)?.toLongOrNull()
                ?: return null
            at to (parts.getOrNull(1)?.toLongOrNull() ?: 0L)
        }.getOrNull()

    /** Age of the last beat, or -1 when there is none. */
    fun ageMs(ctx: Context): Long {
        val (at, _) = read(ctx) ?: return -1L
        return System.currentTimeMillis() - at
    }

    /**
     * v3.0.7: task-removal watchdog. The app never
     * disconnects by itself (user rule) — but when the USER
     * removes the app task (recents swipe / clear-all) the
     * VPN notification must not stay behind, which means
     * the engine stops ([onStale]). Pause is exempt via
     * [TaskGoneTracker]. MIUI often delivers no
     * onTaskRemoved to :xray/:masque services, so each
     * engine polls task presence itself; the guard process
     * being reclaimed does NOT fire this (task still in
     * recents = present).
     */
    fun watch(
        ctx: Context, armed: AtomicBoolean, label: String,
        onStale: () -> Unit
    ) {
        // v3.1.0: no task-removal watchdog off Xiaomi —
        // recents clear must never stop the tunnel there.
        if (!TaskRemovalPolicy.stopOnTaskRemoval()) {
            TaskDiag.log(ctx,
                "watchdog[$label]: disabled on this OEM")
            return
        }
        val appCtx = ctx.applicationContext
        Thread {
            val tracker = TaskGoneTracker()
            var loggedSeen = false
            while (armed.get()) {
                val present = mainTaskPresent(appCtx)
                if (present && !loggedSeen) {
                    loggedSeen = true
                    TaskDiag.log(appCtx,
                        "watchdog[$label]: main task seen")
                }
                if (tracker.onCheck(
                        present, ExternalState.paused(appCtx))
                ) {
                    TaskDiag.log(appCtx,
                        "watchdog[$label]: main task removed by " +
                            "user — stopping engine")
                    runCatching { onStale() }
                    break
                }
                runCatching { Thread.sleep(2_000L) }
            }
        }.apply { isDaemon = true; start() }
    }

    /** True while a MainActivity task exists in recents. */
    fun mainTaskPresent(ctx: Context): Boolean = runCatching {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE)
            as android.app.ActivityManager
        am.appTasks.any { task ->
            val info = task.taskInfo
            val comp = info.baseActivity
                ?: info.baseIntent?.component
                ?: info.topActivity
            comp != null && comp.packageName == ctx.packageName &&
                comp.className == MainActivity::class.java.name
        }
    }.getOrDefault(false)
}

/**
 * Recents-swipe guard, MAIN process. The Xray and MASQUE
 * engines run in :xray / :masque processes. On MIUI neither
 * they nor this guard reliably receive onTaskRemoved on
 * clear-all (device report 2026-12-13: notification and VPN
 * stayed up), so three mechanisms stack:
 *  1. onTaskRemoved here (stock Android path),
 *  2. task polling: once a MainActivity task was seen and
 *     then vanishes, the user cleared recents — stop all,
 *  3. each engine process polls the same task presence
 *     itself, so clear-all still stops the tunnel even if
 *     this process is killed outright — while a background
 *     reclaim of this process (task still in recents) does
 *     NOT stop anything.
 * The stop is intentional: kill switch must not engage.
 */
class TaskGuardService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private val tracker = TaskGoneTracker()
    private var stopped = false
    // Unique per guard instance/process: a changed session in
    // the heartbeat file tells engines the main process died.
    private val session = System.nanoTime()

    private val loop = object : Runnable {
        override fun run() {
            if (stopped) return
            TaskHeartbeat.beat(this@TaskGuardService, session)
            // v3.0.7: user removed the task (not Paused) ->
            // stop engines + cancel every stale notification.
            // Background reclaim keeps the task in recents, so
            // this cannot fire by itself.
            if (TaskRemovalPolicy.stopOnTaskRemoval() &&
                tracker.onCheck(
                    mainTaskPresent(),
                    ExternalState.paused(this@TaskGuardService))
            ) {
                ExternalState.stopAllForTaskRemoval(
                    this@TaskGuardService, "guard poll")
                stopSelf()
                return
            }
            handler.postDelayed(this, 2_000L)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(
        intent: Intent?, flags: Int, startId: Int
    ): Int {
        stopped = false
        TaskHeartbeat.beat(this, session)
        TaskDiag.log(this, "guard started")
        handler.removeCallbacks(loop)
        handler.post(loop)
        // NOT sticky: no need to resurrect after clear-all;
        // the engine-side task watchdogs handle that path.
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // v3.0.7: the user closed the app. Unless Paused
        // (Pause notification stays for Resume), stop the
        // engines and cancel every notification — a leftover
        // FGS notification on Xiaomi is the bug being fixed.
        if (ExternalState.paused(this)) {
            TaskDiag.log(this,
                "guard onTaskRemoved: paused, keeping notification")
        } else {
            ExternalState.stopAllForTaskRemoval(
                this, "guard onTaskRemoved")
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        stopped = true
        handler.removeCallbacks(loop)
        TaskDiag.log(this, "guard destroyed")
        super.onDestroy()
    }

    private fun mainTaskPresent(): Boolean =
        TaskHeartbeat.mainTaskPresent(this)

    companion object {
        fun start(ctx: Context) {
            val ok = runCatching {
                ctx.startService(Intent(ctx, TaskGuardService::class.java))
            }.isSuccess
            if (!ok) TaskDiag.log(ctx, "guard start FAILED")
        }

        /** Intentional stop: heartbeat off, guard down. */
        fun stop(ctx: Context) {
            TaskDiag.log(ctx, "intentional stop")
            TaskHeartbeat.clear(ctx)
            runCatching {
                ctx.stopService(Intent(ctx, TaskGuardService::class.java))
            }
        }
    }
}

/**
 * v3.0.6 — delayed VPN-notification cleanup (MIUI keeps the
 * FGS notification after close-all even though the tunnel is
 * down). Fired by [VpnNotification.scheduleCleanup] alarms;
 * cancels only while fully disconnected and not Paused, so a
 * reconnect or Pause in the meantime keeps its notification.
 * Never disconnects anything.
 */
class NotifCleanupReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val status = ExternalState.statusName(context)
        val statusLive = status == CoreState.Status.STARTED.name ||
            status == CoreState.Status.STARTING.name
        // v3.0.7: persisted status lies after clear-all kills
        // the processes. A tunnel is live only if an engine
        // service actually runs.
        val engineRunning = ExternalState.engineServiceRunning(context)
        val paused = ExternalState.paused(context)
        TaskDiag.log(context,
            "notif cleanup check: status=$status " +
                "engineRunning=$engineRunning paused=$paused")
        if (paused) return // Pause keeps its notification.
        if (statusLive && engineRunning) return // real tunnel.
        VpnNotification.cancelAllStale(context)
        if (statusLive && !engineRunning) {
            // Dead session with a stale STARTED status:
            // settle widget/QS/notification to disconnected.
            ExternalState.markDisconnected(context)
        }
        TaskDiag.log(context,
            "notif cleanup: cancelled stale notifications")
    }

    companion object {
        const val ACTION = "com.cyber6.client.NOTIF_CLEANUP"
    }
}
