package com.example.sticky.event

import android.net.Uri

sealed interface StickerEvent {
    data class ImageSelected(val imageUri: Uri) : StickerEvent
    data class SelectingImage(val isSelectingImage: Boolean) : StickerEvent
}
