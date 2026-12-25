package com.example.sticky.model.database.dao

import androidx.room3.Dao
import androidx.room3.Query
import androidx.room3.Upsert
import androidx.room3.Transaction
import com.example.sticky.model.database.table.StickerPackTable
import com.example.sticky.model.database.table.StickerTable
import kotlinx.coroutines.flow.Flow
import kotlin.uuid.Uuid

@Dao
interface StickerDAO {
    @Query("SELECT * FROM sticker WHERE packId = :packId ORDER BY createdAt DESC")
    fun getStickersByPack(packId: Uuid): Flow<List<StickerTable>>

    @Query("SELECT * FROM sticker WHERE packId = :packId ORDER BY createdAt DESC")
    fun getStickersByPackSync(packId: Uuid): List<StickerTable>

    @Query("DELETE FROM sticker WHERE id = :id")
    suspend fun deleteSticker(id: Int)

    @Query("DELETE FROM sticker WHERE packId = :packId")
    suspend fun deleteStickersByPack(packId: Uuid)

    @Upsert
    suspend fun insertSticker(sticker: StickerTable)

    @Query("SELECT * FROM sticker_pack WHERE packId = :packId")
    suspend fun findPack(packId: Uuid): StickerPackTable?

    @Query("SELECT * FROM sticker WHERE packId = :packId")
    suspend fun findStickers(packId: Uuid): List<StickerTable>

    @Query("UPDATE sticker_pack SET isAnimated = :animated, trayIcon = :trayIcon, imageDataVersion = imageDataVersion + 1 WHERE packId = :packId")
    suspend fun updatePackAfterAdding(packId: Uuid, animated: Boolean, trayIcon: String)

    @Transaction
    suspend fun addToPack(sticker: StickerTable, firstTrayIcon: String?) {
        val pack = requireNotNull(findPack(sticker.packId)) { "Sticker pack not found" }
        val existing = findStickers(sticker.packId)
        require(existing.size < 30) { "Cannot have more than 30 stickers" }
        require(existing.isEmpty() || (pack.isAnimated == sticker.isAnimated &&
            existing.all { it.isAnimated == sticker.isAnimated })) {
            "Static and animated stickers cannot be mixed in one pack"
        }
        val tray = if (existing.isEmpty()) requireNotNull(firstTrayIcon) else pack.trayIcon
        insertSticker(sticker)
        updatePackAfterAdding(sticker.packId, sticker.isAnimated, tray)
    }
}
