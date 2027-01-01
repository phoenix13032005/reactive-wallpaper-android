# Reactive Wallpaper Engine (Android)

An open-source, battery-safe, 100% offline Android live wallpaper engine built with `WallpaperService`, sandboxed `WebView` (`WebViewAssetLoader`), Jetpack Compose (Material 3), and the `.wwp` (Web Wallpaper Package) format.

## Built-in Wallpapers

The app ships with **6 built-in wallpapers** out of the box—each self-contained, offline, and customizable from the Gallery:

| ID | Name | Capabilities | Description |
|---|---|---|---|
| `com.reactivewallpaper.demo` | **Constellation Demo** | `pointer`, `gyro`, `theme` | Interactive particle constellation with touch ripples, gyro parallax, and live style controls. |
| `kintsugi-tide` | **Kintsugi Tide** | `pointer`, `gyro`, `theme`, `power` | Ink-and-gold fluid advection simulation with shockwave taps, tilt gravity, and fracture lines. |
| `cymatic-cathedral` | **Cymatic Cathedral** | `pointer`, `theme`, `power`, `media`, `audio` | Audio-reactive Chladni standing-wave rose window with EMA-smoothed spectrum bins and idle LFO. |
| `monolith-refraction` | **Monolith Refraction** | `pointer`, `gyro`, `theme`, `power` | Raymarched 3D SDF glass monolith with chromatic edge dispersion, caustics, and spring-damped tilt. |
| `monsoon-lanterns` | **Monsoon Lanterns** | `pointer`, `gyro`, `theme`, `power` | Multi-plane parallax paper lanterns rising through wind-sheared rain and battery-tinted mist. |
| `chronicle-oscilloscope` | **Chronicle Oscilloscope** | `pointer`, `theme`, `power`, `media`, `audio` | Swiss-editorial drafting sheet with hairline Bezier telemetry ribbons, micro-grid, and tabular clock. |

## Packaging & Validation

To validate all default wallpapers and build flat `.wwp` archives under `wallpapers/dist/`:

```bash
python3 scripts/package_wallpapers.py
```

## Build & Test

```bash
./gradlew testDebugUnitTest assembleDebug
```

## Opt-In Media & Audio Reactivity
- **Now-Playing Metadata**: Enable **Now-Playing Metadata** in the app and grant Notification Listener access so Android's `MediaSessionManager` can surface active track info, artwork, and progress in `chronicle-oscilloscope`.
- **Microphone Reactivity**: Enable **Microphone Reactivity** and grant `RECORD_AUDIO` for live spectrum-driven oscilloscope ribbons (automatically paused when hidden or screen-off).
