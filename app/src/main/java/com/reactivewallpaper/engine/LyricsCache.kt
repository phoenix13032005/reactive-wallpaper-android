package com.reactivewallpaper.engine

import android.content.Context
import org.json.JSONArray
import java.io.File

/**
 * Loads optional local/cached timed lyrics (.lrc or .json) from `filesDir/lyrics/`.
 * Returns an empty list when no matching lyrics file is cached.
 */
object LyricsCache {

    private val LRC_LINE_REGEX = Regex("""^\[(\d{1,2}):(\d{2})(?:\.(\d{1,3}))?](.*)$""")

    fun loadForTrack(context: Context, title: String, artist: String): List<LyricLine> {
        if (title.isBlank()) return emptyList()
        val dir = File(context.filesDir, "lyrics")
        if (!dir.exists() || !dir.isDirectory) return emptyList()

        val key = sanitizeKey("${artist}_$title")
        val titleKey = sanitizeKey(title)
        val candidates = listOf(
            File(dir, "$key.lrc"),
            File(dir, "$key.json"),
            File(dir, "$titleKey.lrc"),
            File(dir, "$titleKey.json")
        )

        val file = candidates.firstOrNull { it.isFile && it.canRead() } ?: return emptyList()
        return try {
            val raw = file.readText()
            if (file.extension.equals("json", ignoreCase = true)) {
                parseJsonLyrics(raw)
            } else {
                parseLrc(raw)
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    fun parseLrc(raw: String): List<LyricLine> {
        val result = mutableListOf<LyricLine>()
        for (line in raw.lineSequence()) {
            val trimmed = line.trim()
            val match = LRC_LINE_REGEX.matchEntire(trimmed) ?: continue
            val min = match.groupValues[1].toLongOrNull() ?: continue
            val sec = match.groupValues[2].toLongOrNull() ?: continue
            val fracStr = match.groupValues[3]
            val millis = when (fracStr.length) {
                0 -> 0L
                1 -> (fracStr.toLongOrNull() ?: 0L) * 100L
                2 -> (fracStr.toLongOrNull() ?: 0L) * 10L
                else -> fracStr.take(3).toLongOrNull() ?: 0L
            }
            val text = match.groupValues[4].trim()
            if (text.isNotEmpty()) {
                result.add(LyricLine(timeMs = min * 60_000L + sec * 1_000L + millis, text = text))
            }
        }
        return result.sortedBy { it.timeMs }
    }

    fun parseJsonLyrics(raw: String): List<LyricLine> {
        val arr = JSONArray(raw)
        val result = mutableListOf<LyricLine>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val timeMs = obj.optLong("timeMs", -1L)
            val text = obj.optString("text", "").trim()
            if (timeMs >= 0L && text.isNotEmpty()) {
                result.add(LyricLine(timeMs = timeMs, text = text))
            }
        }
        return result.sortedBy { it.timeMs }
    }

    private fun sanitizeKey(input: String): String {
        return input.lowercase()
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
            .take(80)
    }
}
