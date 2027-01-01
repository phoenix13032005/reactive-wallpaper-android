package com.reactivewallpaper.engine

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Metadata and runtime contract for a v1 `.wwp` (Web Wallpaper Package) `manifest.json`.
 */
data class WallpaperManifest(
    val schemaVersion: Int,
    val id: String,
    val name: String,
    val version: String,
    val author: WallpaperAuthor,
    val license: String,
    val type: String,
    val entry: String,
    val preview: String,
    val capabilities: WallpaperCapabilities,
    val performance: WallpaperPerformance,
    val properties: List<WallpaperProperty> = emptyList()
)

data class WallpaperAuthor(
    val name: String,
    val url: String? = null
)

data class WallpaperCapabilities(
    val pointer: Boolean = false,
    val gyro: Boolean = false,
    val theme: Boolean = false,
    val power: Boolean = false,
    val media: Boolean = false,
    val audio: Boolean = false
)

data class WallpaperPerformance(
    val recommendedFps: Int = 60,
    val maxFps: Int = 60,
    val pauseWhenHidden: Boolean = true,
    val requiresWebGl: Boolean = false
)

data class WallpaperProperty(
    val key: String,
    val label: String,
    val type: String,
    val min: Double? = null,
    val max: Double? = null,
    val step: Double? = null,
    val defaultValue: Any? = null,
    val options: List<String>? = null
)

class ManifestValidationException(message: String, cause: Throwable? = null) : Exception(message, cause)

object WallpaperManifestParser {

    const val SUPPORTED_SCHEMA_VERSION = 1
    const val SUPPORTED_TYPE = "web"
    const val DEFAULT_ENTRY = "index.html"
    const val DEFAULT_PREVIEW = "preview.png"

    private val VALID_ID_REGEX = Regex("^[a-zA-Z0-9][a-zA-Z0-9._-]{0,127}$")
    private val VALID_PROPERTY_TYPES = setOf("number", "range", "boolean", "color", "select", "string")

    @Throws(ManifestValidationException::class)
    fun parse(jsonText: String): WallpaperManifest {
        val root = try {
            JSONObject(jsonText)
        } catch (e: JSONException) {
            throw ManifestValidationException("Invalid manifest.json syntax: ${e.message}", e)
        }

        if (!root.has("schemaVersion")) {
            throw ManifestValidationException("Missing required field 'schemaVersion'.")
        }
        val schemaVersion = root.optInt("schemaVersion", -1)
        if (schemaVersion != SUPPORTED_SCHEMA_VERSION || root.opt("schemaVersion") !is Number) {
            throw ManifestValidationException(
                "Unsupported schemaVersion '$schemaVersion'. Expected schemaVersion == $SUPPORTED_SCHEMA_VERSION."
            )
        }

        val id = requireNonBlankString(root, "id")
        if (!VALID_ID_REGEX.matches(id) || id.contains("..") || id.endsWith(".")) {
            throw ManifestValidationException(
                "Invalid package id '$id'. Must be alphanumeric with '.', '-', or '_' and no '..'."
            )
        }

        val name = requireNonBlankString(root, "name")
        val version = requireNonBlankString(root, "version")
        val license = requireNonBlankString(root, "license")

        val type = requireNonBlankString(root, "type").lowercase()
        if (type != SUPPORTED_TYPE) {
            throw ManifestValidationException(
                "Unsupported wallpaper type '$type'. Only '$SUPPORTED_TYPE' packages are supported in this version."
            )
        }

        val authorObj = root.optJSONObject("author")
            ?: throw ManifestValidationException("Missing or invalid 'author' object.")
        val authorName = requireNonBlankString(authorObj, "name", context = "author.name")
        val authorUrl = authorObj.optString("url", "").trim().ifEmpty { null }

        val entry = root.optString("entry", DEFAULT_ENTRY).trim().ifEmpty { DEFAULT_ENTRY }
        validateRelativeAssetPath(entry, "entry")

        val preview = root.optString("preview", DEFAULT_PREVIEW).trim().ifEmpty { DEFAULT_PREVIEW }
        validateRelativeAssetPath(preview, "preview")

        val capabilities = parseCapabilities(root.optJSONObject("capabilities"))
        val performance = parsePerformance(root.optJSONObject("performance"))
        val properties = parseProperties(root.optJSONArray("properties"))

        return WallpaperManifest(
            schemaVersion = schemaVersion,
            id = id,
            name = name,
            version = version,
            author = WallpaperAuthor(name = authorName, url = authorUrl),
            license = license,
            type = type,
            entry = entry,
            preview = preview,
            capabilities = capabilities,
            performance = performance,
            properties = properties
        )
    }

