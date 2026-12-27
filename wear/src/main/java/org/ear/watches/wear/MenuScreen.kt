package org.ear.watches.wear

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import org.ear.watches.remote.WristState

/** What is needed less often than timing; opened by swiping left. */
@Composable
fun MenuScreen(state: WristState, onAdd: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically)
    ) {
        if (!state.isConnected) {
            OfflineText()
        }
        AddWatchButton(state, onAdd)
        if (!state.canAddWatches) {
            Text(stringResource(R.string.only_host_adds), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** Also works without the phone: it gets the new watch once it is back in range. */
@Composable
fun AddWatchButton(state: WristState, onAdd: () -> Unit) {
    Button(
        onClick = onAdd,
        enabled = state.canAddWatches,
        modifier = Modifier.fillMaxWidth(),
        icon = { Icon(painterResource(R.drawable.ic_add), contentDescription = null) },
        label = { Text(stringResource(R.string.add_watch), maxLines = 1) }
    )
}
