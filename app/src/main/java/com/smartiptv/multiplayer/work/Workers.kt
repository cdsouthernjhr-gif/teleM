package com.smartiptv.multiplayer.work

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.smartiptv.multiplayer.R
import com.smartiptv.multiplayer.ServiceLocator
import com.smartiptv.multiplayer.core.DiagLog
import com.smartiptv.multiplayer.ui.MainActivity
import java.util.concurrent.TimeUnit

/** Auto-refreshes playlists whose interval elapsed (per-playlist setting). */
class PlaylistRefreshWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = try {
        val n = ServiceLocator.playlists.refreshDue()
        DiagLog.i("work", "auto-refresh: $n playlists")
        Result.success()
    } catch (e: Exception) { DiagLog.e("work", "auto-refresh failed", e); Result.retry() }
}

/** Refreshes EPG for every enabled playlist with an EPG source. */
class EpgRefreshWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = try {
        for (p in ServiceLocator.playlists.all()) if (p.enabled && p.epgUrl.isNotBlank()) ServiceLocator.epg.refresh(p)
        ServiceLocator.epg.purgeOld()
        Result.success()
    } catch (e: Exception) { DiagLog.e("work", "EPG refresh failed", e); Result.retry() }
}

/** Shows a programme reminder notification. */
class ReminderWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val id = inputData.getLong("program", 0)
        val prog = ServiceLocator.db.epg().program(id) ?: return Result.success()
        if (!prog.reminder) return Result.success()
        Scheduler.ensureChannel(applicationContext)
        val open = PendingIntent.getActivity(applicationContext, id.toInt(),
            Intent(applicationContext, MainActivity::class.java).putExtra(MainActivity.EXTRA_EPG_CHANNEL, prog.xmltvId)
                .putExtra(MainActivity.EXTRA_PLAYLIST, prog.playlistId).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(applicationContext, Scheduler.CHANNEL_REMINDERS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(prog.title)
            .setContentText(applicationContext.getString(R.string.reminder_starting))
            .setContentIntent(open).setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
        try { NotificationManagerCompat.from(applicationContext).notify(id.toInt(), n) } catch (_: SecurityException) {
            DiagLog.w("reminder", "notification permission denied")
        }
        ServiceLocator.db.epg().setReminder(id, false)
        return Result.success()
    }
}

object Scheduler {
    const val CHANNEL_REMINDERS = "reminders"
    const val CHANNEL_HEALTH = "health"
    const val HEALTH_WORK = "health-check"

    fun schedulePeriodic(context: Context) {
        val s = ServiceLocator.settings
        val net = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        val wm = WorkManager.getInstance(context)
        // Checks hourly; each playlist decides by its own auto-refresh interval.
        wm.enqueueUniquePeriodicWork("playlist-refresh", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<PlaylistRefreshWorker>(1, TimeUnit.HOURS).setConstraints(net).build())
        wm.enqueueUniquePeriodicWork("epg-refresh", ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<EpgRefreshWorker>(s.epgRefreshHours.coerceAtLeast(1).toLong(), TimeUnit.HOURS).setConstraints(net).build())
        // Optional daily online/offline check of every enabled playlist.
        if (s.healthDaily) {
            val idle = Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).setRequiresBatteryNotLow(true).build()
            wm.enqueueUniquePeriodicWork("health-daily", ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<HealthCheckWorker>(24, TimeUnit.HOURS).setConstraints(idle).build())
        } else wm.cancelUniqueWork("health-daily")
    }

    /** Checks one playlist (or all with 0). Further requests queue behind a running check. */
    fun checkHealth(context: Context, playlistId: Long) {
        val net = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        WorkManager.getInstance(context).enqueueUniqueWork(HEALTH_WORK, ExistingWorkPolicy.APPEND_OR_REPLACE,
            OneTimeWorkRequestBuilder<HealthCheckWorker>().setConstraints(net)
                .setInputData(workDataOf(HealthCheckWorker.KEY_PLAYLIST to playlistId)).build())
    }

    fun cancelHealth(context: Context) = WorkManager.getInstance(context).cancelUniqueWork(HEALTH_WORK)

    fun refreshEpgNow(context: Context) {
        WorkManager.getInstance(context).enqueueUniqueWork("epg-now", ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<EpgRefreshWorker>().build())
    }

    fun remind(context: Context, programId: Long, startMs: Long) {
        val delay = (startMs - 2 * 60_000L - System.currentTimeMillis()).coerceAtLeast(0)
        WorkManager.getInstance(context).enqueueUniqueWork("reminder-$programId", ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<ReminderWorker>().setInitialDelay(delay, TimeUnit.MILLISECONDS)
                .setInputData(workDataOf("program" to programId)).build())
    }

    fun cancelReminder(context: Context, programId: Long) =
        WorkManager.getInstance(context).cancelUniqueWork("reminder-$programId")

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = context.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL_REMINDERS) == null) {
                nm.createNotificationChannel(NotificationChannel(CHANNEL_REMINDERS,
                    context.getString(R.string.reminders), NotificationManager.IMPORTANCE_HIGH))
            }
            if (nm.getNotificationChannel(CHANNEL_HEALTH) == null) {
                nm.createNotificationChannel(NotificationChannel(CHANNEL_HEALTH,
                    context.getString(R.string.health_check), NotificationManager.IMPORTANCE_LOW))
            }
        }
    }
}

/**
 * Checks whether every live channel and radio stream of one playlist (or of all enabled
 * playlists) is online. Runs as a foreground job with a progress notification because a
 * large playlist can take longer than a normal background job is allowed to run.
 */
class HealthCheckWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val pid = inputData.getLong(KEY_PLAYLIST, 0)
        val health = ServiceLocator.health
        val targets = health.targets(if (pid > 0) pid else null)
        if (targets.isEmpty()) return Result.success(workDataOf(KEY_TOTAL to 0, KEY_ONLINE to 0))
        runCatching { setForeground(foreground(0, targets.size)) }.onFailure { DiagLog.w("health", "no foreground: ${it.javaClass.simpleName}") }
        var lastUi = 0L
        val summary = health.checkAll(targets) { done, total, online ->
            val now = System.currentTimeMillis()
            if (now - lastUi > 700 || done == total) {
                lastUi = now
                setProgress(workDataOf(KEY_DONE to done, KEY_TOTAL to total, KEY_ONLINE to online, KEY_PLAYLIST to pid))
                runCatching { setForeground(foreground(done, total)) }
            }
        }
        DiagLog.i("health", "checked ${summary.total}: ${summary.counts}")
        return Result.success(workDataOf(KEY_DONE to summary.total, KEY_TOTAL to summary.total, KEY_ONLINE to summary.online, KEY_PLAYLIST to pid))
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = foreground(0, 0)

    private fun foreground(done: Int, total: Int): ForegroundInfo {
        Scheduler.ensureChannel(applicationContext)
        val n = NotificationCompat.Builder(applicationContext, Scheduler.CHANNEL_HEALTH)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(applicationContext.getString(R.string.health_checking))
            .setContentText(if (total > 0) "$done / $total" else "")
            .setProgress(total, done, total == 0)
            .setOngoing(true).setOnlyAlertOnce(true).setSilent(true)
            .addAction(0, applicationContext.getString(R.string.cancel), WorkManager.getInstance(applicationContext).createCancelPendingIntent(id))
            .build()
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else ForegroundInfo(NOTIFICATION_ID, n)
    }

    companion object {
        const val KEY_PLAYLIST = "playlist"
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"
        const val KEY_ONLINE = "online"
        const val NOTIFICATION_ID = 7301
    }
}
