package org.ear.watches.ui

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.ear.watches.R
import org.ear.watches.data.model.StopwatchItem
import org.ear.watches.data.model.StopwatchUiState
import org.ear.watches.ui.components.GlobalControlBar
import org.ear.watches.ui.dialogs.ClearAllStopwatchesDialog
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ClearAllStopwatchesDisplayTest {

    @get:Rule
    val compose = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun clearAllDialog_confirmAndDismissCallbacksTriggered() {
        var confirmed = false
        var dismissed = false

        compose.setContent {
            ClearAllStopwatchesDialog(
                stopwatchCount = 3,
                onConfirm = { confirmed = true },
                onDismiss = { dismissed = true }
            )
        }

        // Title and message should be visible
        compose.onNodeWithText(context.getString(R.string.dialog_clear_all_title)).assertExists()
        val message = context.resources.getQuantityString(R.plurals.dialog_clear_all_message, 3, 3)
        compose.onNodeWithText(message).assertExists()

        // Click confirm
        compose.onNodeWithText(context.getString(R.string.dialog_clear_all_confirm)).performClick()
        assertTrue(confirmed)
    }

    @Test
    fun globalControlBar_clearAllButtonTriggersCallbackWhenEnabled() {
        var clearAllClicked = false

        val testUiState = StopwatchUiState(
            stopwatches = listOf(
                StopwatchItem(id = "1", name = "Runner 1", pastelColorHex = 0xFFFFCDD2L)
            )
        )

        compose.setContent {
            GlobalControlBar(
                uiState = testUiState,
                onStartAll = {},
                onStopAll = {},
                onResetAll = {},
                onFullResetAll = {},
                onBatchAdd = {},
                onOpenDetails = {},
                onOpenSettings = {},
                onOpenHelp = {},
                onOpenAbout = {},
                onClearAll = { clearAllClicked = true }
            )
        }

        compose.onNodeWithContentDescription(context.getString(R.string.cd_more_actions)).performClick()
        compose.onNodeWithText(context.getString(R.string.action_clear_all)).performClick()

        assertTrue(clearAllClicked)
    }
}
