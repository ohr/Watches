package org.ear.watches.ui.dialogs

import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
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
import org.ear.watches.session.transport.TransportKind
import org.ear.watches.session.transport.SessionPermissions
import java.util.Locale
import kotlin.time.Duration.Companion.seconds

/**
 * Hosting or joining shared watches, and their state. The technical sync figures (offset,
 * round trip, drift, error bound) are folded into "Sync details".
 *
 * @param localWatchCount Watches on this device that joining would replace (asks first if > 0).
 * @param stationName Name of this device's station, prefilled (last used, else device name).
 */
@Composable
fun SharedWatchesDialog(
    controller: SharedSessionController,
    localWatchCount: Int,
    /** Runtime permissions for all usable transports (Wi-Fi, Nearby if Play Services exist). */
    hostPermissions: List<String>,
    /** As [hostPermissions], plus what finding a host needs (location for Nearby). */
    joinPermissions: List<String>,
    stationName: String,
    onStationNameChange: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by controller.state.collectAsState()
    val lastError by controller.lastError.collectAsState()
    var codeInput by rememberSaveable { mutableStateOf("") }
    var stationInput by rememberSaveable { mutableStateOf(stationName) }
    var pendingAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    var permissionDenied by remember { mutableStateOf(false) }
    /** Hosting or joining is being started: buttons off, "Starting…" shown (no double starts). */
    var starting by remember { mutableStateOf(false) }

    /** Runs a start (host/join) and shows that it is in progress. */
    fun start(block: suspend () -> Unit) {
        starting = true
        scope.launch {
            try {
                block()
            } finally {
                starting = false
            }
        }
    }
    var confirmJoinCode by remember { mutableStateOf<String?>(null) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val action = pendingAction
        pendingAction = null
        // Go on anyway: each transport checks its own permissions (e.g. Wi-Fi only if Nearby
        // was denied). The note explains why something may not work.
        permissionDenied = !results.values.all { it }
        action?.invoke()
    }

    /** Runs [action] after asking for [permissions] that are not granted yet. */
    fun withPermissions(permissions: List<String>, action: () -> Unit) {
        permissionDenied = false
        val missing = SessionPermissions.missing(context, permissions)
        if (missing.isEmpty()) {
            action()
        } else {
            pendingAction = action
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    fun join(code: String) = withPermissions(joinPermissions) {
        onStationNameChange(stationInput)
        start { controller.join(code, stationName = stationInput) }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = stringResource(R.string.shared_title),
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    // Keeps the buttons in view: the details can get long.
                    .heightIn(max = MAX_CONTENT_HEIGHT)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Problems first: further down they may be outside the visible (capped) area.
                if (permissionDenied) {
                    Text(stringResource(R.string.shared_permission_denied), color = MaterialTheme.colorScheme.error)
                }
                lastError?.let {
                    Text(stringResource(R.string.shared_error, it), color = MaterialTheme.colorScheme.error)
                }
                if (starting) {
                    Text(stringResource(R.string.shared_starting), style = MaterialTheme.typography.bodyMedium)
                }
                when (val current = state) {
                    State.Idle -> IdleSection(
                        enabled = !starting,
                        station = stationInput,
                        onStationChange = { stationInput = it.take(MAX_STATION_LENGTH) },
                        code = codeInput,
                        onCodeChange = { codeInput = it.uppercase(Locale.ROOT).filter(Char::isLetterOrDigit).take(12) },
                        onHost = {
                            withPermissions(hostPermissions) {
                                onStationNameChange(stationInput)
                                start { controller.host(stationName = stationInput) }
                            }
                        },
                        onJoin = { if (localWatchCount > 0) confirmJoinCode = codeInput else join(codeInput) }
                    )

                    is State.Hosting -> HostingSection(current, controller)
                    is State.Client -> ClientSection(current, controller)
                }
            }
        },
        // Separate slots (not one Row): the dialog puts them on two lines when they do not fit.
        confirmButton = {
            Button(onClick = onDismiss) { Text(stringResource(R.string.btn_done)) }
        },
        dismissButton = if (state is State.Idle) null else ({
            TextButton(onClick = { scope.launch { controller.leave() } }) {
                Text(stringResource(if (state is State.Hosting) R.string.shared_stop_hosting else R.string.shared_leave))
            }
        })
    )

    confirmJoinCode?.let { code ->
        AlertDialog(
            onDismissRequest = { confirmJoinCode = null },
            title = { Text(stringResource(R.string.shared_join)) },
            text = { Text(pluralStringResource(R.plurals.shared_join_replaces, localWatchCount, localWatchCount)) },
            confirmButton = {
                Button(onClick = {
                    confirmJoinCode = null
                    join(code)
                }) { Text(stringResource(R.string.shared_join)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmJoinCode = null }) { Text(stringResource(R.string.btn_cancel)) }
            }
        )
    }
}

@Composable
private fun IdleSection(
    enabled: Boolean,
    station: String,
    onStationChange: (String) -> Unit,
    code: String,
    onCodeChange: (String) -> Unit,
    onHost: () -> Unit,
    onJoin: () -> Unit
) {
    Text(stringResource(R.string.shared_intro), style = MaterialTheme.typography.bodyMedium)
    OutlinedTextField(
        value = station,
        onValueChange = onStationChange,
        label = { Text(stringResource(R.string.shared_station_name)) },
        supportingText = { Text(stringResource(R.string.shared_station_hint)) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        modifier = Modifier.fillMaxWidth()
    )
    Button(onClick = onHost, enabled = enabled && station.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.shared_host))
    }
    HorizontalDivider()
    OutlinedTextField(
        value = code,
        onValueChange = onCodeChange,
        label = { Text(stringResource(R.string.shared_code)) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
        modifier = Modifier.fillMaxWidth()
    )
    OutlinedButton(
        onClick = onJoin,
        enabled = enabled && code.length >= 4 && station.isNotBlank(),
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(stringResource(R.string.shared_join))
    }
}

