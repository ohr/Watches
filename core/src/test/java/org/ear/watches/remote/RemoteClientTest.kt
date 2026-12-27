package org.ear.watches.remote

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.ear.watches.data.model.AppPrecision
import org.ear.watches.data.model.StopwatchItem
import org.ear.watches.session.timeline.SessionEvent.Type
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** The watch side against the real phone side, with different clocks and a slow connection. */
@OptIn(ExperimentalCoroutinesApi::class)
class RemoteClientTest {

    private val second = 1_000_000_000L

    /** Phone clock − watch clock. */
    private var phoneAhead = 5_000 * second
    private var inRange = true
    private var loseAnswers = false
    private var canAdd = true
    private var pings = 0
    private var phoneBoot = 7
    private var saved: RemoteClient.Saved? = null
    private var phoneWatches = listOf(
        StopwatchItem(id = "anna", name = "Anna", pastelColorHex = 1),
        StopwatchItem(id = "ben", name = "Ben", pastelColorHex = 2)
    )
    private val seqs = mutableMapOf<String, Long>()
    private lateinit var client: RemoteClient
    private var openApp: Job? = null
    private var clientScope: CoroutineScope? = null

    private fun TestScope.watchNow() = 1_000 * second + currentTime * 1_000_000L
    private fun TestScope.phoneNow() = watchNow() + phoneAhead

    private fun TestScope.phoneState() = RemoteMessage.State(
        RemoteWatches.of(phoneWatches, null, AppPrecision.TENTHS).copy(namePrefix = "Athlet", canAddWatches = canAdd),
        phoneBoot, phoneNow()
    )

    private fun TestScope.host() = RemoteHost(
        target = object : RemoteHost.Target {
            override suspend fun apply(type: Type, watchId: String, atNanos: Long) {
                phoneWatches = phoneWatches.map { if (it.id == watchId) it.after(type, atNanos) else it }
            }

            override suspend fun add(watch: NewWatch) {
                phoneWatches = phoneWatches + watch.toStopwatch(phoneWatches.size)
            }

            override suspend fun remove(watch: RemovedWatch) {
                phoneWatches = phoneWatches.filterNot { it.id == watch.id && watch.appliesTo(RemoteWatch.of(it)) }
            }

            override suspend fun save() = Unit
        },
        handled = object : RemoteHost.HandledActions {
            override suspend fun lastSeq(deviceId: String) = seqs[deviceId]
            override suspend fun save(deviceId: String, seq: Long) {
                seqs[deviceId] = seq
            }
        },
        clock = { phoneNow() },
        bootCount = { phoneBoot }
    )

    private fun StopwatchItem.after(type: Type, at: Long) = when (type) {
        Type.START -> startAt(at, 1L, Long.MAX_VALUE)
        Type.LAP -> lapAt(at)
        Type.STOP -> pauseAt(at)
        Type.RESET -> reset(at)
        Type.RESET_FULL -> resetFull()
    }

    private fun TestScope.newClient(scope: CoroutineScope = backgroundScope, boot: Int = 1): RemoteClient {
        // After a restart the earlier one is gone, with everything it was about to send.
        runCurrent()
        openApp?.cancel()
        clientScope?.cancel()
        val ownScope = CoroutineScope(scope.coroutineContext + Job(scope.coroutineContext[Job]))
        clientScope = ownScope
        val host = host()
        val link = RemoteClient.Link { bytes ->
            if (inRange) {
                backgroundScope.launch { answer(host, bytes) }
            }
            inRange
        }
        val store = object : RemoteClient.Store {
            override fun load() = saved
            override fun save(saved: RemoteClient.Saved) {
                this@RemoteClientTest.saved = saved
            }
        }
        client = RemoteClient(link, store, ownScope, { watchNow() }, { 1_000_000L + currentTime }, boot)
        return client
    }

    /** 40 ms there, 40 ms back. */
    private suspend fun TestScope.answer(host: RemoteHost, bytes: ByteArray) {
        delay(40.milliseconds)
        val answer = when (val message = RemoteMessage.decode(bytes)) {
            is RemoteMessage.SyncRequest -> {
                pings++
                host.answer(message, phoneNow())
            }
            is RemoteMessage.Actions -> {
                val ack = host.handle(message)
                // The phone also publishes the change by itself; it may overtake the confirmation.
                client.onMessage(RemoteMessage.encode(phoneState()), watchNow())
                ack?.copy(state = phoneState())
            }
            is RemoteMessage.StateRequest -> phoneState()
            else -> null
        }
        delay(40.milliseconds)
        if (answer != null && !loseAnswers) {
            client.onMessage(RemoteMessage.encode(answer), watchNow())
        }
    }

