@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package com.metrolist.android.ui.screens.settings

import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.plugins_import
import com.metrolist.shared.generated.resources.plugins_import_filename_error
import com.metrolist.shared.generated.resources.plugins_import_open_error
import com.metrolist.shared.generated.resources.plugins_title
import com.metrolist.shared.plugins.MetroFuseHost
import com.metrolist.shared.plugins.PluginManagerScreen
import com.metrolist.shared.ui.icons.MetrolistIcons
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource

@Composable
fun PluginsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val resolver = context.contentResolver
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    var importError by remember { mutableStateOf<String?>(null) }
    var importInProgress by remember { mutableStateOf(false) }
    DisposableEffect(lifecycleOwner) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    scope.launch { MetroFuseHost.refreshExternalPlugins() }
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val filenameError = stringResource(Res.string.plugins_import_filename_error)
    val openError = stringResource(Res.string.plugins_import_open_error)
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                scope.launch {
                    importError = null
                    importInProgress = true
                    try {
                        withContext(Dispatchers.IO) {
                            val name =
                                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                                    if (it.moveToFirst()) it.getString(0) else null
                                }
                            require(!name.isNullOrBlank()) { filenameError }
                            val runtime = MetroFuseHost.runtime
                            runtime.initialize()
                            requireNotNull(resolver.openInputStream(uri)) { openError }.use { runtime.installOrUpdate(it, name) }
                        }
                    } catch (
                        cancelled: CancellationException,
                    ) {
                        throw cancelled
                    } catch (
                        failure: Exception,
                    ) {
                        importError = failure.message ?: failure.toString()
                    } finally {
                        importInProgress = false
                    }
                }
            }
        }
    val launchImport = { picker.launch(arrayOf("*/*")) }
    SettingsSubScreen(
        title = stringResource(Res.string.plugins_title),
        onNavigateBack = onBack,
        contentScrollable = false,
        contentVerticalPadding = 0.dp,
        actions = {
            IconButton(
                onClick = launchImport,
                enabled = !importInProgress,
                shapes = IconButtonDefaults.shapes(),
            ) {
                Icon(
                    imageVector = MetrolistIcons.Filled.Add,
                    contentDescription = stringResource(Res.string.plugins_import),
                )
            }
        },
    ) {
        PluginManagerScreen(
            onImport = launchImport,
            importError = importError,
            importInProgress = importInProgress,
            onDismissImportError = { importError = null },
            onUninstallExternalPackage = { packageName ->
                context.startActivity(
                    Intent(Intent.ACTION_DELETE, Uri.parse("package:$packageName"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            },
            modifier = Modifier.fillMaxSize(),
        )
    }
}
