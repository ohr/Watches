package org.ear.watches.session

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.ear.watches.data.model.StopwatchItem
import org.ear.watches.session.SharedSessionController.Connection
import org.ear.watches.session.SharedSessionController.State
import org.ear.watches.session.persistence.FileSessionStore
import org.ear.watches.session.persistence.SessionSnapshot
import org.ear.watches.session.persistence.SessionStore
import org.ear.watches.session.timeline.SessionEvent.Type
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private const val MS = 1_000_000L
private const val S = 1_000_000_000L

/** Keeps the snapshot as JSON, so everything in it must really be serializable. */
private class MemoryStore : SessionStore {
    var json: String? = null
    override suspend fun load(): SessionSnapshot? =
        json?.let { FileSessionStore.json.decodeFromString(SessionSnapshot.serializer(), it) }
    override suspend fun save(snapshot: SessionSnapshot) {
        json = FileSessionStore.json.encodeToString(SessionSnapshot.serializer(), snapshot)
    }
    override suspend fun clear() {
        json = null
    }
}

/**
 * A session continues after the app was killed: each controller runs in its own scope, which is
 * cancelled to simulate the process dying; a new controller then restores from the same store.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Timeout(value = 30, unit = TimeUnit.SECONDS)
class SessionPersistenceTest {

    private val anna = StopwatchItem(id = "anna", name = "Anna", pastelColorHex = 1)

    private fun TestScope.hostClock(): () -> Long = { 1_000 * S + testScheduler.currentTime * MS }

    /** A client clock; a reboot restarts it ([bootOffset] = how far behind the host it is). */
    private fun TestScope.clientClock(bootOffset: Long = 123 * S): () -> Long =
        { 1_000 * S + testScheduler.currentTime * MS - bootOffset }

    private fun TestScope.processScope() = CoroutineScope(backgroundScope.coroutineContext + Job(backgroundScope.coroutineContext[Job]))

    private fun TestScope.controller(
        network: FakeNetwork,
        clock: () -> Long,
        name: String,
        store: SessionStore,
        boot: Int = 1,
        scope: CoroutineScope = processScope(),
        roster: List<StopwatchItem> = listOf(anna)
    ) = SharedSessionController(
        { network.transport(clock) }, { DeviceInfo("$name-id", name) }, clock, scope,
        rosterProvider = { roster }, store = store, bootCount = { boot }
    )

    private suspend fun SharedSessionController.awaitLaps(count: Int) = withTimeout(10.minutes) {
        watches.first { view -> view?.watches?.firstOrNull { it.id == "anna" }?.currentRunLaps?.size == count }
    }

    private suspend fun SharedSessionController.awaitConnected() = withTimeout(10.minutes) {
        state.first { it is State.Client && it.connection is Connection.Connected && it.samples.isNotEmpty() }
    }

    @Test
    fun clientKilled_continuesAfterRestart_andALapTakenOfflineStillReachesTheHost() = runTest {
        val network = FakeNetwork(backgroundScope, { testScheduler.currentTime })
        val host = controller(network, hostClock(), "Start", MemoryStore())
        val clientStore = MemoryStore()
        val clientProcess = processScope()
        val client = controller(network, clientClock(), "200 m", clientStore, scope = clientProcess)
        assertTrue(host.host())
        val code = (host.state.value as State.Hosting).sessionId
        client.join(code)
        client.awaitConnected()
        host.record(Type.START, listOf("anna"), hostClock()(), 0)
        client.awaitLaps(0)

        // Out of range: a lap only the client has. Then the client app is killed.
        network.reachable = false
        network.breakAllLinks()
        advanceTimeBy(5.seconds)
        client.record(Type.LAP, listOf("anna"), clientClock()(), 0)
        advanceTimeBy(1.seconds) // the save happens shortly after the change
        clientProcess.cancel()

        network.reachable = true
        val restarted = controller(network, clientClock(), "200 m", clientStore)
        assertTrue(restarted.restore())
        val state = restarted.state.value as State.Client
        assertEquals(code, state.sessionId)
        assertTrue(state.samples.isNotEmpty(), "sync samples are kept")

        host.awaitLaps(1)
        restarted.awaitLaps(1)
    }

    @Test
    fun hostKilled_continuesWithTheSameCode_andItsClientsReconnect() = runTest {
        val network = FakeNetwork(backgroundScope, { testScheduler.currentTime })
        val hostStore = MemoryStore()
        val hostProcess = processScope()
        val host = controller(network, hostClock(), "Start", hostStore, scope = hostProcess)
        val client = controller(network, clientClock(), "200 m", MemoryStore())
        assertTrue(host.host())
        val code = (host.state.value as State.Hosting).sessionId
        client.join(code)
        client.awaitConnected()
        host.record(Type.START, listOf("anna"), hostClock()(), 0)
        client.awaitLaps(0)
        advanceTimeBy(5.seconds)
        client.record(Type.LAP, listOf("anna"), clientClock()(), 0)
        host.awaitLaps(1)
        advanceTimeBy(1.seconds)

        hostProcess.cancel()
        network.killHosts()

        val restarted = controller(network, hostClock(), "Start", hostStore)
        assertTrue(restarted.restore())
        assertEquals(code, (restarted.state.value as State.Hosting).sessionId)
        restarted.awaitLaps(1) // the host's own data is back at once

        withTimeout(10.minutes) { client.state.first { it is State.Client && it.connections == 2 } }
        client.record(Type.LAP, listOf("anna"), clientClock()(), 0)
        restarted.awaitLaps(2)
    }

    @Test
    fun hostAfterReboot_cannotContinue_theSavedSessionIsDropped() = runTest {
        val network = FakeNetwork(backgroundScope, { testScheduler.currentTime })
        val store = MemoryStore()
        val process = processScope()
        val host = controller(network, hostClock(), "Start", store, boot = 1, scope = process)
        assertTrue(host.host())
        advanceTimeBy(1.seconds)
        assertNotNull(store.json)
        process.cancel()
        network.killHosts()

        val afterReboot = controller(network, hostClock(), "Start", store, boot = 2)
        assertFalse(afterReboot.restore())
        assertEquals(State.Idle, afterReboot.state.value)
        assertNull(store.json)
    }

    @Test
    fun hostAfterReboot_announcesTheEnd_soItsClientsLeaveInsteadOfSearchingForever() = runTest {
        val network = FakeNetwork(backgroundScope, { testScheduler.currentTime })
        val store = MemoryStore()
        val process = processScope()
        val host = controller(network, hostClock(), "Start", store, boot = 1, scope = process)
        val client = controller(network, clientClock(), "200 m", MemoryStore())
        assertTrue(host.host())
        client.join((host.state.value as State.Hosting).sessionId)
        client.awaitConnected()
        advanceTimeBy(1.seconds)
        process.cancel()
        network.killHosts()

        val afterReboot = controller(network, hostClock(), "Start", store, boot = 2)
        assertFalse(afterReboot.restore())
        assertEquals(State.Idle, afterReboot.state.value)

        withTimeout(10.minutes) { client.endedByHost.first { it != null } }
        assertEquals("Start", client.endedByHost.value)
        assertEquals(State.Idle, client.state.value)
        client.watches.value?.let { assertFalse(it.active) }
    }

    @Test
    fun clientAfterReboot_continues_earlierTimesKept_andNewLapsStillArrive() = runTest {
        val network = FakeNetwork(backgroundScope, { testScheduler.currentTime })
        val host = controller(network, hostClock(), "Start", MemoryStore())
        val store = MemoryStore()
        val process = processScope()
        val client = controller(network, clientClock(), "200 m", store, boot = 1, scope = process)
        assertTrue(host.host())
        client.join((host.state.value as State.Hosting).sessionId)
        client.awaitConnected()
        host.record(Type.START, listOf("anna"), hostClock()(), 0)
        client.awaitLaps(0)
        advanceTimeBy(5.seconds)
        client.record(Type.LAP, listOf("anna"), clientClock()(), 0)
        host.awaitLaps(1)
        advanceTimeBy(5.seconds) // a sync after the lap makes it final; then it is saved
        process.cancel()
        network.breakAllLinks()

        // Reboot: the client's clock restarted (now 900 s behind the host instead of 123 s).
        val rebootedClock = clientClock(bootOffset = 900 * S)
        val restarted = controller(network, rebootedClock, "200 m", store, boot = 2)
        assertTrue(restarted.restore())
        assertTrue((restarted.state.value as State.Client).samples.isEmpty(), "old samples are meaningless now")
        assertEquals(0, restarted.stats.value.ownEvents, "earlier events are not converted or resent")

        restarted.awaitConnected()
        restarted.awaitLaps(1)
        advanceTimeBy(10.seconds)
        restarted.record(Type.LAP, listOf("anna"), rebootedClock(), 0)
        val laps = host.awaitLaps(2)!!.watches.first().currentRunLaps
        // The lap from before the reboot arrives once (no duplicate), the new one as well.
        assertEquals(listOf("200 m", "200 m"), laps.map { it.sourceStation })
        restarted.awaitLaps(2)
    }

    @Test
    fun hostContinuingWithoutWifi_timesLocally_andHostsOnceTheNetworkIsBack() = runTest {
        val network = FakeNetwork(backgroundScope, { testScheduler.currentTime })
        val store = MemoryStore()
        val process = processScope()
        val host = controller(network, hostClock(), "Start", store, scope = process)
        assertTrue(host.host())
        val code = (host.state.value as State.Hosting).sessionId
        advanceTimeBy(1.seconds)
        process.cancel()
        network.killHosts()

        network.reachable = false
        val restarted = controller(network, hostClock(), "Start", store)
        assertTrue(restarted.restore())
        assertNull((restarted.state.value as State.Hosting).endpoint, "waiting for Wi-Fi")
        restarted.record(Type.START, listOf("anna"), hostClock()(), 0)
        assertTrue(restarted.watches.value!!.watches.first().isRunning)

        network.reachable = true
        withTimeout(10.minutes) { restarted.state.first { it is State.Hosting && it.endpoint != null } }
        val client = controller(network, clientClock(), "200 m", MemoryStore())
        client.join(code)
        withTimeout(10.minutes) { client.watches.first { it?.watches?.firstOrNull()?.isRunning == true } }
    }

    @Test
    fun leaving_deletesTheSavedSession() = runTest {
        val network = FakeNetwork(backgroundScope, { testScheduler.currentTime })
        val store = MemoryStore()
        val host = controller(network, hostClock(), "Start", store)
        assertTrue(host.host())
        advanceTimeBy(1.seconds)
        assertNotNull(store.json)

        host.leave()

        assertNull(store.json)
        assertFalse(controller(network, hostClock(), "Start", store).restore())
    }
}
