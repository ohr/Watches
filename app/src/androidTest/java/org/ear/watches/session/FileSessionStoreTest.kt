package org.ear.watches.session

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.ear.watches.data.model.StopwatchItem
import org.ear.watches.session.persistence.FileSessionStore
import org.ear.watches.session.persistence.SessionSnapshot
import org.ear.watches.session.sync.SyncSample
import org.ear.watches.session.timeline.SessionEvent
import org.ear.watches.session.timeline.SessionTimeline
import org.ear.watches.session.transport.HostEndpoint
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class FileSessionStoreTest {

    private val file = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "session-store-test.json")
    private val store = FileSessionStore(file)

    @After
    fun tearDown() {
        file.delete()
    }

    @Test
    fun saveLoadClear_roundTrip() = runBlocking {
        assertNull(store.load())
        val timeline = SessionTimeline("me").apply {
            applyRoster(3, listOf(StopwatchItem(id = "anna", name = "Anna", pastelColorHex = 1).start(5, 0)))
            recordOwn(SessionEvent.Type.LAP, "anna", 10, 20, true, 0, "200 m")
        }
        val snapshot = SessionSnapshot(
            bootCount = 7, isHost = false, sessionId = "ABC234", self = DeviceInfo("me", "Tablet"),
            endpoint = HostEndpoint.Wifi("192.168.1.2", 4711), timeline = timeline.snapshot(),
            samples = listOf(SyncSample(1, 2, 3))
        )

        store.save(snapshot)
        assertEquals(snapshot, store.load())

        store.clear()
        assertNull(store.load())
    }

    @Test
    fun unreadableFile_isTreatedAsNoSession() = runBlocking {
        file.writeText("not json")
        assertNull(store.load())
    }
}
