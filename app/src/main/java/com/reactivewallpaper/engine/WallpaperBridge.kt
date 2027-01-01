package com.reactivewallpaper.engine

import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebView
import org.json.JSONObject

/**
 * Manages the versioned `window.wallpaperBridge` JavaScript contract and host-to-JS push events.
 * All public dispatch methods are safe to call from any thread and marshal onto the main thread.
 */
class WallpaperBridge(
    private val initialStateProvider: () -> WallpaperStateSnapshot,
    private val onJsError: (String) -> Unit,
    private val onAction: (String) -> Unit = {}
) {
    companion object {
        const val BRIDGE_VERSION = "1.0.0"
        const val HOST_INTERFACE_NAME = "__androidWallpaperHost"
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var webView: WebView? = null
    private var isPageReady = false

    val hostInterface: Any = HostInterface()

    fun attach(view: WebView) {
        webView = view
        isPageReady = false
    }

    fun markPageReady() {
        isPageReady = true
    }

    fun detach() {
        isPageReady = false
        webView = null
        mainHandler.removeCallbacksAndMessages(null)
    }

    /**
     * Generates the bootstrap script injected before page scripts execute so
     * `window.wallpaperBridge` is synchronously available on initial load.
     */
    fun buildDocumentStartScript(): String {
        val initialJson = initialStateProvider().toJsonString()
        return """
            (function() {
              if (window.wallpaperBridge) return;
              var listeners = {
                visibility: [],
                pointer: [],
                gyro: [],
                shake: [],
                theme: [],
                power: [],
                media: [],
                audio: [],
                properties: []
              };
              var currentState = $initialJson;

              function subscribe(bucket, cb) {
                if (typeof cb !== 'function') return function() {};
                bucket.push(cb);
                return function() {
                  var idx = bucket.indexOf(cb);
                  if (idx !== -1) bucket.splice(idx, 1);
                };
              }

              function reportHostError(msg) {
                try {
                  if (window.$HOST_INTERFACE_NAME && window.$HOST_INTERFACE_NAME.reportError) {
                    window.$HOST_INTERFACE_NAME.reportError(String(msg));
                  }
                } catch (_) {}
              }

              function emit(bucket, payload) {
                for (var i = 0; i < bucket.length; i++) {
                  try {
                    bucket[i](payload);
                  } catch (e) {
                    reportHostError(e && e.message ? e.message : e);
                  }
                }
              }

              window.wallpaperBridge = Object.freeze({
                version: "$BRIDGE_VERSION",
                getInitialState: function() {
                  return JSON.parse(JSON.stringify(currentState));
                },
                onVisibilityChange: function(cb) { return subscribe(listeners.visibility, cb); },
                onPointer: function(cb) { return subscribe(listeners.pointer, cb); },
                onGyro: function(cb) { return subscribe(listeners.gyro, cb); },
                onShake: function(cb) { return subscribe(listeners.shake, cb); },
                onThemeChange: function(cb) { return subscribe(listeners.theme, cb); },
                onPowerChange: function(cb) { return subscribe(listeners.power, cb); },
                onMediaChange: function(cb) { return subscribe(listeners.media, cb); },
                onAudioSpectrum: function(cb) { return subscribe(listeners.audio, cb); },
                onPropertiesChange: function(cb) { return subscribe(listeners.properties, cb); },
                sendAction: function(action) {
                  try {
                    if (window.$HOST_INTERFACE_NAME && window.$HOST_INTERFACE_NAME.performAction) {
                      window.$HOST_INTERFACE_NAME.performAction(String(action || ''));
                    }
                  } catch (_) {}
                },
                _dispatch: function(type, payload) {
                  if (type === 'visibility') {
                    currentState.visible = !!payload;
                    emit(listeners.visibility, !!payload);
                  } else if (type === 'pointer') {
                    currentState.pointer = payload;
                    emit(listeners.pointer, payload);
                  } else if (type === 'gyro') {
                    currentState.gyro = payload;
                    emit(listeners.gyro, payload);
                  } else if (type === 'shake') {
                    emit(listeners.shake, payload);
                  } else if (type === 'theme') {
                    currentState.darkMode = !!payload;
                    emit(listeners.theme, !!payload);
                  } else if (type === 'power') {
                    currentState.power = payload || currentState.power;
                    emit(listeners.power, currentState.power);
                  } else if (type === 'media') {
                    currentState.media = payload || currentState.media;
                    emit(listeners.media, currentState.media);
                  } else if (type === 'audio') {
                    currentState.audioAvailable = !!(payload && payload.available !== false);
                    emit(listeners.audio, payload);
                  } else if (type === 'properties') {
                    currentState.properties = payload || {};
                    emit(listeners.properties, JSON.parse(JSON.stringify(currentState.properties)));
                  }
                }
              });

              window.addEventListener('error', function(ev) {
                reportHostError(ev && ev.message ? ev.message : 'Uncaught JS error');
              });
              window.addEventListener('unhandledrejection', function(ev) {
                reportHostError(ev && ev.reason ? ev.reason : 'Unhandled promise rejection');
              });
            })();
        """.trimIndent()
    }

    fun dispatchVisibility(visible: Boolean) {
        dispatchRaw("visibility", if (visible) "true" else "false")
    }

    fun dispatchPointer(pointer: PointerState) {
        dispatchRaw("pointer", pointer.toJson().toString())
    }

    fun dispatchGyro(gyro: GyroState) {
        dispatchRaw("gyro", gyro.toJson().toString())
    }

    fun dispatchShake(intensity: Float) {
        val obj = JSONObject().apply {
            put("intensity", intensity.coerceIn(0f, 1f).toDouble())
        }
        dispatchRaw("shake", obj.toString())
    }

    fun dispatchThemeChange(darkMode: Boolean) {
        dispatchRaw("theme", if (darkMode) "true" else "false")
    }

    fun dispatchPowerChange(power: PowerState) {
        dispatchRaw("power", power.toJson().toString())
    }

    fun dispatchMediaChange(media: MediaState) {
        dispatchRaw("media", media.toJson().toString())
    }

    fun dispatchAudioSpectrum(
        bins: FloatArray,
        available: Boolean = true,
        rms: Float = 0f,
        source: String = if (available) "mic" else "none",
        waveform: FloatArray = FloatArray(0)
    ) {
        val arr = org.json.JSONArray()
        for (b in bins) arr.put(b.toDouble())
        val waveArr = org.json.JSONArray()
        for (w in waveform) waveArr.put(w.toDouble())
        val obj = JSONObject().apply {
            put("available", available)
            put("rms", rms.toDouble())
            put("source", source)
            put("bins", arr)
            put("waveform", waveArr)
        }
        dispatchRaw("audio", obj.toString())
    }

    fun dispatchPropertiesChange(properties: Map<String, Any?>) {
        dispatchRaw("properties", serializePropertiesPayload(properties))
    }

    fun serializePropertiesPayload(properties: Map<String, Any?>): String {
        return WallpaperPropertyStore.propertiesMapToJson(properties).toString()
    }

    private fun dispatchRaw(type: String, jsonPayload: String) {
        val script = "window.wallpaperBridge&&window.wallpaperBridge._dispatch('$type',$jsonPayload);"
        if (Looper.myLooper() == Looper.getMainLooper()) {
            evaluateIfReady(script)
        } else {
            mainHandler.post { evaluateIfReady(script) }
        }
    }

    private fun evaluateIfReady(script: String) {
        val view = webView ?: return
        if (!isPageReady) return
        view.evaluateJavascript(script, null)
    }

    private inner class HostInterface {
        @JavascriptInterface
        fun getInitialStateJson(): String = initialStateProvider().toJsonString()

        @JavascriptInterface
        fun reportError(message: String?) {
            val safeMessage = message?.take(512) ?: "Unknown JS error"
            mainHandler.post { onJsError(safeMessage) }
        }

        @JavascriptInterface
        fun performAction(action: String?) {
            val safeAction = action?.trim()?.take(64) ?: return
            if (safeAction.isNotEmpty()) {
                mainHandler.post { onAction(safeAction) }
            }
        }
    }
}
