package org.ear.watches.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.MutableStateFlow
import org.ear.watches.R
import org.ear.watches.data.model.AppPrecision
import org.ear.watches.data.model.StopwatchItem
import org.ear.watches.ui.components.StopwatchTile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Verifies the touch-down behavior of the tile controls (timing must start on press, not on
 * release) and that the same controls are operable through accessibility actions.
 */
@RunWith(AndroidJUnit4::class)
class StopwatchTileGestureTest {

    @get:Rule
    val compose = createComposeRule()

    private val events = mutableListOf<String>()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun setTile(watch: StopwatchItem, canNameRuns: Boolean = true, compact: Boolean = false) {
        compose.setContent {
            StopwatchTile(
                compact = compact,
                watch = watch,
                timePrecision = AppPrecision.TENTHS,
                tickerFlow = MutableStateFlow(0L),
                onStart = { events += "start" },
                onPause = { events += "pause" },
                onLap = { events += "lap" },
                onReset = { events += "reset" },
                onFullReset = { events += "fullReset" },
                onNameRun = if (canNameRuns) ({ events += "name" }) else null,
                onDelete = {},
                onEdit = {},
                onOpenDetails = {},
                onSelectFocus = {}
            )
        }
    }

    private fun button(labelRes: Int): SemanticsNodeInteraction =
        compose.onNode(hasClickAction() and hasText(context.getString(labelRes), ignoreCase = true))

    @Before
    fun clear() = events.clear()

    @Test
    fun start_firesOnTouchDown_beforeRelease() {
        setTile(StopwatchItem(name = "A", pastelColorHex = 0xFF90CAF9))

        button(R.string.btn_start).performTouchInput { down(center) }
        compose.waitForIdle()

        assertEquals(listOf("start"), events)
    }

    @Test
    fun longPressWithoutRunNaming_startsOnce_evenIfTheFingerMovesWhileHeld() {
        // E.g. a client in shared watches: no run naming. The held press must not count again.
        setTile(StopwatchItem(name = "A", pastelColorHex = 0xFF90CAF9), canNameRuns = false)

        button(R.string.btn_start).performTouchInput {
            down(center)
            advanceEventTime(600)
            moveBy(Offset(4f, 4f))
            up()
        }
        compose.waitForIdle()

        assertEquals(listOf("start"), events)
    }

    @Test
    fun lap_firesOnTouchDown() {
        setTile(StopwatchItem(name = "A", pastelColorHex = 0xFF90CAF9).start(1_000L, 1L))

        button(R.string.btn_lap).performTouchInput { down(center) }
        compose.waitForIdle()

        assertEquals(listOf("lap"), events)
    }

    @Test
    fun reset_shortPressResets_longPressFullyResets() {
        setTile(StopwatchItem(name = "A", pastelColorHex = 0xFF90CAF9))

        button(R.string.btn_reset).performTouchInput { down(center); up() }
        compose.waitForIdle()
        assertEquals(listOf("reset"), events)

        events.clear()
        button(R.string.btn_reset).performTouchInput { down(center); advanceEventTime(600); up() }
        compose.waitForIdle()
        assertEquals(listOf("fullReset"), events)
    }

    @Test
    fun controls_areOperableViaAccessibilityActions() {
        setTile(StopwatchItem(name = "A", pastelColorHex = 0xFF90CAF9))

        button(R.string.btn_start).performSemanticsAction(SemanticsActions.OnClick)
        button(R.string.btn_start).performSemanticsAction(SemanticsActions.OnLongClick)
        button(R.string.btn_reset).performSemanticsAction(SemanticsActions.OnClick)
        button(R.string.btn_reset).performSemanticsAction(SemanticsActions.OnLongClick)
        compose.waitForIdle()

        assertEquals(listOf("start", "start", "name", "reset", "fullReset"), events)
    }

    @Test
    fun buttons_showOnlyWhatApplies_lapWhileRunning_resetWhileStopped() {
        setTile(StopwatchItem(name = "A", pastelColorHex = 0xFF90CAF9))
        assertEquals(0, buttonCount(R.string.btn_lap))
        assertEquals(1, buttonCount(R.string.btn_reset))
        assertEquals(1, buttonCount(R.string.btn_start))
    }

    @Test
    fun runningTile_offersStopAndLap_butNoReset() {
        setTile(StopwatchItem(name = "A", pastelColorHex = 0xFF90CAF9).start(1_000L, 1L))
        assertEquals(1, buttonCount(R.string.btn_lap))
        assertEquals(1, buttonCount(R.string.btn_stop))
        assertEquals(0, buttonCount(R.string.btn_reset))
    }

    private fun buttonCount(labelRes: Int) =
        compose.onAllNodes(hasClickAction() and hasText(context.getString(labelRes), ignoreCase = true))
            .fetchSemanticsNodes().size

    @Test
    fun compactRow_offersTheSameControls_asIconButtons() {
        setTile(StopwatchItem(name = "A", pastelColorHex = 0xFF90CAF9), compact = true)
        iconButton(R.string.btn_reset).performTouchInput { down(center); advanceEventTime(600); up() }
        iconButton(R.string.btn_start).performTouchInput { down(center) }
        compose.waitForIdle()
        assertEquals(listOf("fullReset", "start"), events)
    }

    @Test
    fun compactRow_whileRunning_lapsOnTouchDown_andTheNameOpensTheMenu() {
        setTile(StopwatchItem(name = "A", pastelColorHex = 0xFF90CAF9).start(1_000L, 1L), compact = true)
        assertEquals(0, compose.onAllNodes(hasContentDescription(context.getString(R.string.btn_reset))).fetchSemanticsNodes().size)
        iconButton(R.string.btn_lap).performTouchInput { down(center) }
        compose.waitForIdle()
        assertEquals(listOf("lap"), events)
        iconButton(R.string.btn_lap).performTouchInput { up() }

        compose.onNode(hasClickAction() and hasText("A")).performClick()
        compose.onNode(hasText(context.getString(R.string.menu_details))).assertExists()
    }

    private fun iconButton(labelRes: Int): SemanticsNodeInteraction =
        compose.onNode(hasClickAction() and hasContentDescription(context.getString(labelRes)))

    @Test
    fun everyClickableNode_hasALabel() {
        setTile(StopwatchItem(name = "A", pastelColorHex = 0xFF90CAF9).start(1_000L, 1L))

        val nodes = compose.onAllNodes(hasClickAction()).fetchSemanticsNodes()
        assertTrue(nodes.isNotEmpty())
        nodes.forEach { node ->
            val config = node.config
            val labelled = config.contains(SemanticsProperties.ContentDescription) ||
                config.contains(SemanticsProperties.Text)
            assertTrue("Unlabelled clickable node: $config", labelled)
        }
    }
}
