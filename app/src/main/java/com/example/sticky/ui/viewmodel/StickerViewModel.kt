package com.example.sticky.ui.viewmodel

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.sticky.event.StickerEvent
import com.example.sticky.model.database.dao.StickerDAO
import com.example.sticky.model.database.dao.StickerPackDAO
import com.example.sticky.model.database.table.StickerTable
import com.example.sticky.state.StickerState
import com.example.sticky.utils.image.convertGifToSticker
import com.example.sticky.utils.image.convertImageToSticker
import com.example.sticky.utils.image.convertImageToTrayIcon
import com.example.sticky.utils.image.isGif
import com.example.sticky.utils.image.saveTrayIcon
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.uuid.Uuid

class StickerViewModel(
    private val dao: StickerDAO,
    private val packDao: StickerPackDAO
) : ViewModel() {
    private val _state = MutableStateFlow(StickerState())
    private val _packId = MutableStateFlow<Uuid?>(null)

    @OptIn(ExperimentalCoroutinesApi::class)
    val stickers = _packId.flatMapLatest { id ->
        if (id == null) flowOf(emptyList()) else dao.getStickersByPack(id)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val state = _state.asStateFlow()

    fun setPackId(id: Uuid) {
        _packId.value = id
    }

    fun onEvent(event: StickerEvent) {
        when (event) {
            is StickerEvent.SelectingImage -> _state.update { it.copy(isSelectingImage = event.isSelectingImage) }
            is StickerEvent.ImageSelected -> _state.update {
                it.copy(isSelectingImage = false, imageUri = event.imageUri)
            }
        }
    }

    fun selectImage(context: Context, uri: Uri, onError: (String) -> Unit) {
        val packId = _packId.value
        runOperation(onError) {
            if (isGif(context, uri)) {
                save(context, uri, requireNotNull(packId) { "Sticker pack not found" }, animated = true)
            } else {
                _state.update { it.copy(isSelectingImage = false, imageUri = uri) }
            }
        }
    }

    fun saveCroppedImage(context: Context, uri: Uri, onError: (String) -> Unit) {
        val packId = _packId.value
        _state.update { it.copy(imageUri = Uri.EMPTY) }
        runOperation(onError) { save(context, uri, requireNotNull(packId) { "Sticker pack not found" }, animated = false) }
    }

    private fun runOperation(onError: (String) -> Unit, operation: suspend () -> Unit) {
        if (_state.value.isSaving) return
        _state.update { it.copy(isSaving = true, isSelectingImage = false) }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { operation() }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                onError(error.message ?: "Unable to add sticker")
            } finally {
                _state.update { it.copy(isSaving = false) }
            }
        }
    }

    private suspend fun save(context: Context, uri: Uri, packId: Uuid, animated: Boolean) = saveMutex.withLock {
        val pack = requireNotNull(packDao.getStickerPack(packId)) { "Sticker pack not found" }
        val existing = dao.findStickers(packId)
        require(existing.size < 30) { "Cannot have more than 30 stickers" }
        require(existing.isEmpty() || (pack.isAnimated == animated && existing.all { it.isAnimated == animated })) {
            "Static and animated stickers cannot be mixed in one pack"
        }
        val packDir = File(File(context.filesDir, "packs"), packId.toString())
        check(packDir.exists() || packDir.mkdirs()) { "Unable to create sticker pack directory" }
        var stickerFile: File? = null
        var createdTray = false
        try {
            val tray: String?
            if (animated) {
                val converted = convertGifToSticker(context, uri)
                try {
                    stickerFile = File(packDir, "${UUID.randomUUID()}.webp")
                    stickerFile.writeBytes(converted.bytes)
                    tray = if (existing.isEmpty()) {
                        createdTray = true
                        saveTrayIcon(context, converted.firstFrame, packId)
                    } else null
                } finally {
                    converted.firstFrame.recycle()
                }
            } else {
                val relativePath = requireNotNull(convertImageToSticker(context, uri, packId)) {
                    "Unable to convert selected image"
                }
                stickerFile = File(File(context.filesDir, "packs"), relativePath)
                tray = if (existing.isEmpty()) {
                    createdTray = true
                    requireNotNull(convertImageToTrayIcon(context, uri, packId)) { "Unable to create tray icon" }
                } else null
            }
            dao.addToPack(
                StickerTable(packId = packId, fileName = "$packId/${stickerFile.name}", emojis = "☕", isAnimated = animated),
                tray
            )
        } catch (error: Exception) {
            stickerFile?.delete()
            if (createdTray) File(packDir, "tray.webp").delete()
            throw error
        }
    }

    companion object {
        private val saveMutex = Mutex()
    }
}
