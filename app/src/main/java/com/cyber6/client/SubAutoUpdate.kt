package com.cyber6.client

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log

/**
 * Cyber6 v1.5.0 — subscription auto-update (ROADMAP item 1).
 *
 * Each subscription carries its own «آپدیت خودکار» toggle
 * ([Subscription.autoUpdate], set in the subscription's own
 * menu, default OFF). Enabled subscriptions are refreshed
 * automatically every hour, with exactly the manual update's
 * semantics: fetch → parse → the group is REPLACED via
 * [SubscriptionParser.applyImport]; a failed fetch, an HTTP
 * error, or a body with no recognisable profiles keeps the old
 * data and stays silent (no UI exists in the background).
 *
 * MECHANISM (dependency-free, the lightest the toolchain
 * allows): an [AlarmManager] inexact-repeating alarm owned by
 * the app — `setInexactRepeating(ELAPSED_REALTIME_WAKEUP, 1 h)`
 * — firing [SubAutoUpdateReceiver]. No WorkManager / JobScheduler
 * library is added. Consequences, stated plainly:
 *  - Inexact: Android may batch the alarm with others, so the
 *    refresh lands within roughly an hour, not on the minute.
 *    A last-run guard ([AutoUpdatePolicy.isDue]) also stops a
 *    spurious early fire (e.g. right after a reboot re-arm)
 *    from running twice inside the hour.
 *  - The alarm exists ONLY while at least one subscription has
 *    the toggle ON ([AutoUpdatePolicy.shouldSchedule]);
 *    [SubAutoUpdateScheduler.sync] is called on app start, on
 *    every toggle change, on backup restore, and after boot
 *    (BOOT_COMPLETED re-arms it), so the schedule always
 *    matches the flags.
 *  - Doze: a wakeup alarm still fires under Doze (batched into
 *    maintenance windows); the fetch itself needs network,
 *    which a sleeping phone may not have — that run then fails
 *    silently like any other failed fetch and the next hour
 *    retries. Nothing is queued or retried sooner.
 */

/** The scheduling decisions, pure — JVM-tested. */
object AutoUpdatePolicy {
    /** The user-facing cadence: one hour. */
    const val INTERVAL_MS = 60L * 60L * 1000L

    /** Subscriptions taking part in the background refresh. */
    fun enabled(list: List<Subscription>): List<Subscription> =
        list.filter { it.autoUpdate }

    /** The alarm should exist iff at least one toggle is ON. */
    fun shouldSchedule(list: List<Subscription>): Boolean =
        list.any { it.autoUpdate }

    /**
     * Due check for one alarm fire: a refresh runs when the
     * last completed run is at least [INTERVAL_MS] old. A
     * never-run updater (lastRunMs == 0) is always due. A
     * small tolerance (1 minute) absorbs the inexact alarm's
     * early edge so a fire at 59.x minutes still counts.
     */
    fun isDue(lastRunMs: Long, nowMs: Long): Boolean {
        if (lastRunMs <= 0L) return true
        return nowMs - lastRunMs >= INTERVAL_MS - 60_000L
    }
}

/**
 * One background refresh pass over the enabled subscriptions.
 * Blocking — call off the UI thread. Returns how many
 * subscriptions actually updated. Store-level only (loads and
 * saves through the same stores the UI uses), so a pass works
 * identically from the alarm receiver with no activity alive.
 */
object SubAutoUpdater {
    private const val TAG = "SubAutoUpdate"

