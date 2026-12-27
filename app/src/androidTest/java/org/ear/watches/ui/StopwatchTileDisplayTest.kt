package org.ear.watches.ui

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.MutableStateFlow
import org.ear.watches.R
import org.ear.watches.data.model.AppPrecision
import org.ear.watches.data.model.StopwatchItem
import org.ear.watches.ui.components.StopwatchTile
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** The time text must follow the ticker while running (it is the only part that reads it). */
@RunWith(AndroidJUnit4::class)
class StopwatchTileDisplayTest {

    @get:Rule
    val compose = createComposeRule()

    private val separator =
        InstrumentationRegistry.getInstrumentation().targetContext.getString(R.string.subsecond_separator)

    private fun setTile(watch: StopwatchItem, ticker: MutableStateFlow<Long>, lapHold: Duration = Duration.ZERO) {
        compose.setContent {
            StopwatchTile(
                watch = watch,
                timePrecision = AppPrecision.TENTHS,
                tickerFlow = ticker,
                lapHold = lapHold,
                onStart = {}, onPause = {}, onLap = {}, onReset = {},
                onDelete = {}, onEdit = {}, onOpenDetails = {}, onSelectFocus = {}
            )
        }
    }

    @Test
    fun runningWatch_displayFollowsTicker() {
        val start = 1_000_000_000L
        val ticker = MutableStateFlow(start)
        setTile(StopwatchItem(name = "A", pastelColorHex = 0xFF90CAF9).start(start, 1L), ticker)

        ticker.value = start + 1_200_000_000L
        compose.onNodeWithText("00:01${separator}2").assertExists()

        ticker.value = start + 61_500_000_000L
        compose.onNodeWithText("01:01${separator}5").assertExists()
    }

    @Test
    fun lapJustTaken_showsForTheHold_thenTheRunningTimes() {
        val start = 1_000_000_000L
        val lapAt = start + 44_700_000_000L
        val ticker = MutableStateFlow(lapAt)
        val watch = StopwatchItem(name = "A", pastelColorHex = 0xFF90CAF9).start(start, 1L).lapAt(lapAt)
        setTile(watch, ticker, lapHold = 2.seconds)

        // The total and the lap are both the first lap.
        ticker.value = lapAt + 1_900_000_000L
        compose.onAllNodesWithText("00:44${separator}7", useUnmergedTree = true).assertCountEquals(2)

        ticker.value = lapAt + 2_100_000_000L
        compose.onNodeWithText("00:46${separator}8", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("00:02${separator}1", useUnmergedTree = true).assertExists()
    }

    @Test
    fun stoppedWatch_ignoresTicker() {
        val ticker = MutableStateFlow(10_000_000_000L)
        val stopped = StopwatchItem(name = "A", pastelColorHex = 0xFF90CAF9)
            .start(1_000_000_000L, 1L)
            .pause(4_000_000_000L)
        setTile(stopped, ticker)

        ticker.value = 99_000_000_000L
        compose.onNodeWithText("00:03${separator}0").assertExists()
    }
}
