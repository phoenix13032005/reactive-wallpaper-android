package com.reactivewallpaper.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class WallpaperPackageImporterTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `valid wwp package imports cleanly and unpacks into id directory`() {
        val wallpapersRoot = tempFolder.newFolder("wallpapers")
        val importer = WallpaperPackageImporter(wallpapersRoot)

        val manifestJson = """
            {
              "schemaVersion": 1,
              "id": "com.example.nebula-v1",
              "name": "Nebula Drift",
              "version": "1.2.0",
              "author": {
                "name": "Jane Doe",
                "url": "https://example.com"
              },
              "license": "MIT",
              "type": "web",
              "entry": "index.html",
              "preview": "preview.png",
              "capabilities": {
                "pointer": true,
                "gyro": false,
                "theme": true,
                "power": false,
                "media": false,
                "audio": false
              },
              "performance": {
                "recommendedFps": 45,
                "maxFps": 60,
                "pauseWhenHidden": true,
                "requiresWebGl": true
              },
              "properties": [
                {
                  "key": "speed",
                  "label": "Drift Speed",
                  "type": "range",
                  "min": 0.1,
                  "max": 2.0,
                  "step": 0.1,
                  "default": 1.0
                }
              ]
            }
        """.trimIndent()

        val zipBytes = buildZip(
            "manifest.json" to manifestJson.toByteArray(StandardCharsets.UTF_8),
            "index.html" to "<html><body>Nebula</body></html>".toByteArray(StandardCharsets.UTF_8),
            "preview.png" to byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47)
        )

        val result = importer.importFromStream(ByteArrayInputStream(zipBytes))
        assertTrue("Expected Success, got $result", result is WallpaperPackageImporter.ImportResult.Success)
        val success = result as WallpaperPackageImporter.ImportResult.Success

        assertEquals("com.example.nebula-v1", success.manifest.id)
        assertEquals("Nebula Drift", success.manifest.name)
        assertEquals(true, success.manifest.capabilities.pointer)
        assertEquals(false, success.manifest.capabilities.gyro)
        assertEquals(45, success.manifest.performance.recommendedFps)
        assertEquals(1, success.manifest.properties.size)
        assertEquals("speed", success.manifest.properties[0].key)

        assertTrue(File(success.packageDir, "index.html").exists())
        assertTrue(File(success.packageDir, "preview.png").exists())
        assertNoTempDirsRemain(wallpapersRoot)
    }

    @Test
    fun `missing manifest json at root fails validation`() {
        val wallpapersRoot = tempFolder.newFolder("wallpapers")
        val importer = WallpaperPackageImporter(wallpapersRoot)

        val zipBytes = buildZip(
            "index.html" to "<html></html>".toByteArray(StandardCharsets.UTF_8),
            "preview.png" to byteArrayOf(1, 2, 3)
        )

        val result = importer.importFromStream(ByteArrayInputStream(zipBytes))
        assertTrue(result is WallpaperPackageImporter.ImportResult.Failure)
        val failure = result as WallpaperPackageImporter.ImportResult.Failure
        assertTrue(failure.message.contains("manifest.json", ignoreCase = true))
        assertNoTempDirsRemain(wallpapersRoot)
    }

    @Test
    fun `path traversal zip slip attack is rejected before writing`() {
        val wallpapersRoot = tempFolder.newFolder("wallpapers")
        val importer = WallpaperPackageImporter(wallpapersRoot)
        val outsideTarget = File(tempFolder.root, "pwned.txt")

        val zipBytes = buildZip(
            "../../pwned.txt" to "malicious".toByteArray(StandardCharsets.UTF_8),
            "manifest.json" to validMinimalManifest("com.example.safe").toByteArray(StandardCharsets.UTF_8),
            "index.html" to "<html></html>".toByteArray(StandardCharsets.UTF_8),
            "preview.png" to byteArrayOf(1, 2, 3)
        )

        val result = importer.importFromStream(ByteArrayInputStream(zipBytes))
        assertTrue(result is WallpaperPackageImporter.ImportResult.Failure)
        assertFalse("Escaped file must never be created", outsideTarget.exists())
        assertNoTempDirsRemain(wallpapersRoot)
    }

    @Test
    fun `invalid schemaVersion is rejected`() {
        val wallpapersRoot = tempFolder.newFolder("wallpapers")
        val importer = WallpaperPackageImporter(wallpapersRoot)

        val badManifest = """
            {
              "schemaVersion": 2,
              "id": "com.example.future",
              "name": "Future Pack",
              "version": "1.0.0",
              "author": { "name": "Test" },
              "license": "MIT",
              "type": "web",
              "entry": "index.html",
              "preview": "preview.png"
            }
        """.trimIndent()

        val zipBytes = buildZip(
            "manifest.json" to badManifest.toByteArray(StandardCharsets.UTF_8),
            "index.html" to "<html></html>".toByteArray(StandardCharsets.UTF_8),
            "preview.png" to byteArrayOf(1, 2, 3)
        )

        val result = importer.importFromStream(ByteArrayInputStream(zipBytes))
        assertTrue(result is WallpaperPackageImporter.ImportResult.Failure)
        val failure = result as WallpaperPackageImporter.ImportResult.Failure
        assertTrue(failure.message.contains("schemaVersion", ignoreCase = true))
        assertNoTempDirsRemain(wallpapersRoot)
    }

    @Test
    fun `unsupported wallpaper type is rejected with clear message`() {
        val wallpapersRoot = tempFolder.newFolder("wallpapers")
        val importer = WallpaperPackageImporter(wallpapersRoot)

        val shaderManifest = """
            {
              "schemaVersion": 1,
              "id": "com.example.shader",
              "name": "Shader Pack",
              "version": "1.0.0",
              "author": { "name": "Test" },
              "license": "MIT",
              "type": "shader",
              "entry": "index.html",
              "preview": "preview.png"
            }
        """.trimIndent()

        val zipBytes = buildZip(
            "manifest.json" to shaderManifest.toByteArray(StandardCharsets.UTF_8),
            "index.html" to "<html></html>".toByteArray(StandardCharsets.UTF_8),
            "preview.png" to byteArrayOf(1, 2, 3)
        )

        val result = importer.importFromStream(ByteArrayInputStream(zipBytes))
        assertTrue(result is WallpaperPackageImporter.ImportResult.Failure)
        val failure = result as WallpaperPackageImporter.ImportResult.Failure
        assertTrue(failure.message.contains("Unsupported wallpaper type", ignoreCase = true))
        assertNoTempDirsRemain(wallpapersRoot)
    }

    @Test
    fun `missing required entry file is rejected`() {
        val wallpapersRoot = tempFolder.newFolder("wallpapers")
        val importer = WallpaperPackageImporter(wallpapersRoot)

        val zipBytes = buildZip(
            "manifest.json" to validMinimalManifest("com.example.missingentry").toByteArray(StandardCharsets.UTF_8),
            "preview.png" to byteArrayOf(1, 2, 3)
        )

        val result = importer.importFromStream(ByteArrayInputStream(zipBytes))
        assertTrue(result is WallpaperPackageImporter.ImportResult.Failure)
        val failure = result as WallpaperPackageImporter.ImportResult.Failure
        assertTrue(failure.message.contains("entry", ignoreCase = true))
        assertNoTempDirsRemain(wallpapersRoot)
    }

    @Test
    fun `decompressed size cap rejects zip bombs`() {
        val wallpapersRoot = tempFolder.newFolder("wallpapers")
        val importer = WallpaperPackageImporter(
            wallpapersRoot = wallpapersRoot,
            maxTotalUncompressedBytes = 1024L
        )

        val oversizedPayload = ByteArray(2048) { 0x41 }
        val zipBytes = buildZip(
            "manifest.json" to validMinimalManifest("com.example.bomb").toByteArray(StandardCharsets.UTF_8),
            "index.html" to oversizedPayload,
            "preview.png" to byteArrayOf(1, 2, 3)
        )

        val result = importer.importFromStream(ByteArrayInputStream(zipBytes))
        assertTrue(result is WallpaperPackageImporter.ImportResult.Failure)
        assertNoTempDirsRemain(wallpapersRoot)
    }

    private fun validMinimalManifest(id: String): String = """
        {
          "schemaVersion": 1,
          "id": "$id",
          "name": "Test Wallpaper",
          "version": "1.0.0",
          "author": { "name": "Tester" },
          "license": "MIT",
          "type": "web",
          "entry": "index.html",
          "preview": "preview.png"
        }
    """.trimIndent()

    private fun buildZip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            for ((name, bytes) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(bytes)
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    private fun assertNoTempDirsRemain(wallpapersRoot: File) {
        val leftovers = wallpapersRoot.listFiles()?.filter { it.name.startsWith(".tmp-") || it.name.startsWith(".bak-") }
        assertTrue("Expected no leftover temp/backup dirs, found $leftovers", leftovers.isNullOrEmpty())
    }
}
