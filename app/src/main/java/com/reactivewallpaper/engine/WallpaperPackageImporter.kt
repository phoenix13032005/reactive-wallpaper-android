package com.reactivewallpaper.engine

import android.content.Context
import android.net.Uri
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream

/**
 * Safely imports and validates `.wwp` / `.zip` wallpaper packages using standard Java zip APIs.
 *
 * Security guardrails:
 * - Rejects zip-slip / path traversal (`..`, absolute paths, backslashes, NUL bytes) before writing.
 * - Rejects symlinks and verifies canonical path containment within the staging directory.
 * - Enforces a hard 150 MB decompressed size cap and maximum entry count to prevent zip bombs.
 * - Unpacks atomically into a temporary staging directory under `wallpapersRoot`, validates
 *   `manifest.json` and required `entry` / `preview` files, and moves into `wallpapersRoot/<id>`
 *   only on complete success.
 */
class WallpaperPackageImporter(
    private val wallpapersRoot: File,
    private val maxTotalUncompressedBytes: Long = DEFAULT_MAX_UNCOMPRESSED_BYTES,
    private val maxEntryCount: Int = DEFAULT_MAX_ENTRY_COUNT
) {

    constructor(context: Context) : this(File(context.filesDir, WALLPAPERS_DIR_NAME))

    companion object {
        const val WALLPAPERS_DIR_NAME = "wallpapers"
        const val MANIFEST_FILENAME = "manifest.json"
        const val DEFAULT_MAX_UNCOMPRESSED_BYTES = 150L * 1024L * 1024L // 150 MB
        const val DEFAULT_MAX_ENTRY_COUNT = 2_000
        private const val MAX_MANIFEST_BYTES = 1024L * 1024L // 1 MB
        private const val MAX_ENTRY_PATH_LENGTH = 512
        private const val IO_BUFFER_SIZE = 8192
    }

    sealed class ImportResult {
        data class Success(
            val manifest: WallpaperManifest,
            val packageDir: File
        ) : ImportResult()

        data class Failure(
            val message: String,
            val cause: Throwable? = null
        ) : ImportResult()
    }

    class PackageImportException(message: String, cause: Throwable? = null) : Exception(message, cause)

    fun importFromUri(context: Context, uri: Uri): ImportResult {
        return try {
            val stream = context.contentResolver.openInputStream(uri)
                ?: return ImportResult.Failure("Unable to open selected file stream.")
            stream.use { importFromStream(it) }
        } catch (t: Throwable) {
            ImportResult.Failure(t.message ?: "Failed to read selected package.", t)
        }
    }

    fun importFromStream(inputStream: InputStream): ImportResult {
        if (!wallpapersRoot.exists() && !wallpapersRoot.mkdirs()) {
            return ImportResult.Failure("Unable to create wallpapers storage directory.")
        }

        val tempDir = File(wallpapersRoot, ".tmp-${UUID.randomUUID()}")
        if (!tempDir.mkdirs()) {
            return ImportResult.Failure("Unable to create temporary staging directory.")
        }

        return try {
            val canonicalRoot = tempDir.canonicalFile
            unpackSafely(inputStream, canonicalRoot)

            val manifestFile = File(canonicalRoot, MANIFEST_FILENAME)
            if (!manifestFile.exists() || !manifestFile.isFile || Files.isSymbolicLink(manifestFile.toPath())) {
                throw PackageImportException("Archive is missing '$MANIFEST_FILENAME' at the root.")
            }
            if (manifestFile.length() > MAX_MANIFEST_BYTES) {
                throw PackageImportException("'$MANIFEST_FILENAME' exceeds maximum allowed size.")
            }

            val manifestJson = manifestFile.readText(StandardCharsets.UTF_8)
            val manifest = try {
                WallpaperManifestParser.parse(manifestJson)
            } catch (e: ManifestValidationException) {
                throw PackageImportException(e.message ?: "Invalid manifest.json.", e)
            }

            verifyRequiredAssetExists(canonicalRoot, manifest.entry, "entry")
            verifyRequiredAssetExists(canonicalRoot, manifest.preview, "preview")

            val targetDir = File(wallpapersRoot, manifest.id)
            moveAtomicallyIntoPlace(canonicalRoot, targetDir)

            ImportResult.Success(manifest = manifest, packageDir = targetDir)
        } catch (e: PackageImportException) {
            ImportResult.Failure(e.message ?: "Package validation failed.", e)
        } catch (t: Throwable) {
            ImportResult.Failure("Unexpected import error: ${t.message ?: t::class.java.simpleName}", t)
        } finally {
            if (tempDir.exists()) {
                tempDir.deleteRecursively()
            }
        }
    }

    private fun unpackSafely(inputStream: InputStream, canonicalRoot: File) {
        val canonicalRootPath = canonicalRoot.path + File.separator
        val buffer = ByteArray(IO_BUFFER_SIZE)
        var entryCount = 0
        var totalUncompressedBytes = 0L

        ZipInputStream(BufferedInputStream(inputStream)).use { zip ->
            while (true) {
                val entry: ZipEntry = zip.nextEntry ?: break
                entryCount++
                if (entryCount > maxEntryCount) {
                    throw PackageImportException(
                        "Archive exceeds maximum allowed entry count ($maxEntryCount)."
                    )
                }

                val safeRelativePath = sanitizeAndValidateEntryName(entry.name)
                if (safeRelativePath.isEmpty()) {
                    zip.closeEntry()
                    continue
                }

                if (entry.size > maxTotalUncompressedBytes) {
                    throw PackageImportException(
                        "Archive entry '${entry.name}' exceeds maximum decompressed size cap."
                    )
                }

                val targetFile = File(canonicalRoot, safeRelativePath)
                val targetCanonical = targetFile.canonicalFile
                if (!targetCanonical.path.startsWith(canonicalRootPath)) {
                    throw PackageImportException(
                        "Blocked path traversal attempt in archive entry '${entry.name}'."
                    )
                }

                if (Files.isSymbolicLink(targetFile.toPath())) {
                    throw PackageImportException("Symbolic links are not permitted: '${entry.name}'.")
                }

                if (entry.isDirectory) {
                    ensureDirectory(targetCanonical, canonicalRoot)
                    zip.closeEntry()
                    continue
                }

                val parentDir = targetCanonical.parentFile
                    ?: throw PackageImportException("Invalid parent directory for '${entry.name}'.")
                ensureDirectory(parentDir, canonicalRoot)

                FileOutputStream(targetCanonical).use { out ->
                    while (true) {
                        val read = zip.read(buffer)
                        if (read <= 0) break
                        totalUncompressedBytes += read
                        if (totalUncompressedBytes > maxTotalUncompressedBytes) {
                            throw PackageImportException(
                                "Decompressed archive exceeds ${maxTotalUncompressedBytes / (1024 * 1024)} MB safety limit."
                            )
                        }
                        out.write(buffer, 0, read)
                    }
                }
                zip.closeEntry()
            }
        }

        if (entryCount == 0) {
            throw PackageImportException("Selected file is empty or not a valid ZIP archive.")
        }
    }

    private fun sanitizeAndValidateEntryName(rawName: String): String {
        if (rawName.length > MAX_ENTRY_PATH_LENGTH) {
            throw PackageImportException("Archive entry path exceeds maximum length.")
        }
        if (rawName.contains('\u0000')) {
            throw PackageImportException("Archive entry contains invalid NUL byte.")
        }
        if (rawName.contains('\\')) {
            throw PackageImportException("Backslashes are not allowed in archive path '$rawName'.")
        }
        if (rawName.startsWith("/")) {
            throw PackageImportException("Absolute paths are not allowed in archive: '$rawName'.")
        }
        // Reject Windows drive letters like C:...
        if (rawName.length >= 2 && rawName[1] == ':' && rawName[0].isLetter()) {
            throw PackageImportException("Drive-qualified paths are not allowed in archive: '$rawName'.")
        }

        val trimmed = rawName.trimEnd('/')
        if (trimmed.isEmpty()) return ""

        val segments = trimmed.split('/')
        for (segment in segments) {
            if (segment.isEmpty() || segment == "." || segment == "..") {
                throw PackageImportException("Path traversal or invalid segment in archive entry '$rawName'.")
            }
        }
        return trimmed
    }

    private fun ensureDirectory(dir: File, canonicalRoot: File) {
        if (dir == canonicalRoot) return
        if (Files.isSymbolicLink(dir.toPath())) {
            throw PackageImportException("Symbolic link directory is not permitted: ${dir.name}")
        }
        if (!dir.exists() && !dir.mkdirs()) {
            throw PackageImportException("Failed to create directory '${dir.name}'.")
        }
        if (!dir.isDirectory) {
            throw PackageImportException("Expected directory but found file at '${dir.name}'.")
        }
    }

    private fun verifyRequiredAssetExists(canonicalRoot: File, relativePath: String, label: String) {
        val assetFile = File(canonicalRoot, relativePath).canonicalFile
        val rootPrefix = canonicalRoot.path + File.separator
        if (!assetFile.path.startsWith(rootPrefix)) {
            throw PackageImportException("Manifest '$label' path escapes package root: '$relativePath'.")
        }
        if (Files.isSymbolicLink(assetFile.toPath())) {
            throw PackageImportException("Manifest '$label' must not be a symbolic link.")
        }
        if (!assetFile.exists() || !assetFile.isFile) {
            throw PackageImportException("Required $label file '$relativePath' not found in package.")
        }
    }

    private fun moveAtomicallyIntoPlace(stagingDir: File, targetDir: File) {
        val backupDir = if (targetDir.exists()) {
            File(wallpapersRoot, ".bak-${UUID.randomUUID()}").also { backup ->
                if (!targetDir.renameTo(backup)) {
                    throw PackageImportException("Unable to replace existing package '${targetDir.name}'.")
                }
            }
        } else {
            null
        }

        if (!stagingDir.renameTo(targetDir)) {
            backupDir?.renameTo(targetDir)
            throw PackageImportException("Unable to finalize package directory '${targetDir.name}'.")
        }

        backupDir?.deleteRecursively()
    }
}
