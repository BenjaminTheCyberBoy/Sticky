package com.example.sticky.data

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import com.example.sticky.model.database.dao.StickerDAO
import com.example.sticky.model.database.dao.StickerPackDAO
import com.example.sticky.model.database.table.StickerPackTable
import com.example.sticky.model.database.table.StickerTable
import com.example.sticky.utils.image.convertImageToTrayIcon
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.uuid.Uuid

private const val MANIFEST = "manifest.json"
private const val MAX_ARCHIVE_BYTES = 50L * 1024 * 1024
private const val MAX_STICKERS = 30
private const val MAX_STATIC_STICKER_BYTES = 100L * 1024
private const val MAX_ANIMATED_STICKER_BYTES = 500L * 1024
private const val MAX_TRAY_BYTES = 100L * 1024

data class ImportedStickerPack(val pack: StickerPackTable, val stickers: List<StickerTable>)

class StickerPackArchiveService(
    private val context: Context,
    private val packDao: StickerPackDAO,
    private val stickerDao: StickerDAO
) {
    suspend fun exportPack(packId: Uuid, destination: Uri) = withContext(Dispatchers.IO) {
        val pack = packDao.getStickerPack(packId) ?: error("Sticker pack not found")
        val stickers = stickerDao.getStickersByPackSync(packId)
        require(stickers.size in 3..MAX_STICKERS) { "A pack must contain 3 to 30 stickers" }
        val tray = File(File(context.filesDir, "packs"), "$packId/tray.webp")
        if (!tray.isFile) {
            val first = safePackFile(context, stickers.first().fileName)
            require(convertImageToTrayIcon(context, Uri.fromFile(first), packId) != null) {
                "Unable to create tray icon"
            }
        }

        context.contentResolver.openOutputStream(destination, "w")?.use { output ->
            writeStickerPackArchive(
                pack,
                stickers,
                File(File(context.filesDir, "packs"), pack.packId.toString()),
                output
            )
        } ?: error("Unable to open export destination")
    }

    suspend fun importPack(source: Uri): ImportedStickerPack = withContext(Dispatchers.IO) {
        val importedId = Uuid.random()
        val stagingDir = File(context.cacheDir, "sticker-import-${UUID.randomUUID()}")
        val targetDir = File(File(context.filesDir, "packs"), importedId.toString())
        var inserted = false
        try {
            stagingDir.mkdirs()
            val input = context.contentResolver.openInputStream(source)
                ?: error("Unable to open import archive")
            val manifestAndFiles = input.use { readAndValidateArchive(it, stagingDir) }
            val pack = manifestAndFiles.pack.copy(packId = importedId, trayIcon = "$importedId/tray.webp")
            val stickers = manifestAndFiles.stickers.map {
                it.copy(id = 0, packId = importedId, fileName = "$importedId/${File(it.fileName).name}")
            }
            require(stickers.size in 3..MAX_STICKERS) { "A pack must contain 3 to 30 stickers" }

            targetDir.parentFile?.mkdirs()
            if (!stagingDir.renameTo(targetDir)) {
                targetDir.mkdirs()
                stagingDir.copyRecursively(targetDir, overwrite = false)
            }
            targetDir.resolve("stickers").listFiles()?.forEach { file ->
                file.renameTo(targetDir.resolve(file.name.substringAfter('_')))
            }
            targetDir.resolve("stickers").deleteRecursively()
            packDao.insertStickerPack(pack)
            inserted = true
            stickers.forEach { stickerDao.insertSticker(it) }
            return@withContext ImportedStickerPack(pack, stickers)
        } catch (error: Throwable) {
            if (inserted) {
                stickerDao.deleteStickersByPack(importedId)
                packDao.deleteStickerPack(importedId)
            }
            targetDir.deleteRecursively()
            throw error
        } finally {
            stagingDir.deleteRecursively()
        }
    }

}

internal fun writeStickerPackArchive(
    pack: StickerPackTable,
    stickers: List<StickerTable>,
    packDir: File,
    output: OutputStream
) {
    require(stickers.all { it.isAnimated == pack.isAnimated }) {
        "Static and animated stickers cannot be mixed in one pack"
    }
    ZipOutputStream(BufferedOutputStream(output)).use { zip ->
        val manifest = JSONObject().apply {
            put("formatVersion", 1)
            put("name", pack.name)
            put("trayIcon", "tray.webp")
            put("imageDataVersion", pack.imageDataVersion)
            put("isAnimated", pack.isAnimated)
            put("createdAt", pack.createdAt)
            put("stickers", JSONArray().also { array ->
                stickers.forEachIndexed { index, sticker ->
                    array.put(JSONObject().apply {
                        put("fileName", File(sticker.fileName).name)
                        put("archivePath", "stickers/${index}_${File(sticker.fileName).name}")
                        put("emojis", sticker.emojis)
                        put("isAnimated", sticker.isAnimated)
                        put("createdAt", sticker.createdAt)
                    })
                }
            })
        }
        zip.putNextEntry(ZipEntry(MANIFEST))
        zip.write(manifest.toString().toByteArray(Charsets.UTF_8))
        zip.closeEntry()

        val tray = File(packDir, "tray.webp")
        require(tray.isFile) { "Tray icon is missing" }
        addArchiveFile(zip, tray, "tray.webp", MAX_TRAY_BYTES)
        val packsDir = requireNotNull(packDir.parentFile)
        stickers.forEachIndexed { index, sticker ->
            val file = File(packsDir, sticker.fileName).canonicalFile
            require(file.path.startsWith(packsDir.canonicalPath + File.separator))
            require(file.isFile) { "Sticker file is missing" }
            addArchiveFile(zip, file, "stickers/${index}_${file.name}", stickerSizeLimit(sticker.isAnimated))
        }
    }
}

