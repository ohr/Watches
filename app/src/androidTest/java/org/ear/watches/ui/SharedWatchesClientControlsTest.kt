package org.ear.watches.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.MutableStateFlow
import org.ear.watches.R
import org.ear.watches.data.model.AppPrecision
import org.ear.watches.data.model.SessionUiInfo
import org.ear.watches.data.model.StopwatchItem
import org.ear.watches.data.model.StopwatchUiState
import org.ear.watches.ui.components.AddWatchButtons
import org.ear.watches.ui.components.GlobalControlBar
import org.ear.watches.ui.components.StopwatchTile
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** On a shared-watches client, controls that would change the athlete list are not shown. */
@RunWith(AndroidJUnit4::class)
class SharedWatchesClientControlsTest {

    @get:Rule
    val compose = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val watch = StopwatchItem(id = "1", name = "Anna", pastelColorHex = 0xFFFFCDD2L)

    /** The control bar and the add button, with the ⋮ menu opened. */
    private fun setControlBar(session: SessionUiInfo?) {
        val uiState = StopwatchUiState(stopwatches = listOf(watch), session = session)
        compose.setContent {
            Column {
                GlobalControlBar(
                    uiState = uiState,
                    onStartAll = {}, onStopAll = {}, onResetAll = {}, onFullResetAll = {},
                    onOpenDetails = {},
                    onOpenSettings = {}, onOpenHelp = {}, onOpenAbout = {},
                    onImportWatches = {}, onClearAll = {}
                )
                AddWatchButtons(uiState = uiState, onAddWatch = {}, onBatchAdd = {})
            }
        }
        compose.onNodeWithContentDescription(context.getString(R.string.cd_more_actions)).performClick()
    }

    private fun countByDescription(res: Int) =
        compose.onAllNodesWithContentDescription(context.getString(res)).fetchSemanticsNodes().size

    private fun countByText(res: Int) =
        compose.onAllNodesWithText(context.getString(res)).fetchSemanticsNodes().size

    @Test
    fun controlBar_client_hidesListEditingAndImport_butKeepsTiming() {
        setControlBar(SessionUiInfo(isHost = false))

        assertEquals(0, countByText(R.string.action_import))
        assertEquals(0, countByText(R.string.action_clear_all))
        assertEquals(0, countByDescription(R.string.action_add_watch))
        assertEquals(0, countByDescription(R.string.action_batch_add))
        assertEquals(1, countByText(R.string.action_start_all))
        assertEquals(1, countByText(R.string.menu_details))
    }

    @Test
    fun controlBar_host_keepsListEditing_butNoImport() {
        setControlBar(SessionUiInfo(isHost = true))

        assertEquals(1, countByText(R.string.action_clear_all))
        assertEquals(1, countByDescription(R.string.action_batch_add))
        assertEquals(1, countByDescription(R.string.action_add_watch))
        assertEquals(0, countByText(R.string.action_import))
    }

    @Test
    fun tile_withoutEditAndDelete_showsNeitherIcon() {
        compose.setContent {
            StopwatchTile(
                watch = watch,
                timePrecision = AppPrecision.TENTHS,
                tickerFlow = MutableStateFlow(0L),
                onStart = {}, onPause = {}, onLap = {}, onReset = {},
                onDelete = null, onEdit = null, onOpenDetails = {}, onSelectFocus = {},
                onNameRun = null
            )
        }

        compose.onNodeWithContentDescription(context.getString(R.string.cd_more_options, watch.name)).performClick()
        assertEquals(0, countByText(R.string.menu_delete))
        assertEquals(0, countByText(R.string.menu_edit_watch))
        assertEquals(1, countByText(R.string.menu_details))
    }
}
