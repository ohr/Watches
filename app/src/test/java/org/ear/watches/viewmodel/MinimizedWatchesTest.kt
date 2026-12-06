package org.ear.watches.viewmodel

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.ear.watches.data.model.AppAutoSortOption
import org.ear.watches.data.model.PersistedStopwatchState
import org.ear.watches.data.model.StopwatchItem
import org.ear.watches.data.model.StopwatchUiState
import org.ear.watches.data.repository.StopwatchStateStore
import org.ear.watches.service.RunningNotificationModel
import org.ear.watches.session.SessionTiming
import org.ear.watches.session.SessionWatches
import org.ear.watches.session.timeline.SessionEvent
import org.ear.watches.ui.viewmodel.StopwatchViewModel
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

private const val S = 1_000_000_000L

/** Minimized watches: title row only, at the end, local to this device. */
@OptIn(ExperimentalCoroutinesApi::class)
class MinimizedWatchesTest {

    private val dispatcher = UnconfinedTestDispatcher()
    private val time = TestTimeProvider()

    @BeforeEach
    fun setUp() = Dispatchers.setMain(dispatcher)

    @AfterEach
    fun tearDown() = Dispatchers.resetMain()

    private fun viewModel(store: StopwatchStateStore? = null) =
        StopwatchViewModel(timeProvider = time, dispatcher = dispatcher, stateStore = store)

    private fun StopwatchViewModel.names() = uiState.value.stopwatches.map { it.name }
    private fun StopwatchViewModel.idOf(name: String) = uiState.value.stopwatches.first { it.name == name }.id

    private fun withWatches(vararg names: String) = viewModel().apply { batchAddStopwatchesWithNames(names.toList()) }

    @Test
    fun minimizedWatches_goToTheEnd_andSortingIgnoresThem() {
        val vm = withWatches("Cara", "Anna", "Ben")
        vm.toggleMinimized(vm.idOf("Anna"))
        assertEquals(listOf("Cara", "Ben", "Anna"), vm.names())

        vm.setAutoSortOption(AppAutoSortOption.BY_NAME)
        assertEquals(listOf("Ben", "Cara", "Anna"), vm.names())

        vm.toggleMinimized(vm.idOf("Anna"))
        assertEquals(listOf("Anna", "Ben", "Cara"), vm.names())
    }

    @Test
    fun minimizedWatches_cannotBeMoved_andOthersCannotBeMovedBehindThem() {
        val vm = withWatches("A", "B", "C")
        vm.toggleMinimized(vm.idOf("C"))
        vm.reorderStopwatches(2, 0) // the minimized one
        vm.reorderStopwatches(0, 2) // onto the minimized one
        assertEquals(listOf("A", "B", "C"), vm.names())
        vm.reorderStopwatches(0, 1)
        assertEquals(listOf("B", "A", "C"), vm.names())
    }

    @Test
    fun focusAndVolumeKeys_onlyUseVisibleWatches_butStartAllAndStopAllUseAll() {
        val vm = withWatches("A", "B")
        val a = vm.idOf("A")
        val b = vm.idOf("B")
        vm.setFocusedWatch(b)
        vm.toggleMinimized(b)
        assertEquals(a, vm.uiState.value.activeFocusedWatchId, "focus moves away from a minimized watch")

        vm.handleVolumeUp() // nothing visible running: starts all
        assertTrue(vm.uiState.value.stopwatches.all { it.isRunning })

        time.advanceTimeBy(5 * S)
        vm.handleVolumeUp() // lap goes to the visible watch only
        assertEquals(1, vm.uiState.value.stopwatches.first { it.id == a }.currentRunLaps.size)
        assertEquals(0, vm.uiState.value.stopwatches.first { it.id == b }.currentRunLaps.size)

        vm.setFocusedWatch(b) // tapping a minimized watch does not focus it (UI), and neither does this
        vm.handleVolumeDown()
        assertFalse(vm.uiState.value.stopwatches.first { it.id == a }.isRunning)
        assertTrue(vm.uiState.value.stopwatches.first { it.id == b }.isRunning, "minimized watch is not a target")

        vm.pauseAll()
        assertTrue(vm.uiState.value.stopwatches.none { it.isRunning }, "stop all includes minimized watches")
    }

    @Test
    fun notification_showsVisibleWatchesOnly() {
        val running = StopwatchItem(id = "m", name = "M", pastelColorHex = 1).start(1 * S, 0)
        val state = StopwatchUiState(stopwatches = listOf(running), minimizedWatchIds = setOf("m"))
        assertNull(RunningNotificationModel.from(state, 2 * S, 0))
        assertNotEquals(null, RunningNotificationModel.from(state.copy(minimizedWatchIds = emptySet()), 2 * S, 0))
    }

    @Test
    fun minimizedState_isSavedAndRestored() {
        var saved: PersistedStopwatchState? = null
        val store = object : StopwatchStateStore {
            override suspend fun load() = saved
            override suspend fun save(state: PersistedStopwatchState) { saved = state }
        }
        val vm = viewModel(store).apply { batchAddStopwatchesWithNames(listOf("A", "B")) }
        val b = vm.idOf("B")
        vm.toggleMinimized(b)
        vm.persistNow()
        dispatcher.scheduler.runCurrent()
        assertEquals(listOf(b), saved!!.minimizedWatchIds)

        val restored = viewModel(store)
        assertTrue(restored.uiState.value.isMinimized(b))
        assertEquals(listOf("A", "B"), restored.names())
    }

    @Test
    fun deleting_forgetsTheMinimizedState() {
        val vm = withWatches("A", "B")
        val b = vm.idOf("B")
        vm.toggleMinimized(b)
        vm.deleteStopwatch(b)
        assertTrue(vm.uiState.value.minimizedWatchIds.isEmpty())
    }

    @Test
    fun inSharedWatches_minimizingIsLocal_andSurvivesUpdatesFromTheSession() {
        val anna = StopwatchItem(id = "anna", name = "Anna", pastelColorHex = 1)
        val ben = StopwatchItem(id = "ben", name = "Ben", pastelColorHex = 2)
        val edits = mutableListOf<List<StopwatchItem>>()
        val watches = MutableStateFlow<SessionWatches?>(SessionWatches(listOf(anna, ben), active = true))
        val session = object : SessionTiming {
            override val watches: StateFlow<SessionWatches?> = watches
            override val isHost = true
            override fun record(type: SessionEvent.Type, watchIds: List<String>, localTimeNanos: Long, wallClockMillis: Long, sessionName: String?) = Unit
            override fun editRoster(transform: (List<StopwatchItem>) -> List<StopwatchItem>) {
                edits += transform(listOf(anna, ben))
            }
        }
        val vm = viewModel().apply { attachSession(session) }

        vm.toggleMinimized("anna")
        assertEquals(listOf("Ben", "Anna"), vm.names())
        assertTrue(edits.isEmpty(), "the roster (synchronized) is not changed")

        watches.value = SessionWatches(listOf(anna, ben.start(1 * S, 0)), active = true)
        assertEquals(listOf("Ben", "Anna"), vm.names())
        assertTrue(vm.uiState.value.isMinimized("anna"))
    }
}
