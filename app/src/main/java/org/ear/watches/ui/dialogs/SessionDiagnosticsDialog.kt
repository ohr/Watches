package org.ear.watches.ui.dialogs

import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.ear.watches.R
import org.ear.watches.session.SharedSessionController
import org.ear.watches.session.SharedSessionController.Connection
import org.ear.watches.session.SharedSessionController.State
import org.ear.watches.session.transport.HostEndpoint
import org.ear.watches.session.transport.SessionPermissions
import java.util.Locale

/**
 * Developer diagnostics for shared sessions: host or join a session over Wi-Fi and watch the clock
 * sync (offset, round trip, drift, error bound). Used to verify sync accuracy between two real
 * devices before the actual session UI exists.
 */
@Composable
fun SessionDiagnosticsDialog(
    controller: SharedSessionController,
    localWatchCount: Int,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by controller.state.collectAsState()
    val lastError by controller.lastError.collectAsState()
    val stats by controller.stats.collectAsState()
    var confirmJoinId by remember { mutableStateOf<String?>(null) }
    var sessionIdInput by remember { mutableStateOf("") }
    var pendingAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    var permissionDenied by remember { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val action = pendingAction
        pendingAction = null
        if (results.values.all { it }) action?.invoke() else permissionDenied = true
    }

    /** Runs [action] once the local-network permission (Android 17+) is granted. */
    fun withPermissions(action: () -> Unit) {
        permissionDenied = false
        val missing = SessionPermissions.missing(context, SessionPermissions.wifi())
        if (missing.isEmpty()) {
            action()
        } else {
            pendingAction = action
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = stringResource(R.string.diag_title),
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                when (val current = state) {
                    State.Idle -> {
                        Text(stringResource(R.string.diag_idle), style = MaterialTheme.typography.bodyMedium)
                        Button(
                            onClick = { withPermissions { scope.launch { controller.host() } } },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text(stringResource(R.string.diag_host)) }
                        HorizontalDivider()
                        OutlinedTextField(
                            value = sessionIdInput,
                            onValueChange = { sessionIdInput = it.uppercase(Locale.ROOT).filter(Char::isLetterOrDigit).take(12) },
                            label = { Text(stringResource(R.string.diag_session_id)) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedButton(
                            onClick = {
                                val id = sessionIdInput
                                if (localWatchCount > 0) confirmJoinId = id
                                else withPermissions { scope.launch { controller.join(id) } }
                            },
                            enabled = sessionIdInput.length >= 4,
                            modifier = Modifier.fillMaxWidth()
                        ) { Text(stringResource(R.string.diag_join)) }
                    }

                    is State.Hosting -> HostingSection(current)
                    is State.Client -> ClientSection(current)
                }
                if (state !is State.Idle) {
                    Text(
                        stringResource(R.string.diag_events, stats.events, stats.ownEvents, stats.ownProvisional),
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                    )
                }
                if (permissionDenied) {
                    Text(stringResource(R.string.diag_permission_denied), color = MaterialTheme.colorScheme.error)
                }
                lastError?.let {
                    Text(stringResource(R.string.diag_error, it), color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (state is State.Client) {
                    TextButton(onClick = controller::syncNow) { Text(stringResource(R.string.diag_sync_now)) }
                }
                if (state !is State.Idle) {
                    TextButton(onClick = { scope.launch { controller.leave() } }) {
                        Text(stringResource(if (state is State.Hosting) R.string.diag_stop_hosting else R.string.diag_leave))
                    }
                }
                Button(onClick = onDismiss) { Text(stringResource(R.string.btn_done)) }
            }
        }
    )

    confirmJoinId?.let { id ->
        AlertDialog(
            onDismissRequest = { confirmJoinId = null },
            title = { Text(stringResource(R.string.diag_join)) },
            text = { Text(pluralStringResource(R.plurals.diag_join_replaces, localWatchCount, localWatchCount)) },
            confirmButton = {
                Button(onClick = {
                    confirmJoinId = null
                    withPermissions { scope.launch { controller.join(id) } }
                }) { Text(stringResource(R.string.diag_join)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmJoinId = null }) { Text(stringResource(R.string.btn_cancel)) }
            }
        )
    }
}

@Composable
private fun HostingSection(state: State.Hosting) {
    Text(stringResource(R.string.diag_hosting), style = MaterialTheme.typography.titleMedium)
    Text(
        text = state.sessionId,
        style = MaterialTheme.typography.displaySmall.copy(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
    )
    Text(stringResource(R.string.diag_endpoint, describe(state.endpoint)), style = MaterialTheme.typography.bodySmall)
    HorizontalDivider()
    if (state.clients.isEmpty()) {
        Text(stringResource(R.string.diag_clients_none), style = MaterialTheme.typography.bodyMedium)
    } else {
        Text(stringResource(R.string.diag_clients), style = MaterialTheme.typography.bodyMedium)
        state.clients.forEach { client ->
            Text("• ${client.device.deviceName} (${client.remoteDescription})", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun ClientSection(state: State.Client) {
    // Re-evaluate "max. error now" and sample ages once per second.
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtimeNanos()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000)
            now = SystemClock.elapsedRealtimeNanos()
        }
    }
    val mono = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)

    Text(stringResource(R.string.diag_client_session, state.sessionId), style = MaterialTheme.typography.titleMedium)
    Text(
        text = when (val c = state.connection) {
            Connection.Searching -> stringResource(R.string.diag_status_searching)
            Connection.Connecting -> stringResource(R.string.diag_status_connecting)
            is Connection.Connected -> stringResource(R.string.diag_status_connected, c.host.deviceName, c.remoteDescription)
            is Connection.Disconnected -> stringResource(R.string.diag_status_disconnected, c.reason)
            is Connection.Rejected -> stringResource(R.string.diag_status_rejected, c.reason)
        },
        style = MaterialTheme.typography.bodyMedium
    )
    if (state.syncing) Text(stringResource(R.string.diag_syncing), style = MaterialTheme.typography.bodySmall)
    Text(
        stringResource(R.string.diag_counters, state.connections, state.failedSyncs),
        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
    )
    HorizontalDivider()

    val model = state.clockModel
    val samples = model.samples
    if (samples.isEmpty()) {
        Text(stringResource(R.string.diag_no_samples), style = MaterialTheme.typography.bodyMedium)
        return
    }
    val first = samples.first()
    val last = samples.last()
    Text(stringResource(R.string.diag_offset, format(last.offsetNanos / 1e9, 6)), style = mono)
    Text(stringResource(R.string.diag_offset_change, format((last.offsetNanos - first.offsetNanos) / 1e6, 3)), style = mono)
    Text(
        stringResource(R.string.diag_rtt, format(last.rttNanos / 1e6, 3), format(samples.minOf { it.rttNanos } / 1e6, 3)),
        style = mono
    )
    Text(
        model.driftPpm?.let { stringResource(R.string.diag_drift, format(it, 2)) } ?: stringResource(R.string.diag_drift_unknown),
        style = mono
    )
    model.maxErrorAt(now)?.let { Text(stringResource(R.string.diag_max_error, format(it / 1e6, 3)), style = mono) }
    Text(stringResource(R.string.diag_sample_count, samples.size), style = mono)
    HorizontalDivider()
    Text(stringResource(R.string.diag_recent_samples), style = MaterialTheme.typography.bodySmall)
    samples.takeLast(10).asReversed().forEach { sample ->
        Text(
            stringResource(
                R.string.diag_sample_row,
                format((now - sample.localTimeNanos) / 1e9, 0),
                format((sample.offsetNanos - first.offsetNanos) / 1e6, 3),
                format(sample.rttNanos / 1e6, 3)
            ),
            style = mono
        )
    }
}

private fun describe(endpoint: HostEndpoint): String = when (endpoint) {
    is HostEndpoint.Wifi -> "${endpoint.host}:${endpoint.port}"
}

private fun format(value: Double, decimals: Int): String = String.format(Locale.ROOT, "%.${decimals}f", value)
