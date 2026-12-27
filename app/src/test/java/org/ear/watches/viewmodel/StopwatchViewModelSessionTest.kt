package org.ear.watches.viewmodel

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.ear.watches.data.model.StopwatchItem
import org.ear.watches.session.SessionTiming
import org.ear.watches.session.SessionWatches
import org.ear.watches.remote.NewWatch
import org.ear.watches.session.timeline.SessionEvent
import org.ear.watches.session.timeline.SessionTimeline
import org.ear.watches.ui.viewmodel.StopwatchViewModel
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** A session backed by a real timeline on one device (host clock = this clock). */
private class FakeSession(override val isHost: Boolean, roster: List<StopwatchItem>) : SessionTiming {
    val timeline = SessionTimeline("me").apply { editRoster { roster } }
    val recorded = mutableListOf<Pair<SessionEvent.Type, List<String>>>()
    private val _watches = MutableStateFlow<SessionWatches?>(null)
    override val watches: StateFlow<SessionWatches?> = _watches

    fun begin() = refresh()
    fun end() { _watches.value = _watches.value?.copy(active = false) }

    override fun record(type: SessionEvent.Type, watchIds: List<String>, localTimeNanos: Long, wallClockMillis: Long, runName: String?) {
        recorded += type to watchIds
        watchIds.forEach { timeline.recordOwn(type, it, localTimeNanos, localTimeNanos, true, wallClockMillis, "me", runName) }
        refresh()
    }

    override fun editRoster(transform: (List<StopwatchItem>) -> List<StopwatchItem>) {
        if (!isHost) return
        timeline.editRoster(transform)
        refresh()
    }

    private fun refresh() { _watches.value = SessionWatches(timeline.project(0L) { it.localTimeNanos }, active = true) }
}

@OptIn(ExperimentalCoroutinesApi::class)
class StopwatchViewModelSessionTest {

    private val dispatcher = UnconfinedTestDispatcher()
    private val time = TestTimeProvider()

    @BeforeEach
    fun setUp() = Dispatchers.setMain(dispatcher)

    @AfterEach
    fun tearDown() = Dispatchers.resetMain()

    private fun viewModel() = StopwatchViewModel(timeProvider = time, dispatcher = dispatcher)

    private val anna = StopwatchItem(id = "anna", name = "Anna", pastelColorHex = 1)
    private val ben = StopwatchItem(id = "ben", name = "Ben", pastelColorHex = 2)

    @Test
    fun withoutSession_everythingStaysLocal() {
        val vm = viewModel()
        vm.attachSession(FakeSession(isHost = true, roster = emptyList())) // attached but not started
        vm.addStopwatch("Runner")
        vm.startAll()

        assertFalse(vm.isInSession)
        assertTrue(vm.uiState.value.stopwatches.single().isRunning)
    }

    @Test
    fun inSession_watchesComeFromSession_andTimingIsRecordedAsEvents() {
        val vm = viewModel()
        vm.addStopwatch("Local") // replaced when the session begins
        val session = FakeSession(isHost = false, roster = listOf(anna, ben))
        vm.attachSession(session)
        session.begin()

        assertTrue(vm.isInSession)
        assertEquals(setOf("Anna", "Ben"), vm.uiState.value.stopwatches.map { it.name }.toSet())

        vm.startAll()
        time.advanceTimeBy(5_000_000_000L)
        vm.lapStopwatch("anna")
        vm.handleVolumeDown() // stops the target watch

        assertEquals(
            listOf(SessionEvent.Type.START, SessionEvent.Type.LAP, SessionEvent.Type.STOP),
            session.recorded.map { it.first }
        )
        assertEquals(listOf("anna", "ben"), session.recorded[0].second.sorted())
        val annaNow = vm.uiState.value.stopwatches.first { it.id == "anna" }
        assertEquals(5_000_000_000L, annaNow.currentRunLaps.single().totalTimeNanos)
    }

