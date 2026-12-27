package org.ear.watches.wear

import android.os.SystemClock
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import org.ear.watches.remote.RemoteWatch
import org.ear.watches.session.timeline.SessionEvent.Type
import kotlin.math.abs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/** When a touch happened, on the clock of the stopwatches (events carry the uptime clock). */
fun PointerInputChange.touchTimeNanos(): Long {
    val age = (SystemClock.uptimeMillis() - uptimeMillis).coerceAtLeast(0L)
    return SystemClock.elapsedRealtimeNanos() - age * 1_000_000L
}

/** The finger that is down right now, for the ring that fills while holding. */
class TouchState {
    var target: TouchTarget? by mutableStateOf(null)
        private set

    /** The touches so far. */
    var count by mutableIntStateOf(0)
        private set

    /**
     * When a running watch was touched, as long as the finger is there: the display stands still at
     * this time, because it is the one that counts, for a lap as well as for a stop.
     */
    var frozenAtNanos: Long? by mutableStateOf(null)
        private set
    private var downAtNanos = 0L

    fun begin(target: TouchTarget, atNanos: Long) {
        downAtNanos = atNanos
        frozenAtNanos = atNanos.takeIf { target == TouchTarget.LAP_OR_STOP }
        this.target = target
        count++
    }

    /** The touch has done what it does; the display may still stand still, see [release]. */
    fun end() {
        target = null
    }

    /** The display follows the time again. */
    fun release() {
        end()
        frozenAtNanos = null
    }

    /** How full the ring is at [nowNanos], or null without a ring. */
    fun progress(nowNanos: Long): Float? {
        val current = target ?: return null
        val held = (nowNanos - downAtNanos) / 1_000_000L
        if (!current.canHold || held < current.ringFrom.inWholeMilliseconds) {
            return null
        }
        return (held.toFloat() / current.holdTime.inWholeMilliseconds).coerceAtMost(1f)
    }
}

/**
 * Times [watch] by touch, see [TouchTarget]. The time counts from when the finger touched. A touch
 * that moves away never times anything; a swipe up or down changes the athlete ([onStep]),
 * one to the left opens the menu ([onMenu]).
 * After a hold nothing more happens until the finger was
 * lifted, so the finger that stopped a watch cannot reset or resume it.
 */
@Composable
fun Modifier.timingTouch(
    watch: RemoteWatch,
    canRemove: Boolean,
    touch: TouchState,
    onAction: (Type, id: String, atNanos: Long) -> Unit,
    onRemove: (id: String) -> Unit,
    onStep: (steps: Int) -> Unit,
    onMenu: () -> Unit
): Modifier {
    val currentWatch by rememberUpdatedState(watch)
    val currentCanRemove by rememberUpdatedState(canRemove)
    val currentOnRemove by rememberUpdatedState(onRemove)
    val currentOnAction by rememberUpdatedState(onAction)
    val currentOnStep by rememberUpdatedState(onStep)
    val currentOnMenu by rememberUpdatedState(onMenu)
    return pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val atNanos = down.touchTimeNanos()
            val touched = currentWatch
            val target = TouchTarget.at(touched.phase, onLeftHalf = down.position.x < size.width / 2, currentCanRemove)
            touch.begin(target, atNanos)
            try {
                when (val result = awaitResult(down, target)) {
                    is TouchResult.Action -> {
                        currentOnAction(result.type, touched.id, atNanos)
                        touch.end()
                        // Not released before the finger is lifted: by then the stopped time shows,
                        // and the running time does not flash up in between.
                        awaitLifted(down)
                    }
                    TouchResult.Remove -> currentOnRemove(touched.id)
                    TouchResult.Moved -> {
                        touch.release()
                        when (awaitSwipe(down)) {
                            Swipe.UP -> currentOnStep(1)
                            Swipe.DOWN -> currentOnStep(-1)
                            Swipe.LEFT -> currentOnMenu()
                            null -> Unit
                        }
                    }
                    TouchResult.Nothing -> Unit
                }
            } finally {
                touch.release()
            }
        }
    }
}

private sealed interface TouchResult {
    data class Action(val type: Type) : TouchResult
    data object Remove : TouchResult
    data object Moved : TouchResult
    data object Nothing : TouchResult
}

