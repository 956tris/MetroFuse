package com.metrolist.desktop.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.metrolist.desktop.state.app.UiState
import com.metrolist.desktop.storage.DesktopLocalMusicLibrary
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.local_music_add_folder
import com.metrolist.shared.generated.resources.local_music_folder_outside_roots
import com.metrolist.shared.generated.resources.local_music_folder_picker_unavailable
import com.metrolist.shared.generated.resources.local_music_folders_empty
import com.metrolist.shared.generated.resources.local_music_remove_folder
import com.metrolist.shared.generated.resources.local_music_scan
import com.metrolist.shared.generated.resources.local_music_scan_error
import com.metrolist.shared.generated.resources.local_music_scan_result
import com.metrolist.shared.generated.resources.local_music_scanning
import com.metrolist.shared.generated.resources.local_music_summary
import com.metrolist.shared.generated.resources.local_music_title
import com.metrolist.shared.plugins.effectiveMusicFrontendOwner
import com.metrolist.shared.plugins.musicFrontendOwnerChanges
import com.metrolist.shared.ui.icons.MetrolistIcons
import com.metrolist.shared.ui.settings.LocalMusicFilterControls
import com.metrolist.shared.ui.settings.SettingsPageId
import com.metrolist.shared.ui.settings.StorageSection
import com.metrolist.shared.ui.settings.StorageSettingRow
import io.github.vinceglb.filekit.FileKit
import io.github.vinceglb.filekit.dialogs.openDirectoryPicker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import java.io.File

@Composable
internal fun LocalMusicSettingsSection() {
    val state by DesktopLocalMusicLibrary.state.collectAsState()
    val scope = rememberCoroutineScope()
    var choosingFolder by remember { mutableStateOf(false) }
    var folderError by remember { mutableStateOf<StringResource?>(null) }
    val busy = state.scanning || choosingFolder

    fun pickFolder(selected: suspend (File) -> Unit) {
        choosingFolder = true
        folderError = null
        scope.launch {
            try {
                val picked = FileKit.openDirectoryPicker()?.file ?: return@launch
                val folder = withContext(Dispatchers.IO) { picked.canonicalFile }
                selected(folder)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                folderError = Res.string.local_music_folder_picker_unavailable
            } finally {
                choosingFolder = false
            }
        }
    }
    StorageSection(title = stringResource(Res.string.local_music_title)) {
        StorageSettingRow(
            title = stringResource(Res.string.local_music_add_folder),
            subtitle = stringResource(Res.string.local_music_summary),
            isFirst = true,
            enabled = !busy,
            onClick = {
                pickFolder { folder ->
                    withContext(Dispatchers.IO) { DesktopLocalMusicLibrary.addFolder(folder) }
                }
            },
            trailingContent = { Icon(MetrolistIcons.Filled.Add, null) },
        )
        state.folders.forEach { folder ->
            StorageSettingRow(
                title = folder.name,
                subtitle = folder.path,
                trailingContent = {
                    IconButton(enabled = !busy, onClick = { DesktopLocalMusicLibrary.removeFolder(folder) }) {
                        Icon(MetrolistIcons.Outlined.Delete, stringResource(Res.string.local_music_remove_folder))
                    }
                },
            )
        }
        LocalMusicFilterControls(
            relativePaths = false,
            enabled = !busy,
            canBrowseFolders = state.folders.isNotEmpty(),
            rememberFolderPicker = { onPicked ->
                {
                    pickFolder { folder ->
                        val roots = DesktopLocalMusicLibrary.state.value.folders
                        if (roots.any { folder.toPath().startsWith(it.toPath()) }) {
                            onPicked(listOf(folder.path))
                        } else {
                            folderError = Res.string.local_music_folder_outside_roots
                        }
                    }
                }
            },
            onSaved = { if (DesktopLocalMusicLibrary.state.value.folders.isNotEmpty()) DesktopLocalMusicLibrary.scan() },
            modifier = Modifier.fillMaxWidth().padding(16.dp),
        )
        StorageSettingRow(
            title = stringResource(if (state.scanning) Res.string.local_music_scanning else Res.string.local_music_scan),
            subtitle =
                when {
                    folderError != null -> stringResource(checkNotNull(folderError))
                    state.failed -> stringResource(Res.string.local_music_scan_error)
                    state.foundTracks != null -> stringResource(Res.string.local_music_scan_result, state.foundTracks!!)
                    state.folders.isEmpty() -> stringResource(Res.string.local_music_folders_empty)
                    else -> null
                },
            isLast = true,
            enabled = !busy && state.folders.isNotEmpty(),
            onClick = DesktopLocalMusicLibrary::scan,
            trailingContent = { Icon(MetrolistIcons.Outlined.Refresh, null) },
        )
        if (state.scanning) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}

@Composable
internal fun LocalMusicLibraryActions() {
    val owner by remember { musicFrontendOwnerChanges() }.collectAsState(effectiveMusicFrontendOwner())
    if (owner.isNotEmpty()) return
    val state by DesktopLocalMusicLibrary.state.collectAsState()
    Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(MetrolistIcons.Outlined.MusicNote, null, tint = MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f)) {
                Text(stringResource(Res.string.local_music_title), style = MaterialTheme.typography.titleSmall)
                if (state.scanning) {
                    Text(
                        stringResource(Res.string.local_music_scanning),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else if (state.failed) {
                    Text(
                        stringResource(Res.string.local_music_scan_error),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
            TextButton(onClick = {
                UiState.selectedSettingsPage = SettingsPageId.STORAGE
                UiState.showSettings = true
            }) { Text(stringResource(Res.string.local_music_add_folder)) }
            IconButton(enabled = !state.scanning && state.folders.isNotEmpty(), onClick = DesktopLocalMusicLibrary::scan) {
                Icon(MetrolistIcons.Outlined.Refresh, stringResource(Res.string.local_music_scan))
            }
        }
    }
}
