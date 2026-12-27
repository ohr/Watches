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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.LocalContentColor
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import kotlinx.coroutines.delay
import org.ear.watches.data.model.AppPrecision
import org.ear.watches.data.util.TimeFormatter
import org.ear.watches.remote.RemoteWatch.Phase
import org.ear.watches.remote.WristState
import org.ear.watches.remote.WristWatch
import org.ear.watches.session.timeline.SessionEvent.Type
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

private val ResetColor = Color(0xFF5C1A1A)
private val ResumeColor = Color(0xFF1B4D2B)
private val StopRingColor = Color.White
private val DeleteRingColor = Color(0xFFFF5449)
private val EdgeWidth = 4.dp
private val HoldRingWidth = 12.dp
private val LapLineHeight = 26.dp
private val LastLineHeight = 22.dp

/** How far the crown scrolls per athlete. */
private val CrownStep = 32.dp

/** How long the screen stays on for a start, and for the next lap or stop. */
private val ReadyScreenTime = 2.minutes
private val RunningScreenTime = 15.minutes

/** Tabular digits, so a running time does not jump (as `TimeTypography` in the phone app). */
object TimeStyles {
    val large = TextStyle(fontSize = 44.sp, fontWeight = FontWeight.Medium, fontFeatureSettings = "tnum", letterSpacing = (-0.5).sp)
    val largeWithHours = large.copy(fontSize = 36.sp)
    val lapInProgress = TextStyle(fontSize = 19.sp, fontWeight = FontWeight.Medium, fontFeatureSettings = "tnum")
    val list = TextStyle(fontSize = 15.sp, fontFeatureSettings = "tnum")
}

/** The time of [watch], or dashes while it is not known. */
@Composable
fun timeText(watch: WristWatch, nowNanos: Long, precision: AppPrecision): String =
    timeText(watch, nowNanos, precision, stringResource(R.string.subsecond_separator))

private fun timeText(watch: WristWatch, nowNanos: Long, precision: AppPrecision, separator: String): String {
    if (!watch.isTimeKnown) {
        return "–:––"
    }
    val millis = watch.timing.timeAt(nowNanos) / 1_000_000L
    return TimeFormatter.formatTime(millis, precision, separator, watch.timing.isRunning)
}

/** One athlete; the whole screen is the button (see [TouchTarget]), the crown and swiping up or down change the athlete. */
@Composable
fun TimingScreen(
    state: WristState,
    watch: WristWatch,
    onAction: (Type, id: String, atNanos: Long) -> Unit,
    onRemove: (id: String) -> Unit,
    onStep: (steps: Int) -> Unit,
    onMenu: () -> Unit
) {
    val touch = remember { TouchState() }
    if (isInUse(watch, touch.count)) {
        KeepScreenOn()
    }
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .crownSteps(onStep)
            .timingActions(watch, state.canRemoveWatches, onAction, onRemove)
            .timingTouch(watch.timing, state.canRemoveWatches, touch, onAction, onRemove, onStep, onMenu)
    ) {
        if (watch.timing.phase == Phase.STOPPED) {
            StoppedHalves()
        }
        EdgeRings(Color(watch.timing.colorHex), touch)
        SlidingTexts(state, watch, touch)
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

/**
 * True while a touch may come any moment: for a time after the last touch ([touches] counts them),
 * after changing the athlete, and after coming back to the app. Not forever, or a forgotten
 * stopwatch would empty the battery.
 */
@Composable
private fun isInUse(watch: WristWatch, touches: Int): Boolean {
    val phase = watch.timing.phase
    var isInUse by remember(watch.id, phase, touches) { mutableStateOf(phase != Phase.STOPPED) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(watch.id, phase, touches) {
        if (phase != Phase.STOPPED) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                isInUse = true
                delay(if (phase == Phase.RUNNING) RunningScreenTime else ReadyScreenTime)
                isInUse = false
            }
        }
    }
    return isInUse
}

/** The texts of [watch]; those of another athlete slide in from the side they are on in the list. */
@Composable
private fun SlidingTexts(state: WristState, watch: WristWatch, touch: TouchState) {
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
        state.watch(id)?.let { TimingTexts(state, it, touch) }
    }
}

