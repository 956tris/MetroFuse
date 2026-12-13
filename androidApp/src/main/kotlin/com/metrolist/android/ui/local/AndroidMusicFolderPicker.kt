package com.metrolist.android.ui.local

import android.content.ActivityNotFoundException
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.cancel
import com.metrolist.shared.generated.resources.local_music_add_selected_folders
import com.metrolist.shared.generated.resources.local_music_browse_storage
import com.metrolist.shared.generated.resources.local_music_folder_picker_title
import com.metrolist.shared.generated.resources.local_music_folder_picker_unavailable
import com.metrolist.shared.generated.resources.local_music_indexed_folders
import com.metrolist.shared.generated.resources.local_music_permission_required
import com.metrolist.shared.generated.resources.local_music_picker_empty
import com.metrolist.shared.generated.resources.local_music_unknown_folder_location
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource

private const val EXTERNAL_STORAGE_DOCUMENTS = "com.android.externalstorage.documents"
private const val PRIMARY_VOLUME = "primary"

@Composable
internal fun rememberAndroidMusicFolderPicker(
    canReadAudio: Boolean,
    primaryStorageLabel: String,
    onPicked: (List<String>) -> Unit,
): () -> Unit {
    val context = LocalContext.current
    val deliver by rememberUpdatedState(onPicked)
    val invalidFolder = stringResource(Res.string.local_music_unknown_folder_location)
    val unavailable = stringResource(Res.string.local_music_folder_picker_unavailable)
    var showFolders by rememberSaveable { mutableStateOf(false) }
    val launcher =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            val folder =
                if (uri.authority == EXTERNAL_STORAGE_DOCUMENTS) {
                    runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull()?.let(::deviceMusicFolderKey)
                } else {
                    null
                }
            if (folder != null) {
                showFolders = false
                deliver(listOf(folder))
            } else {
                Toast.makeText(context, invalidFolder, Toast.LENGTH_LONG).show()
            }
        }

    if (showFolders) {
        val folders by produceState<List<String>?>(null, context, canReadAudio) {
            value = if (canReadAudio) withContext(Dispatchers.IO) { readIndexedMusicFolders(context) } else emptyList()
        }
        var selected by remember { mutableStateOf(emptySet<String>()) }
        AlertDialog(
            onDismissRequest = { showFolders = false },
            title = { Text(stringResource(Res.string.local_music_folder_picker_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        try {
                            launcher.launch(null)
                        } catch (_: ActivityNotFoundException) {
                            Toast.makeText(context, unavailable, Toast.LENGTH_LONG).show()
                        }
                    }) {
                        Text(stringResource(Res.string.local_music_browse_storage))
                    }
                    Text(
                        stringResource(Res.string.local_music_indexed_folders),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    val options = folders
                    when {
                        !canReadAudio -> Text(stringResource(Res.string.local_music_permission_required))
                        options == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                        options.isEmpty() -> Text(stringResource(Res.string.local_music_picker_empty))
                        else -> LazyColumn(Modifier.fillMaxWidth().heightIn(max = 300.dp)) {
                            items(options, key = { it }) { option ->
                                val checked = option in selected
                                Row(
                                    Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(
                                        value = checked,
                                        role = Role.Checkbox,
                                        onValueChange = { next -> selected = if (next) selected + option else selected - option },
                                    ),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Checkbox(checked = checked, onCheckedChange = null)
                                    Text(deviceMusicFolderLabel(option, primaryStorageLabel), modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = selected.isNotEmpty(),
                    onClick = {
                        deliver(folders.orEmpty().filter { it in selected })
                        showFolders = false
                    },
                ) {
                    Text(stringResource(Res.string.local_music_add_selected_folders))
                }
            },
            dismissButton = {
                TextButton(onClick = { showFolders = false }) { Text(stringResource(Res.string.cancel)) }
            },
        )
    }
    return { showFolders = true }
}

internal fun deviceMusicFolderKey(documentId: String): String? {
    val delimiter = documentId.indexOf(':')
    if (delimiter <= 0) return null
    val volume = documentId.substring(0, delimiter).lowercase(Locale.ROOT)
    if (volume.any { !it.isLetterOrDigit() && it != '-' && it != '_' }) return null
    val components = documentId.substring(delimiter + 1).split('/').filter(String::isNotEmpty)
    if (components.any { part -> part == "." || part == ".." || part.any { it.isISOControl() || it == '\\' } }) return null
    val keyVolume = if (volume == "external_primary") PRIMARY_VOLUME else volume
    return "$keyVolume:${components.joinToString("/")}"
}

internal fun deviceMusicFolderLabel(
    key: String,
    primaryStorageLabel: String,
): String {
    val canonical = deviceMusicFolderKey(key) ?: return key
    val volume = canonical.substringBefore(':')
    val path = canonical.substringAfter(':')
    val label = if (volume == PRIMARY_VOLUME) primaryStorageLabel else volume.uppercase(Locale.ROOT)
    return if (path.isEmpty()) label else "$label / $path"
}

private fun readIndexedMusicFolders(context: Context): List<String> {
    val folders = sortedSetOf<String>()
    fun collectAncestors(key: String) {
        val volume = key.substringBefore(':')
        var relative = key.substringAfter(':')
        folders += "$volume:"
        while (relative.isNotEmpty()) {
            folders += "$volume:$relative"
            relative = relative.substringBeforeLast('/', "")
        }
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val resolver = context.contentResolver
        for (volume in runCatching { MediaStore.getExternalVolumeNames(context) }.getOrDefault(emptySet())) {
            runCatching {
                resolver.query(
                    MediaStore.Audio.Media.getContentUri(volume),
                    arrayOf(MediaStore.MediaColumns.RELATIVE_PATH),
                    null,
                    null,
                    null,
                )?.use { cursor ->
                    while (cursor.moveToNext()) {
                        val path = cursor.getString(0).orEmpty()
                        deviceMusicFolderKey("$volume:$path")?.let(::collectAncestors)
                    }
                }
            }
        }
    } else {
        @Suppress("DEPRECATION")
        val root = Environment.getExternalStorageDirectory().absolutePath.trimEnd('/')
        @Suppress("DEPRECATION")
        val column = MediaStore.MediaColumns.DATA
        runCatching {
            context.contentResolver.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, arrayOf(column), null, null, null)
                ?.use { cursor ->
                    while (cursor.moveToNext()) {
                        val folder = cursor.getString(0)?.let { File(it).parent } ?: continue
                        val key =
                            when {
                                folder == root -> "$PRIMARY_VOLUME:"
                                folder.startsWith("$root/") -> "$PRIMARY_VOLUME:${folder.removePrefix("$root/")}"
                                folder.startsWith("/storage/") -> folder.removePrefix("/storage/").replaceFirst('/', ':')
                                else -> null
                            }
                        key?.let(::deviceMusicFolderKey)?.let(::collectAncestors)
                    }
                }
        }
    }
    return folders.toList()
}
