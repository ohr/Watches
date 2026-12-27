package org.ear.watches.wear

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.navigation.SwipeDismissableNavHost
import androidx.wear.compose.navigation.composable
import androidx.wear.compose.navigation.rememberSwipeDismissableNavController
import kotlinx.coroutines.delay
import org.ear.watches.data.model.AppPrecision
import org.ear.watches.remote.RemoteWatch
import org.ear.watches.remote.WristTiming
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.nanoseconds

private const val LIST = "list"
private const val TIMING = "timing"
private const val MENU = "menu"

/** A watch that is missing this long is gone, not just about to arrive in the state. */
private val GoneAfter = 500.milliseconds

/**
 * The list of athletes, and one athlete to time; swiping right leads back to the
 * list, swiping left opens the menu.
 *
 * @param requestedId The athlete to open now, if any; [onOpened] is called once that is done.
 */
@Composable
fun WearApp(timing: WristTiming, requestedId: String?, onOpened: () -> Unit) {
    val state by timing.state.collectAsStateWithLifecycle()
    val navController = rememberSwipeDismissableNavController()
    val context = LocalContext.current
    val feedback = remember { Feedback(context) }
    var shownId by rememberSaveable { mutableStateOf<String?>(null) }
    var openedOnce by rememberSaveable { mutableStateOf(false) }

    fun open(id: String) {
        shownId = id
        navController.navigate(TIMING) {
            popUpTo(LIST)
            launchSingleTop = true
        }
    }

    fun openMenu() = navController.navigate(MENU) { launchSingleTop = true }

    val namePrefix = stringResource(R.string.default_athlete_prefix)

    fun add() {
        val id = timing.addWatch(namePrefix) ?: return
        feedback.step()
        open(id)
    }

    LaunchedEffect(requestedId, state.isLoaded) {
        if (requestedId != null && state.isLoaded) {
            openedOnce = true
            state.watch(requestedId)?.let { open(it.id) }
            onOpened()
        }
    }

    // A single athlete needs no list.
    LaunchedEffect(state.isLoaded) {
        if (state.isLoaded && !openedOnce) {
            openedOnce = true
            state.watches.singleOrNull()?.let { open(it.id) }
        }
    }

    MaterialTheme {
        AppScaffold(timeText = {}) {
            SwipeDismissableNavHost(navController = navController, startDestination = LIST) {
                composable(LIST) {
                    AthleteListScreen(
                        state = state,
                        onOpen = ::open,
                        onAction = { type, ids, atNanos ->
                            timing.record(type, ids, atNanos)
                            feedback.action(type)
                        },
                        onAdd = ::add,
                        onMenu = ::openMenu
                    )
                }
                composable(TIMING) {
                    val watch = shownId?.let(state::watch)
                    if (watch == null) {
                        LaunchedEffect(Unit) {
                            delay(GoneAfter)
                            navController.popBackStack(LIST, inclusive = false)
                        }
                    } else {
                        TimingScreen(
                            state = state,
                            watch = watch,
                            onAction = { type, id, atNanos ->
                                timing.record(type, listOf(id), atNanos)
                                feedback.action(type)
                            },
                            onRemove = { id ->
                                timing.removeWatch(id)
                                feedback.removed()
                                navController.popBackStack(LIST, inclusive = false)
                            },
                            onStep = { steps ->
                                val next = state.neighbour(watch.id, steps)
                                if (next != null && next.id != watch.id) {
                                    shownId = next.id
                                    feedback.step()
                                }
                            },
                            onMenu = ::openMenu
                        )
                    }
                }
                composable(MENU) { MenuScreen(state, onAdd = ::add) }
            }
        }
    }
}

/**
 * The current time for running stopwatches; stands still while nothing runs or shows. It only moves
 * on when the display changes ([untilNextChange]), because every redraw costs battery.
 */
@Composable
fun rememberNow(ticking: Boolean, untilNextChange: (nowNanos: Long) -> Duration): State<Long> {
    val now = remember { mutableLongStateOf(SystemClock.elapsedRealtimeNanos()) }
    val currentUntilNextChange by rememberUpdatedState(untilNextChange)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(ticking) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            now.longValue = SystemClock.elapsedRealtimeNanos()
            while (ticking) {
                delay(currentUntilNextChange(SystemClock.elapsedRealtimeNanos()))
                now.longValue = SystemClock.elapsedRealtimeNanos()
            }
        }
    }
    return now
}

/**
 * When the times of [timing] look different next: after a lap at the end of [lapHold]. Their digits change at different moments; as long
 * as the lap shows tenths, its moments are enough for both, instead of redrawing twice as often.
 */
fun untilNextChange(timing: RemoteWatch, nowNanos: Long, precision: AppPrecision, lapHold: Duration): Duration {
    val holdLeft = timing.lapHoldLeft(nowNanos, lapHold)
    if (holdLeft > Duration.ZERO) {
        return holdLeft + 1.milliseconds
    }
    val lapNanos = timing.lapTimeAt(nowNanos)
    val untilLapChange = untilNextChange(lapNanos, precision)
    if (precision.whileRunning(lapNanos / 1_000_000L) != AppPrecision.SECONDS) {
        return untilLapChange
    }
    return minOf(untilLapChange, untilNextChange(timing.timeAt(nowNanos), precision))
}

/** When a running time of [elapsedNanos] looks different next: at the next tenth or whole second. */
fun untilNextChange(elapsedNanos: Long, precision: AppPrecision): Duration {
    val shown = precision.whileRunning(elapsedNanos / 1_000_000L)
    val step = if (shown == AppPrecision.SECONDS) 1_000_000_000L else 100_000_000L
    // A little later, so that rounding down does not show the old digit once more.
    return (step - elapsedNanos.mod(step)).nanoseconds + 1.milliseconds
}
