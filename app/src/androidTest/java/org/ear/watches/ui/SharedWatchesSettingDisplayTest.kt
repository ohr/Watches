package org.ear.watches.ui

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.ear.watches.R
import org.ear.watches.data.model.AppSettings
import org.ear.watches.session.DeviceInfo
import org.ear.watches.session.SharedSessionController
import org.ear.watches.ui.dialogs.SharedWatchesDialog
import org.ear.watches.ui.dialogs.SettingsDialog
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SharedWatchesSettingDisplayTest {

    @get:Rule
    val compose = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After
    fun tearDown() = scope.cancel()

    @Test
    fun hostJoinButton_onlyVisibleWhenSharedWatchesEnabled() {
        var settings by mutableStateOf(AppSettings())
        var opened = false
        compose.setContent {
            SettingsDialog(
                settings = settings,
                onToggleSound = {},
                onToggleHaptics = {},
                onToggleHardwareKeys = {},
                onToggleSharedWatches = { settings = settings.copy(sharedWatchesEnabled = !settings.sharedWatchesEnabled) },
                onOpenSharedWatches = { opened = true },
                onSetPrecision = {},
                onDismiss = {}
            )
        }
        val buttonText = context.getString(R.string.btn_shared_host_join)

        compose.onNodeWithText(buttonText).assertDoesNotExist()

        compose.onNodeWithText(context.getString(R.string.setting_shared_watches)).performScrollTo().performClick()

        compose.onNodeWithText(buttonText).performScrollTo().performClick()
        assertTrue(opened)
    }

    @Test
    fun sharedWatchesDialog_idle_offersHostAndJoin() {
        val controller = SharedSessionController(
            transportFactory = { error("not used: nothing is started by just showing the dialog") },
            deviceInfo = { DeviceInfo("id", "name") },
            clock = SystemClock::elapsedRealtimeNanos,
            scope = scope
        )
        compose.setContent { SharedWatchesDialog(controller = controller, localWatchCount = 0, hostPermissions = emptyList(), joinPermissions = emptyList(), stationName = "Start", onStationNameChange = {}, onDismiss = {}) }

        compose.onNodeWithText(context.getString(R.string.shared_title)).assertExists()
        compose.onNodeWithText(context.getString(R.string.shared_host)).assertExists()
        compose.onNodeWithText(context.getString(R.string.shared_join)).assertExists()
    }
}
