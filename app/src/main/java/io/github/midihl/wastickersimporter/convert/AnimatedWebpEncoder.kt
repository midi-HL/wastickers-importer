package io.github.midihl.wastickersimporter.convert

import android.graphics.Bitmap
import com.github.penfeizhou.animation.awebpencoder.WebPEncoder

object AnimatedWebpEncoder {
    const val MAX_BYTES = 500 * 1024

    init {
        System.loadLibrary("wastickers_webp_jni")
    }

    @JvmStatic
    private external fun nativeEncode(
        width: Int,
        height: Int,
        quality: Int,
        frames: Array<Bitmap>,
        durations: IntArray
    ): ByteArray?

    @JvmStatic
    private external fun nativeReadSticker(bytes: ByteArray, pixels: IntArray?): Boolean

    fun isAnimatedSticker(bytes: ByteArray) = nativeReadSticker(bytes, null)

    fun firstFrame(bytes: ByteArray): Bitmap? {
        val pixels = IntArray(512 * 512)
        if (!nativeReadSticker(bytes, pixels)) return null
        return Bitmap.createBitmap(pixels, 512, 512, Bitmap.Config.ARGB_8888)
    }

    data class Frame(val bitmap: Bitmap, val durationMs: Int)

    fun encode(frames: List<Frame>, quality: Int): ByteArray {
        require(frames.isNotEmpty()) { "animated sticker needs at least one frame" }
        val first = frames.first().bitmap
        val bitmaps = Array(frames.size) { index ->
            val bitmap = frames[index].bitmap
            require(bitmap.width == first.width && bitmap.height == first.height) { "all frames must share dimensions" }
            bitmap
        }
        val durations = IntArray(frames.size) { frames[it].durationMs.coerceAtLeast(8) }
        val native = nativeEncode(first.width, first.height, quality, bitmaps, durations)
        if (native != null && native.isNotEmpty()) return native
        val encoder = WebPEncoder().loopCount(0).quality(quality).backgroundColor(0)
        frames.forEach { frame ->
            encoder.addFrame(
                WebPEncoder.FrameBuilder()
                    .bitmap(frame.bitmap)
                    .offsetX(0).offsetY(0)
                    .duration(frame.durationMs.coerceAtLeast(8))
                    .blending(false)
                    .disposal(true)
                    .build()
            )
        }
        return encoder.build()
    }

    /** Quality first, then frame-rate reduction (30 -> 20 -> 15 -> 10 fps) in the coordinator. */
    fun encodeWithinLimit(
        frames: List<Frame>,
        frameRates: IntArray = intArrayOf(30, 20, 15, 10),
        qualities: IntArray = intArrayOf(90, 80, 70, 60, 50, 40),
        cancelled: () -> Boolean = { false }
    ): ByteArray? {
        if (frames.isEmpty()) return null
        var previousSize = 0
        for (fps in frameRates) {
            val sampled = sampleFrames(frames, fps)
            if (sampled.size == previousSize) continue
            previousSize = sampled.size
            for (quality in qualities) {
                if (cancelled()) throw kotlinx.coroutines.CancellationException("cancelled")
                val bytes = encode(sampled, quality)
                if (bytes.size <= MAX_BYTES) return bytes
            }
        }
        return null
    }

    private fun sampleFrames(frames: List<Frame>, fps: Int): List<Frame> {
        val duration = frames.sumOf { it.durationMs }
        val count = ((duration * fps + 500) / 1000).coerceAtLeast(1)
        if (count >= frames.size) return frames
        return List(count) { index ->
            val time = index * duration / count
            Frame(frames[index * frames.size / count].bitmap, (index + 1) * duration / count - time)
        }
    }
}
