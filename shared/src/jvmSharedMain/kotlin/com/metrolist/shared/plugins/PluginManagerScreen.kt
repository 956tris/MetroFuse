@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)
@file:Suppress("ktlint:standard:no-wildcard-imports")

package com.metrolist.shared.plugins

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import androidx.compose.ui.zIndex
import coil3.compose.AsyncImage
import com.metrolist.shared.generated.resources.*
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.ui.components.AlertDialog
import com.metrolist.shared.ui.components.ExpressiveFilterChip
import com.metrolist.shared.ui.components.ExpressiveSwitch
import com.metrolist.shared.ui.components.focusOutline
import com.metrolist.shared.ui.haptics.HapticEvent
import com.metrolist.shared.ui.haptics.rememberMetrolistHaptics
import com.metrolist.shared.ui.icons.MetrolistIcons
import com.metrolist.shared.ui.menu.ExpressiveSelectionMenu
import com.metrolist.shared.ui.menu.trackPressPosition
import com.metrolist.shared.ui.settings.LocalSettingsPageBottomPadding
import com.metrolist.shared.ui.settings.SettingsNavigationRow
import com.metrolist.shared.ui.settings.settingsRowContainerColor
import com.metrolist.shared.ui.utils.segmentedGroupShape
import dev.metrofuse.api.Layer
import dev.metrofuse.api.PluginSettings
import dev.metrofuse.api.SearchRequest
import dev.metrofuse.api.SettingDefinition
import dev.metrofuse.api.SettingType
import dev.metrofuse.api.Track
import dev.metrofuse.api.UiContribution
import dev.metrofuse.runtime.LifecyclePhase
import dev.metrofuse.runtime.PluginStatus
import dev.metrofuse.runtime.ProviderEntry
import dev.metrofuse.runtime.Runtime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import java.io.File

