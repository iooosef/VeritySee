package com.example.annotator.core.imaging

/**
 * Remaps luminance to a perceptually-spread colormap (black -> blue -> cyan -> green -> yellow
 * -> red -> white, the classic microscopy/thermal "Fire" LUT): the eye discriminates hue changes
 * far more sensitively than brightness changes, so two regions that are almost indistinguishable
 * in grayscale can become clearly separated in color once remapped through this.
 */
object FalseColorLut {

    /** 256-entry packed ARGB colormap, index 0 = darkest, 255 = brightest. Alpha always 0xFF. */
    val COLORMAP: IntArray = IntArray(256) { i -> buildEntry(i) }

    private fun buildEntry(level: Int): Int {
        // Six equal segments across seven stops: black->blue->cyan->green->yellow->red->white.
        val t = level / 255f
        val segmentFloat = t * 6f
        val segmentIndex = segmentFloat.toInt().coerceAtMost(5)
        val localT = (segmentFloat - segmentIndex).coerceIn(0f, 1f)
        val (r, g, b) = when (segmentIndex) {
            0 -> Triple(0f, 0f, localT) // black -> blue
            1 -> Triple(0f, localT, 1f) // blue -> cyan
            2 -> Triple(0f, 1f, 1f - localT) // cyan -> green
            3 -> Triple(localT, 1f, 0f) // green -> yellow
            4 -> Triple(1f, 1f - localT, 0f) // yellow -> red
            else -> Triple(1f, localT, localT) // red -> white (segment 5)
        }
        val rr = (r * 255f).toInt().coerceIn(0, 255)
        val gg = (g * 255f).toInt().coerceIn(0, 255)
        val bb = (b * 255f).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (rr shl 16) or (gg shl 8) or bb
    }

    /** [pixels] packed ARGB; replaces RGB with the colormap entry for each pixel's luminance, alpha untouched. */
    fun apply(pixels: IntArray): IntArray {
        val result = IntArray(pixels.size)
        for (i in pixels.indices) {
            val p = pixels[i]
            val a = (p ushr 24) and 0xFF
            val r = (p ushr 16) and 0xFF
            val g = (p ushr 8) and 0xFF
            val b = p and 0xFF
            val luminance = luminanceOf(r, g, b)
            result[i] = (a shl 24) or (COLORMAP[luminance] and 0x00FFFFFF)
        }
        return result
    }

    internal fun luminanceOf(r: Int, g: Int, b: Int): Int =
        ((r * 299 + g * 587 + b * 114) / 1000).coerceIn(0, 255)
}
