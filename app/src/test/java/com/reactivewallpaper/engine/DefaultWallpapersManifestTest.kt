package com.reactivewallpaper.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.charset.StandardCharsets

class DefaultWallpapersManifestTest {

    @Test
    fun `all 8 built-in wallpaper ids are registered`() {
        assertEquals(8, WallpaperRepository.ALL_BUILTIN_IDS.size)
        assertTrue(WallpaperRepository.BUILTIN_DEMO_ID in WallpaperRepository.ALL_BUILTIN_IDS)
        assertTrue("kintsugi-tide" in WallpaperRepository.ALL_BUILTIN_IDS)
        assertTrue("cymatic-cathedral" in WallpaperRepository.ALL_BUILTIN_IDS)
        assertTrue("monolith-refraction" in WallpaperRepository.ALL_BUILTIN_IDS)
        assertTrue("monsoon-lanterns" in WallpaperRepository.ALL_BUILTIN_IDS)
        assertTrue("chronicle-oscilloscope" in WallpaperRepository.ALL_BUILTIN_IDS)
        assertTrue("aether-ferrofluid" in WallpaperRepository.ALL_BUILTIN_IDS)
        assertTrue("obsidian-mercury" in WallpaperRepository.ALL_BUILTIN_IDS)
    }

    @Test
    fun `all 7 flagship default manifests in assets parse cleanly`() {
        val assetRoot = listOf(
            File("src/main/assets/defaults"),
            File("app/src/main/assets/defaults")
        ).firstOrNull { it.isDirectory }
            ?: error("Unable to locate app/src/main/assets/defaults directory")

        for (id in WallpaperRepository.BUILTIN_DEFAULT_IDS) {
            val pkgDir = File(assetRoot, id)
            assertTrue("Missing asset directory for $id", pkgDir.isDirectory)

            val manifestFile = File(pkgDir, "manifest.json")
            assertTrue("Missing manifest.json for $id", manifestFile.isFile)

            val manifest = WallpaperManifestParser.parse(manifestFile.readText(StandardCharsets.UTF_8))
            assertEquals(1, manifest.schemaVersion)
            assertEquals(id, manifest.id)
            assertEquals("web", manifest.type)
            assertTrue("Missing entry ${manifest.entry} for $id", File(pkgDir, manifest.entry).isFile)
            assertTrue("Missing preview ${manifest.preview} for $id", File(pkgDir, manifest.preview).isFile)
            assertTrue("Expected properties for $id", manifest.properties.isNotEmpty())
        }
    }
}