@Composable
private fun TimingTexts(state: WristState, watch: WristWatch, touch: TouchState) {
    val timing = watch.timing
    val ticker = rememberNow(timing.isRunning) { untilNextChange(timing, it, state.precision, state.lapHold) }
    // While a finger is on a running watch, the times stand still (see TouchState.frozenAtNanos).
    val now = remember(ticker, touch) { derivedStateOf { touch.frozenAtNanos ?: ticker.value } }
    val holdsLap = remember(watch, touch, now, state.lapHold) {
        derivedStateOf {
            watch.isTimeKnown && touch.frozenAtNanos == null && timing.lapHoldLeft(now.value, state.lapHold) > Duration.ZERO
        }
    }
    Column(
        Modifier.fillMaxSize().padding(horizontal = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        // Being offline matters more than the position; below there is no room next to the halves.
        if (state.isConnected) {
            Text(positionText(state, watch), Modifier.height(18.dp), style = MaterialTheme.typography.labelSmall)
        } else {
            OfflineText(Modifier.height(18.dp))
        }
        Text(
            watch.timing.name,
            Modifier.padding(horizontal = 16.dp),
            color = Color(watch.timing.colorHex),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.titleMedium
        )
        TickingTimes(watch, state.precision, now, holdsLap)
        if (watch.timing.phase == Phase.READY) {
            // In the place of the lap in progress.
            DetailText(stringResource(R.string.tap_to_start), LapLineHeight)
            DetailText(if (state.canRemoveWatches) stringResource(R.string.hold_to_remove) else "", LastLineHeight)
        } else {
            // Just taken, it shows above.
            DetailText(if (holdsLap.value) "" else lastLapText(state, watch), LastLineHeight)
        }
    }
}

/**
 * The time of the run and below it that of the lap in progress. Ten times a second there is a new
 * digit: it is only drawn, without composing and laying out. That would be most of the work, and it
 * costs battery as long as a stopwatch runs. After a lap ([holdsLap]) both times
 * stand still at that lap.
 */
@Composable
private fun TickingTimes(watch: WristWatch, precision: AppPrecision, now: State<Long>, holdsLap: State<Boolean>) {
    val timing = watch.timing
    val separator = stringResource(R.string.subsecond_separator)
    val lapLabel = if (showsLapInProgress(watch)) stringResource(R.string.lap_result, timing.lapCount + 1, "") else null
    val heldLapLabel = stringResource(R.string.lap_result, timing.lapCount, "")
    val color = LocalContentColor.current
    val measurer = rememberTextMeasurer()
    val large = remember(measurer, color) { DrawnTexts(measurer, TimeStyles.large.copy(color = color)) }
    val withHours = remember(measurer, color) { DrawnTexts(measurer, TimeStyles.largeWithHours.copy(color = color)) }
    val lap = remember(measurer, color) { DrawnTexts(measurer, TimeStyles.lapInProgress.copy(color = color)) }
    // Accessibility services get whole seconds.
    val spoken by remember(watch, separator) {
        derivedStateOf { timeText(watch, now.value, AppPrecision.SECONDS.takeIf { timing.isRunning } ?: precision, separator) }
    }
    val height = with(LocalDensity.current) { large.height.toDp() }
    Spacer(
        Modifier
            .fillMaxWidth()
            .height(if (timing.phase == Phase.READY) height else height + LapLineHeight)
            .semantics { text = AnnotatedString(spoken) }
            // A layer of its own, so that the texts around it are not drawn again.
            .graphicsLayer()
            .drawBehind {
                val isHeld = holdsLap.value
                val time = if (isHeld) {
                    resultText(timing.lastLapTotalNanos, precision, separator)
                } else {
                    timeText(watch, now.value, precision, separator)
                }
                val texts = if (time.count { it == ':' } > 1) withHours else large
                with(texts) { drawCentered(time, centerY = height.toPx() / 2) }
                if (lapLabel != null) {
                    val label = if (isHeld) heldLapLabel else lapLabel
                    val lapTime = if (isHeld) {
                        resultText(timing.lastLapNanos, precision, separator)
                    } else {
                        TimeFormatter.formatTime(timing.lapTimeAt(now.value) / 1_000_000L, precision, separator, timing.isRunning)
                    }
                    with(lap) { drawCentered(lapTime, centerY = (height + LapLineHeight / 2).toPx(), label = label) }
                }
            }
    )
}

private fun resultText(nanos: Long?, precision: AppPrecision, separator: String): String =
    TimeFormatter.formatTime((nanos ?: 0L) / 1_000_000L, precision, separator)

/** In the first lap it is the same as the time of the run. */
private fun showsLapInProgress(watch: WristWatch): Boolean =
    watch.isTimeKnown && watch.timing.phase != Phase.READY && watch.timing.lapCount > 0

/** Measures each character and label once; the digits are all equally wide ([TimeStyles]). */
private class DrawnTexts(private val measurer: TextMeasurer, private val style: TextStyle) {
    private val layouts = mutableMapOf<String, TextLayoutResult>()

    val height: Int get() = layout("0").size.height

    fun DrawScope.drawCentered(time: String, centerY: Float, label: String = "") {
        val parts = listOf(label).filter { it.isNotEmpty() }.map(::layout) + time.map { layout(it.toString()) }
        var x = (size.width - parts.sumOf { it.width.toDouble() }.toFloat()) / 2
        for (part in parts) {
            drawText(part, topLeft = Offset(x, centerY - part.size.height / 2f))
            x += part.width
        }
    }

    private val TextLayoutResult.width: Float get() = multiParagraph.maxIntrinsicWidth

    private fun layout(text: String): TextLayoutResult =
        layouts.getOrPut(text) { measurer.measure(text, style, maxLines = 1) }
}

@Composable
private fun positionText(state: WristState, watch: WristWatch): String {
    if (state.watches.size < 2) {
        return ""
    }
    return stringResource(R.string.position, state.watches.indexOf(watch) + 1, state.watches.size)
}

@Composable
private fun DetailText(text: String, height: Dp) {
    Text(
        text,
        Modifier.height(height),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        style = TimeStyles.list
    )
}

/**
 * The last lap. Nothing when stopped: the icons need the room, and the line above has the time
 * since the last lap.
 */
@Composable
private fun lastLapText(state: WristState, watch: WristWatch): String {
    val lapNanos = watch.timing.lastLapNanos
    return when {
        lapNanos == null || watch.timing.phase == Phase.STOPPED -> ""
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
        while (touch.target?.canHold == true) {
            withFrameNanos { now = SystemClock.elapsedRealtimeNanos() }
        }
    }
    Box(Modifier.fillMaxSize().drawBehind {
        drawRing(color, EdgeWidth, 1f)
        val ringColor = if (touch.target?.deletes == true) DeleteRingColor else StopRingColor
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
private fun Modifier.timingActions(
    watch: WristWatch,
    canRemove: Boolean,
    onAction: (Type, String, Long) -> Unit,
    onRemove: (String) -> Unit
): Modifier {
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
    val removal = CustomAccessibilityAction(stringResource(R.string.remove_watch)) {
        onRemove(watch.id)
        true
    }
    val isRemovable = canRemove && watch.timing.phase == Phase.READY
    return semantics(mergeDescendants = true) { customActions = if (isRemovable) actions + removal else actions }
}
