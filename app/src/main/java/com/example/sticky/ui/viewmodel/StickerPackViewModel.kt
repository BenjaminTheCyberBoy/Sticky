package com.example.sticky.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.sticky.event.StickerPackEvent
import com.example.sticky.data.StickerPackArchiveService
import com.example.sticky.model.database.dao.StickerDAO
import com.example.sticky.model.database.dao.StickerPackDAO
import com.example.sticky.model.database.table.StickerPackTable
import com.example.sticky.state.StickerPackState
import com.example.sticky.utils.image.convertImageToTrayIcon
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import android.net.Uri
import kotlin.uuid.Uuid

class StickerPackViewModel(
    private val dao : StickerPackDAO,
    private val stickerDao: StickerDAO
) : ViewModel(){

    // handles user input like name, author, etc
    private val _state = MutableStateFlow(StickerPackState())
    // handles the list from the database
    val stickerPacks = dao.getAllStickerPacks()

    val state = _state.asStateFlow()

    suspend fun getFirstStickerPath(packId: Uuid): String? {
        return withContext(Dispatchers.IO) {
            dao.getFirstStickerPath(packId)
        }
    }

    fun onEvent(event: StickerPackEvent){
        when(event){
            StickerPackEvent.SaveStickerPack -> {
                val name = state.value.name
                val trayIcon = state.value.trayIcon
                val imageDataVersion = state.value.imageDataVersion
                val isAnimated = state.value.isAnimated
                val createdAt = state.value.createdAt

                val stickerPack = StickerPackTable(
                    name = name,
                    trayIcon = trayIcon,
                    imageDataVersion = imageDataVersion,
                    isAnimated = isAnimated,
                    createdAt = createdAt
                )

                // Insert the sticker pack into the database
                // using a coroutine
                viewModelScope.launch {
                    dao.insertStickerPack(stickerPack)
                    
                }

                // Done adding pack
                _state.update { it.copy(
                    isAddingStickerPack = false,
                    name = "",
                    trayIcon = "",
                ) }
            }
            is StickerPackEvent.SetStickerPackCreatedAt -> {
                _state.update { it.copy(
                    createdAt = event.createdAt
                ) }
            }
            is StickerPackEvent.SetStickerPackImageDataVersion -> {
                _state.update { it.copy(
                    imageDataVersion = event.imageDataVersion
                ) }
            }
            is StickerPackEvent.SetStickerPackIsAnimated -> {
                _state.update {
                    it.copy(
                        isAnimated = event.isAnimated
                    )
                }
            }
            is StickerPackEvent.SetStickerPackName -> {
                _state.update { it.copy(
                    name = event.name
                ) }
            }
            is StickerPackEvent.SetStickerPackTrayIcon -> {
                _state.update { it.copy(
                    trayIcon = event.trayIcon
                ) }
            }
            is StickerPackEvent.ShowDialog -> {
                _state.update { it.copy(
                    isAddingStickerPack = true
                ) }
            }
            is StickerPackEvent.HideDialog -> {
                _state.update { it.copy(
                    isAddingStickerPack = false
                ) }
            }
            is StickerPackEvent.SeedingStickers -> {
                _state.update {
                    it.copy(
                        isSeeingStickers = true
                    )
                }
            }
            is StickerPackEvent.SelectingTrayIcon -> {
                _state.update {
                    it.copy(
                        isSelectingTrayIcon = true
                    )
                }
            }
            is StickerPackEvent.DoneSeedingStickers -> {
                _state.update {
                    it.copy(
                        isSeeingStickers = false
                    )
                }
            }
            is StickerPackEvent.DoneSelectingTrayIcon -> {
                _state.update {
                    it.copy(
                        isSelectingTrayIcon = false
                    )
                }
            }
            is StickerPackEvent.ExportToWhatsApp -> {
                viewModelScope.launch {
                    val result = withContext(Dispatchers.IO) {
                        val stickers = stickerDao.getStickersByPackSync(event.pack.packId)

                        if (stickers.size < 3) {
                            return@withContext false to "You need at least 3 stickers in a pack"
                        }

                        if (stickers.size > 30) {
                            return@withContext false to "No more than 30 stickers allowed in a pack"
                        }
                        val pack = dao.getStickerPack(event.pack.packId)
                            ?: return@withContext false to "Sticker pack not found"
                        if (stickers.any { it.isAnimated != pack.isAnimated }) {
                            return@withContext false to "Static and animated stickers cannot be mixed in one pack"
                        }
                        val limit = if (pack.isAnimated) 500L * 1024 else 100L * 1024
                        if (stickers.any {
                                val file = File(File(event.context.filesDir, "packs"), it.fileName)
                                !file.isFile || file.length() > limit
                            }) {
                            return@withContext false to "A sticker is missing or exceeds the WhatsApp size limit"
                        }

                        // Ensure tray icon exists and DB is updated
                        val trayFile = File(File(event.context.filesDir, "packs/${event.pack.packId}"), "tray.webp")
                        if (pack.trayIcon.isEmpty() || !trayFile.exists()) {
                            if (stickers.isNotEmpty()) {
                                val firstStickerFile = File(event.context.filesDir, "packs/${stickers[0].fileName}")
                                if (firstStickerFile.exists()) {
                                    val trayPath = convertImageToTrayIcon(
                                        event.context,
                                        Uri.fromFile(firstStickerFile),
                                        event.pack.packId
                                    )
                                    if (trayPath != null) {
                                        dao.updateTrayIcon(event.pack.packId, trayPath)
                                    }
                                }
                            }
                            if (!trayFile.isFile || trayFile.length() > 50L * 1024) {
                                return@withContext false to "Tray icon is missing or exceeds 50 KB"
                            }
                        }
                        true to null
                    }
                    event.onResult(result.first, result.second)
                }
            }
            is StickerPackEvent.ExportPack -> viewModelScope.launch {
                runCatching {
                    StickerPackArchiveService(event.context, dao, stickerDao)
                        .exportPack(event.pack.packId, event.destination)
                }.onSuccess { event.onResult(null) }
                    .onFailure { event.onResult(it.message ?: "Export failed") }
            }
            is StickerPackEvent.ImportPack -> viewModelScope.launch {
                runCatching {
                    StickerPackArchiveService(event.context, dao, stickerDao)
                        .importPack(event.source)
                }.onSuccess { event.onResult(null) }
                    .onFailure { event.onResult(it.message ?: "Import failed") }
            }
        }
    }
}
