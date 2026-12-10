package dev.metrofuse.runtime

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.ZipFile

const val METROFUSE_PLUGIN_ACTION = "dev.metrofuse.PLUGIN"
const val METROFUSE_PLUGIN_METADATA = "dev.metrofuse.plugin"

private const val EXTERNAL_MANIFEST_PATH = "assets/metrofuse/manifest.json"

@Serializable
private data class ExternalScanCacheEntry(
    val lastUpdateTime: Long,
    val sourceDir: String,
    val isPlugin: Boolean,
)

class AndroidExternalPluginDiscovery(
    context: Context,
    private val scanCacheFile: File,
) : ExternalPluginProvider {
    private val appContext = context.applicationContext
    private val cacheCodec =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

    @Synchronized
    override fun discover(): List<ExternalNativePlugin> {
        val pm = appContext.packageManager
        val intentMatchedPackages = queryIntentMatchedPackages(pm)
        val installedPackages = queryInstalledPackages(pm)

        val previousCache = loadCache()
        val updatedCache = LinkedHashMap<String, ExternalScanCacheEntry>(previousCache.size)
        var cacheChanged = false
        val discovered = mutableListOf<ExternalNativePlugin>()

        for (packageInfo in installedPackages) {
            val packageName = packageInfo.packageName
            if (packageName == appContext.packageName) continue
            val appInfo = packageInfo.applicationInfo ?: continue
            val sourceDir = appInfo.sourceDir
            if (sourceDir.isNullOrBlank()) continue

            val hasIntentFilter = packageName in intentMatchedPackages
            val hasMetadataMarker = appInfo.metaData?.getBoolean(METROFUSE_PLUGIN_METADATA, false) == true
            val isSystemApp =
                (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
                    (appInfo.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
            if (isSystemApp && !hasIntentFilter && !hasMetadataMarker) continue

            val apkFile = File(sourceDir)
            if (!apkFile.isFile) continue

            val lastUpdateTime = packageInfo.lastUpdateTime
            val cached = previousCache[packageName]
            val isPlugin =
                if (cached != null && cached.lastUpdateTime == lastUpdateTime && cached.sourceDir == sourceDir) {
                    if (hasIntentFilter || hasMetadataMarker || cached.isPlugin) {
                        cached.isPlugin
                    } else {
                        false
                    }
                } else {
                    cacheChanged = true
                    hasEmbeddedManifest(apkFile)
                }

            val entry = ExternalScanCacheEntry(lastUpdateTime, sourceDir, isPlugin)
            if (cached != entry) cacheChanged = true
            updatedCache[packageName] = entry

            if (isPlugin) {
                discovered +=
                    ExternalNativePlugin(
                        packageName = packageName,
                        apkFile = apkFile,
                        nativeLibraryDir = appInfo.nativeLibraryDir?.let(::File)?.takeIf(File::isDirectory),
                        lastUpdateTime = lastUpdateTime,
                    )
            }
        }

        if (previousCache.keys != updatedCache.keys) {
            cacheChanged = true
        }
        if (cacheChanged) {
            saveCache(updatedCache)
        }

        return discovered.sortedBy { it.packageName }
    }

    private fun queryIntentMatchedPackages(pm: PackageManager): Set<String> {
        val intent = Intent(METROFUSE_PLUGIN_ACTION)
        val matched = mutableSetOf<String>()
        if (Build.VERSION.SDK_INT >= 33) {
            val flags = PackageManager.ResolveInfoFlags.of(0)
            pm.queryIntentActivities(intent, flags).forEach { it.activityInfo?.packageName?.let(matched::add) }
            pm.queryIntentServices(intent, flags).forEach { it.serviceInfo?.packageName?.let(matched::add) }
            pm.queryBroadcastReceivers(intent, flags).forEach { it.activityInfo?.packageName?.let(matched::add) }
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(intent, 0).forEach { it.activityInfo?.packageName?.let(matched::add) }
            @Suppress("DEPRECATION")
            pm.queryIntentServices(intent, 0).forEach { it.serviceInfo?.packageName?.let(matched::add) }
            @Suppress("DEPRECATION")
            pm.queryBroadcastReceivers(intent, 0).forEach { it.activityInfo?.packageName?.let(matched::add) }
        }
        return matched
    }

    private fun queryInstalledPackages(pm: PackageManager): List<PackageInfo> =
        if (Build.VERSION.SDK_INT >= 33) {
            pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(PackageManager.GET_META_DATA.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.getInstalledPackages(PackageManager.GET_META_DATA)
        }

    private fun hasEmbeddedManifest(apkFile: File): Boolean =
        runCatching {
            ZipFile(apkFile).use { zip ->
                zip.getEntry(EXTERNAL_MANIFEST_PATH) != null
            }
        }.getOrDefault(false)

    private fun loadCache(): Map<String, ExternalScanCacheEntry> {
        if (!scanCacheFile.isFile) return emptyMap()
        return runCatching {
            cacheCodec.decodeFromString<Map<String, ExternalScanCacheEntry>>(scanCacheFile.readText())
        }.getOrDefault(emptyMap())
    }

    private fun saveCache(cache: Map<String, ExternalScanCacheEntry>) {
        runCatching {
            val parent = scanCacheFile.parentFile
            if (parent != null && !parent.isDirectory) parent.mkdirs()
            val temp = File(scanCacheFile.parentFile, "${scanCacheFile.name}.tmp")
            temp.writeText(cacheCodec.encodeToString(cache))
            try {
                Files.move(temp.toPath(), scanCacheFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temp.toPath(), scanCacheFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        }
    }
}
