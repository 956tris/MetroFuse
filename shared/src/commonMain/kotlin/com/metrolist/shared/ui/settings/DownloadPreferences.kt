package com.metrolist.shared.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.metrolist.shared.generated.resources.*
import com.metrolist.shared.settings.Settings
import org.jetbrains.compose.resources.stringResource

@Composable
fun DownloadPreferences(android: Boolean, verify: suspend () -> Pair<Int, Int>) {
    val prefs = Settings.shared
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        val scope = rememberCoroutineScope()
        var checking by remember { mutableStateOf(false) }
        var failed by remember { mutableStateOf(false) }
        var result by remember { mutableStateOf<Pair<Int, Int>?>(null) }
        TextButton(
            enabled = !checking && !prefs.offlineMode,
            onClick = {
                checking = true
                result = null
                failed = false
                scope.launch {
                    try {
                        result = verify()
                    } catch (cancel: kotlinx.coroutines.CancellationException) {
                        throw cancel
                    } catch (_: Exception) {
                        failed = true
                    } finally {
                        checking = false
                    }
                }
            },
        ) { Text(stringResource(if (checking) Res.string.download_verifying else Res.string.download_verify_repair)) }
        if (failed) Text(stringResource(Res.string.download_verify_error))
        result?.let { Text(stringResource(Res.string.download_verification_result, it.first, it.second)) }
        Toggle(stringResource(Res.string.force_offline_mode), prefs.offlineMode) { prefs.offlineMode = it }
        Choice(stringResource(Res.string.download_quality_setting), prefs.downloadAudioQuality,
            listOf("AUTO", "LOW", "HIGH", "MP4"), { it }) { prefs.downloadAudioQuality = it }
        Choice(stringResource(Res.string.download_parallelism), prefs.downloadConcurrency,
            (1..4).toList(), { it.toString() }) { prefs.downloadConcurrency = it }
        Choice(stringResource(Res.string.download_episode_count), prefs.downloadLatestEpisodes,
            listOf(1, 3, 5, 10, 20, 50, 100), { it.toString() }) { prefs.downloadLatestEpisodes = it }
        val unlimited = stringResource(Res.string.unlimited)
        Choice(stringResource(Res.string.download_storage_budget), prefs.maxDownloadStorageGb,
            listOf(0, 1, 2, 5, 10, 20, 50, 100), { if (it == 0) unlimited else "$it GB" }) { prefs.maxDownloadStorageGb = it }
        val off = stringResource(Res.string.smart_mix_disabled)
        Choice(stringResource(Res.string.smart_mix_limit), prefs.smartMixGb,
            listOf(0, 1, 2, 5, 10), { if (it == 0) off else "$it GB" }) { prefs.smartMixGb = it }
        if (android) {
            Toggle(stringResource(Res.string.download_wifi_only), prefs.downloadWifiOnly) { prefs.downloadWifiOnly = it }
            Toggle(stringResource(Res.string.download_metered), prefs.downloadPauseMetered) { prefs.downloadPauseMetered = it }
            Toggle(stringResource(Res.string.download_battery), prefs.downloadPauseLowBattery) { prefs.downloadPauseLowBattery = it }
            Toggle(stringResource(Res.string.download_resume_network), prefs.downloadAutoResume) { prefs.downloadAutoResume = it }
            Choice(stringResource(Res.string.download_free_space), prefs.downloadReserveMb,
                listOf(128, 256, 512, 1024, 2048), { "$it MB" }) { prefs.downloadReserveMb = it }
        }
    }
}

@Composable
private fun Toggle(label: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(checked, role = Role.Switch, onValueChange = change),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Switch(checked, onCheckedChange = null)
    }
}

@Composable
private fun <T> Choice(label: String, value: T, options: List<T>, format: (T) -> String, change: (T) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Column {
            TextButton(onClick = { expanded = true }) { Text(format(value)) }
            DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                options.forEach { item ->
                    DropdownMenuItem(
                        text = { Text(format(item)) },
                        onClick = { expanded = false; change(item) },
                    )
                }
            }
        }
    }
}
