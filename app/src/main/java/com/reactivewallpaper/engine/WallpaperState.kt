package com.reactivewallpaper.engine

import org.json.JSONObject

data class PointerState(
    val x: Float = 0.5f,
    val y: Float = 0.5f,
    val phase: String = "up"
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("x", x.toDouble())
        put("y", y.toDouble())
        put("phase", phase)
    }
}

data class GyroState(
    val x: Float = 0f,
    val y: Float = 0f,
    val z: Float = 0f
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("x", x.toDouble())
        put("y", y.toDouble())
        put("z", z.toDouble())
    }
}

data class PowerState(
    val isPowerSaveMode: Boolean = false,
    val thermalStatus: String = "nominal",
    val batteryLevel: Int = 100,
    val isCharging: Boolean = false
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("isPowerSaveMode", isPowerSaveMode)
        put("thermalStatus", thermalStatus)
        put("batteryLevel", batteryLevel)
        put("isCharging", isCharging)
    }
}

data class MediaState(
    val isPlaying: Boolean = false,
    val title: String = "",
    val artist: String = "",
    val accentColor: String? = null
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("isPlaying", isPlaying)
        put("title", title)
        put("artist", artist)
        if (accentColor != null) {
            put("accentColor", accentColor)
        } else {
            put("accentColor", JSONObject.NULL)
        }
    }
}

data class WallpaperStateSnapshot(
    val visible: Boolean = false,
    val targetFps: Int = 60,
    val darkMode: Boolean = false,
    val pointer: PointerState = PointerState(),
    val gyro: GyroState = GyroState(),
    val power: PowerState = PowerState(),
    val media: MediaState = MediaState(),
    val audioAvailable: Boolean = false,
    val properties: Map<String, Any?> = emptyMap()
) {
    fun toJsonString(): String = JSONObject().apply {
        put("visible", visible)
        put("targetFps", targetFps)
        put("darkMode", darkMode)
        put("pointer", pointer.toJson())
        put("gyro", gyro.toJson())
        put("power", power.toJson())
        put("media", media.toJson())
        put("audioAvailable", audioAvailable)
        put("properties", WallpaperPropertyStore.propertiesMapToJson(properties))
    }.toString()
}
