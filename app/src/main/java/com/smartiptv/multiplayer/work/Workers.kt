package com.smartiptv.multiplayer.work

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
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

    fun schedulePeriodic(context: Context) {
        val s = ServiceLocator.settings
        val net = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        val wm = WorkManager.getInstance(context)
        // Checks hourly; each playlist decides by its own auto-refresh interval.
        wm.enqueueUniquePeriodicWork("playlist-refresh", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<PlaylistRefreshWorker>(1, TimeUnit.HOURS).setConstraints(net).build())
        wm.enqueueUniquePeriodicWork("epg-refresh", ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<EpgRefreshWorker>(s.epgRefreshHours.coerceAtLeast(1).toLong(), TimeUnit.HOURS).setConstraints(net).build())
    }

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
        }
    }
}
