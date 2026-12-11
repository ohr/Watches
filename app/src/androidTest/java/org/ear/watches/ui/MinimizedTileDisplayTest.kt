package org.ear.watches.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.MutableStateFlow
import org.ear.watches.R
import org.ear.watches.data.model.AppPrecision
import org.ear.watches.data.model.StopwatchItem
import org.ear.watches.ui.components.StopwatchTile
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MinimizedTileDisplayTest {

    @get:Rule
    val compose = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val separator get() = context.getString(R.string.subsecond_separator)

    private fun countText(res: Int) =
        compose.onAllNodesWithText(context.getString(res)).fetchSemanticsNodes().size

    /** Opens the ⋮ menu of the watch [name]. */
    private fun openMenuOf(name: String) {
        compose.onNodeWithContentDescription(context.getString(R.string.cd_more_options, name)).performClick()
    }

    /** Timer buttons, found like in StopwatchTileGestureTest: clickable, label ignoring case. */
    private fun countButtons(res: Int) =
        compose.onAllNodes(hasClickAction() and hasText(context.getString(res), ignoreCase = true)).fetchSemanticsNodes().size

    @Test
    fun minimizedRunningTile_showsTitleAndRunningTimeOnly_andCanBeExpanded() {
        val start = 1_000_000_000L
        val watch = StopwatchItem(id = "1", name = "Anna", pastelColorHex = 0xFF90CAF9).start(start, 1L)
        var toggled: String? = null
        compose.setContent {
            StopwatchTile(
                watch = watch,
                timePrecision = AppPrecision.TENTHS,
                tickerFlow = MutableStateFlow(start + 12_300_000_000L),
                onStart = {}, onPause = {}, onLap = {}, onReset = {},
                onDelete = {}, onEdit = {}, onOpenDetails = {}, onSelectFocus = {},
                minimized = true,
                onToggleMinimized = { toggled = it }
            )
        }

        compose.onNodeWithText("Anna").assertExists()
        compose.onNodeWithText("00:12${separator}3").assertExists()
        assertEquals(0, countButtons(R.string.btn_stop))
        openMenuOf("Anna")
        assertEquals(1, countText(R.string.menu_details))
        assertEquals(0, countText(R.string.menu_delete))
        assertEquals(0, countText(R.string.menu_minimize))
        compose.onNodeWithText(context.getString(R.string.menu_details)).performClick()

        compose.onNodeWithContentDescription(context.getString(R.string.cd_expand_watch)).performClick()
        assertEquals("1", toggled)
    }

    @Test
    fun minimizedStoppedTile_showsItsStoppedTime_butNotAfterAReset() {
        val start = 1_000_000_000L
        val stopped = StopwatchItem(id = "3", name = "Cara", pastelColorHex = 0xFF90CAF9).start(start, 1L).pause(start + 45_600_000_000L)
        var watch by mutableStateOf(stopped)
        compose.setContent {
            StopwatchTile(
                watch = watch,
                timePrecision = AppPrecision.TENTHS,
                tickerFlow = MutableStateFlow(start + 99_000_000_000L),
                onStart = {}, onPause = {}, onLap = {}, onReset = {},
                onDelete = {}, onEdit = {}, onOpenDetails = {}, onSelectFocus = {},
                minimized = true,
                onToggleMinimized = {}
            )
        }
        compose.onNodeWithText("00:45${separator}6").assertExists()

        watch = stopped.reset(start + 50_000_000_000L)
        compose.onNodeWithText("00:00${separator}0").assertDoesNotExist()
        compose.onNodeWithText("Cara").assertExists()
    }

    @Test
    fun normalTile_offersMinimizing() {
        compose.setContent {
            StopwatchTile(
                watch = StopwatchItem(id = "2", name = "Ben", pastelColorHex = 0xFF90CAF9),
                timePrecision = AppPrecision.TENTHS,
                tickerFlow = MutableStateFlow(0L),
                onStart = {}, onPause = {}, onLap = {}, onReset = {},
                onDelete = {}, onEdit = {}, onOpenDetails = {}, onSelectFocus = {},
                onToggleMinimized = {}
            )
        }
        assertEquals(1, countButtons(R.string.btn_start))
        openMenuOf("Ben")
        assertEquals(1, countText(R.string.menu_minimize))
    }
}