    private fun TestScope.openApp() {
        openApp = backgroundScope.launch { client.keepFresh() }
        advanceTimeBy(3.seconds)
        runCurrent()
    }

    private fun shown(id: String = "anna") = client.state.value.watch(id)!!.timing

    @Test
    fun wholeRun_hasTheTimesOfTheTouches_onThePhone() = runTest {
        newClient()
        openApp()
        val start = watchNow()
        client.record(Type.START, listOf("anna"), start)
        advanceTimeBy(20.seconds)
        client.record(Type.LAP, listOf("anna"), start + 19 * second)
        advanceTimeBy(10.seconds)
        client.record(Type.STOP, listOf("anna"), start + 28 * second)
        advanceTimeBy(5.seconds)

        val anna = phoneWatches.first()
        assertEquals(28 * second, anna.getElapsedNanos())
        assertEquals(19 * second, anna.currentRunLaps.single().totalTimeNanos)
        assertEquals(start + phoneAhead, anna.activeRun!!.startTimeNanos)
        assertEquals(0, client.state.value.waitingActions)
        assertEquals(28 * second, shown().timeAt(watchNow()))
    }

    @Test
    fun actions_showAtOnce_andNeverTwice() = runTest {
        newClient()
        openApp()
        client.record(Type.START, listOf("anna"), watchNow())
        assertTrue(shown().isRunning)
        advanceTimeBy(5.seconds)

        val lapCounts = mutableListOf<Int>()
        backgroundScope.launch { client.state.collect { lapCounts += it.watch("anna")!!.timing.lapCount } }
        runCurrent()
        client.record(Type.LAP, listOf("anna"), watchNow())
        advanceTimeBy(5.seconds)
        assertEquals(listOf(0, 1), lapCounts.distinct())
        assertEquals(lapCounts.sorted(), lapCounts)
    }

    @Test
    fun outOfRange_actionsWait_alsoAcrossARestart_andArriveWithTheirTimes() = runTest {
        newClient()
        openApp()
        inRange = false
        val start = watchNow()
        client.record(Type.START, listOf("anna", "ben"), start)
        advanceTimeBy(30.seconds)
        client.record(Type.LAP, listOf("anna"), start + 25 * second)
        advanceTimeBy(1.seconds)
        assertFalse(client.state.value.isConnected)
        assertEquals(3, client.state.value.waitingActions)
        assertFalse(phoneWatches.first().isRunning)

        newClient()
        assertEquals(1, shown().lapCount)
        inRange = true
        openApp()
        assertEquals(0, client.state.value.waitingActions)
        assertEquals(25 * second, phoneWatches.first().currentRunLaps.single().totalTimeNanos)
        assertTrue(phoneWatches.all { it.isRunning })
    }

    @Test
    fun lostConfirmation_isSentAgain_butCountsOnce() = runTest {
        newClient()
        openApp()
        client.record(Type.START, listOf("anna"), watchNow())
        advanceTimeBy(2.seconds)
        loseAnswers = true
        client.record(Type.LAP, listOf("anna"), watchNow())
        advanceTimeBy(10.seconds)
        assertEquals(1, phoneWatches.first().currentRunLaps.size)
        assertEquals(1, client.state.value.waitingActions)
        loseAnswers = false
        advanceTimeBy(80.seconds)
        assertEquals(1, phoneWatches.first().currentRunLaps.size)
        assertEquals(0, client.state.value.waitingActions)
        assertEquals(1, shown().lapCount)
    }

    @Test
    fun phoneRestarted_clocksAreComparedAgain() = runTest {
        newClient()
        openApp()
        phoneBoot = 8
        phoneAhead = -900 * second
        val start = watchNow()
        client.record(Type.START, listOf("anna"), start)
        advanceTimeBy(90.seconds)
        client.record(Type.LAP, listOf("anna"), watchNow())
        val lapAt = watchNow()
        advanceTimeBy(90.seconds)
        // The start was still sent for the old boot; converted again, it arrives with the right time.
        assertEquals(listOf(lapAt - start), phoneWatches.first().currentRunLaps.map { it.totalTimeNanos })
        assertEquals(start + phoneAhead, phoneWatches.first().activeRun!!.startTimeNanos)
        assertEquals(0, client.state.value.waitingActions)
        assertEquals(phoneWatches.first().isRunning, shown().isRunning)
    }

