package com.liberation.office.core

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache

/**
 * 48 MB downsampled bitmap cache so Canvas.onDraw never decodes images per frame
 * and large photos from real .pptx/.docx files never cause OOM on Android.
 */
object DocumentBitmapCache {
    private const val MAX_CACHE_KB = 48 * 1024
    private const val MAX_EDGE_PX = 1600

    private val cache: LruCache<String, Bitmap>? = try {
        object : LruCache<String, Bitmap>(MAX_CACHE_KB) {
            override fun sizeOf(key: String, value: Bitmap): Int {
                return (value.byteCount / 1024).coerceAtLeast(1)
            }
        }
    } catch (_: Throwable) {
        null
    }

    fun getOrDecode(source: ImageSource): Bitmap? {
        val key = source.cacheKey
        try {
            cache?.get(key)?.let { if (!it.isRecycled) return it }
        } catch (_: Throwable) {
        }
        val bytes = source.readBytes() ?: return null
        return decodeDownsampled(bytes, key)
    }

    fun getOrDecodeBytes(bytes: ByteArray, keyHint: String? = null): Bitmap? {
        val key = keyHint ?: "bytes_${bytes.size}_${bytes.contentHashCode()}"
        try {
            cache?.get(key)?.let { if (!it.isRecycled) return it }
        } catch (_: Throwable) {
        }
        return decodeDownsampled(bytes, key)
    }

    private fun decodeDownsampled(bytes: ByteArray, key: String): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            val w = bounds.outWidth
            val h = bounds.outHeight
            if (w <= 0 || h <= 0) return null

            var sampleSize = 1
            while (w / sampleSize > MAX_EDGE_PX || h / sampleSize > MAX_EDGE_PX) {
                sampleSize *= 2
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
            try {
                cache?.put(key, bmp)
            } catch (_: Throwable) {
            }
            bmp
        } catch (_: Throwable) {
            null
        }
    }
}