/** What the finger does first: a tap, a hold, moving away, or nothing of these. */
private suspend fun AwaitPointerEventScope.awaitResult(down: PointerInputChange, target: TouchTarget): TouchResult {
    var released: Duration? = null
    var moved = false
    val finished = withTimeoutOrNull(target.holdMillis) {
        while (released == null && !moved) {
            // Last pass: by then a parent has claimed a swipe.
            val change = awaitPointerEvent(PointerEventPass.Final).changes.find { it.id == down.id }
            if (change == null || change.isConsumed || isAway(down, change)) {
                moved = true
            } else if (!change.pressed) {
                released = (change.uptimeMillis - down.uptimeMillis).milliseconds
            }
        }
        true
    }
    val action = if (finished == null) target.hold else released?.let(target::released)
    return when {
        moved -> TouchResult.Moved
        finished == null && target.removes -> TouchResult.Remove
        action != null -> TouchResult.Action(action)
        else -> TouchResult.Nothing
    }
}

private suspend fun AwaitPointerEventScope.awaitLifted(down: PointerInputChange) {
    while (currentEvent.changes.any { it.id == down.id && it.pressed }) {
        awaitPointerEvent(PointerEventPass.Final)
    }
}

/** Follows a moving finger until it is lifted (null) or has swiped far enough. */
private suspend fun AwaitPointerEventScope.awaitSwipe(down: PointerInputChange): Swipe? {
    while (true) {
        val change = awaitPointerEvent(PointerEventPass.Final).changes.find { it.id == down.id }
        if (change == null || change.isConsumed) {
            return null
        }
        val moved = change.position - down.position
        val swipe = Swipe.of(moved.x, moved.y, SwipeDistance.toPx())
        if (swipe != null || !change.pressed) {
            return swipe
        }
    }
}

private val SwipeDistance = 18.dp

/** The swipes the app handles; one to the right is "back" and belongs to the system. */
enum class Swipe {
    UP, DOWN, LEFT;

    companion object {
        /** The swipe for a finger that moved by [x] and [y], or null if it is not clearly one of them. */
        fun of(x: Float, y: Float, minDistance: Float): Swipe? = when {
            maxOf(abs(x), abs(y)) < minDistance || abs(x) == abs(y) -> null
            abs(x) > abs(y) -> LEFT.takeIf { x < 0f }
            y < 0f -> UP
            else -> DOWN
        }
    }
}

/** Calls [onSwipe] for a swipe to the left, on screens whose content uses taps and vertical scrolling. */
@Composable
fun Modifier.swipeLeft(onSwipe: () -> Unit): Modifier {
    val currentOnSwipe by rememberUpdatedState(onSwipe)
    return pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            // Consuming the movement keeps the button under the finger from being clicked.
            val drag = awaitHorizontalTouchSlopOrCancellation(down.id) { change, overSlop ->
                if (overSlop < 0f) {
                    change.consume()
                }
            }
            if (drag != null) {
                currentOnSwipe()
            }
        }
    }
}

private val TouchTarget.holdMillis: Long
    get() = if (canHold) holdTime.inWholeMilliseconds else Long.MAX_VALUE

/** Twice the usual tolerance: a finger pressed on a small screen rolls a little. */
private fun AwaitPointerEventScope.isAway(down: PointerInputChange, now: PointerInputChange): Boolean =
    (now.position - down.position).getDistance() > viewConfiguration.touchSlop * 2

/** Remembers when a button was touched: the click itself comes when the finger is lifted. */
@Composable
fun Modifier.rememberTouchTime(time: TouchTime): Modifier = pointerInput(time) {
    awaitEachGesture {
        time.atNanos = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial).touchTimeNanos()
        do {
            val event = awaitPointerEvent(PointerEventPass.Final)
        } while (event.changes.any { it.pressed })
        time.atNanos = null
    }
}

class TouchTime {
    var atNanos: Long? = null

    /** The time of the touch, or now for a click without one (accessibility services). */
    fun orNow(): Long = atNanos ?: SystemClock.elapsedRealtimeNanos()
}

@Composable
fun rememberTouchTime(): TouchTime = remember { TouchTime() }
