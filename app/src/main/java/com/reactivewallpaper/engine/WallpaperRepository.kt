package com.reactivewallpaper.engine

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets

data class LoadedWallpaperPackage(
    val manifest: WallpaperManifest,
    val packageDir: File,
    val isBuiltIn: Boolean
) {
    val entryFile: File
        get() = File(packageDir, manifest.entry)

    val previewFile: File
        get() = File(packageDir, manifest.preview)
}

/**
 * Manages installed `.wwp` packages under `context.filesDir/wallpapers/<id>`,
 * materializes all 6 built-in packages (the Phase 1 demo + 5 flagship defaults)
 * so they use the exact same internal-storage loader path, and persists the
 * active wallpaper ID in SharedPreferences.
 */
class WallpaperRepository(private val context: Context) {

    companion object {
        private const val TAG = "WallpaperRepository"
        private const val PREFS_NAME = "reactive_wallpaper_prefs"
        const val KEY_ACTIVE_WALLPAPER_ID = "active_wallpaper_id"
        const val KEY_PROPERTIES_REVISION = "properties_revision"
        private const val DEMO_ASSET_DIR = "demo"
        private const val DEFAULTS_ASSET_ROOT = "defaults"
        const val BUILTIN_DEMO_ID = "com.reactivewallpaper.demo"

        val BUILTIN_DEFAULT_IDS = listOf(
            "kintsugi-tide",
            "cymatic-cathedral",
            "monolith-refraction",
            "monsoon-lanterns",
            "chronicle-oscilloscope",
            "aether-ferrofluid",
            "obsidian-mercury"
        )

        val ALL_BUILTIN_IDS: Set<String> = (listOf(BUILTIN_DEMO_ID) + BUILTIN_DEFAULT_IDS).toSet()
    }

    private val appContext = context.applicationContext
    private val wallpapersRoot = File(appContext.filesDir, WallpaperPackageImporter.WALLPAPERS_DIR_NAME)
    private val prefs: SharedPreferences =
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val importer = WallpaperPackageImporter(appContext)
    private val propertyStore = WallpaperPropertyStore(wallpapersRoot)

