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
import org.junit.Assert.assertThrows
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

    @Test
    fun animatedPackRoundTripsWithFilesLargerThanStaticLimit() {
        val packId = Uuid.random()
        val root = Files.createTempDirectory("sticky-animated-archive").toFile()
        val packDir = root.resolve(packId.toString()).apply { mkdirs() }
        val staging = Files.createTempDirectory("sticky-animated-staging").toFile()
        try {
            packDir.resolve("tray.webp").writeBytes(byteArrayOf(1))
            val stickers = (1..3).map {
                packDir.resolve("$it.webp").writeBytes(ByteArray(120 * 1024))
                StickerTable(packId = packId, fileName = "$packId/$it.webp", emojis = "🙂", isAnimated = true)
            }
            val pack = StickerPackTable(packId = packId, name = "Animated", trayIcon = "$packId/tray.webp",
                imageDataVersion = 0, isAnimated = true, createdAt = 1L)
            val archive = ByteArrayOutputStream()
            writeStickerPackArchive(pack, stickers, packDir, archive)
            val imported = readAndValidateArchive(ByteArrayInputStream(archive.toByteArray()), staging)
            assertTrue(imported.pack.isAnimated)
            assertTrue(imported.stickers.all { it.isAnimated })
            assertThrows(IllegalArgumentException::class.java) {
                writeStickerPackArchive(pack.copy(isAnimated = false), stickers, packDir, ByteArrayOutputStream())
            }
            packDir.resolve("1.webp").writeBytes(ByteArray(500 * 1024 + 1))
            assertThrows(IllegalArgumentException::class.java) {
                writeStickerPackArchive(pack, stickers, packDir, ByteArrayOutputStream())
            }
        } finally {
            staging.deleteRecursively()
            root.deleteRecursively()
        }
    }
}
