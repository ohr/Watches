package org.ear.watches.ui.dialogs

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/**
 * Dialogs with a lot of content (settings, help, details, shared watches) use nearly the full
 * width: the platform's dialog width is narrow in landscape, and Material's AlertDialog is capped
 * at 560 dp. Limited to [WIDE_DIALOG_MAX_WIDTH] so lines stay readable on tablets.
 */
internal val WideDialogProperties = DialogProperties(usePlatformDefaultWidth = false)

internal val WIDE_DIALOG_MAX_WIDTH = 900.dp

/** Width of a wide dialog's surface: a margin to the screen edges, at most [WIDE_DIALOG_MAX_WIDTH]. */
internal fun Modifier.wideDialogWidth(): Modifier =
    padding(horizontal = 16.dp).widthIn(max = WIDE_DIALOG_MAX_WIDTH).fillMaxWidth()

/**
 * An [androidx.compose.material3.AlertDialog] with the same parameters and look, but wide (see
 * [wideDialogWidth]). The buttons wrap onto a second line when they do not fit side by side.
 */
@Composable
internal fun WideAlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null
) {
    Dialog(onDismissRequest = onDismissRequest, properties = WideDialogProperties) {
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 6.dp,
            modifier = modifier.wideDialogWidth()
        ) {
            Column(modifier = Modifier.padding(24.dp)) {
                if (title != null) {
                    ProvideTextStyle(MaterialTheme.typography.headlineSmall) {
                        Box(modifier = Modifier.padding(bottom = 16.dp)) { title() }
                    }
                }
                if (text != null) {
                    ProvideTextStyle(MaterialTheme.typography.bodyMedium) {
                        // Takes the remaining height, so long content scrolls inside the dialog.
                        Box(modifier = Modifier.weight(1f, fill = false).padding(bottom = 24.dp)) { text() }
                    }
                }
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    dismissButton?.invoke()
                    confirmButton()
                }
            }
        }
    }
}