    @Test
    fun watchRestarted_actionsConvertedBefore_stillArrive() = runTest {
        newClient()
        openApp()
        inRange = false
        val start = watchNow()
        client.record(Type.START, listOf("anna"), start)
        advanceTimeBy(1.seconds)
        val phoneStart = start + phoneAhead

        phoneAhead += 100 * second // the watch's clock is another one now
        inRange = true
        newClient(boot = 2)
        openApp()
        assertEquals(phoneStart, phoneWatches.first().activeRun!!.startTimeNanos)
    }

    @Test
    fun runningWatch_withoutComparedClocks_hasNoTime() = runTest {
        phoneWatches = phoneWatches.map { it.start(phoneNow(), 1L) }
        newClient()
        client.onMessage(RemoteMessage.encode(phoneState()), watchNow())
        assertFalse(client.state.value.watch("anna")!!.isTimeKnown)
        openApp()
        assertTrue(client.state.value.watch("anna")!!.isTimeKnown)
        assertEquals(currentTime * 1_000_000L, shown().timeAt(watchNow()))
    }

    @Test
    fun olderState_isIgnored() = runTest {
        newClient()
        val old = phoneState()
        advanceTimeBy(1.seconds)
        phoneWatches = phoneWatches.take(1)
        client.onMessage(RemoteMessage.encode(phoneState()), watchNow())
        client.onMessage(RemoteMessage.encode(old), watchNow())
        assertEquals(1, client.state.value.watches.size)
    }

    @Test
    fun addedWatch_isNamedLikeOnThePhone_andArrivesThere() = runTest {
        newClient()
        openApp()
        val id = client.addWatch("Athlete")!!
        val shownAtOnce = client.state.value.watches.last().timing
        assertEquals("Athlet 3", shownAtOnce.name)
        advanceTimeBy(3.seconds)
        assertEquals(listOf("anna", "ben", id), phoneWatches.map { it.id })
        assertEquals(RemoteWatch.of(phoneWatches.last()), shownAtOnce)
        assertEquals(0, client.state.value.waitingActions)
        assertEquals(3, client.state.value.watches.size)
    }

    @Test
    fun addedOutOfRange_canBeTimedAtOnce_andBothArriveInOrder() = runTest {
        newClient()
        openApp()
        inRange = false
        val first = client.addWatch("Athlete")!!
        val second = client.addWatch("Athlete")!!
        val start = watchNow()
        client.record(Type.START, listOf(first), start)
        advanceTimeBy(20.seconds)
        client.record(Type.LAP, listOf(first), start + 12 * this@RemoteClientTest.second)
        assertEquals(listOf("Athlet 3", "Athlet 4"), client.state.value.watches.drop(2).map { it.timing.name })

        // Meanwhile someone adds one on the phone.
        phoneWatches = phoneWatches + StopwatchItem.newAt(2, "Athlet 3")
        newClient()
        assertEquals(1, shown(first).lapCount)
        inRange = true
        openApp()
        assertEquals(listOf("Anna", "Ben", "Athlet 3", "Athlet 4", "Athlet 5"), phoneWatches.map { it.name })
        assertEquals(first, phoneWatches[3].id)
        assertEquals(second, phoneWatches[4].id)
        assertEquals(12 * this@RemoteClientTest.second, phoneWatches[3].currentRunLaps.single().totalTimeNanos)
        assertEquals(5, client.state.value.watches.size)
    }

    @Test
    fun addedBeforeTheFirstContact_worksToo() = runTest {
        inRange = false
        newClient()
        client.addWatch("Athlete")
        assertEquals(listOf("Athlete 1"), client.state.value.watches.map { it.timing.name })
        inRange = true
        openApp()
        assertEquals(listOf("Anna", "Ben", "Athlete 3"), client.state.value.watches.map { it.timing.name })
    }

    @Test
    fun lostConfirmation_doesNotAddTwice() = runTest {
        newClient()
        openApp()
        loseAnswers = true
        client.addWatch("Athlete")
        advanceTimeBy(10.seconds)
        assertEquals(3, client.state.value.watches.size)
        loseAnswers = false
        advanceTimeBy(80.seconds)
        assertEquals(3, phoneWatches.size)
        assertEquals(0, client.state.value.waitingActions)
    }

