package org.ear.watches.ui.dialogs

import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import org.ear.watches.R

/** Shown once after the app crashed or froze: send a diagnostic report? */
@Composable
fun UnexpectedExitDialog(onSend: () -> Unit, onDismiss: () -> Unit) {
    WideAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.diagnostics_crash_title)) },
        text = { Text(stringResource(R.string.diagnostics_crash_text)) },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.diagnostics_crash_dismiss)) } },
        confirmButton = { Button(onClick = onSend) { Text(stringResource(R.string.diagnostics_crash_send)) } }
    )
}