    @Test
    fun startAllAndStopAll_onlyRecordWatchesThatChange() {
        val vm = viewModel()
        val session = FakeSession(isHost = true, roster = listOf(anna, ben))
        vm.attachSession(session)
        session.begin()

        vm.startStopwatch("anna")
        vm.startAll()
        vm.pauseAll()

        assertEquals(listOf("anna"), session.recorded[0].second)
        assertEquals(listOf("ben"), session.recorded[1].second)
        assertEquals(listOf("anna", "ben"), session.recorded[2].second.sorted())
    }

    @Test
    fun hostEditsRoster_clientCannot() {
        val host = FakeSession(isHost = true, roster = listOf(anna))
        val hostVm = viewModel().apply { attachSession(host); host.begin() }
        hostVm.addStopwatch("Runner", name = "Cara")
        hostVm.updateStopwatch("anna", "Anna B.", 5)
        assertEquals(listOf("Anna B.", "Cara"), host.timeline.roster.map { it.name })
        hostVm.deleteStopwatch("anna")
        assertEquals(listOf("Cara"), hostVm.uiState.value.stopwatches.map { it.name })

        val client = FakeSession(isHost = false, roster = listOf(anna))
        val clientVm = viewModel().apply { attachSession(client); client.begin() }
        clientVm.addStopwatch("Runner", name = "Dan")
        clientVm.deleteAllStopwatches()
        clientVm.updateStopwatch("anna", "Eve", 5)
        assertEquals(listOf("Anna"), clientVm.uiState.value.stopwatches.map { it.name })
        // A rename that was not applied is not remembered as a proposed name either.
        assertTrue("Eve" !in clientVm.uiState.value.settings.proposedAthleteNames)
    }

    @Test
    fun uiState_knowsTheRole_andWhatMayBeEdited() {
        val vm = viewModel()
        assertTrue(vm.uiState.value.canEditWatches && vm.uiState.value.canImport && vm.uiState.value.canNameRuns)

        val client = FakeSession(isHost = false, roster = listOf(anna))
        vm.attachSession(client)
        client.begin()
        val asClient = vm.uiState.value
        assertEquals(false, asClient.session?.isHost)
        assertFalse(asClient.canEditWatches || asClient.canImport || asClient.canNameRuns)

        client.end()
        assertEquals(null, vm.uiState.value.session)
        assertTrue(vm.uiState.value.canEditWatches)

        val host = FakeSession(isHost = true, roster = listOf(anna))
        val hostVm = viewModel().apply { attachSession(host); host.begin() }
        val asHost = hostVm.uiState.value
        assertTrue(asHost.canEditWatches)
        assertFalse(asHost.canImport || asHost.canNameRuns)
    }

    @Test
    fun leavingSession_keepsLastWatchesAsLocalWatches() {
        val vm = viewModel()
        val session = FakeSession(isHost = false, roster = listOf(anna))
        vm.attachSession(session)
        session.begin()
        vm.startStopwatch("anna")

        session.end()

        assertFalse(vm.isInSession)
        val watch = vm.uiState.value.stopwatches.single()
        assertTrue(watch.isRunning)
        // Now plain local timing again.
        time.advanceTimeBy(1_000_000_000L)
        vm.lapStopwatch("anna")
        assertEquals(1, vm.uiState.value.stopwatches.single().currentRunLaps.size)
        assertEquals(1, session.recorded.size)
    }

    @Test
    fun remoteActionsInSession_areRecordedAsEvents_andOnlyTheHostAddsWatches() {
        for (isHost in listOf(true, false)) {
            val vm = viewModel()
            val session = FakeSession(isHost = isHost, roster = listOf(anna))
            vm.attachSession(session)
            session.begin()
            assertEquals(isHost, vm.uiState.value.toRemoteWatches().canAddWatches)

            vm.applyRemoteAction(SessionEvent.Type.START, "anna", time.currentTimeNanos - 500L)
            assertEquals(listOf(SessionEvent.Type.START to listOf("anna")), session.recorded)
            assertTrue(vm.uiState.value.stopwatches.single().isRunning)

            vm.addRemoteWatch(NewWatch("wrist", 1, "new", "Athlete", position = 1))
            assertEquals(if (isHost) 2 else 1, vm.uiState.value.stopwatches.size)
        }
    }
}
