package org.ear.watches.wear

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.wear.ongoing.OngoingActivity
import androidx.wear.ongoing.Status
import org.ear.watches.remote.WristState
import org.ear.watches.remote.WristWatch

/** The running stopwatch on the watch face and in the app list, to get back with one tap. */
class RunningNotification(private val context: Context) {

    private val manager = NotificationManagerCompat.from(context)
    private var shown: Shown? = null

    private data class Shown(val name: String, val startTimeNanos: Long, val count: Int)

    fun show(state: WristState) {
        val wanted = wanted(state)
        if (wanted == shown || (wanted != null && !isAllowed())) {
            return
        }
        shown = wanted
        if (wanted == null) {
            manager.cancel(ID)
        } else {
            notify(wanted)
        }
    }

    /** The running watch expected next, else the one started first. */
    private fun wanted(state: WristState): Shown? {
        val running = state.watches.filter { it.timing.isRunning && it.isTimeKnown }
        val watch: WristWatch = running.find { it.id == state.nextWatchId }
            ?: running.minByOrNull { it.timing.startTimeNanos }
            ?: return null
        // Every clock comparison moves the start a little; that is not worth a new notification.
        val start = watch.timing.startTimeNanos
        val steady = shown?.takeIf { it.name == watch.timing.name && kotlin.math.abs(it.startTimeNanos - start) < TOLERANCE_NANOS }
        return Shown(watch.timing.name, steady?.startTimeNanos ?: start, running.size)
    }

    private fun isAllowed(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission") // Checked in isAllowed().
    private fun notify(content: Shown) {
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.running_channel), NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val title = if (content.count > 1) "${content.name} +${content.count - 1}" else content.name
        val builder = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_stopwatch)
            .setContentTitle(title)
            .setContentIntent(open)
            .setCategory(NotificationCompat.CATEGORY_STOPWATCH)
            .setOngoing(true)
        val status = Status.Builder()
            .addTemplate("#name# #time#")
            .addPart("name", Status.TextPart(title))
            .addPart("time", Status.StopwatchPart(content.startTimeNanos / 1_000_000L))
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
        const val TOLERANCE_NANOS = 200_000_000L
    }
}