    private fun parseCapabilities(obj: JSONObject?): WallpaperCapabilities {
        if (obj == null) return WallpaperCapabilities()
        return WallpaperCapabilities(
            pointer = obj.optBoolean("pointer", false),
            gyro = obj.optBoolean("gyro", false),
            theme = obj.optBoolean("theme", false),
            power = obj.optBoolean("power", false),
            media = obj.optBoolean("media", false),
            audio = obj.optBoolean("audio", false)
        )
    }

    private fun parsePerformance(obj: JSONObject?): WallpaperPerformance {
        if (obj == null) return WallpaperPerformance()
        val recommendedFps = obj.optInt("recommendedFps", 60).coerceIn(1, 120)
        val maxFps = obj.optInt("maxFps", recommendedFps).coerceIn(recommendedFps, 120)
        val pauseWhenHidden = obj.optBoolean("pauseWhenHidden", true)
        val requiresWebGl = obj.optBoolean("requiresWebGl", false)
        return WallpaperPerformance(
            recommendedFps = recommendedFps,
            maxFps = maxFps,
            pauseWhenHidden = pauseWhenHidden,
            requiresWebGl = requiresWebGl
        )
    }

    private fun parseProperties(array: JSONArray?): List<WallpaperProperty> {
        if (array == null) return emptyList()
        val result = ArrayList<WallpaperProperty>(array.length())
        val seenKeys = HashSet<String>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i)
                ?: throw ManifestValidationException("Invalid property descriptor at index $i.")
            val key = requireNonBlankString(item, "key", context = "properties[$i].key")
            if (!seenKeys.add(key)) {
                throw ManifestValidationException("Duplicate property key '$key'.")
            }
            val label = requireNonBlankString(item, "label", context = "properties[$i].label")
            val propType = requireNonBlankString(item, "type", context = "properties[$i].type").lowercase()
            if (propType !in VALID_PROPERTY_TYPES) {
                throw ManifestValidationException(
                    "Unsupported property type '$propType' for property '$key'."
                )
            }

            val min = if (item.has("min") && !item.isNull("min")) item.optDouble("min") else null
            val max = if (item.has("max") && !item.isNull("max")) item.optDouble("max") else null
            val step = if (item.has("step") && !item.isNull("step")) item.optDouble("step") else null
            val defaultVal = if (item.has("default") && !item.isNull("default")) item.get("default") else null

            val options = item.optJSONArray("options")?.let { optArr ->
                List(optArr.length()) { idx -> optArr.optString(idx) }.filter { it.isNotBlank() }
            }

            result.add(
                WallpaperProperty(
                    key = key,
                    label = label,
                    type = propType,
                    min = min,
                    max = max,
                    step = step,
                    defaultValue = defaultVal,
                    options = options
                )
            )
        }
        return result
    }

    private fun requireNonBlankString(
        obj: JSONObject,
        field: String,
        context: String = field
    ): String {
        if (!obj.has(field) || obj.isNull(field)) {
            throw ManifestValidationException("Missing required field '$context'.")
        }
        val value = obj.optString(field, "").trim()
        if (value.isEmpty()) {
            throw ManifestValidationException("Field '$context' must not be blank.")
        }
        return value
    }

    fun validateRelativeAssetPath(path: String, fieldName: String) {
        if (path.isBlank()) {
            throw ManifestValidationException("Field '$fieldName' must not be blank.")
        }
        if (path.startsWith("/") || path.startsWith("\\") || path.contains("\\") || path.contains('\u0000')) {
            throw ManifestValidationException("Invalid relative path '$path' for '$fieldName'.")
        }
        val segments = path.split("/")
        if (segments.any { it.isEmpty() || it == "." || it == ".." }) {
            throw ManifestValidationException("Path traversal or invalid segment in '$fieldName': '$path'.")
        }
    }
}