    fun registerActiveWallpaperListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener
    ) {
        prefs.registerOnSharedPreferenceChangeListener(listener)
    }

    fun unregisterActiveWallpaperListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener
    ) {
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
    }

    fun getActiveWallpaperId(): String {
        return prefs.getString(KEY_ACTIVE_WALLPAPER_ID, BUILTIN_DEMO_ID) ?: BUILTIN_DEMO_ID
    }

    fun setActiveWallpaperId(id: String) {
        prefs.edit().putString(KEY_ACTIVE_WALLPAPER_ID, id).apply()
    }

    fun importAndActivate(uri: Uri): WallpaperPackageImporter.ImportResult {
        val result = importer.importFromUri(appContext, uri)
        if (result is WallpaperPackageImporter.ImportResult.Success) {
            setActiveWallpaperId(result.manifest.id)
        }
        return result
    }

    fun useBuiltInDemo(): LoadedWallpaperPackage? {
        val demo = ensureBuiltInPackageInstalled(DEMO_ASSET_DIR, BUILTIN_DEMO_ID)
        if (demo != null) {
            setActiveWallpaperId(demo.manifest.id)
        } else {
            setActiveWallpaperId(BUILTIN_DEMO_ID)
        }
        return demo
    }

    fun listInstalledPackages(): List<LoadedWallpaperPackage> {
        val packages = mutableListOf<LoadedWallpaperPackage>()
        val seenIds = HashSet<String>()

        ensureBuiltInPackageInstalled(DEMO_ASSET_DIR, BUILTIN_DEMO_ID)?.let { demo ->
            packages.add(demo)
            seenIds.add(demo.manifest.id)
        }

        for (defaultId in BUILTIN_DEFAULT_IDS) {
            ensureBuiltInPackageInstalled("$DEFAULTS_ASSET_ROOT/$defaultId", defaultId)?.let { pkg ->
                if (seenIds.add(pkg.manifest.id)) {
                    packages.add(pkg)
                }
            }
        }

        val dirs = wallpapersRoot.listFiles() ?: emptyArray()
        dirs.asSequence()
            .filter { it.isDirectory && !it.name.startsWith(".") && it.name !in seenIds }
            .sortedBy { it.name.lowercase() }
            .mapNotNull { loadInstalledPackage(it.name, isBuiltIn = false) }
            .forEach { packages.add(it) }

        return packages
    }

    fun getPackageById(id: String): LoadedWallpaperPackage? {
        if (id == BUILTIN_DEMO_ID) {
            return ensureBuiltInPackageInstalled(DEMO_ASSET_DIR, BUILTIN_DEMO_ID)
        }
        if (id in BUILTIN_DEFAULT_IDS) {
            return ensureBuiltInPackageInstalled("$DEFAULTS_ASSET_ROOT/$id", id)
        }
        return loadInstalledPackage(id, isBuiltIn = false)
    }

    fun getProperties(manifest: WallpaperManifest): Map<String, Any> {
        return propertyStore.loadProperties(manifest)
    }

    fun getActiveProperties(): Map<String, Any> {
        val pkg = getActivePackage() ?: return emptyMap()
        return propertyStore.loadProperties(pkg.manifest)
    }

    fun updateProperty(manifest: WallpaperManifest, key: String, value: Any): Map<String, Any> {
        val updated = propertyStore.saveProperty(manifest, key, value)
        if (manifest.id == getActiveWallpaperId()) {
            notifyPropertiesChanged()
        }
        return updated
    }

    fun resetProperties(manifest: WallpaperManifest): Map<String, Any> {
        val defaults = propertyStore.resetToDefaults(manifest)
        if (manifest.id == getActiveWallpaperId()) {
            notifyPropertiesChanged()
        }
        return defaults
    }

    fun deletePackage(id: String): Boolean {
        if (id in ALL_BUILTIN_IDS || id.isBlank() || id.contains("..") || id.contains("/") || id.contains("\\")) {
            return false
        }
        val packageDir = File(wallpapersRoot, id)
        propertyStore.clearProperties(id)
        val deleted = if (packageDir.exists()) packageDir.deleteRecursively() else true
        if (getActiveWallpaperId() == id) {
            useBuiltInDemo()
        }
        return deleted
    }

    private fun notifyPropertiesChanged() {
        val nextRev = prefs.getLong(KEY_PROPERTIES_REVISION, 0L) + 1L
        prefs.edit().putLong(KEY_PROPERTIES_REVISION, nextRev).apply()
    }

    /**
     * Resolves and validates the active package from internal storage.
     * Falls back to the built-in demo package if the active package is missing or corrupted.
     */
    fun getActivePackage(): LoadedWallpaperPackage? {
        val activeId = getActiveWallpaperId()
        val resolved = getPackageById(activeId)
        if (resolved != null) {
            return resolved
        }

        Log.w(TAG, "Active package '$activeId' is missing or invalid; falling back to built-in demo.")
        setActiveWallpaperId(BUILTIN_DEMO_ID)
        return ensureBuiltInPackageInstalled(DEMO_ASSET_DIR, BUILTIN_DEMO_ID)
    }

    fun ensureBuiltInDemoInstalled(): LoadedWallpaperPackage? {
        return ensureBuiltInPackageInstalled(DEMO_ASSET_DIR, BUILTIN_DEMO_ID)
    }

    private fun ensureBuiltInPackageInstalled(
        assetSubdir: String,
        expectedId: String
    ): LoadedWallpaperPackage? {
        val bundledManifest = loadAssetManifest(assetSubdir) ?: return null
        val id = bundledManifest.id.ifBlank { expectedId }
        val existing = loadInstalledPackage(id, isBuiltIn = true)
        if (existing != null && existing.manifest.version == bundledManifest.version) {
            return existing
        }

        return try {
            if (!wallpapersRoot.exists()) {
                wallpapersRoot.mkdirs()
            }
            val targetDir = File(wallpapersRoot, id)
            if (!targetDir.exists()) {
                targetDir.mkdirs()
            }
            val assetFiles = appContext.assets.list(assetSubdir) ?: emptyArray()
            for (fileName in assetFiles) {
                val outFile = File(targetDir, fileName)
                appContext.assets.open("$assetSubdir/$fileName").use { input ->
                    FileOutputStream(outFile).use { output ->
                        input.copyTo(output)
                    }
                }
            }
            loadInstalledPackage(id, isBuiltIn = true)
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to materialize built-in package '$id' from '$assetSubdir'", t)
            null
        }
    }

    private fun loadAssetManifest(assetSubdir: String): WallpaperManifest? {
        return try {
            val json = appContext.assets.open("$assetSubdir/${WallpaperPackageImporter.MANIFEST_FILENAME}")
                .bufferedReader(StandardCharsets.UTF_8)
                .use { it.readText() }
            WallpaperManifestParser.parse(json)
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to parse built-in manifest.json in '$assetSubdir'", t)
            null
        }
    }

    private fun loadInstalledPackage(id: String, isBuiltIn: Boolean): LoadedWallpaperPackage? {
        if (id.isBlank() || id.contains("..") || id.contains("/") || id.contains("\\")) {
            return null
        }
        val packageDir = File(wallpapersRoot, id)
        if (!packageDir.exists() || !packageDir.isDirectory) return null

        val manifestFile = File(packageDir, WallpaperPackageImporter.MANIFEST_FILENAME)
        if (!manifestFile.exists() || !manifestFile.isFile) return null

        return try {
            val manifest = WallpaperManifestParser.parse(manifestFile.readText(StandardCharsets.UTF_8))
            if (manifest.id != id) {
                Log.w(TAG, "Manifest id '${manifest.id}' does not match directory '$id'")
                return null
            }
            val canonicalRoot = packageDir.canonicalPath + File.separator
            val entryFile = File(packageDir, manifest.entry).canonicalFile
            val previewFile = File(packageDir, manifest.preview).canonicalFile
            if (!entryFile.path.startsWith(canonicalRoot) || !entryFile.exists() || !entryFile.isFile) {
                return null
            }
            if (!previewFile.path.startsWith(canonicalRoot) || !previewFile.exists() || !previewFile.isFile) {
                return null
            }
            LoadedWallpaperPackage(
                manifest = manifest,
                packageDir = packageDir,
                isBuiltIn = isBuiltIn
            )
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to load installed package '$id'", t)
            null
        }
    }
}
