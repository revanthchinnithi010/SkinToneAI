package com.skintoneai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.math.max
import kotlin.math.min

/**
 * Fully on-device six-class skin segmentation.
 * Model classes: 0 background, 1 hair, 2 body skin, 3 face skin,
 * 4 clothes, 5 accessories/other.
 */
class SkinRetouchEngine(context: Context) : AutoCloseable {
    private val interpreter: Interpreter
    private var previousMask: FloatArray? = null

    init {
        val modelFile = context.assets.openFd("selfie_multiclass_256x256.tflite")
        val input = FileInputStream(modelFile.fileDescriptor)
        val mapped = input.channel.map(
            FileChannel.MapMode.READ_ONLY,
            modelFile.startOffset,
            modelFile.declaredLength
        )
        interpreter = Interpreter(mapped, Interpreter.Options().setNumThreads(4))
        input.close()
        modelFile.close()
    }

    @Synchronized
    fun process(
        source: Bitmap,
        tone: Float,
        brightness: Float,
        smoothness: Float,
        stabilize: Boolean = true
    ): Bitmap {
        val small = Bitmap.createScaledBitmap(source, 256, 256, true)
        val pixels = IntArray(256 * 256)
        small.getPixels(pixels, 0, 256, 0, 0, 256, 256)
        val input = ByteBuffer.allocateDirect(1 * 256 * 256 * 3 * 4).order(ByteOrder.nativeOrder())
        for (p in pixels) {
            input.putFloat(Color.red(p) / 127.5f - 1f)
            input.putFloat(Color.green(p) / 127.5f - 1f)
            input.putFloat(Color.blue(p) / 127.5f - 1f)
        }
        input.rewind()
        val output = Array(1) { Array(256) { Array(256) { FloatArray(6) } } }
        interpreter.run(input, output)
        small.recycle()

        val current = FloatArray(256 * 256)
        for (i in current.indices) {
            val classes = output[0][i / 256][i % 256]
            // Only body-skin and face-skin classes are editable. Clothes/accessories are excluded.
            current[i] = (classes[2] + classes[3]).coerceIn(0f, 1f)
        }
        val mask = if (stabilize && previousMask != null) {
            FloatArray(current.size) { i -> current[i] * 0.42f + previousMask!![i] * 0.58f }
        } else current
        previousMask = mask.copyOf()

        val w = source.width
        val h = source.height
        val src = IntArray(w * h)
        source.getPixels(src, 0, w, 0, 0, w, h)
        val out = src.copyOf()
        val blur = if (smoothness > 0.01f) boxBlur(src, w, h) else src

        for (y in 0 until h) {
            val my = (y * 255f / max(1, h - 1)).toInt()
            for (x in 0 until w) {
                val mx = (x * 255f / max(1, w - 1)).toInt()
                val idx = y * w + x
                // A conservative threshold prevents most fabric/accessory leakage.
                val m = featheredMask(mask, mx, my)
                if (m < 0.34f) continue
                val original = src[idx]
                val softened = blur[idx]
                val mix = (smoothness.coerceIn(0f, 1f) * 0.28f * m).coerceIn(0f, 0.28f)
                var r = Color.red(original) * (1f - mix) + Color.red(softened) * mix
                var g = Color.green(original) * (1f - mix) + Color.green(softened) * mix
                var b = Color.blue(original) * (1f - mix) + Color.blue(softened) * mix
                val bright = brightness.coerceIn(-0.35f, 0.35f) * m * 255f
                // Subtle warmth control; no global colour transform is applied.
                val warm = tone.coerceIn(-1f, 1f) * m
                r = (r + bright + warm * 7f).coerceIn(0f, 255f)
                g = (g + bright * 0.92f).coerceIn(0f, 255f)
                b = (b + bright - warm * 5f).coerceIn(0f, 255f)
                out[idx] = Color.argb(Color.alpha(original), r.toInt(), g.toInt(), b.toInt())
            }
        }
        return Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
    }

    private fun featheredMask(mask: FloatArray, x: Int, y: Int): Float {
        var sum = 0f
        var count = 0
        for (dy in -1..1) for (dx in -1..1) {
            val xx = (x + dx).coerceIn(0, 255)
            val yy = (y + dy).coerceIn(0, 255)
            sum += mask[yy * 256 + xx]
            count++
        }
        return (sum / count).coerceIn(0f, 1f)
    }

    private fun boxBlur(src: IntArray, w: Int, h: Int): IntArray {
        val out = IntArray(src.size)
        for (y in 0 until h) for (x in 0 until w) {
            var r = 0; var g = 0; var b = 0; var n = 0
            for (dy in -1..1) for (dx in -1..1) {
                val xx = (x + dx).coerceIn(0, w - 1)
                val yy = (y + dy).coerceIn(0, h - 1)
                val c = src[yy * w + xx]
                r += Color.red(c); g += Color.green(c); b += Color.blue(c); n++
            }
            out[y * w + x] = Color.rgb(r / n, g / n, b / n)
        }
        return out
    }

    fun resetTemporalMask() { previousMask = null }

    override fun close() { interpreter.close(); previousMask = null }
}
