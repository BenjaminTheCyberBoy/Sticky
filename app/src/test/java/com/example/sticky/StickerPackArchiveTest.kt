package com.example.sticky

import com.example.sticky.data.isSafeArchivePath
import com.example.sticky.data.isSafeFileName
import com.example.sticky.data.normalizeArchiveEntryName
import com.example.sticky.data.readAndValidateArchive
import com.example.sticky.data.writeStickerPackArchive
import com.example.sticky.model.database.table.StickerPackTable
import com.example.sticky.model.database.table.StickerTable
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import kotlin.uuid.Uuid
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StickerPackArchiveTest {
    @Test
    fun rejectsTraversalAndAbsoluteArchivePaths() {
        assertFalse(isSafeArchivePath("../manifest.json"))
        assertFalse(isSafeArchivePath("stickers/../../secret"))
        assertFalse(isSafeArchivePath("/absolute/file"))
        assertFalse(isSafeArchivePath("stickers\\file.webp"))
    }

    @Test
    fun acceptsOnlySimpleStickerFileNames() {
        assertTrue(isSafeFileName("1.webp"))
        assertTrue(isSafeFileName("emoji.png"))
        assertFalse(isSafeFileName("nested/1.webp"))
        assertFalse(isSafeFileName(".."))
    }

    @Test
    fun normalizesHarmlessZipEntryPrefixes() {
        assertEquals("manifest.json", normalizeArchiveEntryName("./manifest.json"))
        assertEquals("stickers/0.webp", normalizeArchiveEntryName("stickers/./0.webp"))
        assertEquals("manifest.json", normalizeArchiveEntryName("././manifest.json"))
        assertEquals(null, normalizeArchiveEntryName("../manifest.json"))
        assertEquals(null, normalizeArchiveEntryName("/manifest.json"))
        assertEquals(null, normalizeArchiveEntryName("stickers\\0.webp"))
    }

    @Test
    fun exportedArchiveCanBeReadByImporter() {
        val packId = Uuid.random()
        val packsDir = Files.createTempDirectory("sticky-archive-test").toFile()
        val packDir = packsDir.resolve(packId.toString()).apply { mkdirs() }
        try {
            packDir.resolve("tray.webp").writeBytes(byteArrayOf(1, 2, 3))
            val stickers = (1..3).map {
                val fileName = "$packId/$it.webp"
                packDir.resolve("$it.webp").writeBytes(byteArrayOf(it.toByte()))
                StickerTable(
                    packId = packId,
                    fileName = fileName,
                    emojis = "🙂",
                    isAnimated = false
                )
            }
            val pack = StickerPackTable(
                packId = packId,
                name = "Round trip",
                trayIcon = "$packId/tray.webp",
                imageDataVersion = 0,
                isAnimated = false,
                createdAt = 1L
            )
            val archive = ByteArrayOutputStream()
            writeStickerPackArchive(pack, stickers, packDir, archive)
            val staging = Files.createTempDirectory("sticky-archive-staging").toFile()
            try {
                val imported = readAndValidateArchive(ByteArrayInputStream(archive.toByteArray()), staging)
                assertEquals("Round trip", imported.pack.name)
                assertEquals(3, imported.stickers.size)
                assertTrue(staging.resolve("manifest.json").isFile)
            } finally {
                staging.deleteRecursively()
            }
        } finally {
            packsDir.deleteRecursively()
        }
    }

}
