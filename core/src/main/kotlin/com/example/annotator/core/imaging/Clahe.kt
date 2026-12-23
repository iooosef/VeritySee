package com.example.annotator.core.imaging

import kotlin.math.min

/**
 * Contrast Limited Adaptive Histogram Equalization, applied to luminance only (not per-RGB
 * channel) so colony hue isn't distorted -- the equalized luminance is recombined with the
 * original chroma ratio to rebuild RGB. This is the actual fix for "detail I know is there but
 * global brightness/contrast can't reveal it": each tile gets its own histogram equalization,
 * clipped so near-uniform regions (like agar) don't get pushed into harsh posterization, with
 * bilinear interpolation between tiles so there's no visible tile-grid seam.
 */
object Clahe {

    /**
     * [pixels] packed ARGB, row-major, `width * height`. [tileGrid] tiles per axis (e.g. 8 means
     * an 8x8 grid of tiles). [clipLimit] clips each tile's histogram at `clipLimit * (tile pixel
     * count / 256)`; the clipped mass is redistributed uniformly across all 256 bins, per the
     * standard CLAHE algorithm.
     */
    fun apply(pixels: IntArray, width: Int, height: Int, tileGrid: Int, clipLimit: Float): IntArray {
        require(tileGrid >= 1) { "tileGrid must be >= 1" }
        require(width > 0 && height > 0) { "width and height must be > 0" }

        val luminance = IntArray(pixels.size)
        for (i in pixels.indices) {
            val p = pixels[i]
            luminance[i] = FalseColorLut.luminanceOf((p ushr 16) and 0xFF, (p ushr 8) and 0xFF, p and 0xFF)
        }

        val tilesX = min(tileGrid, width)
        val tilesY = min(tileGrid, height)
        val tileMappings = buildTileMappings(luminance, width, height, tilesX, tilesY, clipLimit)
        val equalized = interpolate(luminance, width, height, tilesX, tilesY, tileMappings)

        val result = IntArray(pixels.size)
        for (i in pixels.indices) {
            val p = pixels[i]
            val a = (p ushr 24) and 0xFF
            val r = (p ushr 16) and 0xFF
            val g = (p ushr 8) and 0xFF
            val b = p and 0xFF
            val oldLum = luminance[i]
            val newLum = equalized[i]
            // Scale each channel by the luminance ratio to preserve chroma/hue instead of
            // flattening to grayscale; oldLum == 0 (pure black) has no ratio to preserve from.
            if (oldLum == 0) {
                result[i] = (a shl 24) or (newLum shl 16) or (newLum shl 8) or newLum
            } else {
                val scale = newLum.toFloat() / oldLum
                val rr = (r * scale).toInt().coerceIn(0, 255)
                val gg = (g * scale).toInt().coerceIn(0, 255)
                val bb = (b * scale).toInt().coerceIn(0, 255)
                result[i] = (a shl 24) or (rr shl 16) or (gg shl 8) or bb
            }
        }
        return result
    }

    /** Per-tile 256-entry CDF-based mapping (histogram equalization LUT), indexed `[tileY][tileX][level]`. */
    private fun buildTileMappings(
        luminance: IntArray,
        width: Int,
        height: Int,
        tilesX: Int,
        tilesY: Int,
        clipLimit: Float,
    ): Array<Array<IntArray>> {
        return Array(tilesY) { ty ->
            Array(tilesX) { tx ->
                val x0 = tx * width / tilesX
                val x1 = (tx + 1) * width / tilesX
                val y0 = ty * height / tilesY
                val y1 = (ty + 1) * height / tilesY

                val histogram = IntArray(256)
                for (y in y0 until y1) {
                    val rowOffset = y * width
                    for (x in x0 until x1) {
                        histogram[luminance[rowOffset + x]]++
                    }
                }

                val tilePixelCount = (x1 - x0) * (y1 - y0)
                clipAndRedistribute(histogram, tilePixelCount, clipLimit)

                val cdf = IntArray(256)
                var running = 0
                for (level in 0 until 256) {
                    running += histogram[level]
                    cdf[level] = running
                }
                val cdfMin = cdf.first { it > 0 }
                val denom = tilePixelCount - cdfMin
                if (denom <= 0) {
                    // Every pixel in this tile is the same level (cdfMin == tilePixelCount) --
                    // there's nothing to equalize, and the usual (cdf-cdfMin)/(total-cdfMin)
                    // normalization is 0/0 here, which would otherwise collapse a flat tile to
                    // black. Leave it as an identity mapping instead.
                    IntArray(256) { level -> level }
                } else {
                    IntArray(256) { level ->
                        (((cdf[level] - cdfMin).toLong() * 255L) / denom).toInt().coerceIn(0, 255)
                    }
                }
            }
        }
    }

