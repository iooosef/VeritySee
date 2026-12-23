package com.example.annotator.core.imaging

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FalseColorLutTest {

    @Test
    fun `colormap has 256 entries all fully opaque`() {
        assertEquals(256, FalseColorLut.COLORMAP.size)
        for (entry in FalseColorLut.COLORMAP) {
            assertEquals(0xFF, (entry ushr 24) and 0xFF)
        }
    }

    @Test
    fun `darkest level maps to black, brightest maps to white`() {
        assertEquals(0x000000, FalseColorLut.COLORMAP[0] and 0x00FFFFFF)
        assertEquals(0xFFFFFF, FalseColorLut.COLORMAP[255] and 0x00FFFFFF)
    }

    @Test
    fun `colormap is monotonic in perceived brightness`() {
        // Not every channel increases monotonically (e.g. green dips while blue rises in some
        // segments), but overall luminance of the colormap entries themselves must trend upward,
        // since that's the entire point of the remap.
        var previousLuminance = -1
        for (entry in FalseColorLut.COLORMAP) {
            val r = (entry ushr 16) and 0xFF
            val g = (entry ushr 8) and 0xFF
            val b = entry and 0xFF
            val luminance = FalseColorLut.luminanceOf(r, g, b)
            assertTrue(luminance >= previousLuminance - 5, "luminance should not drop sharply")
            previousLuminance = luminance
        }
    }

    @Test
    fun `apply replaces rgb with the colormap entry for the pixel's luminance`() {
        val gray128 = (0xFF shl 24) or (128 shl 16) or (128 shl 8) or 128
        val result = FalseColorLut.apply(intArrayOf(gray128))
        val expectedLuminance = FalseColorLut.luminanceOf(128, 128, 128)
        val expectedRgb = FalseColorLut.COLORMAP[expectedLuminance] and 0x00FFFFFF
        assertEquals(expectedRgb, result[0] and 0x00FFFFFF)
    }

    @Test
    fun `apply preserves the alpha channel`() {
        val semiTransparent = (0x40 shl 24) or (200 shl 16) or (50 shl 8) or 50
        val result = FalseColorLut.apply(intArrayOf(semiTransparent))
        assertEquals(0x40, (result[0] ushr 24) and 0xFF)
    }

    @Test
    fun `luminanceOf uses standard rec601-ish weighting`() {
        assertEquals(0, FalseColorLut.luminanceOf(0, 0, 0))
        assertEquals(255, FalseColorLut.luminanceOf(255, 255, 255))
        // Green contributes most, matches the 299/587/114 weights.
        assertTrue(FalseColorLut.luminanceOf(0, 255, 0) > FalseColorLut.luminanceOf(255, 0, 0))
    }
}
