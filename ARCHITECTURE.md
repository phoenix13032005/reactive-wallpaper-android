# Reactive Wallpaper Engine — Phase 1 Architecture

## Overview

Phase 1 implements a minimal, battery-safe Android `WallpaperService` (`ReactiveWallpaperService`) that hosts a sandboxed HTML5/Canvas scene inside a hardware-accelerated `WebView` without internet access or third-party runtime dependencies.

## Component & Threading Model

```
+-------------------------------------------------------------------+
| Android Main Thread (WallpaperService.Engine)                     |
|                                                                   |
|  onSurfaceChanged ──▶ VirtualDisplay ──▶ Presentation ──▶ WebView |
|  onVisibilityChanged(false/true)                                  |
|  onTouchEvent (0..1 normalized, non-consuming)                    |
|  onConfigurationChanged (UI_MODE_NIGHT_MASK)                      |
|                                                                   |
|  TiltSensorController (SensorManager)                             |
|    └─ registered ONLY while visible; deadband + 16ms throttle     |
+-------------------------------+-----------------------------------+
                                |
                                | evaluateJavascript (Main Thread)
                                ▼
+-------------------------------------------------------------------+
| WebView Render Process (Sandboxed)                                |
|                                                                   |
|  WebViewAssetLoader (https://appassets.androidplatform.net/assets)|
|  window.wallpaperBridge (v1.0.0, injected at DOCUMENT_START)      |
|    ├─ getInitialState()                                           |
|    ├─ onVisibilityChange / onPointer / onGyro / onThemeChange     |
|    └─ assets/demo/index.html (Canvas + requestAnimationFrame)     |
+-------------------------------------------------------------------+
```

### 1. Rendering Surface (`VirtualDisplay` + `Presentation`)
- `WallpaperService.Engine` provides a `SurfaceHolder` rather than a `Window`.
- On `onSurfaceChanged`, `ReactiveEngine` creates a private `VirtualDisplay` (`VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY`) backed by `holder.surface`, attaches a `Presentation` window to that display, and hosts a `WebView` inside it.
- This enables hardware-accelerated Canvas/WebGL rendering directly into the wallpaper `Surface` without per-frame main-thread bitmap copies.
- `onSurfaceChanged` resizes the existing `VirtualDisplay` when dimensions change.

### 2. Sandboxing & `window.wallpaperBridge`
- **No network access**: `INTERNET` permission is omitted from `AndroidManifest.xml`. `WebViewClient.shouldInterceptRequest` serves only `https://appassets.androidplatform.net/assets/` via AndroidX `WebViewAssetLoader` and returns HTTP `403` for all other origins. `allowFileAccess`, `allowContentAccess`, `domStorageEnabled`, and `databaseEnabled` are disabled.
- **Document-start injection**: `WallpaperBridge` uses `WebViewCompat.addDocumentStartJavaScript` (with an idempotent `onPageStarted` fallback) so `window.wallpaperBridge` is defined before any scene script executes.
- **Host-side sensors**: `TiltSensorController` prefers `TYPE_GAME_ROTATION_VECTOR` (falling back to `TYPE_ROTATION_VECTOR` / `TYPE_ACCELEROMETER`), normalizes tilt to `[-1, 1]`, and pushes `onGyro` events only when values change beyond a `0.008` deadband at most every `16 ms`.

### 3. Strict Lifecycle & Battery Guardrails
| Lifecycle Event | Host Action | JS Bridge / WebView Action |
|---|---|---|
| `onVisibilityChanged(false)` | Immediately `unregisterListener` on `SensorManager` | Dispatch `onVisibilityChange(false)` (cancels `rAF` -> `0 FPS`), call `webView.onPause()` and `webView.pauseTimers()` |
| `onVisibilityChanged(true)` | Re-register `SensorManager` listener | Call `webView.onResume()` and `webView.resumeTimers()`, dispatch `onVisibilityChange(true)` |
| `onTouchEvent(MotionEvent)` | Normalize `(x, y)` to `0..1`, filter tiny `move` deltas, call `super.onTouchEvent(event)` | Dispatch `onPointer({ x, y, phase })` (`down` / `move` / `up`) |
| `onConfigurationChanged` | Detect `UI_MODE_NIGHT_MASK` | Dispatch `onThemeChange(darkMode)` |
| `onSurfaceDestroyed` / `onDestroy` | Unregister sensors, remove active engine ref, clear `Handler` callbacks | `bridge.detach()`, `webView.destroy()`, `presentation.dismiss()`, `virtualDisplay.release()` |

### 4. Crash & Error Safety
- `WebViewClient.onRenderProcessGone`, main-frame `onReceivedError`, and uncaught JS errors (`window.onerror` / `unhandledrejection` via `@JavascriptInterface`) trigger `enterFallbackMode()`.
- In fallback mode, sensors are stopped, the `VirtualDisplay`/`Presentation`/`WebView` host is torn down, and `FallbackBitmapRenderer` draws the bundled `assets/demo/preview.png` directly onto `SurfaceHolder.lockCanvas()` so the user never sees a blank screen or crash.
