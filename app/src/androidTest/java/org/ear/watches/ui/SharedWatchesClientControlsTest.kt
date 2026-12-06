package org.ear.watches.ui

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.MutableStateFlow
import org.ear.watches.R
import org.ear.watches.data.model.AppPrecision
import org.ear.watches.data.model.SessionUiInfo
import org.ear.watches.data.model.StopwatchItem
import org.ear.watches.data.model.StopwatchUiState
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

    private fun setControlBar(session: SessionUiInfo?) = compose.setContent {
        GlobalControlBar(
            uiState = StopwatchUiState(stopwatches = listOf(watch), session = session),
            onStartAll = {}, onStopAll = {}, onResetAll = {}, onFullResetAll = {},
            onAddWatch = {}, onBatchAdd = {}, onShareResults = {},
            onOpenSettings = {}, onOpenHelp = {}, onOpenAbout = {},
            onImportWatches = {}, onClearAll = {}
        )
    }

    private fun countByDescription(res: Int) =
        compose.onAllNodesWithContentDescription(context.getString(res)).fetchSemanticsNodes().size

    private fun countByText(res: Int) =
        compose.onAllNodesWithText(context.getString(res)).fetchSemanticsNodes().size

    @Test
    fun controlBar_client_hidesListEditingAndImport_butKeepsTiming() {
        setControlBar(SessionUiInfo(isHost = false))

        assertEquals(0, countByDescription(R.string.action_import))
        assertEquals(0, countByDescription(R.string.action_clear_all))
        assertEquals(0, countByText(R.string.action_add_watch) + countByDescription(R.string.action_add_watch))
        assertEquals(0, countByText(R.string.action_batch_add) + countByDescription(R.string.action_batch_add))
        assertEquals(1, countByText(R.string.action_start_all) + countByDescription(R.string.action_start_all))
        compose.onNodeWithContentDescription(context.getString(R.string.action_share)).assertExists()
    }

    @Test
    fun controlBar_host_keepsListEditing_butNoImport() {
        setControlBar(SessionUiInfo(isHost = true))

        assertEquals(1, countByDescription(R.string.action_clear_all))
        assertEquals(1, countByText(R.string.action_add_watch) + countByDescription(R.string.action_add_watch))
        assertEquals(0, countByDescription(R.string.action_import))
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
                onNameSession = null
            )
        }

        assertEquals(0, countByDescription(R.string.cd_delete_watch))
        assertEquals(0, countByDescription(R.string.cd_edit_watch))
        assertEquals(0, countByDescription(R.string.cd_drag_handle))
        assertEquals(1, countByDescription(R.string.cd_stopwatch_details))
    }
}
