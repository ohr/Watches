package org.ear.watches.data.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Transitions of [StopwatchUiState]: each keeps the list sorted and the focus valid. */
class StopwatchUiStateTransitionsTest {

    private fun watch(id: String) = StopwatchItem(id = id, name = id, pastelColorHex = 1L)

    private val abc = StopwatchUiState(stopwatches = listOf(watch("a"), watch("b"), watch("c")), activeFocusedWatchId = "a")

    @Test
    fun addedWatches_keepTheFocus_orFocusTheFirstNewOne() {
        assertEquals("a", abc.withAddedWatches(listOf(watch("d"))).activeFocusedWatchId)
        val empty = StopwatchUiState()
        val added = empty.withAddedWatches(listOf(watch("x"), watch("y")))
        assertEquals(listOf("x", "y"), added.stopwatches.map { it.id })
        assertEquals("x", added.activeFocusedWatchId)
        assertSame(empty, empty.withAddedWatches(emptyList()))
    }

    @Test
    fun withoutWatch_movesTheFocusAway_andForgetsItsMinimizedFlag() {
        val state = abc.copy(minimizedWatchIds = setOf("c")).withoutWatch("a")
        assertEquals(listOf("b", "c"), state.stopwatches.map { it.id })
        assertEquals("b", state.activeFocusedWatchId)
        assertTrue(state.withoutWatch("c").minimizedWatchIds.isEmpty())
    }

    @Test
    fun minimizing_movesTheWatchToTheEnd_andTakesItsFocus() {
        val state = abc.withMinimizedToggled("a")
        assertEquals(listOf("b", "c", "a"), state.stopwatches.map { it.id })
        assertEquals("b", state.activeFocusedWatchId)
        assertFalse(state.withMinimizedToggled("a").isMinimized("a"))
    }

    @Test
    fun moving_onlyInManualOrder_andAmongVisibleWatches() {
        assertEquals(listOf("b", "a", "c"), abc.withMoved(0, 1).stopwatches.map { it.id })
        assertFalse(abc.copy(minimizedWatchIds = setOf("c")).canMove(0, 2))
        val sorted = abc.copy(settings = AppSettings(autoSortOption = AppAutoSortOption.BY_NAME))
        assertSame(sorted, sorted.withMoved(0, 1))
    }

    @Test
    fun mergedWithSavedState_keepsWatchesCreatedMeanwhile_andTheSavedFocusIfItExists() {
        val created = StopwatchUiState(stopwatches = listOf(watch("new")), activeFocusedWatchId = "new")
        val saved = PersistedAppState(focusedWatchId = "b", stopwatches = listOf(watch("a"), watch("b")), minimizedWatchIds = listOf("a"))

        val merged = created.mergedWith(saved)

        assertEquals(setOf("a", "b", "new"), merged.stopwatches.map { it.id }.toSet())
        assertEquals("b", merged.activeFocusedWatchId)
        assertTrue(merged.isMinimized("a"))
        assertEquals("new", created.mergedWith(saved.copy(focusedWatchId = "gone")).activeFocusedWatchId)
    }

    @Test
    fun imports_replaceOrAppend_andClearThePendingImport() {
        val pending = abc.copy(pendingImportPayload = StopwatchFilePayload(stopwatches = emptyList()), minimizedWatchIds = setOf("b"))
        val replaced = pending.withImportReplacing(listOf(watch("x")))
        assertEquals(listOf("x"), replaced.stopwatches.map { it.id })
        assertTrue(replaced.minimizedWatchIds.isEmpty())
        assertNull(replaced.pendingImportPayload)

        val appended = pending.withImportAppended(listOf(watch("x")))
        assertEquals(4, appended.stopwatches.size)
        assertEquals("a", appended.activeFocusedWatchId)
        assertNull(appended.pendingImportPayload)
    }

    @Test
    fun settings_sortAgainOnlyWhenTheAutoSortChanges() {
        val unsorted = StopwatchUiState(stopwatches = listOf(watch("b"), watch("a")))
        assertEquals(listOf("b", "a"), unsorted.withSettings { copy(soundEnabled = false) }.stopwatches.map { it.id })
        assertEquals(
            listOf("a", "b"),
            unsorted.withSettings { copy(autoSortOption = AppAutoSortOption.BY_NAME) }.stopwatches.map { it.id }
        )
    }

    @Test
    fun allRunQueries_followTheWatches() {
        val fresh = StopwatchItem(id = "a", name = "A", pastelColorHex = 0xFF90CAF9)
        val running = fresh.start(1_000_000_000L, 1L)
        val stopped = running.pause(3_000_000_000L)

        val none = StopwatchUiState(stopwatches = listOf(fresh))
        assertFalse(none.hasRunData)
        assertFalse(none.canDeleteAllRuns)

        // A run that has just started (no laps yet) has nothing recorded, and runs cannot be
        // deleted while a watch is running.
        val whileRunning = StopwatchUiState(stopwatches = listOf(running))
        assertFalse(whileRunning.hasRunData)
        assertFalse(whileRunning.canDeleteAllRuns)
        assertTrue(StopwatchUiState(stopwatches = listOf(running.lap(2_000_000_000L))).hasRunData)

        val afterStop = StopwatchUiState(stopwatches = listOf(stopped, fresh))
        assertTrue(afterStop.hasRunData)
        assertTrue(afterStop.canDeleteAllRuns)
    }
}
