package com.example.annotator.core.imaging

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

class ClaheTest {

    private fun gray(level: Int) = (0xFF shl 24) or (level shl 16) or (level shl 8) or level

    @Test
    fun `a flat image stays flat`() {
        // Every tile's histogram is a single spike; equalizing a single value must map it back
        // to the same relative position, so a uniform image has nothing to gain contrast from.
        val pixels = IntArray(64) { gray(100) }
        val result = Clahe.apply(pixels, width = 8, height = 8, tileGrid = 2, clipLimit = 2f)
        for (p in result) {
            assertEquals(100, p and 0xFF)
        }
    }

    @Test
    fun `alpha channel is preserved`() {
        val withAlpha = IntArray(64) { ((0x80 shl 24) or ((it * 4) shl 16) or ((it * 4) shl 8) or (it * 4)) }
        val result = Clahe.apply(withAlpha, width = 8, height = 8, tileGrid = 2, clipLimit = 2f)
        for (p in result) {
            assertEquals(0x80, (p ushr 24) and 0xFF)
        }
    }

    @Test
    fun `low contrast region gets stretched toward full range`() {
        // 8x8 image whose values only span a narrow band [100..110] -- exactly the "flat-looking
        // region with detail CLAHE should reveal" scenario from the feature discussion. After
        // equalization the spread should be much wider than the original ~10-level range.
        val size = 8
        val pixels = IntArray(size * size) { i -> gray(100 + (i % 11)) }
        val result = Clahe.apply(pixels, size, size, tileGrid = 1, clipLimit = 10f)

        val levels = result.map { it and 0xFF }
        val spread = (levels.max() - levels.min())
        assertTrue(spread > 50, "expected equalization to stretch a ~10-level band well beyond 50, got spread=$spread")
    }

    @Test
    fun `equalization preserves relative ordering within a tile`() {
        // Histogram equalization is a monotonic remap: a strictly increasing input sequence
        // must stay strictly non-decreasing after equalization within the same tile.
        val size = 6
        val pixels = IntArray(size * size) { i -> gray(i * 7) } // distinct increasing levels
        val result = Clahe.apply(pixels, size, size, tileGrid = 1, clipLimit = 100f)
        val levels = result.map { it and 0xFF }
        for (i in 1 until levels.size) {
            val originalIncreasing = (pixels[i] and 0xFF) >= (pixels[i - 1] and 0xFF)
            if (originalIncreasing) {
                assertTrue(levels[i] >= levels[i - 1], "equalization must not reverse ordering at index $i")
            }
        }
    }

    @Test
    fun `chroma ratio is preserved so hue does not shift`() {
        // A pixel with r=2x the luminance-equivalent of g/b should keep roughly that ratio
        // after re-deriving RGB from the new luminance, not flatten to grayscale.
        val size = 4
        val reddish = (0xFF shl 24) or (200 shl 16) or (50 shl 8) or 50
        val pixels = IntArray(size * size) { if (it == size * size / 2) reddish else gray(60) }
        val result = Clahe.apply(pixels, size, size, tileGrid = 1, clipLimit = 10f)
        val p = result[size * size / 2]
        val r = (p ushr 16) and 0xFF
        val g = (p ushr 8) and 0xFF
        val b = p and 0xFF
        assertTrue(r > g && r > b, "expected the red channel to remain dominant after equalization")
        assertTrue(abs(g - b) <= 1, "green and blue should stay equal since they started equal")
    }

    @Test
    fun `tileGrid larger than the image is clamped instead of crashing`() {
        val pixels = IntArray(9) { gray(it * 25) }
        val result = Clahe.apply(pixels, width = 3, height = 3, tileGrid = 50, clipLimit = 2f)
        assertEquals(9, result.size)
    }
}