private fun addArchiveFile(zip: ZipOutputStream, file: File, entryName: String, maxBytes: Long) {
    require(file.length() <= maxBytes) { "File is too large: $entryName" }
    zip.putNextEntry(ZipEntry(entryName))
    file.inputStream().use { input -> input.copyTo(zip, 8192) }
    zip.closeEntry()
}

internal data class ArchiveContents(val pack: StickerPackTable, val stickers: List<StickerTable>)

internal fun readAndValidateArchive(input: InputStream, stagingDir: File): ArchiveContents {
    var total = 0L
    val files = mutableMapOf<String, File>()
    ZipInputStream(BufferedInputStream(input)).use { zip ->
        while (true) {
            val entry = zip.nextEntry ?: break
            if (entry.isDirectory) {
                zip.closeEntry()
                continue
            }
            val entryName = normalizeArchiveEntryName(entry.name)
            require(entryName != null) { "Unsafe archive path" }
            require(!files.containsKey(entryName)) { "Duplicate archive entry" }
            require(entryName == MANIFEST || entryName.startsWith("stickers/") || entryName == "tray.webp") {
                "Unexpected archive entry"
            }
            val destination = File(stagingDir, entryName)
            destination.parentFile?.mkdirs()
            var entryBytes = 0L
            destination.outputStream().use { output ->
                val buffer = ByteArray(8192)
                while (true) {
                    val read = zip.read(buffer)
                    if (read < 0) break
                    entryBytes += read
                    total += read
                    require(entryBytes <= MAX_ANIMATED_STICKER_BYTES && total <= MAX_ARCHIVE_BYTES) { "Archive is too large" }
                    output.write(buffer, 0, read)
                }
            }
            files[entryName] = destination
            zip.closeEntry()
        }
    }
    val manifest = JSONObject(files[MANIFEST]?.readText(Charsets.UTF_8) ?: error("Manifest missing"))
    require(manifest.optInt("formatVersion") == 1) { "Unsupported archive format" }
    val name = manifest.requireString("name")
    val stickersJson = manifest.optJSONArray("stickers") ?: error("Sticker list missing")
    require(stickersJson.length() in 3..MAX_STICKERS) { "A pack must contain 3 to 30 stickers" }
    require(files.containsKey("tray.webp")) { "Tray icon missing" }
    require(files.getValue("tray.webp").length() <= MAX_TRAY_BYTES) { "Tray icon is too large" }
    val animated = manifest.optBoolean("isAnimated")
    val stickers = buildList {
        for (index in 0 until stickersJson.length()) {
            val item = stickersJson.getJSONObject(index)
            val archivePath = normalizeArchiveEntryName(item.requireString("archivePath"))
            require(archivePath != null && archivePath.startsWith("stickers/")) { "Unsafe sticker path" }
            val fileName = item.requireString("fileName")
            require(
                isSafeFileName(fileName) &&
                    files.containsKey(archivePath) &&
                    File(archivePath).name.substringAfter('_', File(archivePath).name) == fileName
            ) { "Sticker file missing" }
            val stickerAnimated = item.optBoolean("isAnimated")
            require(stickerAnimated == animated) { "Static and animated stickers cannot be mixed in one pack" }
            require(files.getValue(archivePath).length() <= stickerSizeLimit(stickerAnimated)) { "Sticker is too large" }
            add(StickerTable(packId = Uuid.random(), fileName = fileName,
                emojis = item.optString("emojis"), isAnimated = stickerAnimated,
                createdAt = item.optLong("createdAt", System.currentTimeMillis())))
        }
    }
    return ArchiveContents(
        StickerPackTable(
            name = name, trayIcon = "TEMP/tray.webp",
            imageDataVersion = manifest.optInt("imageDataVersion", 0),
            isAnimated = animated,
            createdAt = manifest.optLong("createdAt", System.currentTimeMillis())
        ),
        stickers
    )
}

private fun stickerSizeLimit(animated: Boolean): Long =
    if (animated) MAX_ANIMATED_STICKER_BYTES else MAX_STATIC_STICKER_BYTES

internal fun isSafeArchivePath(path: String): Boolean =
    path.isNotBlank() && !path.startsWith("/") && !path.contains('\\') &&
        path.split('/').none { it.isEmpty() || it == "." || it == ".." }

internal fun normalizeArchiveEntryName(path: String): String? {
    if (path.isBlank() || path.startsWith("/") || path.contains('\\')) return null
    val parts = path.split('/')
    val normalized = buildList {
        for (part in parts) {
            when (part) {
                "" -> if (part != parts.last()) return null
                "." -> Unit
                ".." -> return null
                else -> add(part)
            }
        }
    }
    return normalized.takeIf { it.isNotEmpty() }?.joinToString("/")
}

internal fun isSafeFileName(name: String): Boolean =
    name == File(name).name && isSafeArchivePath(name) && name.length <= 128

private fun JSONObject.requireString(key: String): String =
    optString(key).takeIf { it.isNotBlank() } ?: error("Missing manifest field: $key")

private fun safePackFile(context: Context, relativePath: String): File {
    require(isSafeArchivePath(relativePath))
    val root = File(context.filesDir, "packs").canonicalFile
    val file = File(root, relativePath).canonicalFile
    require(file.path.startsWith(root.path + File.separator)) { "Unsafe sticker path" }
    return file
}
