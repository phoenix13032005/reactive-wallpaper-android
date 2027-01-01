package com.reactivewallpaper.engine

import android.app.Presentation
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.Color
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Handler
import android.os.Looper
import android.service.wallpaper.WallpaperService
import android.util.Log
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.io.ByteArrayInputStream
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.math.abs

class ReactiveWallpaperService : WallpaperService() {

    companion object {
        private const val TAG = "ReactiveWallpaper"
        private const val ASSET_DOMAIN = "appassets.androidplatform.net"
        private const val PACKAGE_PATH_PREFIX = "/package/"
        private const val FALLBACK_SCENE_URL = "https://$ASSET_DOMAIN/assets/demo/index.html"
        private const val DEFAULT_TARGET_FPS = 60
        private const val MOVE_DELTA_THRESHOLD = 0.003f
    }

    private val activeEngines = CopyOnWriteArraySet<ReactiveEngine>()

    override fun onCreateEngine(): Engine = ReactiveEngine()

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val darkMode = isNightMode(newConfig)
        activeEngines.forEach { it.onDarkModeChanged(darkMode) }
    }

    private fun isNightMode(config: Configuration): Boolean {
        return (config.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    }

    inner class ReactiveEngine : Engine() {

        private val mainHandler = Handler(Looper.getMainLooper())
        private val displayManager by lazy {
            getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        }
        private val repository by lazy {
            WallpaperRepository(this@ReactiveWallpaperService)
        }
        private val fallbackRenderer by lazy {
            FallbackBitmapRenderer(this@ReactiveWallpaperService)
        }

        private var activePackage: LoadedWallpaperPackage? = null
        private var assetLoader: WebViewAssetLoader = buildAssetLoader(null)
        private var sceneUrl: String = FALLBACK_SCENE_URL

        private var surfaceWidth = 0
        private var surfaceHeight = 0
        private var isEngineVisible = false
        private var isDarkMode = false
        private var isFallbackMode = false
        private var isDestroyed = false

        private var lastPointer = PointerState()
        private var lastGyro = GyroState()
        private var lastPower = readCurrentPowerState()
        private var lastMedia = MediaState()
        private var audioAvailable = false

        private val settingsStore by lazy { EngineSettingsStore(this@ReactiveWallpaperService) }

        private var virtualDisplay: VirtualDisplay? = null
        private var presentation: Presentation? = null
        private var webView: WebView? = null

        private fun readCurrentPowerState(): PowerState {
            val pm = getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
            val bm = getSystemService(Context.BATTERY_SERVICE) as? android.os.BatteryManager
            val level = bm?.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)
                ?.takeIf { it in 0..100 } ?: 100
            val charging = bm?.isCharging ?: false
            val powerSave = pm?.isPowerSaveMode ?: false
            return PowerState(
                isPowerSaveMode = powerSave,
                thermalStatus = "nominal",
                batteryLevel = level,
                isCharging = charging
            )
        }

        private val powerReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (isDestroyed) return
                val level = if (intent?.action == Intent.ACTION_BATTERY_CHANGED) {
                    val raw = intent.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1)
                    val scale = intent.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100)
                    if (raw >= 0 && scale > 0) ((raw * 100f) / scale).toInt().coerceIn(0, 100) else lastPower.batteryLevel
                } else {
                    readCurrentPowerState().batteryLevel
                }
                val status = intent?.getIntExtra(android.os.BatteryManager.EXTRA_STATUS, -1) ?: -1
                val charging = if (intent?.action == Intent.ACTION_BATTERY_CHANGED) {
                    status == android.os.BatteryManager.BATTERY_STATUS_CHARGING ||
                        status == android.os.BatteryManager.BATTERY_STATUS_FULL
                } else {
                    readCurrentPowerState().isCharging
                }
                val pm = getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
                val nextPower = lastPower.copy(
                    isPowerSaveMode = pm?.isPowerSaveMode ?: lastPower.isPowerSaveMode,
                    batteryLevel = level,
                    isCharging = charging
                )
                if (nextPower != lastPower) {
                    lastPower = nextPower
                    if (isEngineVisible && !isFallbackMode) {
                        bridge.dispatchPowerChange(nextPower)
                    }
                }
            }
        }

        private val mediaSessionObserver by lazy {
            MediaSessionObserver(this@ReactiveWallpaperService) { media ->
                lastMedia = media
                if (isEngineVisible && !isFallbackMode) {
                    bridge.dispatchMediaChange(media)
                }
            }
        }

        private val micSpectrumController by lazy {
            MicSpectrumController(
                context = this@ReactiveWallpaperService,
                onSpectrum = { bins, waveform, rms, source ->
                    audioAvailable = true
                    if (isEngineVisible && !isFallbackMode) {
                        bridge.dispatchAudioSpectrum(
                            bins = bins,
                            available = true,
                            rms = rms,
                            source = source,
                            waveform = waveform
                        )
                    }
                },
                onUnavailable = {
                    audioAvailable = false
                    if (isEngineVisible && !isFallbackMode) {
                        bridge.dispatchAudioSpectrum(
                            bins = FloatArray(24),
                            available = false,
                            rms = 0f,
                            source = "none",
                            waveform = FloatArray(64)
                        )
                    }
                }
            )
        }

        private val screenOffReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                    micSpectrumController.stop()
                    mediaSessionObserver.stop()
                    tiltSensorController.stop()
                    audioAvailable = false
                }
            }
        }

        private val preferenceListener =
            android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                if (isDestroyed) return@OnSharedPreferenceChangeListener
                when (key) {
                    WallpaperRepository.KEY_ACTIVE_WALLPAPER_ID -> {
                        mainHandler.post { reloadActivePackage() }
                    }
                    WallpaperRepository.KEY_PROPERTIES_REVISION -> {
                        mainHandler.post {
                            if (!isDestroyed && !isFallbackMode) {
                                val pkg = activePackage ?: return@post
                                val props = repository.getProperties(pkg.manifest)
                                bridge.dispatchPropertiesChange(props)
                            }
                        }
                    }
                }
            }

        private val bridge = WallpaperBridge(
            initialStateProvider = {
                val pkg = activePackage
                WallpaperStateSnapshot(
                    visible = isEngineVisible,
                    targetFps = pkg?.manifest?.performance?.recommendedFps ?: DEFAULT_TARGET_FPS,
                    darkMode = isDarkMode,
                    pointer = lastPointer,
                    gyro = lastGyro,
                    power = lastPower,
                    media = lastMedia,
                    audioAvailable = audioAvailable,
                    properties = if (pkg != null) repository.getProperties(pkg.manifest) else emptyMap()
                )
            },
            onJsError = { message ->
                Log.e(TAG, "JS runtime error reported: $message")
                handlePackageRuntimeFailure()
            },
            onAction = { action ->
                handleBridgeAction(action)
            }
        )

        private val tiltSensorController by lazy {
            TiltSensorController(
                context = this@ReactiveWallpaperService,
                onTiltChanged = { gyro ->
                    lastGyro = gyro
                    if (isEngineVisible && !isFallbackMode && isGyroEnabled()) {
                        bridge.dispatchGyro(gyro)
                    }
                },
                onShake = { intensity ->
                    if (isEngineVisible && !isFallbackMode) {
                        bridge.dispatchShake(intensity)
                    }
                }
            )
        }

        private fun handleBridgeAction(action: String) {
            when (action) {
                "open_clock" -> launchClockApp()
                "open_weather" -> launchGoogleWeatherApp()
                "media_prev" -> mediaSessionObserver.sendTransportControl("prev")
                "media_play_pause" -> mediaSessionObserver.sendTransportControl("play_pause")
                "media_next" -> mediaSessionObserver.sendTransportControl("next")
            }
        }

        private fun launchClockApp() {
            try {
                val alarmIntent = Intent(android.provider.AlarmClock.ACTION_SHOW_ALARMS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(alarmIntent)
                return
            } catch (_: Throwable) {}
            val clockPackages = listOf(
                "com.google.android.deskclock",
                "com.android.deskclock"
            )
            for (pkg in clockPackages) {
                try {
                    val launch = packageManager.getLaunchIntentForPackage(pkg)
                    if (launch != null) {
                        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        startActivity(launch)
                        return
                    }
                } catch (_: Throwable) {}
            }
        }

        private fun launchGoogleWeatherApp() {
            val pm = packageManager
            val weatherPackages = listOf(
                "com.google.android.apps.weather"
            )
            for (pkg in weatherPackages) {
                try {
                    val launch = pm.getLaunchIntentForPackage(pkg)
                    if (launch != null) {
                        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        startActivity(launch)
                        return
                    }
                } catch (_: Throwable) {}
            }
            val uris = listOf(
                Intent(Intent.ACTION_VIEW, android.net.Uri.parse("dynact://velour/weather/ProxyActivity"))
                    .setPackage("com.google.android.googlequicksearchbox"),
                Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://www.google.com/search?q=weather"))
                    .setPackage("com.google.android.googlequicksearchbox"),
                Intent(Intent.ACTION_MAIN).addCategory("android.intent.category.APP_WEATHER"),
                Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://www.google.com/search?q=weather"))
            )
            for (intent in uris) {
                try {
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivity(intent)
                    return
                } catch (_: Throwable) {}
            }
        }

        override fun onCreate(surfaceHolder: SurfaceHolder) {
            super.onCreate(surfaceHolder)
            isDarkMode = isNightMode(resources.configuration)
            lastPower = readCurrentPowerState()
            loadActivePackageState()
            repository.registerActiveWallpaperListener(preferenceListener)
            setTouchEventsEnabled(isPointerEnabled())
            activeEngines.add(this)
            registerReceiver(screenOffReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF))
            registerReceiver(
                powerReceiver,
                IntentFilter().apply {
                    addAction(Intent.ACTION_BATTERY_CHANGED)
                    addAction(android.os.PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
                }
            )
        }

        override fun onSurfaceChanged(
            holder: SurfaceHolder,
            format: Int,
            width: Int,
            height: Int
        ) {
            super.onSurfaceChanged(holder, format, width, height)
            if (width <= 0 || height <= 0 || isDestroyed) return
            surfaceWidth = width
            surfaceHeight = height

            if (isFallbackMode) {
                fallbackRenderer.draw(holder, isDarkMode)
                return
            }

            if (virtualDisplay == null) {
                setupWebHost(holder, width, height)
            } else {
                val densityDpi = resources.displayMetrics.densityDpi
                virtualDisplay?.resize(width, height, densityDpi)
            }
        }

        override fun onSurfaceRedrawNeeded(holder: SurfaceHolder) {
            super.onSurfaceRedrawNeeded(holder)
            if (isFallbackMode) {
                fallbackRenderer.draw(holder, isDarkMode)
            }
        }

        override fun onVisibilityChanged(visible: Boolean) {
            super.onVisibilityChanged(visible)
            if (isEngineVisible == visible || isDestroyed) return
            isEngineVisible = visible

            if (isFallbackMode) {
                if (visible) {
                    fallbackRenderer.draw(surfaceHolder, isDarkMode)
                }
                return
            }

            if (visible) {
                webView?.onResume()
                webView?.resumeTimers()
                if (isGyroEnabled()) {
                    tiltSensorController.start()
                }
                if (settingsStore.isMediaMetadataEnabled()) {
                    mediaSessionObserver.start()
                }
                if (settingsStore.isMicReactivityEnabled()) {
                    micSpectrumController.start()
                }
                bridge.dispatchVisibility(true)
            } else {
                tiltSensorController.stop()
                micSpectrumController.stop()
                mediaSessionObserver.stop()
                audioAvailable = false
                bridge.dispatchVisibility(false)
                webView?.onPause()
                webView?.pauseTimers()
            }
        }

        override fun onTouchEvent(event: MotionEvent) {
            if (isEngineVisible && !isFallbackMode && isPointerEnabled() && surfaceWidth > 0 && surfaceHeight > 0) {
                val nx = (event.x / surfaceWidth.toFloat()).coerceIn(0f, 1f)
                val ny = (event.y / surfaceHeight.toFloat()).coerceIn(0f, 1f)

                val phase = when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> "down"
                    MotionEvent.ACTION_MOVE -> "move"
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> "up"
                    else -> null
                }

                if (phase != null) {
                    val shouldDispatch = phase != "move" ||
                        abs(nx - lastPointer.x) >= MOVE_DELTA_THRESHOLD ||
                        abs(ny - lastPointer.y) >= MOVE_DELTA_THRESHOLD

                    if (shouldDispatch) {
                        val nextPointer = PointerState(x = nx, y = ny, phase = phase)
                        lastPointer = nextPointer
                        bridge.dispatchPointer(nextPointer)
                    }
                }
            }
            super.onTouchEvent(event)
        }

        fun onDarkModeChanged(darkMode: Boolean) {
            if (isDarkMode == darkMode || isDestroyed) return
            isDarkMode = darkMode
            if (isFallbackMode) {
                fallbackRenderer.draw(surfaceHolder, isDarkMode)
            } else if (isThemeEnabled()) {
                bridge.dispatchThemeChange(darkMode)
            }
        }

        override fun onSurfaceDestroyed(holder: SurfaceHolder) {
            tiltSensorController.stop()
            micSpectrumController.stop()
            mediaSessionObserver.stop()
            teardownWebHost()
            super.onSurfaceDestroyed(holder)
        }

        override fun onDestroy() {
            isDestroyed = true
            activeEngines.remove(this)
            repository.unregisterActiveWallpaperListener(preferenceListener)
            try {
                unregisterReceiver(screenOffReceiver)
            } catch (_: Throwable) {}
            try {
                unregisterReceiver(powerReceiver)
            } catch (_: Throwable) {}
            tiltSensorController.stop()
            micSpectrumController.stop()
            mediaSessionObserver.stop()
            teardownWebHost()
            fallbackRenderer.release()
            mainHandler.removeCallbacksAndMessages(null)
            super.onDestroy()
        }

        private fun isGyroEnabled(): Boolean =
            activePackage?.manifest?.capabilities?.gyro ?: true

        private fun isPointerEnabled(): Boolean =
            activePackage?.manifest?.capabilities?.pointer ?: true

        private fun isThemeEnabled(): Boolean =
            activePackage?.manifest?.capabilities?.theme ?: true

        private fun loadActivePackageState() {
            val pkg = repository.getActivePackage()
            activePackage = pkg
            assetLoader = buildAssetLoader(pkg)
            sceneUrl = if (pkg != null) {
                "https://$ASSET_DOMAIN$PACKAGE_PATH_PREFIX${pkg.manifest.entry}"
            } else {
                FALLBACK_SCENE_URL
            }
            fallbackRenderer.setPreviewFile(pkg?.previewFile)
        }

        private fun reloadActivePackage() {
            if (isDestroyed) return
            isFallbackMode = false
            tiltSensorController.stop()
            loadActivePackageState()
            setTouchEventsEnabled(isPointerEnabled())
            teardownWebHost()
            if (surfaceWidth > 0 && surfaceHeight > 0 && surfaceHolder.surface?.isValid == true) {
                setupWebHost(surfaceHolder, surfaceWidth, surfaceHeight)
            }
        }

        private fun buildAssetLoader(pkg: LoadedWallpaperPackage?): WebViewAssetLoader {
            val builder = WebViewAssetLoader.Builder().setDomain(ASSET_DOMAIN)
            if (pkg != null) {
                builder.addPathHandler(
                    PACKAGE_PATH_PREFIX,
                    WebViewAssetLoader.InternalStoragePathHandler(
                        this@ReactiveWallpaperService,
                        pkg.packageDir
                    )
                )
            }
            builder.addPathHandler(
                "/assets/",
                WebViewAssetLoader.AssetsPathHandler(this@ReactiveWallpaperService)
            )
            return builder.build()
        }

        private fun handlePackageRuntimeFailure() {
            val current = activePackage
            if (current != null && !current.isBuiltIn) {
                Log.w(TAG, "Falling back to built-in demo after package '${current.manifest.id}' failed.")
                val demo = repository.useBuiltInDemo()
                if (demo != null) {
                    reloadActivePackage()
                    return
                }
            }
            enterFallbackMode()
        }

        private fun setupWebHost(holder: SurfaceHolder, width: Int, height: Int) {
            val densityDpi = resources.displayMetrics.densityDpi
            val display = displayManager.createVirtualDisplay(
                "ReactiveWallpaperDisplay",
                width,
                height,
                densityDpi,
                holder.surface,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
            )
            virtualDisplay = display

            val hostPresentation = Presentation(this@ReactiveWallpaperService, display.display)
            presentation = hostPresentation

            val view = WebView(hostPresentation.context).apply {
                setBackgroundColor(if (isDarkMode) Color.rgb(12, 16, 28) else Color.rgb(242, 245, 250))
                configureSandboxedSettings(settings)
                addJavascriptInterface(bridge.hostInterface, WallpaperBridge.HOST_INTERFACE_NAME)

                if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                    WebViewCompat.addDocumentStartJavaScript(
                        this,
                        bridge.buildDocumentStartScript(),
                        setOf("https://$ASSET_DOMAIN")
                    )
                }

                webViewClient = createSandboxedWebViewClient()
                webChromeClient = createErrorCatchingChromeClient()
            }

            bridge.attach(view)
            webView = view

            hostPresentation.setContentView(
                view,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
            hostPresentation.show()

            if (!isEngineVisible) {
                view.onPause()
                view.pauseTimers()
            } else if (isGyroEnabled()) {
                tiltSensorController.start()
            }

            view.loadUrl(sceneUrl)
        }

        private fun configureSandboxedSettings(settings: WebSettings) {
            @Suppress("SetJavaScriptEnabled")
            settings.javaScriptEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            @Suppress("DEPRECATION")
            settings.allowFileAccessFromFileURLs = false
            @Suppress("DEPRECATION")
            settings.allowUniversalAccessFromFileURLs = false
            settings.domStorageEnabled = false
            settings.databaseEnabled = false
            settings.cacheMode = WebSettings.LOAD_NO_CACHE
            settings.setSupportZoom(false)
            settings.builtInZoomControls = false
            settings.displayZoomControls = false
            settings.mediaPlaybackRequiresUserGesture = true
        }

        private fun createSandboxedWebViewClient(): WebViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest
            ): WebResourceResponse {
                val url = request.url
                if (url.scheme == "https" && url.host == ASSET_DOMAIN) {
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

            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: WebResourceRequest
            ): Boolean = true

            override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                super.onPageStarted(view, url, favicon)
                if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                    view.evaluateJavascript(bridge.buildDocumentStartScript(), null)
                }
            }

            override fun onPageFinished(view: WebView, url: String?) {
                super.onPageFinished(view, url)
                bridge.markPageReady()
                bridge.dispatchVisibility(isEngineVisible)
                if (isThemeEnabled()) {
                    bridge.dispatchThemeChange(isDarkMode)
                }
            }

            override fun onReceivedError(
                view: WebView,
                request: WebResourceRequest,
                error: WebResourceError
            ) {
                super.onReceivedError(view, request, error)
                if (request.isForMainFrame) {
                    Log.e(TAG, "Main frame load error: ${error.description}")
                    handlePackageRuntimeFailure()
                }
            }

            override fun onRenderProcessGone(
                view: WebView,
                detail: RenderProcessGoneDetail
            ): Boolean {
                Log.e(TAG, "WebView render process gone (didCrash=${detail.didCrash()})")
                handlePackageRuntimeFailure()
                return true
            }
        }

        private fun createErrorCatchingChromeClient(): WebChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean {
                if (consoleMessage.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                    Log.e(
                        TAG,
                        "WebView console error [${consoleMessage.lineNumber()}]: ${consoleMessage.message()}"
                    )
                }
                return true
            }
        }

        private fun enterFallbackMode() {
            if (isFallbackMode || isDestroyed) return
            isFallbackMode = true
            tiltSensorController.stop()
            teardownWebHost()
            fallbackRenderer.draw(surfaceHolder, isDarkMode)
        }

        private fun teardownWebHost() {
            bridge.detach()
            webView?.let { view ->
                view.stopLoading()
                view.removeJavascriptInterface(WallpaperBridge.HOST_INTERFACE_NAME)
                (view.parent as? ViewGroup)?.removeView(view)
                view.destroy()
            }
            webView = null

            presentation?.let { pres ->
                if (pres.isShowing) {
                    pres.dismiss()
                }
            }
            presentation = null

            virtualDisplay?.release()
            virtualDisplay = null
        }
    }
}
