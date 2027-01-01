package com.reactivewallpaper.engine

import android.app.Presentation
import android.content.Context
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
        private const val SCENE_URL = "https://$ASSET_DOMAIN/assets/demo/index.html"
        private const val TARGET_FPS = 60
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
        private val assetLoader by lazy {
            WebViewAssetLoader.Builder()
                .setDomain(ASSET_DOMAIN)
                .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this@ReactiveWallpaperService))
                .build()
        }
        private val fallbackRenderer by lazy {
            FallbackBitmapRenderer(this@ReactiveWallpaperService)
        }

        private var surfaceWidth = 0
        private var surfaceHeight = 0
        private var isEngineVisible = false
        private var isDarkMode = false
        private var isFallbackMode = false
        private var isDestroyed = false

        private var lastPointer = PointerState()
        private var lastGyro = GyroState()

        private var virtualDisplay: VirtualDisplay? = null
        private var presentation: Presentation? = null
        private var webView: WebView? = null

        private val bridge = WallpaperBridge(
            initialStateProvider = {
                WallpaperStateSnapshot(
                    visible = isEngineVisible,
                    targetFps = TARGET_FPS,
                    darkMode = isDarkMode,
                    pointer = lastPointer,
                    gyro = lastGyro
                )
            },
            onJsError = { message ->
                Log.e(TAG, "JS runtime error reported: $message")
                enterFallbackMode()
            }
        )

        private val tiltSensorController by lazy {
            TiltSensorController(this@ReactiveWallpaperService) { gyro ->
                lastGyro = gyro
                if (isEngineVisible && !isFallbackMode) {
                    bridge.dispatchGyro(gyro)
                }
            }
        }

        override fun onCreate(surfaceHolder: SurfaceHolder) {
            super.onCreate(surfaceHolder)
            isDarkMode = isNightMode(resources.configuration)
            setTouchEventsEnabled(true)
            activeEngines.add(this)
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
                tiltSensorController.start()
                bridge.dispatchVisibility(true)
            } else {
                tiltSensorController.stop()
                bridge.dispatchVisibility(false)
                webView?.onPause()
                webView?.pauseTimers()
            }
        }

        override fun onTouchEvent(event: MotionEvent) {
            if (isEngineVisible && !isFallbackMode && surfaceWidth > 0 && surfaceHeight > 0) {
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
            } else {
                bridge.dispatchThemeChange(darkMode)
            }
        }

        override fun onSurfaceDestroyed(holder: SurfaceHolder) {
            tiltSensorController.stop()
            teardownWebHost()
            super.onSurfaceDestroyed(holder)
        }

        override fun onDestroy() {
            isDestroyed = true
            activeEngines.remove(this)
            tiltSensorController.stop()
            teardownWebHost()
            fallbackRenderer.release()
            mainHandler.removeCallbacksAndMessages(null)
            super.onDestroy()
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
            } else {
                tiltSensorController.start()
            }

            view.loadUrl(SCENE_URL)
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
                bridge.dispatchThemeChange(isDarkMode)
            }

            override fun onReceivedError(
                view: WebView,
                request: WebResourceRequest,
                error: WebResourceError
            ) {
                super.onReceivedError(view, request, error)
                if (request.isForMainFrame) {
                    Log.e(TAG, "Main frame load error: ${error.description}")
                    enterFallbackMode()
                }
            }

            override fun onRenderProcessGone(
                view: WebView,
                detail: RenderProcessGoneDetail
            ): Boolean {
                Log.e(TAG, "WebView render process gone (didCrash=${detail.didCrash()})")
                enterFallbackMode()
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