    fun runOnce(ctx: Context): Int {
        val subs = SubscriptionStore.load(ctx)
        val targets = AutoUpdatePolicy.enabled(subs)
        if (targets.isEmpty()) return 0
        var profiles = ProfileStore.load(ctx)
        var updated = 0
        var subsChanged = false
        for (sub in targets) {
            val parsed = when (val r = SubscriptionFetcher.fetchSync(BuiltInSubscription.urlFor(sub))) {
                is SubscriptionFetcher.FetchResult.Err -> {
                    Log.i(TAG, "auto-update ${sub.name}: ${r.message} (keeping old data)")
                    null
                }
                is SubscriptionFetcher.FetchResult.Ok -> {
                    val p = SubscriptionParser.parseBody(r.body)
                    if (p.profiles.isEmpty()) {
                        Log.i(TAG, "auto-update ${sub.name}: no profiles recognised (keeping old data)")
                        null
                    } else p
                }
            } ?: continue
            // Same replacement semantics as the manual update.
            profiles = SubscriptionParser.applyImport(profiles, sub.id, parsed.profiles)
                .toMutableList()
            val idx = subs.indexOfFirst { it.id == sub.id }
            if (idx >= 0) {
                subs[idx] = subs[idx].copy(
                    lastUpdated = System.currentTimeMillis(),
                    profileCount = parsed.profiles.size
                )
                subsChanged = true
            }
            updated++
        }
        if (updated > 0) {
            ProfileStore.save(ctx, profiles)
            if (subsChanged) SubscriptionStore.save(ctx, subs)
        }
        return updated
    }
}

/** Owns the hourly alarm; [sync] reconciles it with the flags. */
object SubAutoUpdateScheduler {
    const val ACTION_FIRE = "com.cyber6.client.SUB_AUTO_UPDATE"
    private const val REQUEST_CODE = 1501
    private const val PREFS = "sub_auto_update"
    private const val KEY_LAST_RUN = "last_run_ms"

    private fun pendingIntent(ctx: Context): PendingIntent {
        val intent = Intent(ctx, SubAutoUpdateReceiver::class.java).setAction(ACTION_FIRE)
        return PendingIntent.getBroadcast(
            ctx, REQUEST_CODE, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    /**
     * Make the alarm match the current toggles: schedule the
     * inexact hourly alarm when any subscription is enabled,
     * cancel it otherwise. Idempotent — safe to call on every
     * app start and every toggle change.
     */
    fun sync(ctx: Context) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val subs = SubscriptionStore.load(ctx)
        if (AutoUpdatePolicy.shouldSchedule(subs)) {
            am.setInexactRepeating(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + AutoUpdatePolicy.INTERVAL_MS,
                AutoUpdatePolicy.INTERVAL_MS,
                pendingIntent(ctx)
            )
        } else {
            am.cancel(pendingIntent(ctx))
        }
    }

    fun lastRunMs(ctx: Context): Long =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_LAST_RUN, 0L)

    fun stampRun(ctx: Context, nowMs: Long) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong(KEY_LAST_RUN, nowMs).apply()
    }
}

/**
 * Alarm + boot entry point. The alarm fire runs one refresh
 * pass on a worker thread (goAsync); BOOT_COMPLETED only
 * re-arms the alarm via [SubAutoUpdateScheduler.sync] (alarms
 * do not survive a reboot) — the due guard decides whether the
 * first post-boot fire also refreshes.
 */
class SubAutoUpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        when (intent?.action) {
            Intent.ACTION_BOOT_COMPLETED -> SubAutoUpdateScheduler.sync(context)
            SubAutoUpdateScheduler.ACTION_FIRE -> {
                val now = System.currentTimeMillis()
                if (!AutoUpdatePolicy.isDue(SubAutoUpdateScheduler.lastRunMs(context), now)) {
                    return
                }
                val pending = goAsync()
                Thread {
                    try {
                        val n = SubAutoUpdater.runOnce(context)
                        // Stamp even a zero-update pass: the hour
                        // is measured between ATTEMPTS, so a dead
                        // network does not cause a retry storm at
                        // every batched wakeup.
                        SubAutoUpdateScheduler.stampRun(context, System.currentTimeMillis())
                        Log.i("SubAutoUpdate", "auto-update pass done: $n updated")
                    } catch (e: Exception) {
                        Log.w("SubAutoUpdate", "auto-update pass failed: ${e.message}")
                    } finally {
                        pending.finish()
                    }
                }.start()
            }
        }
    }
}
