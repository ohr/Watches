package org.ear.watches.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.ear.watches.R
import org.ear.watches.session.SharedSessionController
import org.ear.watches.session.SharedSessionController.Connection
import org.ear.watches.session.SharedSessionController.State

/**
 * One-line status of shared watches below the control bar (code, role, connection); a tap
 * opens the shared watches dialog. Shows nothing when not hosting or joined.
 */
@Composable
fun SharedWatchesBanner(
    controller: SharedSessionController,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val state by controller.state.collectAsState()
    val text = when (val current = state) {
        State.Idle -> return
        is State.Hosting -> if (current.endpoint == null) {
            stringResource(R.string.shared_banner_host_no_wifi, current.sessionId)
        } else {
            pluralStringResource(R.plurals.shared_banner_host, current.clients.size, current.sessionId, current.clients.size)
        }
        is State.Client -> stringResource(
            R.string.shared_banner_client,
            current.sessionId,
            when (val c = current.connection) {
                is Connection.Connected -> stringResource(R.string.shared_short_connected, c.host.deviceName)
                is Connection.Rejected -> stringResource(R.string.shared_short_rejected)
                else -> stringResource(R.string.shared_short_offline)
            }
        )
    }
    val offline = when (val current = state) {
        is State.Client -> current.connection !is Connection.Connected
        is State.Hosting -> current.endpoint == null
        State.Idle -> false
    }
    Surface(
        color = if (offline) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer,
        contentColor = if (offline) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer,
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Default.Groups, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(text, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
