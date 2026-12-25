package com.example.sticky.utils.image

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import android.net.Uri
import com.github.penfeizhou.animation.awebpencoder.WebPEncoder
import com.github.penfeizhou.animation.gif.decode.GifDecoder
import com.github.penfeizhou.animation.loader.ByteBufferLoader
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

private const val MAX_INPUT_BYTES = 20 * 1024 * 1024
private const val MAX_INPUT_PIXELS = 4_000_000
private const val MAX_GIF_FRAMES = 500
private const val MAX_OUTPUT_FRAMES = 24
private const val MAX_DURATION_MS = 10_000
private const val MAX_ANIMATED_BYTES = 500 * 1024

internal data class TimedFrame(val index: Int, val duration: Int)

internal fun selectGifFrames(durations: List<Int>): List<TimedFrame> {
    val trimmed = mutableListOf<TimedFrame>()
    var remaining = MAX_DURATION_MS
    for ((index, duration) in durations.withIndex()) {
        if (remaining < 8) break
        val length = duration.coerceAtLeast(8).coerceAtMost(remaining)
        trimmed.add(TimedFrame(index, length))
        remaining -= length
    }
    if (trimmed.size == 1 && durations.size > 1) {
        val secondDuration = durations[1].coerceIn(8, MAX_DURATION_MS - 8)
        return listOf(
            TimedFrame(0, MAX_DURATION_MS - secondDuration),
            TimedFrame(1, secondDuration)
        )
    }
    if (trimmed.size <= MAX_OUTPUT_FRAMES) return trimmed
    val result = mutableListOf<TimedFrame>()
    for (group in 0 until MAX_OUTPUT_FRAMES) {
        val start = group * trimmed.size / MAX_OUTPUT_FRAMES
        val end = (group + 1) * trimmed.size / MAX_OUTPUT_FRAMES
        result.add(TimedFrame(trimmed[start].index, trimmed.subList(start, end).sumOf { it.duration }))
    }
    return result
}

internal fun isGif(context: Context, uri: Uri): Boolean =
    context.contentResolver.openInputStream(uri)?.use { input ->
        val header = ByteArray(6)
        var read = 0
        while (read < header.size) {
            val count = input.read(header, read, header.size - read)
            if (count < 0) break
            read += count
        }
        read == 6 && (header.contentEquals("GIF87a".toByteArray()) ||
            header.contentEquals("GIF89a".toByteArray()))
    } ?: error("Unable to open the selected image")

internal data class AnimatedSticker(val bytes: ByteArray, val firstFrame: Bitmap)

internal fun convertGifToSticker(context: Context, uri: Uri): AnimatedSticker {
    val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            require(output.size() + count <= MAX_INPUT_BYTES) { "GIF is too large to process" }
            output.write(buffer, 0, count)
        }
        output.toByteArray()
    } ?: error("Unable to open the selected GIF")
    require(bytes.size >= 10) { "Invalid GIF" }
    val width = (bytes[6].toInt() and 255) or ((bytes[7].toInt() and 255) shl 8)
    val height = (bytes[8].toInt() and 255) or ((bytes[9].toInt() and 255) shl 8)
    require(width > 0 && height > 0 && width.toLong() * height <= MAX_INPUT_PIXELS) {
        "GIF dimensions are too large to process"
    }
    val loader = object : ByteBufferLoader() {
        override fun getByteBuffer(): ByteBuffer = ByteBuffer.wrap(bytes)
    }
    val decoder = GifDecoder(loader, null)
    val bounds = decoder.bounds
    require(bounds.width() == width && bounds.height() == height) { "Unable to decode GIF" }
    val frameCount = decoder.frameCount
    require(frameCount in 2..MAX_GIF_FRAMES) { "GIF must have 2 to $MAX_GIF_FRAMES frames" }
    val frames = selectGifFrames((0 until frameCount).map { decoder.getFrame(it).frameDuration })
    require(frames.size >= 2) { "GIF must contain at least two frames within 10 seconds" }
    val bitmaps = mutableListOf<Bitmap>()
    try {
        for (frame in frames) {
            val source = requireNotNull(decoder.getFrameBitmap(frame.index)) { "Unable to decode GIF frame" }
            val output = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
            val scale = minOf(512f / source.width, 512f / source.height)
            val w = source.width * scale
            val h = source.height * scale
            Canvas(output).drawBitmap(source, null, RectF((512 - w) / 2, (512 - h) / 2, (512 + w) / 2, (512 + h) / 2), null)
            source.recycle()
            bitmaps.add(output)
        }
        for (quality in listOf(80, 60, 40, 20, 10)) {
            val encoder = WebPEncoder().loopCount(0).quality(quality)
            frames.forEachIndexed { index, frame ->
                encoder.addFrame(
                    WebPEncoder.FrameBuilder().bitmap(bitmaps[index]).offsetX(0).offsetY(0)
                        .duration(frame.duration).blending(true).disposal(false).build()
                )
            }
            val encoded = encoder.build()
            if (encoded.size <= MAX_ANIMATED_BYTES) {
                val first = bitmaps.removeAt(0)
                return AnimatedSticker(encoded, first)
            }
        }
        error("Unable to fit GIF within WhatsApp's animated sticker size limit")
    } finally {
        bitmaps.forEach { it.recycle() }
    }
}
