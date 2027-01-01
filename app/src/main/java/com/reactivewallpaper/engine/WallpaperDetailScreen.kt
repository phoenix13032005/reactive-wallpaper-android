package com.reactivewallpaper.engine

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.io.ByteArrayInputStream
import java.util.Locale
import kotlin.math.roundToInt

private val PRESET_COLORS = listOf(
    "#60A5FA",
    "#34D399",
    "#A78BFA",
    "#F472B6",
    "#FBBF24",
    "#F87171"
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun WallpaperDetailScreen(
    pkg: LoadedWallpaperPackage,
    isActive: Boolean,
    properties: Map<String, Any>,
    onBack: () -> Unit,
    onPropertyChange: (key: String, value: Any) -> Unit,
    onResetDefaults: () -> Unit,
    onSetActiveAndApply: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    val manifest = pkg.manifest
    var showLivePreview by remember(manifest.id) { mutableStateOf(false) }
    var livePreviewFailed by remember(manifest.id) { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = { Text(text = manifest.name) },
                navigationIcon = {
                    TextButton(onClick = onBack) {
                        Text(text = "Back")
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Preview Header
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                )
            ) {
                Column {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(220.dp)
                    ) {
                        if (showLivePreview && !livePreviewFailed) {
                            SandboxedLivePreview(
                                pkg = pkg,
                                properties = properties,
                                onError = { livePreviewFailed = true },
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            PackagePreviewImage(
                                previewFile = pkg.previewFile,
                                contentDescription = manifest.name,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (livePreviewFailed) {
                                "Live preview unavailable (showing static)"
                            } else if (showLivePreview) {
                                "Live sandboxed preview"
                            } else {
                                "Static preview"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        FilterChip(
                            selected = showLivePreview && !livePreviewFailed,
                            onClick = {
                                livePreviewFailed = false
                                showLivePreview = !showLivePreview
                            },
                            label = { Text(text = if (showLivePreview) "Static" else "Live Preview") }
                        )
                    }
                }
            }

            // Metadata & Capabilities
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                )
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(text = manifest.name, style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = manifest.id,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "Author: ${manifest.author.name}  •  v${manifest.version}  •  ${manifest.license}  •  ${manifest.type}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    val caps = capabilityLabels(manifest.capabilities)
                    Spacer(modifier = Modifier.height(4.dp))
                    if (caps.isEmpty()) {
                        Text(
                            text = "Capabilities: None declared",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            caps.forEach { label ->
                                AssistChip(
                                    onClick = {},
                                    label = { Text(text = label, style = MaterialTheme.typography.labelSmall) }
                                )
                            }
                        }
                    }
                }
            }

            // Dynamic Properties Panel
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                )
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Customize Properties",
                            style = MaterialTheme.typography.titleSmall
                        )
                        if (manifest.properties.isNotEmpty()) {
                            TextButton(onClick = onResetDefaults) {
                                Text(text = "Reset to Defaults")
                            }
                        }
                    }

                    if (manifest.properties.isEmpty()) {
                        Text(
                            text = "This wallpaper has no configurable properties.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        manifest.properties.forEachIndexed { index, prop ->
                            if (index > 0) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            }
                            DynamicPropertyControl(
                                prop = prop,
                                currentValue = properties[prop.key] ?: prop.defaultValue,
                                onValueChange = { newVal -> onPropertyChange(prop.key, newVal) }
                            )
                        }
                    }
                }
            }

            // Actions
            Button(
                onClick = onSetActiveAndApply,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(text = if (isActive) "Apply Active Wallpaper" else "Set Active & Apply")
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedButton(
                    onClick = onResetDefaults,
                    enabled = manifest.properties.isNotEmpty(),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(text = "Reset to Defaults")
                }

                OutlinedButton(
                    onClick = { confirmDelete = true },
                    enabled = !pkg.isBuiltIn,
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.error
                    ),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(text = if (pkg.isBuiltIn) "Built-in" else "Delete")
                }
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(text = "Delete Wallpaper?") },
            text = {
                Text(
                    text = "Remove '${manifest.name}' and its saved settings from device storage?"
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDelete = false
                        onDelete()
                    }
                ) {
                    Text(text = "Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) {
                    Text(text = "Cancel")
                }
            }
        )
    }
}

