package com.example.annotator.core.imaging

/**
 * Sharpens packed ARGB pixels by subtracting a blurred copy from the original and adding the
 * difference back in (classic unsharp mask): `sharpened = original + strength * (original - blurred)`,
 * per channel, clamped to 0..255. Alpha is preserved untouched.
 */
object UnsharpMask {

    private const val BLUR_RADIUS = 2

    /** [strength] 0 = no-op, 1 = strong. [pixels] is row-major packed ARGB, size `width * height`. */
    fun apply(pixels: IntArray, width: Int, height: Int, strength: Float): IntArray {
        if (strength <= 0f) return pixels
        val blurred = boxBlur(pixels, width, height, BLUR_RADIUS)
        val result = IntArray(pixels.size)
        for (i in pixels.indices) {
            val p = pixels[i]
            val b = blurred[i]
            val a = (p ushr 24) and 0xFF
            val r = sharpenChannel((p ushr 16) and 0xFF, (b ushr 16) and 0xFF, strength)
            val g = sharpenChannel((p ushr 8) and 0xFF, (b ushr 8) and 0xFF, strength)
            val bl = sharpenChannel(p and 0xFF, b and 0xFF, strength)
            result[i] = (a shl 24) or (r shl 16) or (g shl 8) or bl
        }
        return result
    }

    private fun sharpenChannel(original: Int, blurred: Int, strength: Float): Int =
        (original + strength * (original - blurred)).toInt().coerceIn(0, 255)

    /** Separable box blur: one horizontal pass, then one vertical pass, each O(n) via a sliding sum. */
    internal fun boxBlur(pixels: IntArray, width: Int, height: Int, radius: Int): IntArray {
        val horizontal = IntArray(pixels.size)
        for (y in 0 until height) {
            val rowOffset = y * width
            blurLine(
                size = width,
                radius = radius,
                get = { x -> pixels[rowOffset + x] },
                set = { x, value -> horizontal[rowOffset + x] = value },
            )
        }
        val result = IntArray(pixels.size)
        for (x in 0 until width) {
            blurLine(
                size = height,
                radius = radius,
                get = { y -> horizontal[y * width + x] },
                set = { y, value -> result[y * width + x] = value },
            )
        }
        return result
    }

    /**
     * Blurs one 1-D line of packed ARGB values in place via [get]/[set], per channel, using a
     * constant-size sliding window with clamp-to-edge extension (out-of-range samples repeat
     * the nearest edge pixel) -- the window size never shrinks near the edges, which keeps the
     * running sum consistent as it slides: the sample conceptually leaving the window at a
     * clamped position was itself added at a clamped position, so subtracting the same clamped
     * `get` call always cancels out exactly.
     */
    private fun blurLine(size: Int, radius: Int, get: (Int) -> Int, set: (Int, Int) -> Unit) {
        if (size == 0) return
        val windowSize = 2 * radius + 1
        var sumA = 0L; var sumR = 0L; var sumG = 0L; var sumB = 0L
        fun add(p: Int) {
            sumA += (p ushr 24) and 0xFF
            sumR += (p ushr 16) and 0xFF
            sumG += (p ushr 8) and 0xFF
            sumB += p and 0xFF
        }
        fun sub(p: Int) {
            sumA -= (p ushr 24) and 0xFF
            sumR -= (p ushr 16) and 0xFF
            sumG -= (p ushr 8) and 0xFF
            sumB -= p and 0xFF
        }
        for (i in -radius..radius) {
            add(get(i.coerceIn(0, size - 1)))
        }
        for (i in 0 until size) {
            val a = (sumA / windowSize).toInt().coerceIn(0, 255)
            val r = (sumR / windowSize).toInt().coerceIn(0, 255)
            val g = (sumG / windowSize).toInt().coerceIn(0, 255)
            val b = (sumB / windowSize).toInt().coerceIn(0, 255)
            set(i, (a shl 24) or (r shl 16) or (g shl 8) or b)

            sub(get((i - radius).coerceIn(0, size - 1)))
            add(get((i + radius + 1).coerceIn(0, size - 1)))
        }
    }
}
