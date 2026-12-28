// SPDX-License-Identifier: GPL-3.0-or-later
package zone.ave.potg

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Keeps the process alive while the app prints, and shows progress in a notification. */
class PrintJobService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var watching = false

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            PrintJobs.cancel(intent.getIntExtra(EXTRA_ID, 0))
        }
        val notifications = notifications(this)
        try {
            ServiceCompat.startForeground(
                this, NOTIFICATION, notification(this, PrintJobs.state.value),
                if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0,
            )
        } catch (e: RuntimeException) {
            // Android refuses this without USB access, for instance if the printer was unplugged just now.
            // The job goes on without protection from being killed, and reports its own errors.
            Log.w("potg", "No foreground service", e)
            stopSelf()
            return START_NOT_STICKY
        }
        if (!watching) {
            watching = true
            scope.launch {
                PrintJobs.state.collect { state ->
                    if (PrintJobs.isIdle()) {
                        ServiceCompat.stopForeground(this@PrintJobService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    } else {
                        notifications.notify(NOTIFICATION, notification(this@PrintJobService, state))
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() = scope.cancel()

    companion object {
        private const val CHANNEL = "printing"
        private const val NOTIFICATION = 1
        /** Plus the job's ID, so that one failure does not replace another. */
        private const val RESULTS = 1
        private const val ACTION_CANCEL = "cancel"
        private const val EXTRA_ID = "id"

        /** Tells about a failed job. The service may be busy with the next one or not running at all. */
        fun showFailure(context: Context, state: JobState) =
            notifications(context).notify(RESULTS + state.id, notification(context, state))

        /** Call only while the app is visible. startForegroundService() would crash the app if Android said no. */
        fun start(context: Context) {
            context.startService(Intent(context, PrintJobService::class.java))
        }

        private fun notifications(context: Context) = context.getSystemService(NotificationManager::class.java).apply {
            createNotificationChannel(NotificationChannel(CHANNEL, "Printing", NotificationManager.IMPORTANCE_LOW))
        }

        private fun notification(context: Context, state: JobState?): Notification {
            val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            val builder = NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_print)
                .setContentTitle(state?.name ?: "Printing")
                .setContentText(state?.describe())
                .setContentIntent(open)
                .setOnlyAlertOnce(true)
            if (state != null && state.result == null) {
                val cancel = Intent(context, PrintJobService::class.java).setAction(ACTION_CANCEL).putExtra(EXTRA_ID, state.id)
                builder.setOngoing(true)
                    .setProgress(state.pages, state.page, state.pages == 0)
                    .addAction(
                        0, "Cancel",
                        PendingIntent.getService(context, state.id, cancel, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT),
                    )
            } else {
                builder.setAutoCancel(true)
            }
            return builder.build()
        }
    }
}

fun JobState.describe(): String = when (result) {
    JobState.Result.DONE -> "Sent to the printer"
    JobState.Result.CANCELLED -> "Canceled"
    JobState.Result.FAILED -> status ?: "Failed"
    null -> listOfNotNull(if (pages > 0) "Page $page of $pages" else null, status).joinToString(" · ").ifEmpty { "Printing" }
}
