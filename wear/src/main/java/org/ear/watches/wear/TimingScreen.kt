package org.ear.watches.wear

import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import kotlinx.coroutines.delay
import org.ear.watches.data.model.AppPrecision
import org.ear.watches.data.util.TimeFormatter
import org.ear.watches.remote.RemoteWatch.Phase
import org.ear.watches.remote.WristState
import org.ear.watches.remote.WristWatch
import org.ear.watches.session.timeline.SessionEvent.Type
import kotlin.time.Duration.Companion.minutes

private val ResetColor = Color(0xFF5C1A1A)
private val ResumeColor = Color(0xFF1B4D2B)
private val StopRingColor = Color.White
private val DeleteRingColor = Color(0xFFFF5449)
private val EdgeWidth = 4.dp
private val HoldRingWidth = 12.dp

/** How far the crown scrolls per athlete. */
private val CrownStep = 32.dp

/** How long the screen stays on for a start. */
private val ReadyScreenTime = 2.minutes

/** Tabular digits, so a running time does not jump (as `TimeTypography` in the phone app). */
object TimeStyles {
    val large = TextStyle(fontSize = 44.sp, fontWeight = FontWeight.Medium, fontFeatureSettings = "tnum", letterSpacing = (-0.5).sp)
    val largeWithHours = large.copy(fontSize = 36.sp)
    val list = TextStyle(fontSize = 15.sp, fontFeatureSettings = "tnum")
}

/** The time of [watch], or dashes while it is not known. */
@Composable
fun timeText(watch: WristWatch, nowNanos: Long, precision: AppPrecision): String {
    if (!watch.isTimeKnown) {
        return "–:––"
    }
    val millis = watch.timing.timeAt(nowNanos) / 1_000_000L
    return TimeFormatter.formatTime(millis, precision, stringResource(R.string.subsecond_separator), watch.timing.isRunning)
}

/** One athlete; the whole screen is the button (see [TouchTarget]), the crown and swiping up or down change the athlete. */
@Composable
fun TimingScreen(
    state: WristState,
    watch: WristWatch,
    onAction: (Type, id: String, atNanos: Long) -> Unit,
    onStep: (steps: Int) -> Unit
) {
    val touch = remember { TouchState() }
    if (watch.timing.isRunning || isWaitingForStart(watch)) {
        KeepScreenOn()
    }
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .crownSteps(onStep)
            .timingActions(watch, onAction)
            .timingTouch(watch.timing, touch, onAction, onStep)
    ) {
        if (watch.timing.phase == Phase.STOPPED) {
            StoppedHalves()
        }
        EdgeRings(Color(watch.timing.colorHex), touch)
        SlidingTexts(state, watch)
    }
}

