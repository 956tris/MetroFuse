package com.metrolist.shared.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.local_music_browse_folder
import com.metrolist.shared.generated.resources.local_music_exclude_folders
import com.metrolist.shared.generated.resources.local_music_include_folders
import com.metrolist.shared.generated.resources.local_music_no_exclusions
import com.metrolist.shared.generated.resources.local_music_remove_filter_folder
import com.metrolist.shared.generated.resources.local_music_save_filters
import com.metrolist.shared.generated.resources.local_music_scan_filter_absolute
import com.metrolist.shared.generated.resources.local_music_scan_filter_relative
import com.metrolist.shared.generated.resources.local_music_scan_minimum_duration
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.ui.icons.MetrolistIcons
import org.jetbrains.compose.resources.stringResource

@Composable
fun LocalMusicFilterControls(
    relativePaths: Boolean,
    enabled: Boolean,
    rememberFolderPicker: @Composable (onPicked: (List<String>) -> Unit) -> (() -> Unit),
    onSaved: () -> Unit,
    canBrowseFolders: Boolean = true,
    folderLabel: (String) -> String = { it },
    modifier: Modifier = Modifier,
) {
    val settings = Settings.shared
    var include by rememberSaveable { mutableStateOf(settings.localMusicIncludeFolders) }
    var exclude by rememberSaveable { mutableStateOf(settings.localMusicExcludeFolders) }
    var duration by rememberSaveable { mutableStateOf(settings.localMusicMinDurationSeconds.toString()) }
    val seconds = duration.toIntOrNull()?.takeIf { it >= 0 }
    val changed =
        include != settings.localMusicIncludeFolders || exclude != settings.localMusicExcludeFolders ||
            seconds != settings.localMusicMinDurationSeconds
    val chooseIncludes = rememberFolderPicker { include = addMusicFilterFolders(include, it) }
    val chooseExcludes = rememberFolderPicker { exclude = addMusicFilterFolders(exclude, it) }

    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        FilterFolderList(
            title = stringResource(Res.string.local_music_include_folders),
            emptyLabel = stringResource(
                if (relativePaths) Res.string.local_music_scan_filter_relative else Res.string.local_music_scan_filter_absolute,
            ),
            folders = musicFilterFolders(include),
            folderLabel = folderLabel,
            enabled = enabled,
            browseEnabled = enabled && canBrowseFolders,
            onBrowse = chooseIncludes,
            onRemove = { folder -> include = musicFilterFolders(include).filterNot { it == folder }.joinToString("\n") },
        )
        FilterFolderList(
            title = stringResource(Res.string.local_music_exclude_folders),
            emptyLabel = stringResource(Res.string.local_music_no_exclusions),
            folders = musicFilterFolders(exclude),
            folderLabel = folderLabel,
            enabled = enabled,
            browseEnabled = enabled && canBrowseFolders,
            onBrowse = chooseExcludes,
            onRemove = { folder -> exclude = musicFilterFolders(exclude).filterNot { it == folder }.joinToString("\n") },
        )
        OutlinedTextField(
            value = duration,
            onValueChange = { duration = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(Res.string.local_music_scan_minimum_duration)) },
            isError = seconds == null,
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            enabled = enabled,
        )
        OutlinedButton(
            onClick = {
                if (seconds != null) {
                    settings.localMusicIncludeFolders = include
                    settings.localMusicExcludeFolders = exclude
                    settings.localMusicMinDurationSeconds = seconds
                    onSaved()
                }
            },
            enabled = enabled && changed && seconds != null,
        ) {
            Text(stringResource(Res.string.local_music_save_filters))
        }
    }
}

@Composable
private fun FilterFolderList(
    title: String,
    emptyLabel: String,
    folders: List<String>,
    folderLabel: (String) -> String,
    enabled: Boolean,
    browseEnabled: Boolean,
    onBrowse: () -> Unit,
    onRemove: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall)
        if (folders.isEmpty()) {
            Text(emptyLabel, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        folders.forEach { folder ->
            val label = folderLabel(folder)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                IconButton(onClick = { onRemove(folder) }, enabled = enabled) {
                    Icon(MetrolistIcons.Outlined.Delete, stringResource(Res.string.local_music_remove_filter_folder, label))
                }
            }
        }
        OutlinedButton(onClick = onBrowse, enabled = browseEnabled) {
            Text(stringResource(Res.string.local_music_browse_folder, title))
        }
    }
}

internal fun musicFilterFolders(value: String): List<String> =
    value.lineSequence().filter { it.isNotBlank() }.distinct().toList()

internal fun addMusicFilterFolders(current: String, picked: List<String>): String =
    (musicFilterFolders(current) + picked.filter { folder -> folder.isNotBlank() && folder.none(Char::isISOControl) })
        .distinct()
        .joinToString("\n")
