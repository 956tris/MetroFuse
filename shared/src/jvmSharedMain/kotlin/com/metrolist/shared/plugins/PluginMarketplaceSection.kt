@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)
@file:Suppress("ktlint:standard:no-wildcard-imports")

package com.metrolist.shared.plugins

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.metrolist.shared.generated.resources.*
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.ui.components.ExpressiveFilterChip
import com.metrolist.shared.ui.icons.MetrolistIcons
import com.metrolist.shared.ui.settings.settingsRowContainerColor
import com.metrolist.shared.ui.utils.segmentedGroupShape
import dev.metrofuse.runtime.MarketplaceClient
import dev.metrofuse.runtime.MarketplaceEntry
import dev.metrofuse.runtime.PluginStatus
import dev.metrofuse.runtime.Runtime
import dev.metrofuse.runtime.SemVer
import kotlinx.coroutines.CancellationException
import org.jetbrains.compose.resources.stringResource

internal val sharedMarketplaceClient by lazy { MarketplaceClient() }

internal class PluginMarketplaceState(
    savedUrl: String,
    platform: String,
) {
    var registryUrl by mutableStateOf(savedUrl)
    var catalogUrl by mutableStateOf(savedUrl)
    var catalog by mutableStateOf(sharedMarketplaceClient.cached(savedUrl))
    var query by mutableStateOf("")
    var category by mutableStateOf<String?>(null)
    var platformFilter by mutableStateOf(platform.takeIf { it == "android" || it == "desktop" })
    var expandedId by mutableStateOf<String?>(null)
    var editingUrl by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)

    val activeCatalog: List<MarketplaceEntry>?
        get() = catalog.takeIf { catalogUrl == registryUrl.trim() }

    val categories: List<String> by derivedStateOf {
        activeCatalog
            .orEmpty()
            .flatMap(MarketplaceEntry::displayCategories)
            .distinct()
            .sorted()
    }

    val filteredResults: List<MarketplaceEntry> by derivedStateOf {
        val currentCatalog = activeCatalog.orEmpty()
        val selectedCategory = category?.takeIf { it in categories }
        val normalizedQuery = query.trim()
        currentCatalog.filter { entry ->
            val searchable = listOf(entry.name, entry.author, entry.id, entry.description) + entry.displayCategories
            (selectedCategory == null || selectedCategory in entry.displayCategories) &&
                (platformFilter?.let(entry::supports) != false) &&
                (normalizedQuery.isEmpty() || searchable.any { it.contains(normalizedQuery, ignoreCase = true) })
        }
    }

    suspend fun refresh() {
        val url = registryUrl.trim()
        error = null
        try {
            catalog = sharedMarketplaceClient.fetch(url)
            catalogUrl = url
            editingUrl = false
            Settings.shared.pluginMarketplaceUrl = url
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            error = failure.message ?: failure.toString()
        }
    }
}

