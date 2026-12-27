package org.ear.watches.wear

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import org.ear.watches.data.model.AppPrecision
import org.ear.watches.remote.WristState
import org.ear.watches.remote.WristWatch
import org.ear.watches.session.timeline.SessionEvent.Type
import kotlin.time.Duration.Companion.milliseconds

/** The watches started at different moments, so their seconds change at different moments too. */
private val ListRefresh = 500.milliseconds

@Composable
fun AthleteListScreen(
    state: WristState,
    onOpen: (id: String) -> Unit,
    onAction: (Type, ids: List<String>, atNanos: Long) -> Unit,
    onAdd: () -> Unit,
    onMenu: () -> Unit
) {
    if (state.watches.isEmpty()) {
        EmptyList(state, onAdd)
        return
    }
    val listState = rememberScalingLazyListState(initialCenterItemIndex = 0)
    val now = rememberNow(state.anyRunning) { ListRefresh }
    ScreenScaffold(scrollState = listState) { contentPadding ->
        ScalingLazyColumn(
            state = listState,
            contentPadding = contentPadding,
            modifier = Modifier.fillMaxSize().swipeLeft(onMenu)
        ) {
            if (!state.isConnected) {
                item { OfflineText() }
            }
            if (state.watches.size > 1 && state.stoppedWatchIds.isNotEmpty()) {
                item { StartAllButton { atNanos -> onAction(Type.START, state.stoppedWatchIds, atNanos) } }
            }
            items(state.watches, key = { it.id }) { watch ->
                AthleteButton(watch, now, state.precision, onClick = { onOpen(watch.id) })
            }
        }
    }
}

@Composable
private fun EmptyList(state: WristState, onAdd: () -> Unit) {
    val text = if (state.isLoaded) R.string.no_athletes else R.string.open_phone_app
    Column(
        Modifier.fillMaxSize().padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically)
    ) {
        Text(stringResource(text), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
        AddWatchButton(state, onAdd)
    }
}

/** The phone is out of range; what is done meanwhile is sent later. */
@Composable
fun OfflineText(modifier: Modifier = Modifier) {
    Text(
        stringResource(R.string.offline), modifier,
        color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall
    )
}

@Composable
private fun StartAllButton(onStart: (atNanos: Long) -> Unit) {
    val touchTime = rememberTouchTime()
    Button(
        onClick = { onStart(touchTime.orNow()) },
        modifier = Modifier.fillMaxWidth().rememberTouchTime(touchTime),
        label = { Text(stringResource(R.string.start_all), Modifier.fillMaxWidth(), textAlign = TextAlign.Center) }
    )
}

@Composable
private fun AthleteButton(watch: WristWatch, now: State<Long>, precision: AppPrecision, onClick: () -> Unit) {
    // Running times in whole seconds: the list is for finding an athlete, and redraws cost battery.
    val shownPrecision = if (watch.timing.isRunning) AppPrecision.SECONDS else precision
    Button(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        colors = ButtonDefaults.filledTonalButtonColors(contentColor = Color(watch.timing.colorHex)),
        label = { Text(watch.timing.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        secondaryLabel = { Text(timeText(watch, now.value, shownPrecision), style = TimeStyles.list) }
    )
}
