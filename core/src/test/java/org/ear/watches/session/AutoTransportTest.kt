package org.ear.watches.session

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.ear.watches.session.SharedSessionController.Connection
import org.ear.watches.session.SharedSessionController.State
import org.ear.watches.session.transport.AutoSessionTransport
import org.ear.watches.session.transport.HostEndpoint
import org.ear.watches.session.transport.TransportKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.minutes

private const val MS = 1_000_000L
private const val S = 1_000_000_000L

/** Wi-Fi when there is one, otherwise Nearby: two fake networks, one per kind. */
@OptIn(ExperimentalCoroutinesApi::class)
@Timeout(value = 30, unit = TimeUnit.SECONDS)
class AutoTransportTest {

    private class Networks(val wifi: FakeNetwork, val nearby: FakeNetwork)

    private fun TestScope.networks() = Networks(
        FakeNetwork(backgroundScope, { testScheduler.currentTime }, kind = TransportKind.WIFI),
        FakeNetwork(backgroundScope, { testScheduler.currentTime }, kind = TransportKind.NEARBY)
    )

    private fun TestScope.controller(n: Networks, name: String, offset: Long): SharedSessionController {
        val clock = { 1_000 * S + testScheduler.currentTime * MS - offset }
        return SharedSessionController(
            { AutoSessionTransport(n.wifi.transport(clock), n.nearby.transport(clock)) },
            { DeviceInfo("$name-id", name) }, clock, backgroundScope
        )
    }

    private suspend fun SharedSessionController.connectedVia(): TransportKind {
        val state = withTimeout(10.minutes) {
            state.first { it is State.Client && it.connection is Connection.Connected && it.samples.isNotEmpty() }
        } as State.Client
        return (state.connection as Connection.Connected).via
    }

    @Test
    fun bothAvailable_hostOffersBoth_clientUsesWifi() = runTest {
        val n = networks()
        val host = controller(n, "Start", 0)
        val client = controller(n, "Ziel", 77 * S)
        assertTrue(host.host())
        assertTrue((host.state.value as State.Hosting).endpoint is HostEndpoint.Wifi)

        client.join((host.state.value as State.Hosting).sessionId)

        assertEquals(TransportKind.WIFI, client.connectedVia())
    }

    @Test
    fun clientWithoutWifi_findsTheHostViaNearby() = runTest {
        val n = networks()
        val host = controller(n, "Start", 0)
        assertTrue(host.host())
        n.wifi.reachable = false // the client (and the host) are not on a shared Wi-Fi anymore

        val client = controller(n, "Ziel", 77 * S)
        client.join((host.state.value as State.Hosting).sessionId)

        assertEquals(TransportKind.NEARBY, client.connectedVia())
    }

    @Test
    fun hostWithoutWifi_hostsViaNearbyOnly() = runTest {
        val n = networks()
        n.wifi.reachable = false
        val host = controller(n, "Start", 0)
        assertTrue(host.host())
        assertTrue((host.state.value as State.Hosting).endpoint is HostEndpoint.Nearby)

        val client = controller(n, "Ziel", 77 * S)
        client.join((host.state.value as State.Hosting).sessionId)
        assertEquals(TransportKind.NEARBY, client.connectedVia())
    }

    @Test
    fun hostStartedWithoutWifi_offersWifiOnceAvailable_andItsNearbyClientMovesThere() = runTest {
        val n = networks()
        n.wifi.reachable = false
        val host = controller(n, "Start", 0)
        assertTrue(host.host())
        val code = (host.state.value as State.Hosting).sessionId
        val client = controller(n, "Ziel", 77 * S)
        client.join(code)
        assertEquals(TransportKind.NEARBY, client.connectedVia())

        n.wifi.reachable = true

        withTimeout(10.minutes) { host.state.first { (it as State.Hosting).endpoint is HostEndpoint.Wifi } }
        withTimeout(10.minutes) {
            client.state.first { ((it as State.Client).connection as? Connection.Connected)?.via == TransportKind.WIFI }
        }
        val late = controller(n, "200 m", 55 * S)
        late.join(code)
        assertEquals(TransportKind.WIFI, late.connectedVia())
    }

    @Test
    fun hostLosesWifi_clientsFallBackToNearby_andReturnToWifiWhenItIsBack() = runTest {
        val n = networks()
        val host = controller(n, "Start", 0)
        assertTrue(host.host())
        val client = controller(n, "Ziel", 77 * S)
        client.join((host.state.value as State.Hosting).sessionId)
        assertEquals(TransportKind.WIFI, client.connectedVia())

        n.wifi.reachable = false
        n.wifi.breakAllLinks()
        withTimeout(10.minutes) { host.state.first { (it as State.Hosting).endpoint is HostEndpoint.Nearby } }
        withTimeout(10.minutes) {
            client.state.first { ((it as State.Client).connection as? Connection.Connected)?.via == TransportKind.NEARBY }
        }

        n.wifi.reachable = true
        withTimeout(10.minutes) {
            client.state.first { ((it as State.Client).connection as? Connection.Connected)?.via == TransportKind.WIFI }
        }
        assertTrue((host.state.value as State.Hosting).endpoint is HostEndpoint.Wifi)
    }

    @Test
    fun wifiFindsTheHostButCannotReachIt_joiningFallsBackToNearby() = runTest {
        val n = networks()
        n.wifi.connectable = false // e.g. a guest Wi-Fi that keeps devices apart
        val host = controller(n, "Start", 0)
        assertTrue(host.host())

        val client = controller(n, "Ziel", 77 * S)
        client.join((host.state.value as State.Hosting).sessionId)

        assertEquals(TransportKind.NEARBY, client.connectedVia())
    }

    @Test
    fun betterRouteThatDoesNotWork_clientStaysOnNearby_withoutDroppingTheConnection() = runTest {
        val n = networks()
        n.wifi.reachable = false
        val host = controller(n, "Start", 0)
        assertTrue(host.host())
        val client = controller(n, "Ziel", 77 * S)
        client.join((host.state.value as State.Hosting).sessionId)
        assertEquals(TransportKind.NEARBY, client.connectedVia())

        // Wi-Fi comes back, the host is found there, but connections fail.
        n.wifi.reachable = true
        n.wifi.connectable = false
        withTimeout(10.minutes) { host.state.first { (it as State.Hosting).endpoint is HostEndpoint.Wifi } }
        advanceTimeBy(5.minutes)

        val state = client.state.value as State.Client
        assertEquals(TransportKind.NEARBY, (state.connection as Connection.Connected).via)
        assertEquals(1, state.connections) // never left the Nearby link
    }

    @Test
    fun neitherAvailable_hostingFailsWithAReason() = runTest {
        val n = networks()
        n.wifi.reachable = false
        n.nearby.reachable = false
        val host = controller(n, "Start", 0)

        assertFalse(host.host())
        assertEquals("Neither Wi-Fi nor Nearby available", host.lastError.value)
    }
}
