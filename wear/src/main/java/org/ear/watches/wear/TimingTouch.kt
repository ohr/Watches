package org.ear.watches.wear

import android.os.SystemClock
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
    private var downAtNanos = 0L

    fun begin(target: TouchTarget, atNanos: Long) {
        downAtNanos = atNanos
        this.target = target
    }

    fun end() {
        target = null
    }

    /** How full the ring is at [nowNanos], or null without a ring. */
    fun progress(nowNanos: Long): Float? {
        val current = target ?: return null
        val held = (nowNanos - downAtNanos) / 1_000_000L
        if (current.hold == null || held < current.ringFrom.inWholeMilliseconds) {
            return null
        }
        return (held.toFloat() / current.holdTime.inWholeMilliseconds).coerceAtMost(1f)
    }
}

/**
 * Times [watch] by touch, see [TouchTarget]. The time counts from when the finger touched. A touch
 * that moves away never times anything; a swipe up or down changes the athlete ([onStep]). After a hold nothing more happens until the finger was
 * lifted, so the finger that stopped a watch cannot reset or resume it.
 */
@Composable
fun Modifier.timingTouch(
    watch: RemoteWatch,
    touch: TouchState,
    onAction: (Type, id: String, atNanos: Long) -> Unit,
    onStep: (steps: Int) -> Unit
): Modifier {
    val currentWatch by rememberUpdatedState(watch)
    val currentOnAction by rememberUpdatedState(onAction)
    val currentOnStep by rememberUpdatedState(onStep)
    return pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val atNanos = down.touchTimeNanos()
            val touched = currentWatch
            val target = TouchTarget.at(touched.phase, onLeftHalf = down.position.x < size.width / 2)
            touch.begin(target, atNanos)
            try {
                when (val result = awaitResult(down, target)) {
                    is TouchResult.Action -> currentOnAction(result.type, touched.id, atNanos)
                    TouchResult.Moved -> {
                        touch.end()
                        currentOnStep(awaitSwipe(down))
                    }
                    TouchResult.Nothing -> Unit
                }
            } finally {
                touch.end()
            }
        }
    }
}

private sealed interface TouchResult {
    data class Action(val type: Type) : TouchResult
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
        action != null -> TouchResult.Action(action)
        else -> TouchResult.Nothing
    }
}

/** Follows a moving finger until it is lifted or has swiped far enough. @return the athletes to move on by. */
private suspend fun AwaitPointerEventScope.awaitSwipe(down: PointerInputChange): Int {
    while (true) {
        val change = awaitPointerEvent(PointerEventPass.Final).changes.find { it.id == down.id }
        if (change == null || change.isConsumed) {
            return 0
        }
        val moved = change.position - down.position
        val steps = swipeSteps(moved.x, moved.y, SwipeDistance.toPx())
        if (steps != 0 || !change.pressed) {
            return steps
        }
    }
}

private val SwipeDistance = 18.dp

/** Up is the next athlete (1), down the previous one (-1), as when scrolling the list; else 0. */
fun swipeSteps(x: Float, y: Float, minDistance: Float): Int = when {
    abs(y) < minDistance || abs(y) <= abs(x) -> 0
    y < 0f -> 1
    else -> -1
}

private val TouchTarget.holdMillis: Long
    get() = if (hold == null) Long.MAX_VALUE else holdTime.inWholeMilliseconds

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
