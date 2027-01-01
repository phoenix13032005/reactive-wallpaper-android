package com.reactivewallpaper.engine

import org.json.JSONObject
import java.io.File
import java.nio.charset.StandardCharsets

/**
 * Persists user-customized property values per wallpaper package ID as `properties.json`
 * inside `<wallpapersRoot>/<id>/properties.json`.
 */
class WallpaperPropertyStore(private val wallpapersRoot: File) {

    companion object {
        const val PROPERTIES_FILENAME = "properties.json"

        fun propertiesMapToJson(properties: Map<String, Any?>): JSONObject {
            val json = JSONObject()
            for ((key, value) in properties) {
                when (value) {
                    null -> json.put(key, JSONObject.NULL)
                    is Boolean, is Int, is Long, is Double, is Float, is String -> json.put(key, value)
                    else -> json.put(key, value.toString())
                }
            }
            return json
        }
    }

    fun getDefaults(manifest: WallpaperManifest): Map<String, Any> {
        val result = LinkedHashMap<String, Any>()
        for (prop in manifest.properties) {
            val fallback: Any = when (prop.type) {
                "boolean" -> (prop.defaultValue as? Boolean) ?: false
                "range", "number" -> (prop.defaultValue as? Number)?.toDouble() ?: (prop.min ?: 0.0)
                "color" -> (prop.defaultValue as? String)?.takeIf { it.isNotBlank() } ?: "#60A5FA"
                "select" -> (prop.defaultValue as? String)?.takeIf { it.isNotBlank() }
                    ?: prop.options?.firstOrNull()
                    ?: ""
                else -> prop.defaultValue?.toString() ?: ""
            }
            result[prop.key] = fallback
        }
        return result
    }

    fun loadProperties(manifest: WallpaperManifest): Map<String, Any> {
        val merged = LinkedHashMap(getDefaults(manifest))
        val file = propertiesFileFor(manifest.id)
        if (!file.exists() || !file.isFile) {
            return merged
        }

        val savedJson = try {
            JSONObject(file.readText(StandardCharsets.UTF_8))
        } catch (_: Throwable) {
            return merged
        }

        for (prop in manifest.properties) {
            if (!savedJson.has(prop.key) || savedJson.isNull(prop.key)) continue
            val coerced = coerceValue(prop, savedJson.get(prop.key))
            if (coerced != null) {
                merged[prop.key] = coerced
            }
        }
        return merged
    }

    fun saveProperty(manifest: WallpaperManifest, key: String, value: Any): Map<String, Any> {
        val current = LinkedHashMap(loadProperties(manifest))
        val prop = manifest.properties.firstOrNull { it.key == key }
        if (prop != null) {
            val coerced = coerceValue(prop, value)
            if (coerced != null) {
                current[key] = coerced
                writePropertiesFile(manifest.id, current)
            }
        }
        return current
    }

    fun saveProperties(packageId: String, values: Map<String, Any?>) {
        writePropertiesFile(packageId, values)
    }

    fun resetToDefaults(manifest: WallpaperManifest): Map<String, Any> {
        clearProperties(manifest.id)
        return getDefaults(manifest)
    }

    fun clearProperties(packageId: String) {
        val file = propertiesFileFor(packageId)
        if (file.exists()) {
            file.delete()
        }
    }

    private fun propertiesFileFor(packageId: String): File {
        return File(File(wallpapersRoot, packageId), PROPERTIES_FILENAME)
    }

    private fun writePropertiesFile(packageId: String, values: Map<String, Any?>) {
        val packageDir = File(wallpapersRoot, packageId)
        if (!packageDir.exists()) {
            packageDir.mkdirs()
        }
        val file = File(packageDir, PROPERTIES_FILENAME)
        file.writeText(propertiesMapToJson(values).toString(2), StandardCharsets.UTF_8)
    }

    private fun coerceValue(prop: WallpaperProperty, raw: Any?): Any? {
        if (raw == null) return null
        return when (prop.type) {
            "boolean" -> when (raw) {
                is Boolean -> raw
                is String -> raw.toBooleanStrictOrNull()
                else -> null
            }
            "range", "number" -> {
                val num = when (raw) {
                    is Number -> raw.toDouble()
                    is String -> raw.toDoubleOrNull()
                    else -> null
                } ?: return null
                if (!num.isFinite()) return null
                val minVal = prop.min
                val maxVal = prop.max
                var clamped = num
                if (minVal != null) clamped = maxOf(minVal, clamped)
                if (maxVal != null) clamped = minOf(maxVal, clamped)
                clamped
            }
            "color" -> {
                val s = raw.toString().trim()
                if (s.matches(Regex("^#[0-9a-fA-F]{6}([0-9a-fA-F]{2})?$"))) s.uppercase() else null
            }
            "select" -> {
                val s = raw.toString()
                val options = prop.options
                if (options.isNullOrEmpty() || s in options) s else null
            }
            else -> raw.toString()
        }
    }
}