    @Test
    fun removedOutOfRange_isGoneAtOnce_andOnThePhoneLater() = runTest {
        newClient()
        openApp()
        inRange = false
        val added = client.addWatch("Athlete")!!
        client.removeWatch("anna")
        client.removeWatch(added)
        newClient()
        assertEquals(listOf("ben"), client.state.value.watches.map { it.id })
        client.addWatch("Athlete")
        assertEquals("Athlet 2", client.state.value.watches.last().timing.name)
        inRange = true
        openApp()
        assertEquals(listOf("Ben", "Athlet 2"), phoneWatches.map { it.name })
        assertEquals(2, client.state.value.watches.size)
        assertEquals(0, client.state.value.waitingActions)
    }

    @Test
    fun removedWatch_thatWasStartedOnThePhone_comesBack() = runTest {
        newClient()
        openApp()
        inRange = false
        client.removeWatch("anna")
        phoneWatches = phoneWatches.map { if (it.id == "anna") it.after(Type.START, phoneNow()) else it }
        inRange = true
        openApp()
        assertTrue(shown("anna").isRunning)
        client.removeWatch("anna")
        assertEquals(2, client.state.value.watches.size)
    }

    @Test
    fun whereOnlyTheHostAdds_nothingIsAdded() = runTest {
        canAdd = false
        newClient()
        openApp()
        assertEquals(null, client.addWatch("Athlete"))
        client.removeWatch("anna")
        assertEquals(2, client.state.value.watches.size)
    }

    @Test
    fun clocksAreComparedRarely_onlyWhileSomethingRuns() = runTest {
        newClient()
        openApp()
        assertEquals(10, pings)
        advanceTimeBy(1.hours)
        assertEquals(10, pings)

        client.record(Type.START, listOf("anna"), watchNow())
        val start = watchNow()
        advanceTimeBy(1.hours)
        // Every minute would be 600.
        assertTrue(pings in 100..200, "$pings pings")
        client.record(Type.STOP, listOf("anna"), watchNow())
        val stop = watchNow()
        advanceTimeBy(5.seconds)
        assertEquals(stop - start, phoneWatches.first().getElapsedNanos())
    }

    @Test
    fun failedAction_isSentAgainSoon_alsoWhileTheAppIsNotVisible() = runTest {
        newClient()
        openApp()
        openApp?.cancel()
        inRange = false
        val start = watchNow()
        client.record(Type.START, listOf("anna"), start)
        advanceTimeBy(1.seconds)
        inRange = true
        advanceTimeBy(8.seconds)
        assertEquals(start + phoneAhead, phoneWatches.first().activeRun?.startTimeNanos)
        assertEquals(0, client.state.value.waitingActions)
    }

    @Test
    fun newAction_afterALongTimeOutOfRange_isRetriedSoon() = runTest {
        newClient()
        openApp()
        openApp?.cancel()
        inRange = false
        client.record(Type.START, listOf("anna"), watchNow())
        advanceTimeBy(20.minutes)
        client.record(Type.LAP, listOf("anna"), watchNow())
        advanceTimeBy(1.seconds)
        inRange = true
        advanceTimeBy(8.seconds)
        assertEquals(1, phoneWatches.first().currentRunLaps.size)
        assertEquals(0, client.state.value.waitingActions)
    }

    @Test
    fun neighbour_stopsAtTheEnds() = runTest {
        newClient()
        client.onMessage(RemoteMessage.encode(phoneState()), watchNow())
        assertEquals("ben", client.state.value.neighbour("anna", 1)?.id)
        assertEquals("ben", client.state.value.neighbour("anna", 5)?.id)
        assertEquals("anna", client.state.value.neighbour("anna", -1)?.id)
    }

    /** The preview on the watch must do the same as the models on the phone. */
    @Test
    fun preview_equalsThePhone() {
        val at = { s: Int -> s * second }
        val steps = listOf(
            Type.START to at(10), Type.LAP to at(20), Type.LAP to at(35), Type.STOP to at(40), Type.LAP to at(41),
            Type.START to at(60), Type.LAP to at(70), Type.STOP to at(80), Type.RESET to at(90),
            Type.START to at(100), Type.STOP to at(110), Type.RESET_FULL to at(120)
        )
        var phone = phoneWatches.first()
        var preview = RemoteWatch.of(phone)
        for ([type, time] in steps) {
            phone = phone.after(type, time)
            preview = preview.after(type, time)
            assertEquals(RemoteWatch.of(phone), preview, "$type at $time")
        }
    }
}