@Composable
private fun HostingSection(state: State.Hosting, controller: SharedSessionController) {
    Text(stringResource(R.string.shared_hosting), style = MaterialTheme.typography.bodyMedium)
    Text(
        text = state.sessionId,
        style = MaterialTheme.typography.displaySmall.copy(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
    )
    HorizontalDivider()
    if (state.clients.isEmpty()) {
        Text(stringResource(R.string.shared_clients_none), style = MaterialTheme.typography.bodyMedium)
    } else {
        Text(stringResource(R.string.shared_clients), style = MaterialTheme.typography.bodyMedium)
        state.clients.forEach { client ->
            Text("• ${client.device.deviceName}", style = MaterialTheme.typography.bodyMedium)
        }
    }
    if (state.endpoint == null) {
        Text(stringResource(R.string.shared_waiting_for_wifi), color = MaterialTheme.colorScheme.error)
    }
    DetailsSection {
        state.endpoint?.let { Text(stringResource(R.string.shared_endpoint, describe(it)), style = monoSmall()) }
        EventStats(controller)
    }
}

@Composable
private fun ClientSection(state: State.Client, controller: SharedSessionController) {
    Text(stringResource(R.string.shared_client_code, state.sessionId), style = MaterialTheme.typography.titleMedium)
    Text(
        text = when (val c = state.connection) {
            Connection.Searching -> stringResource(R.string.shared_status_searching)
            Connection.Connecting -> stringResource(R.string.shared_status_connecting)
            is Connection.Connected -> stringResource(
                R.string.shared_status_connected,
                c.host.deviceName,
                stringResource(if (c.via == TransportKind.NEARBY) R.string.shared_via_nearby else R.string.shared_via_wifi)
            )
            is Connection.Disconnected -> stringResource(R.string.shared_status_disconnected, c.reason)
            is Connection.Rejected -> stringResource(R.string.shared_status_rejected, c.reason)
        },
        style = MaterialTheme.typography.bodyMedium
    )
    if (state.syncing) {
        Text(stringResource(R.string.shared_syncing), style = MaterialTheme.typography.bodySmall)
    } else if (state.connection is Connection.Connected) {
        OutlinedButton(onClick = controller::syncNow) { Text(stringResource(R.string.shared_sync_now)) }
    }
    DetailsSection { SyncDetails(state, controller) }
}

/** Collapsible area for the technical figures; collapsed by default. */
@Composable
private fun DetailsSection(content: @Composable () -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    HorizontalDivider()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { expanded = !expanded }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            stringResource(R.string.shared_details),
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.weight(1f)
        )
        Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, contentDescription = null, modifier = Modifier.size(20.dp))
    }
    if (expanded) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) { content() }
    }
}

@Composable
private fun SyncDetails(state: State.Client, controller: SharedSessionController) {
    // Re-evaluate "max. error now" and sample ages once per second.
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtimeNanos()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1.seconds)
            now = SystemClock.elapsedRealtimeNanos()
        }
    }
    val mono = monoSmall()
    val model = state.clockModel
    val samples = model.samples
    Text(stringResource(R.string.shared_counters, samples.size, state.failedSyncs, state.connections), style = mono)
    EventStats(controller)
    if (samples.isEmpty()) {
        Text(stringResource(R.string.shared_no_samples), style = mono)
        return
    }
    val first = samples.first()
    val last = samples.last()
    Text(stringResource(R.string.shared_offset, format(last.offsetNanos / 1e9, 6)), style = mono)
    Text(stringResource(R.string.shared_offset_change, format((last.offsetNanos - first.offsetNanos) / 1e6, 3)), style = mono)
    Text(
        stringResource(R.string.shared_rtt, format(last.rttNanos / 1e6, 3), format(samples.minOf { it.rttNanos } / 1e6, 3)),
        style = mono
    )
    Text(
        model.driftPpm?.let { stringResource(R.string.shared_drift, format(it, 2)) } ?: stringResource(R.string.shared_drift_unknown),
        style = mono
    )
    model.maxErrorAt(now)?.let { Text(stringResource(R.string.shared_max_error, format(it / 1e6, 3)), style = mono) }
    Text(stringResource(R.string.shared_recent), style = MaterialTheme.typography.bodySmall)
    samples.takeLast(RECENT_SAMPLES).asReversed().forEach { sample ->
        Text(
            stringResource(
                R.string.shared_sample_row,
                format((now - sample.localTimeNanos) / 1e9, 0),
                format((sample.offsetNanos - first.offsetNanos) / 1e6, 3),
                format(sample.rttNanos / 1e6, 3)
            ),
            style = mono
        )
    }
}

@Composable
private fun EventStats(controller: SharedSessionController) {
    val stats by controller.stats.collectAsState()
    Text(stringResource(R.string.shared_events, stats.events, stats.ownEvents, stats.ownProvisional), style = monoSmall())
}

@Composable
private fun monoSmall() = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)

private fun describe(endpoint: HostEndpoint): String = when (endpoint) {
    is HostEndpoint.Wifi -> "Wi-Fi ${endpoint.host}:${endpoint.port}"
    is HostEndpoint.Nearby -> "Nearby ${endpoint.name}"
}

private fun format(value: Double, decimals: Int): String = String.format(Locale.ROOT, "%.${decimals}f", value)

private val MAX_CONTENT_HEIGHT = 420.dp
private const val RECENT_SAMPLES = 5
private const val MAX_STATION_LENGTH = 30
