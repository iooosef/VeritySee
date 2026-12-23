package com.example.annotator.render

import android.content.Context
import android.graphics.Bitmap
import com.example.annotator.core.imaging.Clahe
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Computes CLAHE (expensive: can take a second or more) with caching so toggling it off and
 * back on, or dragging the tile-grid/clip-limit sliders back to a value already seen, doesn't
 * always re-pay that cost.
 *
 * Below [LARGE_IMAGE_PIXEL_THRESHOLD] the result is kept in [ramCache], a plain map the caller
 * owns -- in `ImageCanvas` that's `remember(imageUri) { mutableMapOf() }`, so it's freed
 * automatically on image navigation, no explicit cleanup needed. Above the threshold, the
 * result is written as raw ARGB bytes under `context.cacheDir/clahe_cache/` instead of kept in
 * [ramCache], so toggling CLAHE off on a large image frees the big bitmap from RAM immediately
 * rather than holding both the original and the CLAHE'd bitmap alive at once; toggling back on
 * re-reads the raw file (fast) instead of recomputing (slow). The caller is responsible for
 * deleting a given image's disk entry when navigating away ([deleteDiskCache]) and sweeping the
 * whole directory once at app startup ([clearAllDiskCache]) as a crash-safety net.
 */
object ClaheCache {

    private const val LARGE_IMAGE_PIXEL_THRESHOLD = 8_000_000L // ~8 megapixels
    private const val CACHE_DIR_NAME = "clahe_cache"

    fun getOrCompute(
        context: Context,
        ramCache: MutableMap<String, Bitmap>,
        documentId: String,
        source: Bitmap,
        tileGrid: Int,
        clipLimit: Float,
    ): Bitmap {
        val key = cacheKey(documentId, tileGrid, clipLimit)
        ramCache[key]?.let { return it }

        val isLarge = source.width.toLong() * source.height.toLong() > LARGE_IMAGE_PIXEL_THRESHOLD
        if (isLarge) {
            readFromDisk(context, key, source.width, source.height)?.let { return it }
        }

        val pixels = IntArray(source.width * source.height)
        source.getPixels(pixels, 0, source.width, 0, 0, source.width, source.height)
        val equalized = Clahe.apply(pixels, source.width, source.height, tileGrid, clipLimit)
        val result = Bitmap.createBitmap(source.width, source.height, source.config ?: Bitmap.Config.ARGB_8888)
        result.setPixels(equalized, 0, source.width, 0, 0, source.width, source.height)

        if (isLarge) {
            writeToDisk(context, key, equalized)
        } else {
            ramCache[key] = result
        }
        return result
    }

    /** Deletes [documentId]'s disk-cached temp file(s), across all tile-grid/clip-limit params. */
    fun deleteDiskCache(context: Context, documentId: String) {
        val prefix = "${documentId}_"
        cacheDir(context).listFiles { file -> file.name.startsWith(prefix) }?.forEach { it.delete() }
    }

    /** Clears the whole disk cache. Call once at app startup as a crash-safety net. */
    fun clearAllDiskCache(context: Context) {
        cacheDir(context).deleteRecursively()
    }

    private fun cacheKey(documentId: String, tileGrid: Int, clipLimit: Float) = "${documentId}_${tileGrid}_$clipLimit"

    private fun cacheDir(context: Context): File = File(context.cacheDir, CACHE_DIR_NAME).apply { mkdirs() }

    private fun diskFile(context: Context, key: String): File = File(cacheDir(context), "$key.raw")

    private fun writeToDisk(context: Context, key: String, pixels: IntArray) {
        val file = diskFile(context, key)
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.outputStream().buffered().use { out -> out.write(packPixels(pixels)) }
        if (!tmp.renameTo(file)) tmp.delete()
    }

    private fun readFromDisk(context: Context, key: String, width: Int, height: Int): Bitmap? {
        val file = diskFile(context, key)
        if (!file.exists()) return null
        return try {
            val bytes = file.readBytes()
            if (bytes.size != width * height * 4) return null
            val pixels = unpackPixels(bytes)
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
                setPixels(pixels, 0, width, 0, 0, width, height)
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun packPixels(pixels: IntArray): ByteArray {
        val buffer = ByteBuffer.allocate(pixels.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        buffer.asIntBuffer().put(pixels)
        return buffer.array()
    }

    private fun unpackPixels(bytes: ByteArray): IntArray {
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val pixels = IntArray(bytes.size / 4)
        buffer.asIntBuffer().get(pixels)
        return pixels
    }
}
