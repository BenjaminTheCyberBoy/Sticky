package com.example.sticky

import androidx.room3.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.sticky.model.database.database.StickerDB
import com.example.sticky.model.database.table.StickerPackTable
import com.example.sticky.model.database.table.StickerTable
import kotlinx.coroutines.runBlocking
import kotlin.uuid.Uuid
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StickerPackTypeTest {
    @Test
    fun firstStickerSetsTypeAndMismatchesAreRejectedAtomically() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder<StickerDB>(context).build()
        try {
            val packId = Uuid.random()
            db.stickerPackDao.insertStickerPack(
                StickerPackTable(packId, "Pack", "", 0, false, 1)
            )
            val animated = StickerTable(packId = packId, fileName = "$packId/1.webp", emojis = "🙂", isAnimated = true)
            db.stickerDao.addToPack(animated, "$packId/tray.webp")
            val pack = requireNotNull(db.stickerPackDao.getStickerPack(packId))
            assertTrue(pack.isAnimated)
            assertEquals(1, pack.imageDataVersion)
            assertEquals("$packId/tray.webp", pack.trayIcon)
            try {
                db.stickerDao.addToPack(animated.copy(fileName = "$packId/2.webp", isAnimated = false), null)
                fail("Expected mixed pack rejection")
            } catch (_: IllegalArgumentException) {
                assertEquals(1, db.stickerDao.findStickers(packId).size)
                assertEquals(1, requireNotNull(db.stickerPackDao.getStickerPack(packId)).imageDataVersion)
            }
        } finally {
            db.close()
        }
    }
}