/** A dark screen would swallow the first tap (it only wakes the watch), so no lap may need it. */
@Composable
private fun KeepScreenOn() {
    val window = LocalActivity.current?.window
    DisposableEffect(window) {
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
}

/** True for the first [ReadyScreenTime] with a watch that is ready, so its start does not find a dark screen. */
@Composable
private fun isWaitingForStart(watch: WristWatch): Boolean {
    val isReady = watch.timing.phase == Phase.READY
    var isWaiting by remember(watch.id, isReady) { mutableStateOf(isReady) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(watch.id, isReady) {
        // Again whenever the app comes back to the front.
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            isWaiting = isReady
            delay(ReadyScreenTime)
            isWaiting = false
        }
    }
    return isWaiting
}

/** The texts of [watch]; those of another athlete slide in from the side they are on in the list. */
@Composable
private fun SlidingTexts(state: WristState, watch: WristWatch) {
    val currentState by rememberUpdatedState(state)
    AnimatedContent(
        targetState = watch.id,
        transitionSpec = {
            val ids = currentState.watches.map { it.id }
            val direction = if (ids.indexOf(targetState) > ids.indexOf(initialState)) 1 else -1
            (slideInVertically { it * direction } + fadeIn()) togetherWith (slideOutVertically { -it * direction } + fadeOut())
        },
        label = "athlete"
    ) { id ->
        state.watch(id)?.let { TimingTexts(state, it) }
    }
}

@Composable
private fun TimingTexts(state: WristState, watch: WristWatch) {
    val now by rememberNow(watch.timing.isRunning, state.precision)
    val time = timeText(watch, now, state.precision)
    Column(
        Modifier.fillMaxSize().padding(horizontal = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        // Being offline matters more than the position; below there is no room next to the halves.
        if (state.isConnected) {
            Text(positionText(state, watch), Modifier.height(18.dp), style = MaterialTheme.typography.labelSmall)
        } else {
            ConnectionText(state, Modifier.height(18.dp))
        }
        Text(
            watch.timing.name,
            Modifier.padding(horizontal = 16.dp),
            color = Color(watch.timing.colorHex),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.titleMedium
        )
        Text(time, maxLines = 1, style = if (time.count { it == ':' } > 1) TimeStyles.largeWithHours else TimeStyles.large)
        Text(detailText(state, watch), Modifier.height(24.dp), maxLines = 1, style = TimeStyles.list)
        Spacer(Modifier.height(18.dp))
    }
}

@Composable
private fun positionText(state: WristState, watch: WristWatch): String {
    if (state.watches.size < 2) {
        return ""
    }
    return stringResource(R.string.position, state.watches.indexOf(watch) + 1, state.watches.size)
}

/** The last lap, or what a tap does on a watch that is ready. */
@Composable
private fun detailText(state: WristState, watch: WristWatch): String {
    val lapNanos = watch.timing.lastLapNanos
    return when {
        watch.timing.phase == Phase.READY -> stringResource(R.string.tap_to_start)
        lapNanos == null -> ""
        else -> stringResource(
            R.string.lap_result,
            watch.timing.lapCount,
            TimeFormatter.formatCompactTime(lapNanos / 1_000_000L, state.precision, stringResource(R.string.subsecond_separator))
        )
    }
}

/**
 * Left reset, right resume; the time goes across both. Icons, because words do not fit next to the
 * round edge in every language.
 */
@Composable
private fun StoppedHalves() {
    Row(Modifier.fillMaxSize()) {
        Half(R.drawable.ic_reset, R.string.reset, ResetColor, Modifier.weight(1f))
        Spacer(Modifier.width(2.dp))
        Half(R.drawable.ic_resume, R.string.resume, ResumeColor, Modifier.weight(1f))
    }
}

@Composable
private fun Half(@DrawableRes icon: Int, @StringRes description: Int, color: Color, modifier: Modifier) {
    Box(modifier.fillMaxHeight().background(color), contentAlignment = Alignment.BottomCenter) {
        Icon(painterResource(icon), stringResource(description), Modifier.padding(bottom = 30.dp).size(32.dp), tint = Color.White)
    }
}

/** The athlete's color around the edge, and the ring that fills while holding. */
@Composable
private fun EdgeRings(color: Color, touch: TouchState) {
    var now by remember { mutableLongStateOf(0L) }
    LaunchedEffect(touch.target) {
        now = 0L
        while (touch.target?.hold != null) {
            withFrameNanos { now = SystemClock.elapsedRealtimeNanos() }
        }
    }
    Box(Modifier.fillMaxSize().drawBehind {
        drawRing(color, EdgeWidth, 1f)
        val ringColor = if (touch.target == TouchTarget.RESET) DeleteRingColor else StopRingColor
        touch.progress(now)?.let { drawRing(ringColor, HoldRingWidth, it) }
    })
}

private fun DrawScope.drawRing(color: Color, width: Dp, progress: Float) {
    val stroke = width.toPx()
    drawArc(
        color = color,
        startAngle = -90f,
        sweepAngle = 360f * progress,
        useCenter = false,
        topLeft = Offset(stroke / 2, stroke / 2),
        size = Size(size.width - stroke, size.height - stroke),
        style = Stroke(stroke, cap = StrokeCap.Butt)
    )
}

/** Turning the crown by [CrownStep] is one athlete. */
@Composable
private fun Modifier.crownSteps(onStep: (Int) -> Unit): Modifier {
    val focusRequester = remember { FocusRequester() }
    val currentOnStep by rememberUpdatedState(onStep)
    val stepPixels = with(LocalDensity.current) { CrownStep.toPx() }
    val crown = remember { CrownSteps() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }
    return onRotaryScrollEvent { event ->
        val steps = crown.add(event.verticalScrollPixels / stepPixels)
        if (steps != 0) {
            currentOnStep(steps)
        }
        true
    }.focusRequester(focusRequester).focusable()
}

/** Collects the small movements of the crown into whole steps. */
class CrownSteps {
    private var rest = 0f

    /** @return the whole steps reached with [amount] more; turning back starts over. */
    fun add(amount: Float): Int {
        if (rest * amount < 0f) {
            rest = 0f
        }
        rest += amount
        val steps = rest.toInt()
        rest -= steps
        return steps
    }
}

/** The touch actions for accessibility services, which cannot hold or hit halves. */
@Composable
private fun Modifier.timingActions(watch: WristWatch, onAction: (Type, String, Long) -> Unit): Modifier {
    val types = when (watch.timing.phase) {
        Phase.READY -> listOf(Type.START to R.string.start)
        Phase.RUNNING -> listOf(Type.LAP to R.string.lap, Type.STOP to R.string.stop)
        Phase.STOPPED -> listOf(
            Type.START to R.string.resume, Type.RESET to R.string.reset, Type.RESET_FULL to R.string.delete_all_runs
        )
    }
    val actions = types.map { [type, label] ->
        CustomAccessibilityAction(stringResource(label)) {
            onAction(type, watch.id, SystemClock.elapsedRealtimeNanos())
            true
        }
    }
    return semantics(mergeDescendants = true) { customActions = actions }
}