    private fun clipAndRedistribute(histogram: IntArray, tilePixelCount: Int, clipLimit: Float) {
        if (clipLimit <= 0f) return
        // No floor of 1: for a tiny tile (or a tile that's genuinely flat), clipLimit * average
        // bin height can legitimately round down to 0, meaning "don't clip" -- flooring that to
        // 1 would instead force every tile to be clipped regardless of size, turning an
        // inherently flat tile's single-bin histogram into an artificial multi-bin one via the
        // redistribution step below, and visibly speckling a region that should stay calm.
        val clip = (clipLimit * tilePixelCount / 256f).toInt()
        if (clip <= 0) return
        var excess = 0
        for (level in histogram.indices) {
            if (histogram[level] > clip) {
                excess += histogram[level] - clip
                histogram[level] = clip
            }
        }
        val redistribute = excess / 256
        val remainder = excess % 256
        for (level in histogram.indices) {
            histogram[level] += redistribute
        }
        // Spread the remainder across the first `remainder` bins -- negligible visually, keeps
        // the total pixel count exact so the CDF-based mapping below stays well-formed.
        for (level in 0 until remainder) {
            histogram[level]++
        }
    }

    /** Bilinearly interpolates each pixel's new luminance between its 4 nearest tile centers. */
    private fun interpolate(
        luminance: IntArray,
        width: Int,
        height: Int,
        tilesX: Int,
        tilesY: Int,
        tileMappings: Array<Array<IntArray>>,
    ): IntArray {
        val tileWidth = width.toFloat() / tilesX
        val tileHeight = height.toFloat() / tilesY
        val result = IntArray(luminance.size)

        for (y in 0 until height) {
            // Position within the tile grid, offset by half a tile so pixel (0,0) sits at the
            // first tile's center rather than its corner -- this is what makes it interpolate
            // smoothly between tile centers instead of between tile edges.
            val gy = (y + 0.5f) / tileHeight - 0.5f
            val ty0 = gy.toInt().coerceIn(0, tilesY - 1)
            val ty1 = (ty0 + 1).coerceIn(0, tilesY - 1)
            val fy = (gy - ty0).coerceIn(0f, 1f)
            val rowOffset = y * width

            for (x in 0 until width) {
                val gx = (x + 0.5f) / tileWidth - 0.5f
                val tx0 = gx.toInt().coerceIn(0, tilesX - 1)
                val tx1 = (tx0 + 1).coerceIn(0, tilesX - 1)
                val fx = (gx - tx0).coerceIn(0f, 1f)

                val level = luminance[rowOffset + x]
                val v00 = tileMappings[ty0][tx0][level]
                val v01 = tileMappings[ty0][tx1][level]
                val v10 = tileMappings[ty1][tx0][level]
                val v11 = tileMappings[ty1][tx1][level]

                val top = v00 * (1 - fx) + v01 * fx
                val bottom = v10 * (1 - fx) + v11 * fx
                result[rowOffset + x] = (top * (1 - fy) + bottom * fy).toInt().coerceIn(0, 255)
            }
        }
        return result
    }
}
