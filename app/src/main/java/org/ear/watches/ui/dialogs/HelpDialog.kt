package org.ear.watches.ui.dialogs

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Label
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.GroupAdd
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.UnfoldLess
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import org.ear.watches.R
import org.ear.watches.ui.theme.WatchesTheme

private class HelpTopic(val icon: ImageVector, @param:StringRes val title: Int, @param:StringRes val text: Int)

private class HelpSection(@param:StringRes val title: Int, val topics: List<HelpTopic>)

private val helpSections = listOf(
    HelpSection(
        R.string.help_section_timing,
        listOf(
            HelpTopic(Icons.Default.PlayArrow, R.string.help_start_title, R.string.help_start_desc),
            HelpTopic(Icons.Default.Refresh, R.string.help_reset_title, R.string.help_reset_desc),
            HelpTopic(Icons.AutoMirrored.Filled.VolumeUp, R.string.help_focus_title, R.string.help_focus_desc),
            HelpTopic(Icons.Default.Notifications, R.string.help_notification_title, R.string.help_notification_desc),
            HelpTopic(Icons.AutoMirrored.Filled.TrendingUp, R.string.help_pace_title, R.string.help_pace_desc)
        )
    ),
    HelpSection(
        R.string.help_section_watches,
        listOf(
            HelpTopic(Icons.Default.GroupAdd, R.string.help_add_title, R.string.help_add_desc),
            HelpTopic(Icons.Default.Edit, R.string.help_edit_title, R.string.help_edit_desc),
            HelpTopic(Icons.Default.UnfoldLess, R.string.help_minimize_title, R.string.help_minimize_desc),
            HelpTopic(Icons.Default.DeleteSweep, R.string.help_remove_title, R.string.help_remove_desc)
        )
    ),
    HelpSection(
        R.string.help_section_results,
        listOf(
            HelpTopic(Icons.AutoMirrored.Filled.Label, R.string.help_run_naming_title, R.string.help_run_naming_desc),
            HelpTopic(Icons.Default.Info, R.string.help_details_title, R.string.help_details_desc),
            HelpTopic(Icons.Default.Share, R.string.help_share_title, R.string.help_share_desc)
        )
    ),
    HelpSection(
        R.string.help_section_shared,
        listOf(
            HelpTopic(Icons.Default.Groups, R.string.help_shared_title, R.string.help_shared_desc),
            HelpTopic(Icons.Default.Link, R.string.help_host_title, R.string.help_host_desc),
            HelpTopic(Icons.Default.Place, R.string.help_station_title, R.string.help_station_desc),
            HelpTopic(Icons.Default.Wifi, R.string.help_network_title, R.string.help_network_desc),
            HelpTopic(Icons.Default.Sync, R.string.help_offline_title, R.string.help_offline_desc)
        )
    ),
    HelpSection(
        R.string.help_section_settings,
        listOf(
            HelpTopic(Icons.Default.Settings, R.string.help_settings_title, R.string.help_settings_desc),
            HelpTopic(Icons.Default.BugReport, R.string.help_diagnostics_title, R.string.help_diagnostics_desc)
        )
    )
)

/** From this width on, the sections are shown in two columns. */
private val TWO_COLUMN_MIN_WIDTH = 600.dp

/**
 * Help & quick guide: the app's functions in collapsible sections (the first one open), in two
 * columns on wide screens.
 */
@Composable
fun HelpDialog(
    onDismiss: () -> Unit,
) {
    // Indices of the open sections; survives rotation.
    var expanded by rememberSaveable { mutableStateOf(listOf(0)) }

    Dialog(onDismissRequest = onDismiss, properties = WideDialogProperties) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
            modifier = Modifier
                .wideDialogWidth()
                .padding(vertical = 16.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.dialog_help_title),
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                        Icon(imageVector = Icons.Default.Close, contentDescription = stringResource(R.string.btn_close))
                    }
                }

                BoxWithConstraints(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                ) {
                    val section: @Composable (Int) -> Unit = { index ->
                        HelpSectionView(
                            section = helpSections[index],
                            expanded = index in expanded,
                            onToggle = { expanded = if (index in expanded) expanded - index else expanded + index }
                        )
                    }
                    if (maxWidth >= TWO_COLUMN_MIN_WIDTH) {
                        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            for (columnIndices in helpSections.indices.partition { it % 2 == 0 }.toList()) {
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    columnIndices.forEach { section(it) }
                                }
                            }
                        }
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            helpSections.indices.forEach { section(it) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HelpSectionView(section: HelpSection, expanded: Boolean, onToggle: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggle)
                .padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(section.title),
                style = MaterialTheme.typography.titleMedium.copy(
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                ),
                modifier = Modifier.weight(1f),
            )
            Icon(
                imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
        }
        if (expanded) {
            section.topics.forEach { HelpTopicCard(it) }
        }
    }
}

@Composable
private fun HelpTopicCard(topic: HelpTopic) {
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(
                imageVector = topic.icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .size(24.dp)
                    .padding(top = 2.dp),
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(topic.title),
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                    ),
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = stringResource(topic.text),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
fun HelpDialogPreview() {
    WatchesTheme {
        HelpDialog {}
    }
}
