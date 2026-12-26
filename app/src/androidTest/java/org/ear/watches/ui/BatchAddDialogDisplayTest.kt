package org.ear.watches.ui

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.ear.watches.R
import org.ear.watches.ui.dialogs.BatchAddDialog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BatchAddDialogDisplayTest {

    @get:Rule
    val compose = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun batchAddDialog_allowsDirectTypingOfCount() {
        var confirmedCount = 0
        var confirmedPrefix = ""

        compose.setContent {
            BatchAddDialog(
                onConfirm = { count, prefix ->
                    confirmedCount = count
                    confirmedPrefix = prefix
                },
                onDismiss = {}
            )
        }

        val countCd = context.getString(R.string.cd_batch_count)

        // Initial default count is 4
        compose.onNodeWithContentDescription(countCd).assertExists()
        compose.onNodeWithText("4").assertExists()

        // Type in "18" directly
        compose.onNodeWithContentDescription(countCd).performTextClearance()
        compose.onNodeWithContentDescription(countCd).performTextInput("18")
        compose.waitForIdle()

        compose.onNodeWithText("18").assertExists()

        // Click confirm
        val confirmPlural = context.resources.getQuantityString(R.plurals.dialog_batch_add_confirm, 18, 18)
        compose.onNodeWithText(confirmPlural).performClick()

        assertEquals(18, confirmedCount)
        assertTrue(confirmedPrefix.isNotBlank())
    }

    @Test
    fun batchAddDialog_stepperButtonsIncrementAndDecrement() {
        var confirmedCount = 0

        compose.setContent {
            BatchAddDialog(
                onConfirm = { count, _ ->
                    confirmedCount = count
                },
                onDismiss = {}
            )
        }

        val countCd = context.getString(R.string.cd_batch_count)
        val incCd = context.getString(R.string.cd_increase_count)
        val decCd = context.getString(R.string.cd_decrease_count)

        // Increment to 5
        compose.onNodeWithContentDescription(incCd).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("5").assertExists()

        // Decrement back to 4
        compose.onNodeWithContentDescription(decCd).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("4").assertExists()

        val confirmPlural = context.resources.getQuantityString(R.plurals.dialog_batch_add_confirm, 4, 4)
        compose.onNodeWithText(confirmPlural).performClick()

        assertEquals(4, confirmedCount)
    }
}