@Composable
private fun DynamicPropertyControl(
    prop: WallpaperProperty,
    currentValue: Any?,
    onValueChange: (Any) -> Unit
) {
    when (prop.type) {
        "range", "number" -> {
            val minVal = (prop.min ?: 0.0).toFloat()
            val maxVal = (prop.max ?: 100.0).toFloat().coerceAtLeast(minVal + 0.01f)
            val step = (prop.step ?: 0.0).toFloat()
            val numeric = ((currentValue as? Number)?.toFloat() ?: minVal).coerceIn(minVal, maxVal)
            val stepsCount = if (step > 0f && maxVal > minVal) {
                ((maxVal - minVal) / step).roundToInt().minus(1).coerceAtLeast(0)
            } else {
                0
            }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(text = prop.label, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        text = String.format(Locale.US, "%.2f", numeric).trimEnd('0').trimEnd('.'),
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Slider(
                    value = numeric,
                    onValueChange = { raw ->
                        val snapped = if (step > 0f) {
                            val idx = ((raw - minVal) / step).roundToInt()
                            (minVal + idx * step).coerceIn(minVal, maxVal)
                        } else {
                            raw
                        }
                        onValueChange(snapped.toDouble())
                    },
                    valueRange = minVal..maxVal,
                    steps = stepsCount
                )
            }
        }

        "boolean" -> {
            val checked = (currentValue as? Boolean) ?: false
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(text = prop.label, style = MaterialTheme.typography.bodyMedium)
                Switch(
                    checked = checked,
                    onCheckedChange = { onValueChange(it) }
                )
            }
        }

        "color" -> {
            val currentHex = (currentValue as? String)?.uppercase(Locale.US) ?: "#60A5FA"
            var hexInput by remember(prop.key, currentHex) { mutableStateOf(currentHex) }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(text = prop.label, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        text = currentHex,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    PRESET_COLORS.forEach { swatchHex ->
                        val selected = swatchHex.equals(currentHex, ignoreCase = true)
                        val swatchColor = parseComposeColor(swatchHex) ?: Color.Gray
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(swatchColor)
                                .border(
                                    BorderStroke(
                                        width = if (selected) 2.5.dp else 1.dp,
                                        color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outlineVariant
                                    ),
                                    shape = CircleShape
                                )
                                .clickable {
                                    hexInput = swatchHex
                                    onValueChange(swatchHex)
                                }
                        )
                    }
                }

                OutlinedTextField(
                    value = hexInput,
                    onValueChange = { text ->
                        val cleaned = text.uppercase(Locale.US).take(7)
                        hexInput = cleaned
                        if (cleaned.matches(Regex("^#[0-9A-F]{6}$"))) {
                            onValueChange(cleaned)
                        }
                    },
                    label = { Text(text = "Hex (#RRGGBB)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        "select" -> {
            val options = prop.options.orEmpty()
            val selected = currentValue?.toString() ?: options.firstOrNull().orEmpty()
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(text = prop.label, style = MaterialTheme.typography.bodyMedium)
                if (options.size in 1..4) {
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        options.forEachIndexed { index, option ->
                            SegmentedButton(
                                selected = option == selected,
                                onClick = { onValueChange(option) },
                                shape = SegmentedButtonDefaults.itemShape(
                                    index = index,
                                    count = options.size
                                )
                            ) {
                                Text(text = option, maxLines = 1)
                            }
                        }
                    }
                } else if (options.isNotEmpty()) {
                    SelectDropdown(
                        options = options,
                        selected = selected,
                        onSelect = { onValueChange(it) }
                    )
                }
            }
        }

        else -> {
            val textVal = currentValue?.toString().orEmpty()
            var localText by remember(prop.key, textVal) { mutableStateOf(textVal) }
            OutlinedTextField(
                value = localText,
                onValueChange = {
                    localText = it
                    onValueChange(it)
                },
                label = { Text(text = prop.label) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SelectDropdown(
    options: List<String>,
    selected: String,
    onSelect: (String) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { expanded = !expanded }
    ) {
        OutlinedTextField(
            value = selected,
            onValueChange = {},
            readOnly = true,
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier
                .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                .fillMaxWidth()
        )
        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false }
        ) {
            options.forEach { option ->
                DropdownMenuItem(
                    text = { Text(text = option) },
                    onClick = {
                        expanded = false
                        onSelect(option)
                    }
                )
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun SandboxedLivePreview(
    pkg: LoadedWallpaperPackage,
    properties: Map<String, Any>,
    onError: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val darkMode = isSystemInDarkTheme()
    val domain = "appassets.androidplatform.net"
    val previewBridge = remember(pkg.manifest.id) {
        WallpaperBridge(
            initialStateProvider = {
                WallpaperStateSnapshot(
                    visible = true,
                    targetFps = pkg.manifest.performance.recommendedFps,
                    darkMode = darkMode,
                    pointer = PointerState(),
                    gyro = GyroState(),
                    properties = properties
                )
            },
            onJsError = { onError() }
        )
    }

    val assetLoader = remember(pkg.manifest.id, pkg.packageDir.absolutePath) {
        WebViewAssetLoader.Builder()
            .setDomain(domain)
            .addPathHandler(
                "/package/",
                WebViewAssetLoader.InternalStoragePathHandler(context, pkg.packageDir)
            )
            .build()
    }

    LaunchedEffect(properties) {
        previewBridge.dispatchPropertiesChange(properties)
    }

    LaunchedEffect(darkMode) {
        previewBridge.dispatchThemeChange(darkMode)
    }

    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    DisposableEffect(pkg.manifest.id) {
        onDispose {
            previewBridge.detach()
            webViewRef?.let { wv ->
                wv.stopLoading()
                wv.removeJavascriptInterface(WallpaperBridge.HOST_INTERFACE_NAME)
                wv.destroy()
            }
            webViewRef = null
        }
    }

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            WebView(ctx).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                settings.javaScriptEnabled = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.domStorageEnabled = false
                settings.databaseEnabled = false
                settings.cacheMode = WebSettings.LOAD_NO_CACHE

                addJavascriptInterface(previewBridge.hostInterface, WallpaperBridge.HOST_INTERFACE_NAME)
                if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                    WebViewCompat.addDocumentStartJavaScript(
                        this,
                        previewBridge.buildDocumentStartScript(),
                        setOf("https://$domain")
                    )
                }

                webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(
                        view: WebView,
                        request: WebResourceRequest
                    ): WebResourceResponse {
                        val url = request.url
                        if (url.scheme == "https" && url.host == domain) {
                            assetLoader.shouldInterceptRequest(url)?.let { return it }
                        }
                        return WebResourceResponse(
                            "text/plain",
                            "UTF-8",
                            403,
                            "Forbidden",
                            emptyMap(),
                            ByteArrayInputStream(ByteArray(0))
                        )
                    }

                    override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                        super.onPageStarted(view, url, favicon)
                        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                            view.evaluateJavascript(previewBridge.buildDocumentStartScript(), null)
                        }
                    }

                    override fun onPageFinished(view: WebView, url: String?) {
                        super.onPageFinished(view, url)
                        previewBridge.markPageReady()
                        previewBridge.dispatchVisibility(true)
                        previewBridge.dispatchPropertiesChange(properties)
                    }
                }

                previewBridge.attach(this)
                webViewRef = this
                loadUrl("https://$domain/package/${pkg.manifest.entry}")
            }
        }
    )
}

private fun capabilityLabels(capabilities: WallpaperCapabilities): List<String> = buildList {
    if (capabilities.pointer) add("Touch")
    if (capabilities.gyro) add("Gyro")
    if (capabilities.theme) add("Theme")
    if (capabilities.power) add("Power")
    if (capabilities.media) add("Media")
    if (capabilities.audio) add("Audio")
}

private fun parseComposeColor(hex: String): Color? {
    return try {
        Color(android.graphics.Color.parseColor(hex))
    } catch (_: Throwable) {
        null
    }
}
