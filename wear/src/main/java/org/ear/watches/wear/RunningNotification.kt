package org.ear.watches.wear

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.wear.ongoing.OngoingActivity
import androidx.wear.ongoing.Status

/** The running stopwatch on the watch face and in the app list, to get back with one tap. */
class RunningNotification(private val context: Context) {

    private val manager = NotificationManagerCompat.from(context)
    private var shown: RunningSummary? = null

    fun show(running: RunningSummary?) {
        if (running == shown || (running != null && !isAllowed())) {
            return
        }
        shown = running
        if (running == null) {
            manager.cancel(ID)
        } else {
            notify(running)
        }
    }

    private fun isAllowed(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission") // Checked in isAllowed().
    private fun notify(running: RunningSummary) {
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.running_channel), NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(
            context, 0, MainActivity.intent(context, running.watchId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_stopwatch)
            .setContentTitle(running.title)
            .setContentIntent(open)
            .setCategory(NotificationCompat.CATEGORY_STOPWATCH)
            .setOngoing(true)
        val status = Status.Builder()
            .addTemplate("#name# #time#")
            .addPart("name", Status.TextPart(running.title))
            .addPart("time", Status.StopwatchPart(running.startTimeNanos / 1_000_000L))
            .build()
        OngoingActivity.Builder(context, ID, builder)
            .setStaticIcon(R.drawable.ic_stat_stopwatch)
            .setTouchIntent(open)
            .setStatus(status)
            .build()
            .apply(context)
        manager.notify(ID, builder.build())
    }

    private companion object {
        const val ID = 1
        const val CHANNEL = "running"
    }
}
