package org.ear.watches.wear

import android.content.ComponentName
import android.content.Context
import android.os.SystemClock
import androidx.concurrent.futures.CallbackToFutureAdapter
import androidx.wear.protolayout.ActionBuilders.launchAction
import androidx.wear.protolayout.ActionBuilders.stringExtra
import androidx.wear.protolayout.LayoutElementBuilders.Column
import androidx.wear.protolayout.LayoutElementBuilders.LayoutElement
import androidx.wear.protolayout.LayoutElementBuilders.TEXT_ALIGN_CENTER
import androidx.wear.protolayout.ModifiersBuilders.Clickable
import androidx.wear.protolayout.TimelineBuilders.Timeline
import androidx.wear.protolayout.TypeBuilders.StringLayoutConstraint
import androidx.wear.protolayout.expression.DynamicBuilders.DynamicInstant
import androidx.wear.protolayout.expression.DynamicBuilders.DynamicInt32
import androidx.wear.protolayout.expression.DynamicBuilders.DynamicString
import androidx.wear.protolayout.material3.MaterialScope
import androidx.wear.protolayout.material3.Typography
import androidx.wear.protolayout.material3.materialScope
import androidx.wear.protolayout.material3.primaryLayout
import androidx.wear.protolayout.material3.text
import androidx.wear.protolayout.modifiers.clickable
import androidx.wear.protolayout.types.LayoutString
import androidx.wear.protolayout.types.layoutString
import androidx.wear.tiles.RequestBuilders.TileRequest
import androidx.wear.tiles.TileBuilders.Tile
import androidx.wear.tiles.TileService
import com.google.common.util.concurrent.ListenableFuture
import java.time.Instant

/**
 * Tile with the running stopwatch. It only opens the app: a tile does not tell when the finger
 * touched it, so it could not time exactly.
 */
class StopwatchTileService : TileService() {

    override fun onTileRequest(requestParams: TileRequest): ListenableFuture<Tile> {
        val content = TileContent.of((application as WearApplication).timing.state.value)
        val layout = materialScope(this, requestParams.deviceConfiguration) { tileLayout(content) }
        val tile = Tile.Builder()
            .setResourcesVersion("1")
            .setTileTimeline(Timeline.fromLayoutElement(layout))
            .build()
        return CallbackToFutureAdapter.getFuture { completer -> completer.set(tile) }
    }

    private fun MaterialScope.tileLayout(content: TileContent): LayoutElement = primaryLayout(
        titleSlot = { text(title(content).layoutString) },
        mainSlot = { if (content.running == null) idle(content) else running(content.running) },
        onClick = openApp(content.running?.watchId)
    )

    private fun title(content: TileContent): String {
        val running = content.running ?: return getString(R.string.app_name)
        return getString(R.string.tile_running, running.count)
    }

    private fun MaterialScope.idle(content: TileContent): LayoutElement {
        val message = when {
            !content.isLoaded -> getString(R.string.open_phone_app)
            content.athletes == 0 -> getString(R.string.no_athletes)
            else -> getString(R.string.tile_athletes, content.athletes)
        }
        return text(message.layoutString, typography = Typography.TITLE_MEDIUM, maxLines = 4, alignment = TEXT_ALIGN_CENTER)
    }

    private fun MaterialScope.running(running: RunningSummary): LayoutElement = Column.Builder()
        .addContent(text(running.name.layoutString, typography = Typography.TITLE_MEDIUM, maxLines = 1))
        .addContent(text(tickingTime(running.startTimeNanos), typography = Typography.NUMERAL_MEDIUM))
        .build()

    /** A time that the watch counts on by itself, in whole seconds. */
    private fun tickingTime(startTimeNanos: Long): LayoutString {
        val elapsedNanos = (SystemClock.elapsedRealtimeNanos() - startTimeNanos).coerceAtLeast(0L)
        val elapsed = DynamicInstant.withSecondsPrecision(Instant.now().minusNanos(elapsedNanos))
            .durationUntil(DynamicInstant.platformTimeWithSecondsPrecision())
        val minutesAndSeconds = elapsed.minutesPart.twoDigits()
            .concat(DynamicString.constant(":"))
            .concat(elapsed.secondsPart.twoDigits())
        val hours = elapsed.toIntHours()
        val time = DynamicString.onCondition(hours.gt(0))
            .use(hours.format()
                .concat(DynamicString.constant(":"))
                .concat(minutesAndSeconds))
            .elseUse(minutesAndSeconds)
        return LayoutString("--:--", time, StringLayoutConstraint.Builder("0:00:00").build())
    }

    private fun DynamicInt32.twoDigits(): DynamicString =
        format(DynamicInt32.IntFormatter.Builder().setMinIntegerDigits(2).build())

    private fun openApp(watchId: String?): Clickable {
        val extras = watchId?.let { mapOf(MainActivity.EXTRA_WATCH_ID to stringExtra(it)) }.orEmpty()
        return clickable(action = launchAction(ComponentName(this, MainActivity::class.java), extras), id = "open")
    }

    companion object {
        fun requestUpdate(context: Context) = getUpdater(context).requestUpdate(StopwatchTileService::class.java)
    }
}
