package org.ear.watches.session

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.ear.watches.session.transport.HostEndpoint
import org.ear.watches.session.transport.NsdSessionDiscovery
import org.ear.watches.session.transport.SessionPermissions
import org.ear.watches.session.transport.WifiLanMonitor
import org.ear.watches.session.transport.WifiSessionTransport
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

/**
 * Hosts a session over Wi-Fi, finds it with NSD and connects to it, all on one device.
 * Skipped when the device has no Wi-Fi (the emulator provides a virtual "AndroidWifi").
 */
@RunWith(AndroidJUnit4::class)
class WifiSessionTransportTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val transport = WifiSessionTransport(WifiLanMonitor(context), NsdSessionDiscovery(context), scope, SystemClock::elapsedRealtimeNanos)

    @Before
    fun grantPermissions() {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        SessionPermissions.wifi().forEach { automation.grantRuntimePermission(context.packageName, it) }
    }

    @After
    fun tearDown() = scope.cancel()

    @Test
    fun hostDiscoverConnectAndExchangeMessages() = runBlocking {
        assumeTrue("No Wi-Fi", transport.isAvailable())
        val sessionId = UUID.randomUUID().toString().take(8)

        transport.startHosting(sessionId).use { hosted ->
            val hostEndpoint = hosted.endpoint as HostEndpoint.Wifi

            val found = transport.discover(sessionId, timeout = 15.seconds)
            assertNotNull("Session not found via NSD", found)
            assertEquals(hostEndpoint.port, (found as HostEndpoint.Wifi).port)

            withTimeout(10.seconds) {
                val acceptedLink = async { hosted.peers.first() }
                val client = transport.connect(found)
                val host = acceptedLink.await()

                client.send("ping".toByteArray())
                assertEquals("ping", String(host.incoming.first().payload))
                host.send("pong".toByteArray())
                assertEquals("pong", String(client.incoming.first().payload))

                client.close()
                host.close()
            }
        }
    }

    @Test
    fun unknownSession_isNotFound() = runBlocking {
        assumeTrue("No Wi-Fi", transport.isAvailable())
        assertEquals(null, transport.discover("no-such-session", timeout = 3.seconds))
    }
}
