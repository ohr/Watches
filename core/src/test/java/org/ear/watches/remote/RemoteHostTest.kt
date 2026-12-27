package org.ear.watches.remote

import kotlinx.coroutines.test.runTest
import org.ear.watches.data.model.AppPrecision
import org.ear.watches.data.model.StopwatchItem
import org.ear.watches.session.timeline.SessionEvent
import org.ear.watches.session.timeline.SessionEvent.Type
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RemoteHostTest {

    private class MemoryHandled : RemoteHost.HandledActions {
        val seqs = mutableMapOf<String, Long>()
        override suspend fun lastSeq(deviceId: String) = seqs[deviceId]
        override suspend fun save(deviceId: String, seq: Long) {
            seqs[deviceId] = seq
        }
    }

    private val applied = mutableListOf<Pair<Type, Long>>()
    private val added = mutableListOf<String>()
    private val handled = MemoryHandled()
    private val handledWhenSaving = mutableListOf<Long?>()
    private var boot = 7

    private fun host() = RemoteHost(
        target = object : RemoteHost.Target {
            override suspend fun apply(type: Type, watchId: String, atNanos: Long) {
                applied += type to atNanos
            }

            override suspend fun add(watch: NewWatch) {
                added += watch.id
            }

            override suspend fun remove(watch: RemovedWatch) {
                added -= watch.id
            }

            override suspend fun save() {
                handledWhenSaving += handled.seqs["watch"]
            }
        },
        handled = handled,
        clock = { 1_000L },
        bootCount = { boot }
    )

    private fun event(seq: Long, type: Type, hostTime: Long?) = SessionEvent(
        deviceId = "watch", seq = seq, type = type, watchId = "anna", localTimeNanos = 5L,
        hostTimeNanos = hostTime, final = false, wallClockMillis = 0L, station = ""
    )

    private fun actions(vararg events: SessionEvent) = RemoteMessage.Actions(events.toList(), hostBoot = 7)

    @Test
    fun actions_areAppliedInOrder_andConfirmed() = runTest {
        val ack = host().handle(actions(event(2, Type.LAP, 200), event(1, Type.START, 100)))
        assertEquals(listOf(Type.START to 100L, Type.LAP to 200L), applied)
        assertEquals(RemoteMessage.Ack(2), ack)
    }

    @Test
    fun resentActions_areAppliedOnce_alsoAfterARestart() = runTest {
        host().handle(actions(event(1, Type.START, 100)))
        val ack = host().handle(actions(event(1, Type.START, 100), event(2, Type.LAP, 200)))
        assertEquals(listOf(Type.START to 100L, Type.LAP to 200L), applied)
        assertEquals(RemoteMessage.Ack(2), ack)
        assertEquals(RemoteMessage.Ack(2), host().handle(actions(event(2, Type.LAP, 200))))
        assertEquals(2, applied.size)
    }

    @Test
    fun unconvertedAction_stopsThere_soTheOrderIsKept() = runTest {
        val ack = host().handle(actions(event(1, Type.START, 100), event(2, Type.LAP, null), event(3, Type.STOP, 300)))
        assertEquals(listOf(Type.START to 100L), applied)
        assertEquals(RemoteMessage.Ack(1), ack)
    }

    @Test
    fun newWatches_areAddedOnce_alsoAfterAReboot() = runTest {
        boot = 8
        val message = RemoteMessage.Actions(emptyList(), 7, listOf(NewWatch("watch", 1, "x", "Athlete", 0)))
        assertEquals(RemoteMessage.Ack(1), host().handle(message))
        assertEquals(RemoteMessage.Ack(1), host().handle(message))
        assertEquals(listOf("x"), added)
        assertEquals(message, RemoteMessage.decode(RemoteMessage.encode(message)))
    }

    @Test
    fun addingAndRemoving_happenInOrder() = runTest {
        val message = RemoteMessage.Actions(
            emptyList(), 7,
            newWatches = listOf(NewWatch("watch", 1, "x", "Athlete", 0), NewWatch("watch", 3, "y", "Athlete", 0)),
            removedWatches = listOf(RemovedWatch("watch", 2, "x", hadRuns = false))
        )
        assertEquals(RemoteMessage.Ack(3), host().handle(message))
        assertEquals(listOf("y"), added)
    }

    @Test
    fun timesInTheFuture_becomeNow() = runTest {
        host().handle(actions(event(1, Type.START, 5_000)))
        assertEquals(listOf(Type.START to 1_000L), applied)
    }

    @Test
    fun actionsFromBeforeAPhoneReboot_areNotConfirmed_untilConvertedAgain() = runTest {
        host().handle(actions(event(1, Type.START, 100)))
        boot = 8
        val lap = event(2, Type.LAP, 200)
        assertEquals(RemoteMessage.Ack(1), host().handle(actions(lap)))
        assertEquals(1, applied.size)
        assertEquals(RemoteMessage.Ack(2), host().handle(RemoteMessage.Actions(listOf(lap), hostBoot = 8)))
        assertEquals(2, applied.size)
    }

    @Test
    fun firstActionFromBeforeAReboot_isAnsweredToo_soTheRemoteLearnsOfIt() = runTest {
        boot = 8
        assertEquals(RemoteMessage.Ack(0), host().handle(actions(event(1, Type.START, 100))))
        assertEquals(emptyList<Pair<Type, Long>>(), applied)
    }

    @Test
    fun eachAction_isStored_beforeItCountsAsHandled() = runTest {
        host().handle(actions(event(1, Type.START, 100), event(2, Type.LAP, 200)))
        assertEquals(listOf(null, 1L), handledWhenSaving)
        assertEquals(2L, handled.seqs["watch"])
    }

    @Test
    fun nothingToConfirm_noAck() = runTest {
        assertNull(host().handle(actions()))
        assertNull(host().handle(actions(event(1, Type.LAP, null))))
    }

    @Test
    fun syncAnswer_carriesTimesAndBoot() {
        val answer = host().answer(RemoteMessage.SyncRequest(3, 50), receivedAtNanos = 990)
        assertEquals(RemoteMessage.SyncResponse(3, 50, 990, 1_000, 7), answer)
    }

    @Test
    fun messages_surviveEncoding_andGarbageIsNull() {
        val running = StopwatchItem(id = "anna", name = "Anna", pastelColorHex = 1).start(100, 1).lap(150).lap(220)
        val content = RemoteWatches(listOf(RemoteWatch.of(running)), "anna", AppPrecision.TENTHS)
        val messages = listOf(
            RemoteMessage.State(content, 7, 5), RemoteMessage.StateRequest, RemoteMessage.Ack(4), actions(event(1, Type.LAP, 9))
        )
        messages.forEach { assertEquals(it, RemoteMessage.decode(RemoteMessage.encode(it))) }
        assertNull(RemoteMessage.decode(byteArrayOf(1, 2, 3)))
        assertEquals(70L, content.watches.single().lastLapNanos)
        assertEquals(120L, content.watches.single().lastLapTotalNanos)
        assertEquals(2, content.watches.single().lapCount)
    }

    @Test
    fun largestList_fitsIntoADataItem() {
        val name = "Ä".repeat(300)
        val watches = List(500) { index ->
            StopwatchItem(name = name, pastelColorHex = 0xFFFFFFFF).start(Long.MAX_VALUE - index, 1).lap(Long.MAX_VALUE)
        }
        val content = RemoteWatches.of(watches, watches.last().id, AppPrecision.TENTHS)
        assertEquals(RemoteWatches.MAX_WATCHES, content.watches.size)
        assertNull(content.nextWatchId) // not among the watches sent
        assertTrue(RemoteMessage.encode(RemoteMessage.State(content, 7, Long.MAX_VALUE)).size < 100 * 1024)
    }
}
