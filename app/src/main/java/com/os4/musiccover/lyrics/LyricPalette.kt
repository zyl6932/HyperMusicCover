package com.os4.musiccover.lyrics

import android.graphics.Bitmap
import com.materialkolor.hct.Hct
import com.materialkolor.quantize.QuantizerCelebi
import com.materialkolor.score.Score
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Extracts a vivid seed colour and average luminance from the album cover using Material Color
 * Utilities (QuantizerCelebi + Score), then derives four HCT tones for the lock screen lyrics.
 */
object LyricPalette {
    private const val SAMPLE_MAX_DIM = 48
    private const val QUANTIZE_MAX_COLORS = 16
    private const val LUMA_BUCKETS = 20
    private const val BRIGHT_LUMA_START = 0.45f

    class Sample(
        @JvmField val seed: Int,
        @JvmField val luma: Float,
    )

    class Colors(
        @JvmField val seed: Int,
        @JvmField val lumaBucket: Int,
        @JvmField val mainDim: Int,
        @JvmField val mainLit: Int,
        @JvmField val bgDim: Int,
        @JvmField val bgLit: Int,
    )

    private val cache = object : LinkedHashMap<Long, Colors>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Colors>?): Boolean = size > 16
    }

    /** Rec. 709 relative luminance in 0..1 for an ARGB colour. */
    @JvmStatic
    fun lumaOf(argb: Int): Float {
        val r = (argb ushr 16) and 0xff
        val g = (argb ushr 8) and 0xff
        val b = argb and 0xff
        return (0.2126f * r + 0.7152f * g + 0.0722f * b) / 255f
    }

    /** Quantises a 0..1 luminance into 0..20 (or -1 when unknown/NaN) for stable caching. */
    @JvmStatic
    fun lumaBucket(luma: Float): Int =
        if (!luma.isFinite()) -1 else (luma.coerceIn(0f, 1f) * LUMA_BUCKETS).roundToInt()

    /** Downscales [art] to at most 48px on its long edge and extracts seed + average luminance. */
    @JvmStatic
    fun extract(art: Bitmap?): Sample {
        if (art == null || art.isRecycled || art.width <= 0 || art.height <= 0) {
            return Sample(0, Float.NaN)
        }
        val w = art.width
        val h = art.height
        val longEdge = max(w, h)
        val scaled = if (longEdge > SAMPLE_MAX_DIM) {
            val scale = SAMPLE_MAX_DIM.toFloat() / longEdge
            val sw = max(1, (w * scale).roundToInt())
            val sh = max(1, (h * scale).roundToInt())
            Bitmap.createScaledBitmap(art, sw, sh, true)
        } else {
            art
        }
        return try {
            val pixels = IntArray(scaled.width * scaled.height)
            scaled.getPixels(pixels, 0, scaled.width, 0, 0, scaled.width, scaled.height)
            extract(pixels)
        } finally {
            if (scaled !== art && !scaled.isRecycled) scaled.recycle()
        }
    }

    /** Pure-JVM dominant-colour + luminance extraction from ARGB pixels. */
    @JvmStatic
    fun extract(pixels: IntArray): Sample {
        if (pixels.isEmpty()) return Sample(0, Float.NaN)
        var sr = 0L
        var sg = 0L
        var sb = 0L
        var lumaSum = 0.0
        var count = 0
        for (c in pixels) {
            if ((c ushr 24) == 0) continue
            val r = (c ushr 16) and 0xff
            val g = (c ushr 8) and 0xff
            val b = c and 0xff
            sr += r
            sg += g
            sb += b
            lumaSum += (0.2126 * r + 0.7152 * g + 0.0722 * b) / 255.0
            count++
        }
        if (count == 0) return Sample(0, Float.NaN)
        val avgArgb = (0xff shl 24) or
            ((sr / count).toInt() shl 16) or
            ((sg / count).toInt() shl 8) or
            (sb / count).toInt()
        val luma = (lumaSum / count).toFloat().coerceIn(0f, 1f)
        val quantized = QuantizerCelebi.quantize(pixels, QUANTIZE_MAX_COLORS)
        val ranked = Score.score(quantized, desired = 1, fallbackColorArgb = avgArgb, filter = true)
        val seed = ranked.firstOrNull() ?: avgArgb
        return Sample(seed, luma)
    }

    /** Convenience overload with default (dark-ground) tones when background luminance is unknown. */
    @JvmStatic
    fun colors(seed: Int): Colors = colors(seed, Float.NaN)

    /**
     * Called on the lyric worker, never from onDraw. Reuse colors when returning to a cover.
     * On bright covers (average luma > 0.45), lifts HCT tones smoothly so lyrics retain contrast
     * over the lighter mid-grey frosted backdrop.
     */
    @JvmStatic
    @Synchronized
    fun colors(seed: Int, bgLuma: Float): Colors {
        val bucket = lumaBucket(bgLuma)
        val key = (seed.toLong() shl 8) or (bucket.toLong() and 0xffL)
        return cache.getOrPut(key) {
            if (seed == 0) return@getOrPut Colors(0, bucket, -1, -1, -1, -1)
            val source = Hct.fromInt(seed)
            val effectiveLuma = if (bucket < 0) 0f else bucket.toFloat() / LUMA_BUCKETS
            val lift = ((effectiveLuma - BRIGHT_LUMA_START) / (1f - BRIGHT_LUMA_START))
                .coerceIn(0f, 1f).toDouble()
            fun color(backing: Boolean, active: Boolean): Int {
                val chroma = minOf(source.chroma, if (backing) 24.0 else 36.0)
                val tone = if (active) {
                    if (backing) 85.0 + 9.0 * lift else 90.0 + 8.0 * lift
                } else {
                    if (backing) 72.0 + 12.0 * lift else 78.0 + 10.0 * lift
                }
                return Hct.from(source.hue, chroma, tone).toInt()
            }
            Colors(
                seed = seed,
                lumaBucket = bucket,
                mainDim = color(backing = false, active = false),
                mainLit = color(backing = false, active = true),
                bgDim = color(backing = true, active = false),
                bgLit = color(backing = true, active = true),
            )
        }
    }
}