internal fun LazyListScope.pluginMarketplace(
    state: PluginMarketplaceState,
    runtime: Runtime,
    installedPlugins: List<PluginStatus>,
    busy: Boolean,
    operation: (suspend () -> Unit) -> Unit,
) {
    val catalog = state.activeCatalog
    val categories = state.categories
    val selectedCategory = state.category?.takeIf { it in categories }
    val results = state.filteredResults
    val installedVersionsById = installedPlugins.associate { it.manifest.id to it.manifest.version }

    item(key = "marketplace-header") {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.settingsRowContainerColor(),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (catalog == null) {
                    Text(
                        text = stringResource(Res.string.plugins_marketplace),
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    )
                    Text(
                        text = stringResource(Res.string.plugins_marketplace_summary),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = state.registryUrl,
                        onValueChange = {
                            state.registryUrl = it
                            state.error = null
                        },
                        label = { Text(stringResource(Res.string.plugins_registry_url)) },
                        enabled = !busy,
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Button(
                        enabled = !busy && state.registryUrl.isNotBlank(),
                        shapes = ButtonDefaults.shapes(),
                        onClick = { operation { state.refresh() } },
                    ) {
                        Icon(MetrolistIcons.Outlined.Refresh, null, Modifier.size(18.dp))
                        Text(stringResource(Res.string.plugins_fetch), Modifier.padding(start = 8.dp))
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = stringResource(Res.string.plugins_marketplace),
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            )
                            Text(
                                text = state.catalogUrl,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        IconButton(
                            onClick = { state.editingUrl = !state.editingUrl },
                            enabled = !busy,
                            shapes = IconButtonDefaults.shapes(),
                        ) {
                            Icon(MetrolistIcons.Outlined.Edit, stringResource(Res.string.edit))
                        }
                        IconButton(
                            onClick = { operation { state.refresh() } },
                            enabled = !busy && state.registryUrl.isNotBlank(),
                            shapes = IconButtonDefaults.shapes(),
                        ) {
                            Icon(MetrolistIcons.Outlined.Refresh, stringResource(Res.string.refresh))
                        }
                    }
                    AnimatedVisibility(
                        visible = state.editingUrl,
                        enter = expandVertically() + fadeIn(),
                        exit = shrinkVertically() + fadeOut(),
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = state.registryUrl,
                                onValueChange = {
                                    state.registryUrl = it
                                    state.error = null
                                },
                                label = { Text(stringResource(Res.string.plugins_registry_url)) },
                                enabled = !busy,
                                singleLine = true,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Button(
                                enabled = !busy && state.registryUrl.isNotBlank(),
                                shapes = ButtonDefaults.shapes(),
                                onClick = { operation { state.refresh() } },
                            ) {
                                Text(stringResource(Res.string.refresh))
                            }
                        }
                    }
                    OutlinedTextField(
                        value = state.query,
                        onValueChange = { state.query = it },
                        placeholder = { Text(stringResource(Res.string.search)) },
                        leadingIcon = { Icon(MetrolistIcons.Outlined.Search, null) },
                        trailingIcon =
                            if (state.query.isNotEmpty()) {
                                {
                                    IconButton(onClick = { state.query = "" }) {
                                        Icon(MetrolistIcons.Filled.Clear, stringResource(Res.string.clear))
                                    }
                                }
                            } else {
                                null
                            },
                        singleLine = true,
                        shape = RoundedCornerShape(28.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val platformOptions =
                            listOf(
                                null to stringResource(Res.string.all),
                                "android" to stringResource(Res.string.plugins_marketplace_android),
                                "desktop" to stringResource(Res.string.plugins_marketplace_desktop),
                            )
                        platformOptions.forEach { (value, label) ->
                            ExpressiveFilterChip(
                                selected = state.platformFilter == value,
                                onClick = { state.platformFilter = value },
                                label = { Text(label) },
                            )
                        }
                    }
                    if (categories.isNotEmpty()) {
                        Row(
                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ExpressiveFilterChip(
                                selected = selectedCategory == null,
                                onClick = { state.category = null },
                                label = { Text(stringResource(Res.string.all)) },
                            )
                            categories.forEach { category ->
                                ExpressiveFilterChip(
                                    selected = selectedCategory == category,
                                    onClick = { state.category = if (selectedCategory == category) null else category },
                                    label = { Text(category) },
                                )
                            }
                        }
                    }
                }
                state.error?.let { PluginNotice(it, isError = true, onDismiss = { state.error = null }) }
            }
        }
        Spacer(Modifier.height(10.dp))
    }

    if (catalog != null && results.isEmpty()) {
        item(key = "marketplace-empty") {
            PluginNotice(stringResource(Res.string.plugins_marketplace_empty))
        }
    }

    itemsIndexed(results, key = { _, it -> "marketplace:${it.id}" }) { index, entry ->
        val installedVersion = installedVersionsById[entry.id]
        val hasUpdate = installedVersion?.let { SemVer.parse(entry.version) > SemVer.parse(it) } == true
        val artifact = entry.artifact(runtime.platform)
        val expanded = state.expandedId == entry.id
        var installError by remember(entry.id, entry.version) { mutableStateOf<String?>(null) }
        val shape = segmentedGroupShape(isFirst = index == 0, isLast = index == results.lastIndex, pressed = expanded)

        Surface(
            shape = shape,
            color = MaterialTheme.colorScheme.settingsRowContainerColor(),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    val iconUrl = entry.icon?.takeIf { it.startsWith("https://", ignoreCase = true) }
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        modifier = Modifier.size(44.dp),
                    ) {
                        if (iconUrl != null) {
                            AsyncImage(
                                model = iconUrl,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(14.dp)),
                            )
                        } else {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = MetrolistIcons.Outlined.Extension,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                        }
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = entry.name,
                            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = stringResource(Res.string.plugins_author_version, entry.author, entry.version),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (entry.description.isNotBlank()) {
                    Text(
                        text = entry.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = if (expanded) Int.MAX_VALUE else 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                AnimatedVisibility(
                    visible = expanded,
                    enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically() + fadeOut(),
                ) {
                    MarketplaceDetails(entry, artifact?.fileName)
                }
                installError?.let { PluginNotice(it, isError = true, onDismiss = { installError = null }) }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    TextButton(
                        onClick = { state.expandedId = if (expanded) null else entry.id },
                        shapes = ButtonDefaults.shapes(),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Text(stringResource(if (expanded) Res.string.close else Res.string.details))
                        Icon(
                            if (expanded) MetrolistIcons.Outlined.KeyboardArrowUp else MetrolistIcons.Outlined.KeyboardArrowDown,
                            contentDescription = null,
                            modifier = Modifier.padding(start = 2.dp).size(18.dp),
                        )
                    }
                    when {
                        artifact == null -> {
                            Text(
                                text = stringResource(Res.string.plugins_marketplace_incompatible),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        installedVersion == null || hasUpdate -> {
                            val onInstallClick = {
                                operation {
                                    installError = null
                                    try {
                                        sharedMarketplaceClient.install(runtime, entry)
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (failure: Exception) {
                                        installError = failure.message ?: failure.toString()
                                    }
                                }
                            }
                            if (hasUpdate) {
                                Button(
                                    enabled = !busy,
                                    onClick = onInstallClick,
                                    shapes = ButtonDefaults.shapes(),
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                                    modifier = Modifier.heightIn(min = 36.dp),
                                ) {
                                    Text(stringResource(Res.string.plugins_marketplace_update))
                                }
                            } else {
                                FilledTonalButton(
                                    enabled = !busy,
                                    onClick = onInstallClick,
                                    shapes = ButtonDefaults.shapes(),
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                                    modifier = Modifier.heightIn(min = 36.dp),
                                ) {
                                    Text(stringResource(Res.string.plugins_install))
                                }
                            }
                        }

                        else -> {
                            Surface(
                                shape = RoundedCornerShape(100.dp),
                                color = MaterialTheme.colorScheme.secondaryContainer,
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Icon(
                                        imageVector = MetrolistIcons.Filled.Check,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                        modifier = Modifier.size(14.dp),
                                    )
                                    Text(
                                        text = stringResource(Res.string.plugins_installed),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MarketplaceDetails(
    entry: MarketplaceEntry,
    fileName: String?,
) {
    val platforms =
        buildList {
            if (entry.supports("android")) add(stringResource(Res.string.plugins_marketplace_android))
            if (entry.supports("desktop")) add(stringResource(Res.string.plugins_marketplace_desktop))
        }
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (entry.displayCategories.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    entry.displayCategories.forEach { category ->
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHighest,
                        ) {
                            Text(
                                text = category,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                        }
                    }
                }
            }
            Text(
                text = platforms.joinToString(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = stringResource(Res.string.plugins_marketplace_compatibility, entry.pluginApiVersion),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            fileName?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            entry.sourceUrl?.let { url ->
                val uriHandler = LocalUriHandler.current
                TextButton(
                    onClick = { uriHandler.openUri(url) },
                    shapes = ButtonDefaults.shapes(),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                ) {
                    Text(stringResource(Res.string.plugins_marketplace_source))
                    Icon(MetrolistIcons.Outlined.ChevronRight, null, Modifier.size(16.dp))
                }
            }
        }
    }
}
