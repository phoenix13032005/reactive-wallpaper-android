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
- `WebViewClient.onRenderProcessGone`, main-frame `onReceivedError`, and uncaught JS errors (`window.onerror` / `unhandledrejection` via `@JavascriptInterface`) trigger `handlePackageRuntimeFailure()`, which falls back to the built-in demo package or `enterFallbackMode()`.
- In fallback mode, sensors are stopped, the `VirtualDisplay`/`Presentation`/`WebView` host is torn down, and `FallbackBitmapRenderer` draws the active package's `preview.png` (or the bundled `assets/demo/preview.png`) directly onto `SurfaceHolder.lockCanvas()` so the user never sees a blank screen or crash.

---

## Phase 2 — `.wwp` Package Format, Safe Importer & Dynamic Loader

### 1. Internal Storage Layout
All active wallpaper packages—including the bundled `assets/demo/` package materialized on first load—are served through the same app-internal storage path:

```
<context.filesDir>/
└── wallpapers/
    ├── com.reactivewallpaper.demo/      # Materialized built-in demo package
    │   ├── manifest.json
    │   ├── index.html
    │   └── preview.png
    └── <package-id>/                    # Imported .wwp/.zip packages
        ├── manifest.json                # Schema v1 metadata & capabilities
        ├── <entry>                      # e.g. index.html
        └── <preview>                    # e.g. preview.png
```

- `WallpaperRepository` persists the active package ID in `SharedPreferences` (`reactive_wallpaper_prefs` / `active_wallpaper_id`) so `ReactiveWallpaperService` restores it across reboots and restarts, and notifies running engines via `OnSharedPreferenceChangeListener`.
- `ReactiveEngine` mounts the active package directory via `WebViewAssetLoader.InternalStoragePathHandler` at `https://appassets.androidplatform.net/package/` while keeping `allowFileAccess = false` and returning HTTP `403` for all external/network origins.

### 2. Import & Validation Pipeline (`WallpaperPackageImporter`)
```
  SAF Uri (OpenDocument)
         │
         ▼
  ZipInputStream ──▶ [Path & Symlink Guard] ──▶ [150 MB / 2,000-entry Cap]
         │                                               │
         ▼                                               ▼
  Unpack to wallpapers/.tmp-<uuid>/             Any violation -> abort & delete .tmp
         │
         ▼
  WallpaperManifestParser.parse(manifest.json)
    ├─ schemaVersion == 1, safe id, type == "web"
    └─ verify entry & preview files exist inside .tmp-<uuid>/
         │
         ▼
  Atomic rename .tmp-<uuid>/ -> wallpapers/<id>/ (with backup swap if updating)
```

### 3. Capability-Gating Flow
- **`capabilities.gyro`**: `TiltSensorController` is registered on `onVisibilityChanged(true)` **only** when `gyro == true`, and always unregistered when hidden or destroyed.
- **`capabilities.pointer`**: `ReactiveEngine` calls `setTouchEventsEnabled(capabilities.pointer)` and forwards normalized `onPointer` events to `WallpaperBridge` **only** when `pointer == true`.
- **`capabilities.theme`**: `onConfigurationChanged` dispatches `onThemeChange(darkMode)` to JS when `theme == true` (host background/fallback colors still adapt to dark mode).

---

## Phase 3 — Compose Gallery, Dynamic Properties & Live Bridge Sync

### 1. 2-Screen Compose Navigation Flow
```
  GalleryScreen (Home)
   ├─ LazyVerticalGrid of installed packages (preview.png, name, author, version, Active badge)
   ├─ FAB: Import .wwp / .zip (SAF OpenDocument -> WallpaperPackageImporter -> inline error banner)
   ├─ TopBar: Apply (launches system live wallpaper picker)
   └─ Tap card ──▶ WallpaperDetailScreen (packageId)
                    ├─ Static preview.png <-> Sandboxed Live WebView Preview toggle
                    ├─ Metadata & capability chips
                    ├─ Dynamic Properties Panel (from manifest.json `properties`)
                    │   ├─ range/number -> Slider
                    │   ├─ boolean -> Switch
                    │   ├─ color -> Swatches + Hex input
                    │   └─ select -> SegmentedButtons / Dropdown
                    └─ Actions: Set Active & Apply | Reset to Defaults | Delete (non-built-in)
```

### 2. Live Property Sync Path (Zero WebView Reload)
```
  Compose Control (Slider / Switch / Color / Select)
         │
         ▼
  WallpaperRepository.updateProperty(manifest, key, value)
         ├─▶ WallpaperPropertyStore -> writes wallpapers/<id>/properties.json
         └─▶ If active package: bumps `properties_revision` in SharedPreferences
                   │
                   ▼
  ReactiveWallpaperService.ReactiveEngine (OnSharedPreferenceChangeListener)
         │
         ▼
  WallpaperBridge.dispatchPropertiesChange(properties)
         └─▶ window.wallpaperBridge._dispatch('properties', {...})
               └─▶ Scene receives `onPropertiesChange(props)` live at 60 FPS
```

### 3. Safe Deletion
- `WallpaperRepository.deletePackage(id)` refuses to delete the built-in demo, removes `wallpapers/<id>/` (including `properties.json`), and—if the deleted package was active—automatically switches `active_wallpaper_id` back to the built-in demo so `ReactiveWallpaperService` reloads cleanly without a missing-file state.


### 5. Opt-In Media Session & Microphone Reactivity
- **Media Metadata (`MediaSessionObserver` + `NowPlayingNotificationListener`)**: Disabled by default (`EngineSettingsStore`). When opted in and granted Notification Listener access, `MediaSessionObserver` listens to `MediaSessionManager` for active playback (`title`, `artist`, `packageName`, `isPlaying`, `positionMs`, `durationMs`, downscaled `artworkDataUrl` / `appIconDataUrl`, and optional local `.lrc`/`.json` timed lyrics from `LyricsCache`).
- **Microphone Spectrum (`MicSpectrumController`)**: Disabled by default and gated behind `RECORD_AUDIO` + user opt-in. Uses `AudioRecord` (16 kHz mono) with a lightweight 24-bin Goertzel/EMA analyzer on a background thread.
- **Strict Battery Guardrails**: Both `MicSpectrumController` and `MediaSessionObserver` (including its 1 Hz progress ticker) are immediately stopped on `onVisibilityChanged(false)`, `Intent.ACTION_SCREEN_OFF`, `onSurfaceDestroyed`, and `onDestroy`.
