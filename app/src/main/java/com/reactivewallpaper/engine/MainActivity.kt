package com.reactivewallpaper.engine

import android.app.WallpaperManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private sealed interface WallpaperRoute {
    data object Gallery : WallpaperRoute
    data class Detail(val packageId: String) : WallpaperRoute
}

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val repository = WallpaperRepository(applicationContext)

        setContent {
            val colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()
            MaterialTheme(colorScheme = colorScheme) {
                WallpaperApp(
                    repository = repository,
                    onApplyWallpaper = ::launchLiveWallpaperPicker
                )
            }
        }
    }

    private fun launchLiveWallpaperPicker() {
        val component = ComponentName(this, ReactiveWallpaperService::class.java)
        val directIntent = Intent(WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER).apply {
            putExtra(WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT, component)
        }
        try {
            startActivity(directIntent)
        } catch (_: ActivityNotFoundException) {
            startActivity(Intent(WallpaperManager.ACTION_LIVE_WALLPAPER_CHOOSER))
        }
    }
}

@Composable
private fun WallpaperApp(
    repository: WallpaperRepository,
    onApplyWallpaper: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var route by remember { mutableStateOf<WallpaperRoute>(WallpaperRoute.Gallery) }
    var packages by remember { mutableStateOf<List<LoadedWallpaperPackage>>(emptyList()) }
    var activeWallpaperId by remember { mutableStateOf(repository.getActiveWallpaperId()) }
    var isImporting by remember { mutableStateOf(false) }
    var importError by remember { mutableStateOf<String?>(null) }
    var statusNotice by remember { mutableStateOf<String?>(null) }

    suspend fun refreshGallery() {
        val loaded = withContext(Dispatchers.IO) {
            val list = repository.listInstalledPackages()
            val activeId = repository.getActivePackage()?.manifest?.id ?: repository.getActiveWallpaperId()
            list to activeId
        }
        packages = loaded.first
        activeWallpaperId = loaded.second
    }

    LaunchedEffect(Unit) {
        refreshGallery()
    }

    val documentPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        isImporting = true
        importError = null
        statusNotice = null

        scope.launch {
            val result = withContext(Dispatchers.IO) {
                repository.importAndActivate(uri)
            }
            when (result) {
                is WallpaperPackageImporter.ImportResult.Success -> {
                    refreshGallery()
                    statusNotice = "Imported & activated '${result.manifest.name}'."
                }
                is WallpaperPackageImporter.ImportResult.Failure -> {
                    importError = result.message
                }
            }
            isImporting = false
        }
    }

    when (val currentRoute = route) {
        WallpaperRoute.Gallery -> {
            GalleryScreen(
                packages = packages,
                activeWallpaperId = activeWallpaperId,
                isImporting = isImporting,
                importError = importError,
                statusNotice = statusNotice,
                onDismissError = { importError = null },
                onImportClick = {
                    documentPicker.launch(
                        arrayOf(
                            "application/zip",
                            "application/x-zip-compressed",
                            "application/octet-stream",
                            "*/*"
                        )
                    )
                },
                onApplyWallpaperClick = onApplyWallpaper,
                onSelectPackage = { pkg ->
                    importError = null
                    statusNotice = null
                    route = WallpaperRoute.Detail(pkg.manifest.id)
                },
                modifier = Modifier.fillMaxSize()
            )
        }

        is WallpaperRoute.Detail -> {
            BackHandler {
                route = WallpaperRoute.Gallery
            }

            val selectedPkg = packages.firstOrNull { it.manifest.id == currentRoute.packageId }
            if (selectedPkg == null) {
                LaunchedEffect(currentRoute.packageId) {
                    route = WallpaperRoute.Gallery
                }
            } else {
                var detailProperties by remember(selectedPkg.manifest.id) {
                    mutableStateOf<Map<String, Any>>(emptyMap())
                }

                LaunchedEffect(selectedPkg.manifest.id) {
                    detailProperties = withContext(Dispatchers.IO) {
                        repository.getProperties(selectedPkg.manifest)
                    }
                }

                WallpaperDetailScreen(
                    pkg = selectedPkg,
                    isActive = selectedPkg.manifest.id == activeWallpaperId,
                    properties = detailProperties,
                    onBack = { route = WallpaperRoute.Gallery },
                    onPropertyChange = { key, value ->
                        scope.launch {
                            val updated = withContext(Dispatchers.IO) {
                                repository.updateProperty(selectedPkg.manifest, key, value)
                            }
                            detailProperties = updated
                        }
                    },
                    onResetDefaults = {
                        scope.launch {
                            val defaults = withContext(Dispatchers.IO) {
                                repository.resetProperties(selectedPkg.manifest)
                            }
                            detailProperties = defaults
                        }
                    },
                    onSetActiveAndApply = {
                        repository.setActiveWallpaperId(selectedPkg.manifest.id)
                        activeWallpaperId = selectedPkg.manifest.id
                        onApplyWallpaper()
                    },
                    onDelete = {
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                repository.deletePackage(selectedPkg.manifest.id)
                            }
                            refreshGallery()
                            statusNotice = "Deleted '${selectedPkg.manifest.name}'."
                            route = WallpaperRoute.Gallery
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    }
}
