package org.ear.watches.remote

import kotlinx.coroutines.CoroutineScope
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

/** The watch side against the real phone side, with different clocks and a slow connection. */
@OptIn(ExperimentalCoroutinesApi::class)
class RemoteClientTest {

    private val second = 1_000_000_000L

    /** Phone clock − watch clock. */
    private var phoneAhead = 5_000 * second
    private var inRange = true
    private var loseAnswers = false
    private var phoneBoot = 7
    private var saved: RemoteClient.Saved? = null
    private var phoneWatches = listOf(
        StopwatchItem(id = "anna", name = "Anna", pastelColorHex = 1),
        StopwatchItem(id = "ben", name = "Ben", pastelColorHex = 2)
    )
    private val seqs = mutableMapOf<String, Long>()
    private lateinit var client: RemoteClient

    private fun TestScope.watchNow() = 1_000 * second + currentTime * 1_000_000L
    private fun TestScope.phoneNow() = watchNow() + phoneAhead

    private fun TestScope.phoneState() =
        RemoteMessage.State(RemoteWatches.of(phoneWatches, null, AppPrecision.TENTHS), phoneBoot, phoneNow())

    private fun TestScope.host() = RemoteHost(
        target = { type, id, at -> phoneWatches = phoneWatches.map { if (it.id == id) it.after(type, at) else it } },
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
        client = RemoteClient(link, store, scope, { watchNow() }, { 1_000_000L + currentTime }, boot)
        return client
    }

    /** 40 ms there, 40 ms back. */
    private suspend fun TestScope.answer(host: RemoteHost, bytes: ByteArray) {
        delay(40)
        val answer = when (val message = RemoteMessage.decode(bytes)) {
            is RemoteMessage.SyncRequest -> host.answer(message, phoneNow())
            is RemoteMessage.Actions -> {
                val ack = host.handle(message)
                // The phone also publishes the change by itself; it may overtake the confirmation.
                client.onMessage(RemoteMessage.encode(phoneState()), watchNow())
                ack?.copy(state = phoneState())
            }
            is RemoteMessage.StateRequest -> phoneState()
            else -> null
        }
        delay(40)
        if (answer != null && !loseAnswers) {
            client.onMessage(RemoteMessage.encode(answer), watchNow())
        }
    }

    private fun TestScope.openApp() {
        backgroundScope.launch { client.keepFresh() }
        advanceTimeBy(3_000)
        runCurrent()
    }

    private fun shown(id: String = "anna") = client.state.value.watch(id)!!.timing

    @Test
    fun wholeRun_hasTheTimesOfTheTouches_onThePhone() = runTest {
        newClient()
        openApp()
        val start = watchNow()
        client.record(Type.START, listOf("anna"), start)
        advanceTimeBy(20_000)
        client.record(Type.LAP, listOf("anna"), start + 19 * second)
        advanceTimeBy(10_000)
        client.record(Type.STOP, listOf("anna"), start + 28 * second)
        advanceTimeBy(5_000)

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
        advanceTimeBy(5_000)

        val lapCounts = mutableListOf<Int>()
        backgroundScope.launch { client.state.collect { lapCounts += it.watch("anna")!!.timing.lapCount } }
        runCurrent()
        client.record(Type.LAP, listOf("anna"), watchNow())
        advanceTimeBy(5_000)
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
        advanceTimeBy(30_000)
        client.record(Type.LAP, listOf("anna"), start + 25 * second)
        advanceTimeBy(1_000)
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
        advanceTimeBy(2_000)
        loseAnswers = true
        client.record(Type.LAP, listOf("anna"), watchNow())
        advanceTimeBy(10_000)
        assertEquals(1, phoneWatches.first().currentRunLaps.size)
        assertEquals(1, client.state.value.waitingActions)
        loseAnswers = false
        advanceTimeBy(80_000)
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
        advanceTimeBy(90_000)
        client.record(Type.LAP, listOf("anna"), watchNow())
        val lapAt = watchNow()
        advanceTimeBy(90_000)
        // The start was still sent for the old boot and is dropped; no wrong time gets in.
        val laps = phoneWatches.first().currentRunLaps.map { it.totalTimeNanos }
        assertTrue(laps.isEmpty() || laps == listOf(lapAt - start), laps.toString())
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
        advanceTimeBy(1_000)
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
        advanceTimeBy(1_000)
        phoneWatches = phoneWatches.take(1)
        client.onMessage(RemoteMessage.encode(phoneState()), watchNow())
        client.onMessage(RemoteMessage.encode(old), watchNow())
        assertEquals(1, client.state.value.watches.size)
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
