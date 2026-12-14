package com.cyber6.client

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Icon

/**
 * v1.9.3 — the shared foreground-notification shape for all
 * three engines (user request): Pause/Resume beside
 * Disconnect, a live connection-duration chronometer, and
 * the exit location line once MainActivity's ExitInfo lookup
 * resolves it (pushed to the service via ACTION_LOCATION).
 */
object VpnNotification {

    const val ID = 1001
    const val EXTRA_LOCATION = "location"

    /** Remove the shared VPN notification (never on Pause). */
    fun cancel(ctx: Context) {
        runCatching {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE)
                as android.app.NotificationManager
            // v3.0.6: MIUI keeps the FGS notification after
            // stopForeground(REMOVE) alone (field report, twice).
            // Cancel every VPN notification id explicitly,
            // including the legacy 1002/1003.
            nm.cancel(ID)
            nm.cancel(1002)
            nm.cancel(1003)
            nm.cancel(73) // auto-connect FGS
        }
    }

    /**
     * v3.0.7: cancel EVERY Cyber6 notification that can be
     * stale after close-all / full disconnect: VPN 1001-1003,
     * auto-connect 73, kill-switch 76 (only when not actually
     * blocking) and Share 77 (only when Share is off). The
     * user kept seeing a leftover notification on Xiaomi
     * after closing the app; whichever of these it was, it
     * goes now. Never call while Paused (Pause keeps its
     * notification for Resume).
     */
    fun cancelAllStale(ctx: Context) {
        runCatching {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE)
                as android.app.NotificationManager
            nm.cancel(ID)
            nm.cancel(1002)
            nm.cancel(1003)
            nm.cancel(73)
            if (!ExternalState.killSwitchActive(ctx)) nm.cancel(76)
            if (!FeatureStore.shareHttp(ctx) &&
                !FeatureStore.shareLan(ctx)
            ) nm.cancel(77)
        }
    }

    /**
     * v3.0.6: schedule delayed re-cancels after a full
     * disconnect. MIUI can resurrect/keep the notification
     * when the task is cleared right after disconnect, when
     * no app code runs anymore; an alarm wakes the cleanup
     * receiver, which cancels only if still disconnected
     * and not Paused (Pause keeps its notification).
     */
    fun scheduleCleanup(ctx: Context) {
        runCatching {
            val am = ctx.getSystemService(Context.ALARM_SERVICE)
                as android.app.AlarmManager
            val now = System.currentTimeMillis()
            // v3.0.7: four stages — MIUI can resurrect the
            // notification well after the first cancels.
            for ((code, delay) in listOf(
                6101 to 2_000L, 6102 to 8_000L,
                6103 to 20_000L, 6104 to 45_000L
            )) {
                val pi = PendingIntent.getBroadcast(
                    ctx, code,
                    Intent(ctx, NotifCleanupReceiver::class.java)
                        .setAction(NotifCleanupReceiver.ACTION),
                    PendingIntent.FLAG_IMMUTABLE or
                        PendingIntent.FLAG_UPDATE_CURRENT
                )
                am.setAndAllowWhileIdle(
                    android.app.AlarmManager.RTC_WAKEUP, now + delay, pi)
            }
        }
    }

    fun build(
        ctx: Context,
        channelId: String,
        text: String,
        location: String?,
        startedAtMillis: Long,
        paused: Boolean,
        openIntent: PendingIntent,
        pauseResumeIntent: PendingIntent,
        stopIntent: PendingIntent,
        switchIntent: PendingIntent?,
        speedLine: String? = null
    ): Notification {
        val builder = Notification.Builder(ctx, channelId)
            .setContentTitle("Cyber6")
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_stat_cyber6)
            .setLargeIcon(largeIcon(ctx))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openIntent)
        if (!paused && !speedLine.isNullOrBlank()) {
            // Live down/up speeds beside the connection chronometer.
            builder.setSubText(speedLine)
        }
        if (!location.isNullOrBlank()) {
            // v2.1.3: no location subText beside the app name.
            builder.setStyle(
                Notification.BigTextStyle().bigText("$text\n$location")
            )
        }
        // Live duration: the system chronometer counts up from
        // the session start — no periodic re-posting needed.
        if (!paused && startedAtMillis > 0L) {
            builder.setWhen(startedAtMillis)
            builder.setShowWhen(true)
            builder.setUsesChronometer(true)
        } else {
            builder.setShowWhen(false)
        }
        if (!paused && switchIntent != null) {
            builder.addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(
                        ctx, android.R.drawable.ic_menu_rotate
                    ),
                    "Switch",
                    switchIntent
                ).build()
            )
        }
        builder.addAction(
            Notification.Action.Builder(
                Icon.createWithResource(
                    ctx,
                    if (paused) android.R.drawable.ic_media_play
                    else android.R.drawable.ic_media_pause
                ),
                if (paused) "Resume" else "Pause",
                pauseResumeIntent
            ).build()
        )
        builder.addAction(
            Notification.Action.Builder(
                Icon.createWithResource(
                    ctx, android.R.drawable.ic_menu_close_clear_cancel
                ),
                "Disconnect", stopIntent
            ).build()
        )
        return builder.build()
    }

    /** Colour C6 mark rendered from the vector foreground. */
    private fun largeIcon(ctx: Context): Bitmap? = runCatching {
        val d = ctx.getDrawable(R.drawable.ic_launcher_foreground)
            ?: return null
        val size = 192
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        // MIUI puts a transparent large icon on white, washing
        // the neon mark out (Samsung is fine). Paint the same
        // black as the adaptive-icon background first.
        canvas.drawColor(android.graphics.Color.BLACK)
        d.setBounds(0, 0, size, size)
        d.draw(canvas)
        bmp
    }.getOrNull()

    fun speedLine(downRate: Long, upRate: Long): String =
        "↓ ${formatRate(downRate)} · ↑ ${formatRate(upRate)}"

    private fun formatRate(bytesPerSecond: Long): String {
        val v = bytesPerSecond.coerceAtLeast(0L).toDouble()
        return when {
            v < 1024 -> "${v.toLong()} B/s"
            v < 1024 * 1024 -> String.format(java.util.Locale.US, "%.1f KB/s", v / 1024)
            v < 1024 * 1024 * 1024 -> String.format(java.util.Locale.US, "%.1f MB/s", v / (1024 * 1024))
            else -> String.format(java.util.Locale.US, "%.1f GB/s", v / (1024 * 1024 * 1024))
        }
    }

    /** Pure text composition (JVM-tested). */
    fun locationLine(flag: String, country: String?, ip: String?): String? {
        val c = country?.trim().orEmpty()
        val i = ip?.trim().orEmpty()
        if (c.isEmpty() && i.isEmpty()) return null
        val head = listOf(flag.trim(), c).filter { it.isNotEmpty() }
            .joinToString(" ")
        return when {
            head.isEmpty() -> i
            i.isEmpty() -> head
            else -> "$head · $i"
        }
    }
}
