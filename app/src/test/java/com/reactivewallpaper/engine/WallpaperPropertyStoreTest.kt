package com.reactivewallpaper.engine

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class WallpaperPropertyStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun sampleManifest(id: String = "com.example.test"): WallpaperManifest {
        return WallpaperManifest(
            schemaVersion = 1,
            id = id,
            name = "Test Pack",
            version = "1.0.0",
            author = WallpaperAuthor(name = "Tester"),
            license = "MIT",
            type = "web",
            entry = "index.html",
            preview = "preview.png",
            capabilities = WallpaperCapabilities(pointer = true, gyro = true, theme = true),
            performance = WallpaperPerformance(),
            properties = listOf(
                WallpaperProperty(
                    key = "accentColor",
                    label = "Accent Color",
                    type = "color",
                    defaultValue = "#60A5FA"
                ),
                WallpaperProperty(
                    key = "motionSpeed",
                    label = "Motion Speed",
                    type = "range",
                    min = 0.2,
                    max = 2.5,
                    step = 0.1,
                    defaultValue = 1.0
                ),
                WallpaperProperty(
                    key = "gyroEnabled",
                    label = "Gyro Parallax",
                    type = "boolean",
                    defaultValue = true
                ),
                WallpaperProperty(
                    key = "visualStyle",
                    label = "Visual Style",
                    type = "select",
                    defaultValue = "Constellation",
                    options = listOf("Constellation", "Aurora", "Minimal")
                )
            )
        )
    }

    @Test
    fun `loadProperties returns manifest defaults when no saved file exists`() {
        val root = tempFolder.newFolder("wallpapers")
        val store = WallpaperPropertyStore(root)
        val manifest = sampleManifest()

        val loaded = store.loadProperties(manifest)
        assertEquals("#60A5FA", loaded["accentColor"])
        assertEquals(1.0, loaded["motionSpeed"] as Double, 0.0001)
        assertEquals(true, loaded["gyroEnabled"])
        assertEquals("Constellation", loaded["visualStyle"])
    }

    @Test
    fun `saveProperty persists values and clamps out-of-range numbers`() {
        val root = tempFolder.newFolder("wallpapers")
        val store = WallpaperPropertyStore(root)
        val manifest = sampleManifest()

        store.saveProperty(manifest, "accentColor", "#34d399")
        store.saveProperty(manifest, "motionSpeed", 9.9) // should clamp to max 2.5
        store.saveProperty(manifest, "gyroEnabled", false)
        store.saveProperty(manifest, "visualStyle", "Aurora")

        val reloaded = store.loadProperties(manifest)
        assertEquals("#34D399", reloaded["accentColor"])
        assertEquals(2.5, reloaded["motionSpeed"] as Double, 0.0001)
        assertEquals(false, reloaded["gyroEnabled"])
        assertEquals("Aurora", reloaded["visualStyle"])
    }

    @Test
    fun `resetToDefaults deletes saved file and restores manifest defaults`() {
        val root = tempFolder.newFolder("wallpapers")
        val store = WallpaperPropertyStore(root)
        val manifest = sampleManifest()

        store.saveProperty(manifest, "motionSpeed", 2.1)
        val savedFile = File(File(root, manifest.id), WallpaperPropertyStore.PROPERTIES_FILENAME)
        assertTrue(savedFile.exists())

        val reset = store.resetToDefaults(manifest)
        assertFalse(savedFile.exists())
        assertEquals(1.0, reset["motionSpeed"] as Double, 0.0001)
    }

    @Test
    fun `clearProperties removes persisted properties file`() {
        val root = tempFolder.newFolder("wallpapers")
        val store = WallpaperPropertyStore(root)
        val manifest = sampleManifest()

        store.saveProperty(manifest, "gyroEnabled", false)
        val savedFile = File(File(root, manifest.id), WallpaperPropertyStore.PROPERTIES_FILENAME)
        assertTrue(savedFile.exists())

        store.clearProperties(manifest.id)
        assertFalse(savedFile.exists())
    }

    @Test
    fun `properties serialize cleanly for onPropertiesChange and getInitialState`() {
        val props = linkedMapOf<String, Any?>(
            "accentColor" to "#F472B6",
            "motionSpeed" to 1.75,
            "gyroEnabled" to false,
            "visualStyle" to "Minimal"
        )

        val payloadJson = WallpaperPropertyStore.propertiesMapToJson(props)
        assertEquals("#F472B6", payloadJson.getString("accentColor"))
        assertEquals(1.75, payloadJson.getDouble("motionSpeed"), 0.0001)
        assertEquals(false, payloadJson.getBoolean("gyroEnabled"))
        assertEquals("Minimal", payloadJson.getString("visualStyle"))

        val snapshot = WallpaperStateSnapshot(
            visible = true,
            targetFps = 60,
            darkMode = true,
            properties = props
        )
        val snapshotObj = JSONObject(snapshot.toJsonString())
        val embeddedProps = snapshotObj.getJSONObject("properties")
        assertEquals("#F472B6", embeddedProps.getString("accentColor"))
        assertEquals(1.75, embeddedProps.getDouble("motionSpeed"), 0.0001)
        assertEquals(false, embeddedProps.getBoolean("gyroEnabled"))
        assertEquals("Minimal", embeddedProps.getString("visualStyle"))
    }
}
