package com.example.sticky.state

import android.net.Uri
data class StickerState(
    val isSelectingImage: Boolean = false,
    val imageUri: Uri = Uri.EMPTY,
    val isSaving: Boolean = false
)