@Composable
fun PluginManagerScreen(
    onImport: () -> Unit,
    importError: String? = null,
    importInProgress: Boolean = false,
    onDismissImportError: () -> Unit = {},
    onUninstallExternalPackage: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val runtime = MetroFuseHost.runtime
    val plugins by runtime.plugins.collectAsState()
    val registry by runtime.registry.state.collectAsState()
    val recovery by runtime.recovery.collectAsState()
    val safeMode by runtime.uiSafeMode.collectAsState()
    val replacements = remember(registry) { registry.ui.filter { it.point == "ui.app" && it.layer == Layer.REPLACE } }
    val contributionsByOwner = remember(registry) { registry.ui.groupBy { it.owner } }
    val scope = rememberCoroutineScope()
    val hapticManager = rememberMetrolistHaptics()
    var operationInProgress by remember { mutableStateOf(false) }
    val busy = operationInProgress || importInProgress
    val pluginsById = remember(plugins) { plugins.associateBy { it.manifest.id } }
    val orderedPlugins =
        remember(registry, pluginsById) {
            runtime.registry.order("plugins", pluginsById.keys).mapNotNull(pluginsById::get)
        }
    val pluginIds = remember(orderedPlugins) { orderedPlugins.map { it.manifest.id } }
    val activePluginCount = remember(plugins) { plugins.count { it.phase == LifecyclePhase.ACTIVE } }
    val providerGroups: List<Triple<String, StringResource, List<ProviderEntry<*>>>> =
        remember(runtime, registry, pluginsById) {
            listOf(
                Triple("audio.resolve", Res.string.plugins_provider_audio, runtime.registry.audioSources().filter { it.owner != "builtin" }),
                Triple("metadata.resolve", Res.string.plugins_provider_metadata, runtime.registry.metadataSources()),
                Triple("lyrics.resolve", Res.string.plugins_provider_lyrics, runtime.registry.lyricsProviders()),
                Triple("search.resolve", Res.string.plugins_provider_search, runtime.registry.searchProviders()),
            ).filter { it.third.isNotEmpty() }
        }
    var section by rememberSaveable { mutableStateOf(0) }
    val installedListState = rememberLazyListState()
    val marketplaceListState = rememberLazyListState()
    val orderListState = rememberLazyListState()
    val advancedListState = rememberLazyListState()

    fun moveOrder(
        point: String?,
        ids: List<String>,
        from: Int,
        to: Int,
    ) {
        if (busy || from == to || from !in ids.indices || to !in ids.indices) return
        orderListState.requestScrollToItem(
            orderListState.firstVisibleItemIndex,
            orderListState.firstVisibleItemScrollOffset,
        )
        runtime.registry.reorderVisible(point, ids.toMutableList().apply { add(to, removeAt(from)) })
    }
    val currentPluginIds by rememberUpdatedState(pluginIds)
    val currentProviderGroups by rememberUpdatedState(providerGroups)
    val reorderState =
        rememberReorderableLazyListState(orderListState) { from, to ->
            val fromKey = from.key as? String ?: return@rememberReorderableLazyListState
            val toKey = to.key as? String ?: return@rememberReorderableLazyListState
            if (fromKey.startsWith("plugin:") && toKey.startsWith("plugin:")) {
                val ids = currentPluginIds
                val fromIdx = ids.indexOf(fromKey.removePrefix("plugin:"))
                val toIdx = ids.indexOf(toKey.removePrefix("plugin:"))
                if (fromIdx != -1 && toIdx != -1 && fromIdx != toIdx) {
                    hapticManager.perform(HapticEvent.DRAG_SNAP)
                    moveOrder(null, ids, fromIdx, toIdx)
                }
            } else {
                currentProviderGroups.forEach { (point, _, entries) ->
                    val order = entries.map { it.id }
                    val keys = order.map { "$point:$it" }
                    val fromIdx = keys.indexOf(fromKey)
                    val toIdx = keys.indexOf(toKey)
                    if (fromIdx != -1 && toIdx != -1 && fromIdx != toIdx) {
                        hapticManager.perform(HapticEvent.DRAG_SNAP)
                        moveOrder(point, order, fromIdx, toIdx)
                    }
                }
            }
        }
    var error by remember { mutableStateOf<String?>(null) }
    var advancedSection by rememberSaveable { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var searchResults by remember { mutableStateOf<List<Track>>(emptyList()) }
    var searchAttempted by remember { mutableStateOf(false) }
    val marketplace =
        remember(runtime.platform) {
            PluginMarketplaceState(Settings.shared.pluginMarketplaceUrl, runtime.platform)
        }

    fun operation(block: suspend () -> Unit) {
        if (busy) return
        operationInProgress = true
        error = null
        scope.launch {
            try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = failure.message ?: failure.toString()
            } finally {
                operationInProgress = false
            }
        }
    }
    LaunchedEffect(runtime) {
        runtime.initialize()
        runtime.refreshExternalPlugins()
    }
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 840.dp).fillMaxSize()) {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val sections =
                    listOf(
                        Res.string.plugins_installed,
                        Res.string.plugins_marketplace,
                        Res.string.plugin_order_title,
                        Res.string.plugins_advanced,
                    )
                sections.forEachIndexed { index, label ->
                    ExpressiveFilterChip(selected = section == index, onClick = { section = index }, label = { Text(stringResource(label)) })
                }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            LazyColumn(
                state =
                    when (section) {
                        0 -> installedListState
                        1 -> marketplaceListState
                        2 -> orderListState
                        else -> advancedListState
                    },
                modifier = Modifier.fillMaxSize(),
                contentPadding =
                    PaddingValues(
                        start = 16.dp,
                        end = 16.dp,
                        top = 8.dp,
                        bottom = 24.dp + LocalSettingsPageBottomPadding.current,
                    ),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                (error ?: importError)?.let { message ->
                    item(key = "plugin-error-notice") {
                        PluginNotice(
                            message = message,
                            isError = true,
                            onDismiss = {
                                if (error != null) error = null else onDismissImportError()
                            },
                        )
                        Spacer(Modifier.height(8.dp))
                    }
                }
                if (recovery) {
                    item(key = "plugin-recovery-notice") {
                        PluginNotice(stringResource(Res.string.plugins_recovery), isError = true)
                        Spacer(Modifier.height(8.dp))
                    }
                }
                when (section) {
                    0 -> {
                        if (safeMode || replacements.isNotEmpty()) {
                            item(key = "app-interface-header") {
                                PluginSectionHeader(stringResource(Res.string.plugins_app_interface))
                            }
                            item(key = "app-interface-safe-mode") {
                                val rowCount = 1 + if (replacements.size > 1) replacements.size else 0
                                val shape = segmentedGroupShape(isFirst = true, isLast = rowCount == 1, pressed = false)
                                Surface(
                                    shape = shape,
                                    color = MaterialTheme.colorScheme.settingsRowContainerColor(),
                                ) {
                                    Row(
                                        modifier =
                                            Modifier
                                                .fillMaxWidth()
                                                .clickable(enabled = !busy) {
                                                    operation { runtime.setUiSafeMode(!safeMode) }
                                                }.padding(horizontal = 16.dp, vertical = 14.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Text(
                                                text = stringResource(Res.string.plugins_enable_custom_ui),
                                                style = MaterialTheme.typography.bodyLarge,
                                            )
                                            if (replacements.size > 1) {
                                                Text(
                                                    text = stringResource(Res.string.plugins_ui_conflict),
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                        }
                                        ExpressiveSwitch(
                                            checked = !safeMode,
                                            onCheckedChange = { enabled ->
                                                operation { runtime.setUiSafeMode(!enabled) }
                                            },
                                            enabled = !busy,
                                        )
                                    }
                                }
                            }
                            if (replacements.size > 1) {
                                val selectedOwner = registry.selections["ui.app"] ?: replacements.firstOrNull()?.owner
                                itemsIndexed(replacements, key = { _, candidate -> "ui-candidate:${candidate.owner}" }) { index, candidate ->
                                    val name = pluginsById[candidate.owner]?.manifest?.name ?: candidate.owner
                                    val selected = !safeMode && candidate.owner == selectedOwner
                                    val shape = segmentedGroupShape(isFirst = false, isLast = index == replacements.lastIndex, pressed = selected)
                                    Surface(
                                        shape = shape,
                                        color =
                                            if (selected) {
                                                MaterialTheme.colorScheme.secondaryContainer
                                            } else {
                                                MaterialTheme.colorScheme.settingsRowContainerColor()
                                            },
                                    ) {
                                        Row(
                                            modifier =
                                                Modifier
                                                    .fillMaxWidth()
                                                    .clickable(enabled = !busy && !recovery) {
                                                        operation {
                                                            runtime.registry.select("ui.app", candidate.owner)
                                                            runtime.setUiSafeMode(false)
                                                        }
                                                    }.padding(horizontal = 16.dp, vertical = 14.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        ) {
                                            Text(
                                                text = name,
                                                style = MaterialTheme.typography.bodyLarge,
                                                fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                                                modifier = Modifier.weight(1f),
                                            )
                                            if (selected) {
                                                Icon(
                                                    imageVector = MetrolistIcons.Filled.Check,
                                                    contentDescription = null,
                                                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                                    modifier = Modifier.size(20.dp),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            item(key = "app-interface-spacer") {
                                Spacer(Modifier.height(12.dp))
                            }
                        }

                        if (plugins.isNotEmpty()) {
                            item(key = "plugin-import-row") {
                                PluginImportRow(onImport = onImport, enabled = !busy)
                            }
                            item(key = "your-plugins-header") {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = stringResource(Res.string.plugins_your_plugins),
                                        modifier = Modifier.semantics { heading() },
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium),
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                    Surface(
                                        shape = RoundedCornerShape(100.dp),
                                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    ) {
                                        Text(
                                            text = stringResource(Res.string.plugins_installed_summary, activePluginCount, plugins.size),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                        )
                                    }
                                }
                            }
                            itemsIndexed(orderedPlugins, key = { _, it -> it.manifest.id }) { index, plugin ->
                                InstalledPluginCard(
                                    runtime = runtime,
                                    plugin = plugin,
                                    contributions = contributionsByOwner[plugin.manifest.id].orEmpty(),
                                    first = index == 0,
                                    last = index == orderedPlugins.lastIndex,
                                    busy = busy,
                                    onUninstallExternalPackage = onUninstallExternalPackage,
                                    operation = ::operation,
                                )
                            }
                        } else {
                            item(key = "plugins-empty-state") {
                                PluginEmptyStateCard(
                                    onImport = onImport,
                                    onBrowseMarketplace = { section = 1 },
                                    enabled = !busy,
                                )
                            }
                        }

                        item(key = "plugins-trust-footer") {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(top = 14.dp, start = 4.dp, end = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.Top,
                            ) {
                                Icon(
                                    imageVector = MetrolistIcons.Outlined.Info,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(top = 1.dp).size(16.dp),
                                )
                                Text(
                                    text = stringResource(Res.string.plugins_trust),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }

                    1 -> {
                        pluginMarketplace(marketplace, runtime, plugins, busy, ::operation)
                    }

                    2 -> {
                        item(key = "plugin-order-heading") {
                            PluginOrderHeading(
                                title = stringResource(Res.string.plugins_your_plugins),
                                description = stringResource(Res.string.plugin_order_summary),
                            )
                        }
                        if (orderedPlugins.isEmpty()) {
                            item(key = "plugin-order-empty") { PluginNotice(stringResource(Res.string.plugins_empty_title)) }
                        }
                        itemsIndexed(orderedPlugins, key = { _, it -> "plugin:${it.manifest.id}" }) { index, plugin ->
                            val canDrag = !busy && pluginIds.size > 1
                            ReorderableItem(reorderState, key = "plugin:${plugin.manifest.id}", enabled = canDrag) { dragging ->
                                val rowDragModifier =
                                    if (canDrag) {
                                        Modifier.longPressDraggableHandle(
                                            onDragStarted = { hapticManager.perform(HapticEvent.DRAG_START) },
                                        )
                                    } else {
                                        Modifier
                                    }
                                val handleDragModifier =
                                    if (canDrag) {
                                        Modifier.draggableHandle(
                                            onDragStarted = { hapticManager.perform(HapticEvent.DRAG_START) },
                                        )
                                    } else {
                                        Modifier
                                    }
                                PluginOrderRow(
                                    title = plugin.manifest.name,
                                    detail = null,
                                    index = index,
                                    count = pluginIds.size,
                                    dragging = dragging,
                                    modifier = rowDragModifier,
                                ) {
                                    PluginOrderHandle(
                                        name = plugin.manifest.name,
                                        index = index,
                                        count = pluginIds.size,
                                        enabled = !busy,
                                        dragging = dragging,
                                        modifier = handleDragModifier,
                                    ) { target -> moveOrder(null, pluginIds, index, target) }
                                }
                            }
                        }
                        item(key = "provider-order-heading") {
                            PluginOrderHeading(
                                title = stringResource(Res.string.plugins_providers),
                                description = stringResource(Res.string.plugin_order_provider_summary),
                            )
                        }
                        if (providerGroups.isEmpty()) {
                            item(key = "provider-order-empty") { PluginNotice(stringResource(Res.string.plugins_no_providers)) }
                        }
                        providerGroups.forEach { (point, label, entries) ->
                            item(key = "heading:$point") {
                                PluginSectionHeader(stringResource(label), modifier = Modifier.padding(top = 12.dp, bottom = 6.dp))
                            }
                            val ids = entries.map { it.id }
                            itemsIndexed(entries, key = { _, it -> "$point:${it.id}" }) { index, provider ->
                                val name = pluginsById[provider.owner]?.manifest?.name ?: provider.id
                                val detail = provider.id.takeUnless { it == name }
                                val canDrag = !busy && ids.size > 1
                                ReorderableItem(reorderState, key = "$point:${provider.id}", enabled = canDrag) { dragging ->
                                    val rowDragModifier =
                                        if (canDrag) {
                                            Modifier.longPressDraggableHandle(
                                                onDragStarted = { hapticManager.perform(HapticEvent.DRAG_START) },
                                            )
                                        } else {
                                            Modifier
                                        }
                                    val handleDragModifier =
                                        if (canDrag) {
                                            Modifier.draggableHandle(
                                                onDragStarted = { hapticManager.perform(HapticEvent.DRAG_START) },
                                            )
                                        } else {
                                            Modifier
                                        }
                                    PluginOrderRow(
                                        title = name,
                                        detail = detail,
                                        index = index,
                                        count = ids.size,
                                        dragging = dragging,
                                        modifier = rowDragModifier,
                                    ) {
                                        PluginOrderHandle(
                                            name = name,
                                            index = index,
                                            count = ids.size,
                                            enabled = !busy,
                                            dragging = dragging,
                                            modifier = handleDragModifier,
                                        ) { target ->
                                            moveOrder(point, ids, index, target)
                                        }
                                    }
                                }
                            }
                        }
                    }

                    else -> {
                        item(key = "advanced-summary") {
                            Text(
                                text = stringResource(Res.string.plugins_advanced_summary),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
                            )
                        }
                        item(key = "advanced-nav-group") {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                listOf(
                                    Triple("search", Res.string.plugins_search, MetrolistIcons.Outlined.Search),
                                    Triple("diagnostics", Res.string.plugins_diagnostics, MetrolistIcons.Outlined.Info),
                                ).forEachIndexed { index, (id, label, icon) ->
                                    val expanded = advancedSection == id
                                    SettingsNavigationRow(
                                        title = stringResource(label),
                                        icon = icon,
                                        first = index == 0,
                                        last = index == 1,
                                        onClick = { advancedSection = if (expanded) null else id },
                                        trailingContent = {
                                            Icon(
                                                if (expanded) {
                                                    MetrolistIcons.Outlined.KeyboardArrowUp
                                                } else {
                                                    MetrolistIcons.Outlined.KeyboardArrowDown
                                                },
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        },
                                    )
                                }
                            }
                        }
                        when (advancedSection) {
                            "search" -> {
                                item(key = "advanced-search-spacer") { Spacer(Modifier.height(12.dp)) }
                                item(key = "advanced-search-box") {
                                    Surface(
                                        shape = RoundedCornerShape(20.dp),
                                        color = MaterialTheme.colorScheme.settingsRowContainerColor(),
                                    ) {
                                        Column(
                                            Modifier.fillMaxWidth().padding(16.dp),
                                            verticalArrangement = Arrangement.spacedBy(12.dp),
                                        ) {
                                            OutlinedTextField(
                                                value = query,
                                                onValueChange = { query = it },
                                                label = { Text(stringResource(Res.string.plugins_query)) },
                                                leadingIcon = { Icon(MetrolistIcons.Outlined.Search, null) },
                                                trailingIcon =
                                                    if (query.isNotEmpty()) {
                                                        {
                                                            IconButton(onClick = { query = "" }) {
                                                                Icon(MetrolistIcons.Filled.Clear, stringResource(Res.string.clear))
                                                            }
                                                        }
                                                    } else {
                                                        null
                                                    },
                                                singleLine = true,
                                                shape = RoundedCornerShape(14.dp),
                                                modifier = Modifier.fillMaxWidth(),
                                            )
                                            Button(
                                                enabled = !busy && query.isNotBlank(),
                                                shapes = ButtonDefaults.shapes(),
                                                onClick = {
                                                    operation {
                                                        searchAttempted = true
                                                        searchResults = runtime.pipelines.search(SearchRequest(query)).tracks
                                                    }
                                                },
                                            ) {
                                                Icon(MetrolistIcons.Outlined.Search, null, Modifier.size(18.dp))
                                                Text(stringResource(Res.string.search), Modifier.padding(start = 8.dp))
                                            }
                                        }
                                    }
                                }
                                if (searchResults.isNotEmpty()) {
                                    item(key = "advanced-search-results-spacer") { Spacer(Modifier.height(8.dp)) }
                                    itemsIndexed(searchResults, key = { _, it -> "adv-track:${it.id}" }) { index, track ->
                                        Surface(
                                            shape = segmentedGroupShape(index == 0, index == searchResults.lastIndex, false),
                                            color = MaterialTheme.colorScheme.settingsRowContainerColor(),
                                        ) {
                                            Row(
                                                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                            ) {
                                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                                    Text(
                                                        text = track.title,
                                                        style = MaterialTheme.typography.bodyLarge,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                    Text(
                                                        text = track.artist,
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                }
                                                FilledTonalButton(
                                                    onClick = { operation { MetroFuseHost.playTrack(track) } },
                                                    enabled = !busy,
                                                    shapes = ButtonDefaults.shapes(),
                                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                                ) {
                                                    Icon(MetrolistIcons.Filled.PlayArrow, null, Modifier.size(18.dp))
                                                    Text(stringResource(Res.string.plugins_play), Modifier.padding(start = 4.dp))
                                                }
                                            }
                                        }
                                    }
                                } else if (searchAttempted && !busy) {
                                    item(key = "advanced-search-empty") {
                                        Spacer(Modifier.height(8.dp))
                                        PluginNotice(stringResource(Res.string.search_no_results))
                                    }
                                }
                            }

                            "diagnostics" -> {
                                item(key = "advanced-diagnostics") {
                                    Spacer(Modifier.height(12.dp))
                                    PluginDiagnosticsSection(runtime)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PluginDiagnosticsSection(runtime: Runtime) {
    val logs by runtime.logs.collectAsState()
    if (logs.isEmpty()) {
        PluginNotice(stringResource(Res.string.plugins_no_diagnostics))
        return
    }
    val recent = remember(logs) { logs.takeLast(50) }
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            recent.forEachIndexed { index, line ->
                Text(
                    text = line,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (index < recent.lastIndex) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                }
            }
        }
    }
}

@Composable
internal fun PluginSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = title,
        modifier = modifier.padding(top = 8.dp, bottom = 8.dp).semantics { heading() },
        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium),
        color = MaterialTheme.colorScheme.primary,
    )
}

@Composable
private fun PluginImportRow(
    onImport: () -> Unit,
    enabled: Boolean,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val shape = segmentedGroupShape(isFirst = true, isLast = true, pressed = pressed)
    val background by animateColorAsState(
        targetValue = MaterialTheme.colorScheme.settingsRowContainerColor(pressed),
        label = "pluginImportRow",
    )
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(background)
                .focusOutline(shape)
                .clickable(
                    interactionSource = interactionSource,
                    indication = ripple(),
                    enabled = enabled,
                    role = Role.Button,
                    onClick = onImport,
                ).padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier.size(40.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = MetrolistIcons.Filled.Add,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = stringResource(Res.string.plugins_import_title),
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
            )
            Text(
                text = stringResource(Res.string.plugins_import_summary),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(
            imageVector = MetrolistIcons.Outlined.ChevronRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PluginEmptyStateCard(
    onImport: () -> Unit,
    onBrowseMarketplace: () -> Unit,
    enabled: Boolean,
) {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.settingsRowContainerColor(),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.size(56.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = MetrolistIcons.Outlined.Extension,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(28.dp),
                    )
                }
            }
            Text(
                text = stringResource(Res.string.plugins_empty_title),
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                textAlign = TextAlign.Center,
            )
            Text(
                text = stringResource(Res.string.plugins_empty_summary),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(onClick = onImport, enabled = enabled, shapes = ButtonDefaults.shapes()) {
                    Icon(MetrolistIcons.Filled.Add, null, Modifier.size(18.dp))
                    Text(stringResource(Res.string.plugins_import), Modifier.padding(start = 6.dp))
                }
                FilledTonalButton(onClick = onBrowseMarketplace, enabled = enabled, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(Res.string.plugins_marketplace))
                }
            }
        }
    }
}

@Composable
private fun PluginOrderHeading(
    title: String,
    description: String? = null,
) {
    Column(
        Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = title,
            modifier = Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium),
            color = MaterialTheme.colorScheme.primary,
        )
        description?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun PluginOrderRow(
    title: String,
    detail: String?,
    index: Int,
    count: Int,
    dragging: Boolean,
    modifier: Modifier = Modifier,
    handle: @Composable () -> Unit,
) {
    val isTop = index == 0
    val containerColor by animateColorAsState(
        if (dragging) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.settingsRowContainerColor(),
    )
    val elevation by animateDpAsState(if (dragging) 8.dp else 0.dp)
    Surface(
        modifier = modifier.zIndex(if (dragging) 1f else 0f),
        shape = segmentedGroupShape(index == 0, index == count - 1, dragging),
        color = containerColor,
        shadowElevation = elevation,
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 16.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (count > 1) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (isTop) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest,
                ) {
                    Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) {
                        Text(
                            text = (index + 1).toString(),
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = if (isTop) FontWeight.Bold else FontWeight.Medium),
                            color = if (isTop) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = if (isTop) FontWeight.Medium else FontWeight.Normal),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                detail?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (count > 1) handle()
        }
    }
}

@Composable
internal fun PluginNotice(
    message: String,
    isError: Boolean = false,
    onDismiss: (() -> Unit)? = null,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = if (isError) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = if (isError) MetrolistIcons.Filled.Error else MetrolistIcons.Outlined.Info,
                contentDescription = null,
                tint = if (isError) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = if (isError) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            onDismiss?.let { dismiss ->
                IconButton(onClick = dismiss, modifier = Modifier.size(28.dp)) {
                    Icon(
                        imageVector = MetrolistIcons.Filled.Close,
                        contentDescription = stringResource(Res.string.close),
                        tint = if (isError) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InstalledPluginCard(
    runtime: Runtime,
    plugin: PluginStatus,
    contributions: List<UiContribution>,
    first: Boolean,
    last: Boolean,
    busy: Boolean,
    onUninstallExternalPackage: ((String) -> Unit)? = null,
    operation: (suspend () -> Unit) -> Unit,
) {
    val manifest = plugin.manifest
    var menuOpen by remember(manifest.id) { mutableStateOf(false) }
    var showDetails by rememberSaveable(manifest.id) { mutableStateOf(false) }
    var showSettings by rememberSaveable(manifest.id) { mutableStateOf(false) }
    var confirmUninstall by remember(manifest.id) { mutableStateOf(false) }
    val settingsContributions =
        remember(contributions) {
            contributions.filter {
                (it.point.startsWith("settings.") || it.point.endsWith(".settings")) && it.point != "ui.settings"
            }
        }
    val screenContributions =
        remember(contributions) {
            contributions.filter { it.point.startsWith(PLUGIN_SCREEN_POINT_PREFIX) }.distinctBy { it.point }
        }
    val iconFile =
        remember(plugin.directory, manifest.icon) {
            manifest.icon?.let { File(plugin.directory, it) }?.takeIf {
                it.canonicalPath.startsWith(plugin.directory.canonicalPath + File.separator) && it.isFile
            }
        }
    val enabled = plugin.phase == LifecyclePhase.ACTIVE
    val toggleLabel = stringResource(if (enabled) Res.string.plugins_disable else Res.string.plugins_enable)
    val configurable = manifest.settings.isNotEmpty() || settingsContributions.isNotEmpty()
    val shape = segmentedGroupShape(isFirst = first, isLast = last, pressed = showSettings || showDetails)
    val statusDotColor =
        when (plugin.phase) {
            LifecyclePhase.ACTIVE -> MaterialTheme.colorScheme.primary
            LifecyclePhase.FAILED -> MaterialTheme.colorScheme.error
            else -> MaterialTheme.colorScheme.outline
        }
    val statusLabel =
        stringResource(
            when (plugin.phase) {
                LifecyclePhase.ACTIVE -> Res.string.plugins_active
                LifecyclePhase.FAILED -> Res.string.plugins_failed
                LifecyclePhase.DISABLED, LifecyclePhase.UNLOADED -> Res.string.plugins_disabled
                LifecyclePhase.LOADING -> Res.string.plugins_loading
                else -> Res.string.plugins_installed
            },
        )
    val runtimeLabel =
        stringResource(
            if (manifest.runtime == "javascript") Res.string.plugins_javascript else Res.string.plugins_native,
        )

    Surface(
        shape = shape,
        color = MaterialTheme.colorScheme.settingsRowContainerColor(),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = if (enabled) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest,
                    modifier = Modifier.size(44.dp),
                ) {
                    if (iconFile == null) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = MetrolistIcons.Outlined.Extension,
                                contentDescription = null,
                                tint =
                                    if (enabled) {
                                        MaterialTheme.colorScheme.onPrimaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    } else {
                        AsyncImage(
                            model = iconFile,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(14.dp)),
                        )
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = manifest.name,
                        style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = stringResource(Res.string.plugins_author_version, manifest.author, manifest.version),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            modifier = Modifier.size(6.dp).clip(CircleShape).background(statusDotColor),
                        )
                        Text(
                            text = statusLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color =
                                when (plugin.phase) {
                                    LifecyclePhase.ACTIVE -> MaterialTheme.colorScheme.primary
                                    LifecyclePhase.FAILED -> MaterialTheme.colorScheme.error
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                },
                        )
                        Text(
                            text = "·",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = runtimeLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (plugin.isSystemInstalledApk) {
                            Text(
                                text = "·",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = stringResource(Res.string.plugins_android_app),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                ExpressiveSwitch(
                    checked = enabled,
                    onCheckedChange = { active ->
                        operation { if (active) runtime.enableOrdered(setOf(manifest.id)) else runtime.disable(manifest.id) }
                    },
                    enabled = !busy && plugin.phase != LifecyclePhase.LOADING,
                    modifier = Modifier.semantics { contentDescription = toggleLabel },
                )
                Box {
                    IconButton(
                        onClick = { menuOpen = true },
                        enabled = !busy,
                        shapes = IconButtonDefaults.shapes(),
                    ) {
                        Icon(MetrolistIcons.Outlined.MoreVert, stringResource(Res.string.plugins_actions))
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(if (showDetails) Res.string.close else Res.string.details)) },
                            leadingIcon = { Icon(MetrolistIcons.Outlined.Info, null, Modifier.size(20.dp)) },
                            onClick = {
                                menuOpen = false
                                showDetails = !showDetails
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(Res.string.plugins_reload)) },
                            leadingIcon = { Icon(MetrolistIcons.Outlined.Refresh, null, Modifier.size(20.dp)) },
                            enabled = enabled,
                            onClick = {
                                menuOpen = false
                                operation { runtime.hotReplace(manifest.id) }
                            },
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    stringResource(Res.string.plugins_uninstall),
                                    color = MaterialTheme.colorScheme.error,
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    MetrolistIcons.Outlined.Delete,
                                    null,
                                    Modifier.size(20.dp),
                                    tint = MaterialTheme.colorScheme.error,
                                )
                            },
                            onClick = {
                                menuOpen = false
                                val externalPackage = plugin.androidPackageName
                                if (externalPackage != null && onUninstallExternalPackage != null) {
                                    operation {
                                        if (enabled) runtime.disable(manifest.id)
                                        onUninstallExternalPackage(externalPackage)
                                    }
                                } else {
                                    confirmUninstall = true
                                }
                            },
                        )
                    }
                }
            }
            if (manifest.description.isNotBlank()) {
                Text(
                    text = manifest.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = if (showDetails) Int.MAX_VALUE else 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (configurable || screenContributions.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (configurable) {
                        FilledTonalButton(
                            onClick = { showSettings = !showSettings },
                            enabled = !busy,
                            shapes = ButtonDefaults.shapes(),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier = Modifier.heightIn(min = 34.dp),
                        ) {
                            Icon(MetrolistIcons.Outlined.Settings, null, Modifier.size(16.dp))
                            Text(stringResource(Res.string.plugins_settings), Modifier.padding(start = 6.dp))
                            Icon(
                                if (showSettings) MetrolistIcons.Outlined.KeyboardArrowUp else MetrolistIcons.Outlined.KeyboardArrowDown,
                                contentDescription = null,
                                modifier = Modifier.padding(start = 4.dp).size(16.dp),
                            )
                        }
                    }
                    screenContributions.forEach { contribution ->
                        val route = PluginScreenRoute(manifest.id, contribution.point)
                        val title = contribution.tree?.props?.get("title") ?: manifest.name
                        FilledTonalButton(
                            onClick = { runtime.host.navigation.navigate(route.toDestination()) },
                            shapes = ButtonDefaults.shapes(),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier = Modifier.heightIn(min = 34.dp),
                        ) {
                            Text(stringResource(Res.string.plugins_open_screen, title))
                            Icon(MetrolistIcons.Outlined.ChevronRight, null, Modifier.padding(start = 2.dp).size(16.dp))
                        }
                    }
                }
            }
            plugin.error?.let { PluginNotice(it, isError = true) }
            AnimatedVisibility(
                visible = showDetails,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(manifest.id, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurface)
                        plugin.androidPackageName?.let { packageName ->
                            Text(
                                text = packageName,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(
                            manifest.platforms.joinToString(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            stringResource(Res.string.plugins_marketplace_compatibility, manifest.api),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        manifest.minimumHostVersion?.let {
                            Text(
                                stringResource(Res.string.plugins_minimum_host_version, it),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (manifest.capabilities.isNotEmpty()) {
                            Text(
                                stringResource(Res.string.plugins_capabilities, manifest.capabilities.joinToString()),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (manifest.dependencies.isNotEmpty()) {
                            Text(
                                stringResource(
                                    Res.string.plugins_dependencies,
                                    manifest.dependencies.entries.sortedBy { it.key }.joinToString { (id, version) ->
                                        "$id $version"
                                    },
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            AnimatedVisibility(
                visible = showSettings && configurable,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    Column(
                        Modifier.fillMaxWidth().padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        PluginDefinedSettings(runtime, manifest.id, manifest.version, manifest.settings, busy, operation)
                        settingsContributions.forEach { PluginContributionContent(it, runtime) }
                    }
                }
            }
        }
    }

    if (confirmUninstall) {
        AlertDialog(
            onDismissRequest = { confirmUninstall = false },
            title = { Text(stringResource(Res.string.plugins_uninstall)) },
            text = { Text(manifest.name) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmUninstall = false
                        operation { runtime.uninstall(manifest.id) }
                    },
                    shapes = ButtonDefaults.shapes(),
                ) {
                    Text(stringResource(Res.string.plugins_uninstall), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { confirmUninstall = false },
                    shapes = ButtonDefaults.shapes(),
                ) {
                    Text(stringResource(Res.string.cancel))
                }
            },
        )
    }
}

@Composable
private fun PluginOrderHandle(
    name: String,
    index: Int,
    count: Int,
    enabled: Boolean,
    dragging: Boolean,
    modifier: Modifier = Modifier,
    onMove: (Int) -> Unit,
) {
    val up = stringResource(Res.string.plugin_order_move_up)
    val down = stringResource(Res.string.plugin_order_move_down)
    val description = stringResource(Res.string.plugin_order_handle, name, index + 1, count)
    Box(
        contentAlignment = Alignment.Center,
        modifier =
            modifier
                .size(48.dp)
                .onPreviewKeyEvent { event ->
                    if (enabled && event.type == KeyEventType.KeyDown && event.isAltPressed) {
                        when {
                            event.key == Key.DirectionUp && index > 0 -> {
                                onMove(index - 1)
                                true
                            }

                            event.key == Key.DirectionDown && index < count - 1 -> {
                                onMove(index + 1)
                                true
                            }

                            else -> {
                                false
                            }
                        }
                    } else {
                        false
                    }
                }.semantics(mergeDescendants = true) {
                    contentDescription = description
                    customActions =
                        if (enabled && count > 1) {
                            buildList {
                                if (index > 0) {
                                    add(
                                        CustomAccessibilityAction(up) {
                                            onMove(index - 1)
                                            true
                                        },
                                    )
                                }
                                if (index < count - 1) {
                                    add(
                                        CustomAccessibilityAction(down) {
                                            onMove(index + 1)
                                            true
                                        },
                                    )
                                }
                            }
                        } else {
                            emptyList()
                        }
                },
    ) {
        Icon(
            imageVector = MetrolistIcons.Outlined.DragHandle,
            contentDescription = null,
            tint =
                if (dragging) {
                    MaterialTheme.colorScheme.onSecondaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
        )
    }
}

@Composable
private fun PluginDefinedSettings(
    runtime: Runtime,
    id: String,
    version: String,
    definitions: List<SettingDefinition>,
    busy: Boolean,
    operation: (suspend () -> Unit) -> Unit,
) {
    var settings by remember(id, version, definitions) { mutableStateOf<PluginSettings?>(null) }
    LaunchedEffect(id, version, definitions) { settings = runtime.settingsFor(id) }
    val store = settings ?: return
    val values by store.values.collectAsState()
    definitions.forEach { definition ->
        val value = values[definition.key] ?: definition.default
        if (definition.type == SettingType.BOOLEAN) {
            val checked = value.jsonPrimitive.booleanOrNull == true
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(enabled = !busy) {
                            operation { store.set(definition.key, JsonPrimitive(!checked)) }
                        }.padding(horizontal = 4.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(definition.title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                ExpressiveSwitch(
                    checked = checked,
                    onCheckedChange = null,
                    enabled = !busy,
                )
            }
        } else if (definition.options.isNotEmpty() && definition.type != SettingType.OBJECT) {
            var expanded by remember(definition.key) { mutableStateOf(false) }
            var anchorOffset by remember(definition.key) { mutableStateOf(IntOffset.Zero) }
            val currentText = value.jsonPrimitive.content
            Box(Modifier.fillMaxWidth().trackPressPosition { anchorOffset = it.round() }) {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(enabled = !busy) { expanded = true }
                            .padding(horizontal = 4.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(definition.title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                    Text(
                        text = currentText,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        imageVector = if (expanded) MetrolistIcons.Outlined.KeyboardArrowUp else MetrolistIcons.Outlined.KeyboardArrowDown,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                ExpressiveSelectionMenu(
                    expanded = expanded,
                    onDismissRequest = { expanded = false },
                    anchorOffset = anchorOffset,
                    options = definition.options,
                    selectedOption = currentText.takeIf { it in definition.options },
                    optionLabel = { it },
                    onOptionSelected = { selected ->
                        operation {
                            val next =
                                when (definition.type) {
                                    SettingType.NUMBER -> JsonPrimitive(selected.toDouble())
                                    else -> JsonPrimitive(selected)
                                }
                            store.set(definition.key, next)
                        }
                    },
                )
            }
        } else {
            val savedText =
                remember(definition.type, value) {
                    if (definition.type == SettingType.OBJECT) value.toString() else value.jsonPrimitive.content
                }
            var input by remember(definition.key, savedText) { mutableStateOf(savedText) }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    enabled = !busy,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(definition.title) },
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    FilledTonalButton(
                        enabled = !busy && input != savedText,
                        shapes = ButtonDefaults.shapes(),
                        onClick = {
                            operation {
                                val next =
                                    when (definition.type) {
                                        SettingType.NUMBER -> JsonPrimitive(input.toDouble())
                                        SettingType.OBJECT -> Json.parseToJsonElement(input)
                                        else -> JsonPrimitive(input)
                                    }
                                store.set(definition.key, next)
                            }
                        },
                    ) {
                        Text(stringResource(Res.string.plugins_save))
                    }
                }
            }
        }
    }
}
