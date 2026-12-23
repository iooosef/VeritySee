package com.example.annotator.core.imaging

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class UnsharpMaskTest {

    private fun gray(level: Int) = (0xFF shl 24) or (level shl 16) or (level shl 8) or level

    @Test
    fun `strength zero returns the same array unchanged`() {
        val pixels = IntArray(9) { gray(it * 10) }
        val result = UnsharpMask.apply(pixels, 3, 3, strength = 0f)
        assertArrayEquals(pixels, result)
    }

    @Test
    fun `a flat image is unaffected by sharpening`() {
        // Blurring a uniform image returns the same uniform image, so original - blurred == 0
        // everywhere: sharpening a flat region must be a true no-op, not just close to one.
        val pixels = IntArray(16) { gray(100) }
        val result = UnsharpMask.apply(pixels, 4, 4, strength = 1f)
        assertArrayEquals(pixels, result)
    }

    @Test
    fun `sharpening a center bright spot increases its contrast with neighbors`() {
        // 5x5, flat except a bright center pixel -- unsharp mask should push the center further
        // above its (darker) blurred neighborhood, and clamp stays within 0..255.
        val size = 5
        val pixels = IntArray(size * size) { gray(50) }
        pixels[2 * size + 2] = gray(200)

        val result = UnsharpMask.apply(pixels, size, size, strength = 1f)
        val centerLevel = result[2 * size + 2] and 0xFF
        assertEquals(255, centerLevel) // already brighter than its blurred neighborhood, strength 1 pushes it to the clamp
    }

    @Test
    fun `alpha channel is preserved untouched`() {
        val withAlpha = (0x80 shl 24) or (10 shl 16) or (10 shl 8) or 10
        val pixels = IntArray(9) { if (it == 4) withAlpha else gray(10) }
        val result = UnsharpMask.apply(pixels, 3, 3, strength = 1f)
        assertEquals(0x80, (result[4] ushr 24) and 0xFF)
    }

    @Test
    fun `box blur of a flat line returns the same values`() {
        val pixels = IntArray(10) { gray(42) }
        val blurred = UnsharpMask.boxBlur(pixels, width = 10, height = 1, radius = 2)
        assertArrayEquals(pixels, blurred)
    }
}
