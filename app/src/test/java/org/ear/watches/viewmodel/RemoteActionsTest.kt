package org.ear.watches.viewmodel

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.ear.watches.remote.NewWatch
import org.ear.watches.remote.RemovedWatch
import org.ear.watches.session.timeline.SessionEvent.Type
import org.ear.watches.ui.viewmodel.StopwatchViewModel
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RemoteActionsTest {

    private val second = 1_000_000_000L
    private val dispatcher = UnconfinedTestDispatcher()
    private val time = TestTimeProvider(currentTimeNanos = 100 * second, currentTimeMillis = 100_000L)
    private lateinit var viewModel: StopwatchViewModel
    private val watch get() = viewModel.uiState.value.stopwatches.single()

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        viewModel = StopwatchViewModel(timeProvider = time, dispatcher = dispatcher)
        viewModel.addStopwatch("Athlete", "Anna")
    }

    @AfterEach
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun wholeRun_arrivingLate_hasTheTimesOfTheTaps() {
        time.advanceTimeBy(100 * second)
        viewModel.applyRemoteAction(Type.START, watch.id, 110 * second)
        viewModel.applyRemoteAction(Type.LAP, watch.id, 125 * second)
        viewModel.applyRemoteAction(Type.STOP, watch.id, 140 * second)

        assertFalse(watch.isRunning)
        assertEquals(30 * second, watch.getElapsedNanos())
        assertEquals(15 * second, watch.currentRunLaps.single().totalTimeNanos)
        assertEquals(110_000L, watch.activeRun?.startTimeMillis)
    }

    @Test
    fun outdatedReset_doesNotStopARunStartedSince() {
        viewModel.startStopwatch(watch.id)
        time.advanceTimeBy(20 * second)
        viewModel.applyRemoteAction(Type.RESET, watch.id, 90 * second)
        viewModel.applyRemoteAction(Type.RESET_FULL, watch.id, 119 * second)
        assertTrue(watch.isRunning)
        assertEquals(1, watch.runs.size)
    }

    @Test
    fun deletingAllRuns_worksInTime_butNotLate() {
        viewModel.startStopwatch(watch.id)
        time.advanceTimeBy(20 * second)
        viewModel.pauseStopwatch(watch.id)
        time.advanceTimeBy(60 * second)

        viewModel.applyRemoteAction(Type.RESET_FULL, watch.id, 125 * second) // 55 s ago
        assertEquals(1, watch.effectiveRuns.size)
        assertEquals(0L, watch.getElapsedNanos())
        viewModel.applyRemoteAction(Type.RESET_FULL, watch.id, 175 * second) // 5 s ago
        assertTrue(watch.runs.isEmpty())
    }

    @Test
    fun newRunAfterALateDelete_startsAtZero() {
        viewModel.startStopwatch(watch.id)
        time.advanceTimeBy(20 * second)
        viewModel.pauseStopwatch(watch.id)
        time.advanceTimeBy(100 * second)

        viewModel.applyRemoteAction(Type.RESET_FULL, watch.id, 125 * second)
        viewModel.applyRemoteAction(Type.START, watch.id, 130 * second)
        assertTrue(watch.isRunning)
        assertEquals(130 * second, watch.activeRun!!.startTimeNanos)
        assertEquals(2, watch.effectiveRuns.size)
    }

    @Test
    fun reset_keepsTheHistory() {
        viewModel.startStopwatch(watch.id)
        time.advanceTimeBy(20 * second)
        viewModel.pauseStopwatch(watch.id)
        viewModel.applyRemoteAction(Type.RESET, watch.id, 120 * second)
        assertEquals(1, watch.effectiveRuns.size)
        assertEquals(0L, watch.getElapsedNanos())
    }

    @Test
    fun unknownWatch_isIgnored() {
        val before = viewModel.uiState.value
        viewModel.applyRemoteAction(Type.START, "deleted", 100 * second)
        assertEquals(before, viewModel.uiState.value)
    }

    @Test
    fun remoteState_showsVisibleWatchesOnly() {
        val anna = watch.id
        viewModel.addStopwatch("Athlete", "Ben")
        viewModel.toggleMinimized(anna)
        val remote = viewModel.uiState.value.toRemoteWatches()
        assertEquals(listOf("Ben"), remote.watches.map { it.name })
        assertEquals(remote.watches.single().id, remote.nextWatchId)
    }

    @Test
    fun watchAddedOnTheRemote_isAddedOnce_withItsId() {
        val added = NewWatch("wrist", 1, "new", "Athlete", position = 1)
        viewModel.addRemoteWatch(added)
        viewModel.addRemoteWatch(added)
        val watches = viewModel.uiState.value.stopwatches
        assertEquals(listOf("Anna", "Athlete 2"), watches.map { it.name })
        assertEquals("new", watches.last().id)
        viewModel.applyRemoteAction(Type.START, "new", 100 * second)
        assertTrue(viewModel.uiState.value.stopwatches.single { it.id == "new" }.isRunning)
    }

    @Test
    fun remoteState_countsMinimizedWatchesToo() {
        viewModel.toggleMinimized(watch.id)
        val remote = viewModel.uiState.value.toRemoteWatches("Athlet")
        assertEquals(0, remote.watches.size)
        assertEquals(1, remote.totalWatches)
        assertEquals("Athlet", remote.namePrefix)
        assertTrue(remote.canAddWatches)
    }

    @Test
    fun watchRemovedOnTheRemote_isRemoved_unlessItWasUsedHere() {
        viewModel.applyRemoteAction(Type.START, watch.id, 100 * second)
        viewModel.removeRemoteWatch(RemovedWatch("wrist", 1, watch.id, hadRuns = true))
        assertEquals(1, viewModel.uiState.value.stopwatches.size)

        viewModel.addRemoteWatch(NewWatch("wrist", 2, "new", "Athlete", position = 1))
        viewModel.removeRemoteWatch(RemovedWatch("wrist", 3, "new", hadRuns = false))
        assertEquals(listOf(watch.id), viewModel.uiState.value.stopwatches.map { it.id })
    }

    @Test
    fun lapHold_isTwoSecondsByDefault_andTheRemoteGetsTheSetting() {
        assertEquals(2, viewModel.uiState.value.toRemoteWatches().lapHoldSeconds)
        viewModel.setLapHoldSeconds(0)
        assertEquals(0, viewModel.uiState.value.toRemoteWatches().lapHoldSeconds)
    }
}
