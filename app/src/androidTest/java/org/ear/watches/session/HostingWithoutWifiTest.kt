package org.ear.watches.session

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.ear.watches.session.transport.AutoSessionTransport
import org.ear.watches.session.transport.NearbySessionTransport
import org.ear.watches.session.transport.NsdSessionDiscovery
import org.ear.watches.session.transport.SessionPermissions
import org.ear.watches.session.transport.WifiLanMonitor
import org.ear.watches.session.transport.WifiSessionTransport
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.time.Duration.Companion.seconds

/**
 * Hosting with Wi-Fi switched off must not hang: it either hosts via Nearby or fails with a
 * reason, within a bounded time.
 */
@RunWith(AndroidJUnit4::class)
class HostingWithoutWifiTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private fun shell(command: String) = instrumentation.uiAutomation.executeShellCommand(command).close()

    @Before
    fun setUp() {
        for (permission in SessionPermissions.wifi() + SessionPermissions.nearby(discovering = true)) {
            try {
                instrumentation.uiAutomation.grantRuntimePermission(context.packageName, permission)
            } catch (_: Exception) {
                // Not a runtime permission on this Android version.
            }
        }
        shell("svc wifi disable")
        SystemClock.sleep(3_000)
    }

    @After
    fun tearDown() {
        scope.cancel()
        shell("svc wifi enable")
    }

    @Test
    fun hostingWithoutWifi_finishesInBoundedTime() = runBlocking {
        val clock = SystemClock::elapsedRealtimeNanos
        val nearby = NearbySessionTransport(context, clock).takeIf { it.playServicesAvailable }
        val controller = SharedSessionController(
            transportFactory = {
                AutoSessionTransport(WifiSessionTransport(WifiLanMonitor(context), NsdSessionDiscovery(context), scope, clock), nearby)
            },
            deviceInfo = { DeviceInfo("test", "Test") },
            clock = clock,
            scope = scope
        )
        // On the main thread, like the dialog's coroutine scope.
        val hosted = withContext(Dispatchers.Main) { withTimeoutOrNull(30.seconds) { controller.host("Start") } }
        Log.i(TAG, "playServices=${nearby != null} hosted=$hosted state=${controller.state.value} error=${controller.lastError.value}")
        assertNotNull("host() did not finish within 30 s", hosted)
        controller.leave()
    }

    private companion object {
        const val TAG = "HostingWithoutWifi"
    }
}
