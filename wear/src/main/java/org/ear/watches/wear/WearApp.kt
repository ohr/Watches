package org.ear.watches.wear

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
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
import org.ear.watches.remote.WristTiming

private const val LIST = "list"
private const val TIMING = "timing"

/**
 * The list of athletes, and one athlete to time; swiping right leads back to the list.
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
        navController.navigate(TIMING) { launchSingleTop = true }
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
                        }
                    )
                }
                composable(TIMING) {
                    val watch = shownId?.let(state::watch)
                    if (watch == null) {
                        LaunchedEffect(Unit) { navController.popBackStack(LIST, inclusive = false) }
                    } else {
                        TimingScreen(
                            state = state,
                            watch = watch,
                            onAction = { type, id, atNanos ->
                                timing.record(type, listOf(id), atNanos)
                                feedback.action(type)
                            },
                            onStep = { steps ->
                                val next = state.neighbour(watch.id, steps)
                                if (next != null && next.id != watch.id) {
                                    shownId = next.id
                                    feedback.step()
                                }
                            }
                        )
                    }
                }
            }
        }
    }
}

/** The current time for running stopwatches; stands still while nothing runs or shows. */
@Composable
fun rememberNow(ticking: Boolean, precision: AppPrecision): State<Long> {
    val now = remember { mutableLongStateOf(SystemClock.elapsedRealtimeNanos()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(ticking, precision) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            now.longValue = SystemClock.elapsedRealtimeNanos()
            while (ticking) {
                delay(precision.whileRunning(0L).refreshInterval)
                now.longValue = SystemClock.elapsedRealtimeNanos()
            }
        }
    }
    return now
}
