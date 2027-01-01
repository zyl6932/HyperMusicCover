package com.os4.musiccover.island

import kotlin.math.roundToInt

/**
 * HyperLight SFG v1, restricted to LOCKSCREEN and NOTIFICATION.
 * Adapted from KiminonawaResa/HyperLight, HyperLight SFG API/HyperLightSoftGlassClient.java.
 * All inputs are the OEM's original values, never the result of a previous frame.
 */
internal class SfgSnapshot(
    val revision: Long,
    val enabled: Boolean,
    val preset: String,
    val unify: Boolean = false,
    val base: FloatArray = DEFAULT_BASE,
    val offsets: FloatArray = FloatArray(SLOTS),
    val mask: Long = 0,
    val glassPercent: Int = 100,
    val backgroundPercent: Int = 100,
    val lockBrightness: Float = 0f,
    val aodBrightness: Float = 0f,
    val lockOffset: Float = 0.48f,
    val autoDarken: Float = 0f,
    val tint: Int = -1,
    val strength: Float = 0f,
) {
    companion object {
        const val SLOTS = 42
        val DEFAULT_BASE = floatArrayOf(
            0.67f, 0.16f, 0.09f, 0f, 0.24f, 1.4f, -0.02f, 0.30f, 0.6f, 1f,
            0.03f, 1f, 1f, 1f, 0.10f, 0.2f, 0.3f, 1f, 1f, 72f,
            3.8f, 80f, 800f, 1.2f, 1f, -0.4f, 0.6f, -0.8f, 1.4f, 0.7f,
            0.8f, 1.15f, 4f, 2f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f,
        )
    }

    private fun channel(color: Int, shift: Int) = (color ushr shift) and 255
    private fun mix(a: Float, b: Float) = a + (b - a) * strength

    fun tuneInto(original: FloatArray?, out: FloatArray, doze: Float, light: Boolean) {
        val src = if (unify || original == null || original.size < SLOTS) base else original
        for (i in 0 until SLOTS) {
            val v = src[i]
            out[i] = when {
                mask and (1L shl i) == 0L -> v
                v == 0f -> offsets[i]
                else -> v * (1f + offsets[i] / 10f)
            }
        }
        // Only the lock screen end of the transition sees the bright wallpaper.
        val lock = lockBrightness - if (light) autoDarken else 0f
        out[34] = lock + (aodBrightness - lock) * doze.coerceIn(0f, 1f) +
            (if (unify) lockOffset else 0f)
        if (strength <= 0f) return
        for (i in 0..2) out[11 + i] = mix(out[11 + i], channel(tint, 16 - 8 * i) / 255f)
        out[16] = mix(out[16], 1f)
        out[15] = mix(out[15], 0f)
    }

    fun glassRadius(radius: Int) = when (glassPercent) {
        100 -> radius
        0 -> 0
        else -> (radius * glassPercent / 100f).roundToInt().coerceAtLeast(1)
    }

    fun backgroundRadius(radius: Int) = (radius * (backgroundPercent / 100f)).toInt()

    fun blend(color: Int): Int {
        if (strength <= 0f) return color
        var result = 0
        for (shift in 0..24 step 8) {
            val target = if (shift == 24) 255 else channel(tint, shift)
            val mixed = mix(channel(color, shift).toFloat(), target.toFloat()).roundToInt()
            result = result or (mixed shl shift)
        }
        return result
    }
}
