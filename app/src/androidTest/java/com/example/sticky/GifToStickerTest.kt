package com.example.sticky

import android.net.Uri
import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.sticky.utils.image.convertGifToSticker
import com.github.penfeizhou.animation.loader.ByteBufferLoader
import com.github.penfeizhou.animation.webp.decode.WebPDecoder
import java.io.File
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GifToStickerTest {
    @Test
    fun convertsFramesAndTimingToAnimatedWebp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val gif = File.createTempFile("sticker-test", ".gif", context.cacheDir)
        gif.writeBytes(Base64.decode(
            "R0lGODlhBAACAIEAAP8AAAAAAAAAAAAAACH/C05FVFNDQVBFMi4wAwEAAAAh+QQIDAAAACwAAAAABAACAAAIBwABCBwoMCAAIfkECBgAAAAsAAAAAAQAAgCBAAD/AAAAAAAAAAAACAcAAQgcKDAgADs=",
            Base64.DEFAULT
        ))
        try {
            val result = convertGifToSticker(context, Uri.fromFile(gif))
            result.firstFrame.recycle()
            assertTrue(result.bytes.size <= 500 * 1024)
            val decoder = WebPDecoder(object : ByteBufferLoader() {
                override fun getByteBuffer(): ByteBuffer = ByteBuffer.wrap(result.bytes)
            }, null)
            assertEquals(512, decoder.bounds.width())
            assertEquals(512, decoder.bounds.height())
            assertEquals(2, decoder.frameCount)
            assertEquals(120, decoder.getFrame(0).frameDuration)
            assertEquals(240, decoder.getFrame(1).frameDuration)
            val first = decoder.getFrameBitmap(0)
            val second = decoder.getFrameBitmap(1)
            try {
                assertEquals(0, android.graphics.Color.alpha(first.getPixel(0, 0)))
                assertTrue(android.graphics.Color.red(first.getPixel(256, 256)) > 200)
                assertTrue(android.graphics.Color.blue(second.getPixel(256, 256)) > 200)
            } finally {
                first.recycle()
                second.recycle()
            }
        } finally {
            gif.delete()
        }
    }
}
