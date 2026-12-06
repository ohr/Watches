package org.ear.watches.session

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.ear.watches.session.SharedSessionController.Connection
import org.ear.watches.session.SharedSessionController.State
import org.ear.watches.session.transport.NsdSessionDiscovery
import org.ear.watches.session.transport.SessionPermissions
import org.ear.watches.session.transport.WifiLanMonitor
import org.ear.watches.session.transport.WifiSessionTransport
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs
import kotlin.time.Duration.Companion.seconds

/**
 * Hosts and joins a session on the same device over the real Wi-Fi stack (TCP + NSD). Host and
 * client share one clock, so the measured offset must be close to zero: an end-to-end check of
 * the sync path including real socket latencies.
 */
@RunWith(AndroidJUnit4::class)
class SharedSessionLoopbackTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val clock: () -> Long = SystemClock::elapsedRealtimeNanos

    private fun controller(name: String) = SharedSessionController(
        transportFactory = { WifiSessionTransport(WifiLanMonitor(context), NsdSessionDiscovery(context), scope, clock) },
        deviceInfo = { DeviceInfo("$name-id", name) },
        clock = clock,
        scope = scope
    )

    @Before
    fun grantPermissions() {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        SessionPermissions.wifi().forEach { automation.grantRuntimePermission(context.packageName, it) }
    }

    @After
    fun tearDown() = scope.cancel()

    @Test
    fun hostAndJoin_sameClock_offsetNearZero() = runBlocking {
        assumeTrue("No Wi-Fi", WifiLanMonitor(context).current() != null)
        val host = controller("host")
        val client = controller("client")

        assertTrue(host.lastError.value ?: "", host.host())
        val sessionId = (host.state.value as State.Hosting).sessionId
        client.join(sessionId)

        val state = withTimeout(30.seconds) {
            client.state.first { it is State.Client && it.samples.isNotEmpty() } as State.Client
        }
        assertTrue(state.connection is Connection.Connected)

        val sample = state.samples.single()
        val offsetMs = abs(sample.offsetNanos) / 1e6
        val rttMs = sample.rttNanos / 1e6
        android.util.Log.i("SessionLoopback", "offset=%.3f ms rtt=%.3f ms".format(offsetMs, rttMs))
        assertTrue("offset $offsetMs ms", offsetMs < 1.0)
        assertTrue("error bound violated: offset $offsetMs ms, rtt $rttMs ms", sample.offsetNanos.let(::abs) <= sample.maxErrorNanos + 100_000)

        client.leave()
        host.leave()
    }
}
