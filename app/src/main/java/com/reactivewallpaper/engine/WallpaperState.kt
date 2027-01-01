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

data class WallpaperStateSnapshot(
    val visible: Boolean = false,
    val targetFps: Int = 60,
    val darkMode: Boolean = false,
    val pointer: PointerState = PointerState(),
    val gyro: GyroState = GyroState(),
    val properties: Map<String, Any?> = emptyMap()
) {
    fun toJsonString(): String = JSONObject().apply {
        put("visible", visible)
        put("targetFps", targetFps)
        put("darkMode", darkMode)
        put("pointer", pointer.toJson())
        put("gyro", gyro.toJson())
        put("properties", WallpaperPropertyStore.propertiesMapToJson(properties))
    }.toString()
}
