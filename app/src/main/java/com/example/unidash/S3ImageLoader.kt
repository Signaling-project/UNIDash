package com.example.unidash

import android.graphics.Bitmap
import android.util.Log
import android.util.LruCache
import android.widget.ImageView
import androidx.annotation.DrawableRes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Loads images whose S3 URLs are saved in Firebase into ImageViews.
 *
 * The bucket is private, so images are downloaded through the S3 SDK
 * (same as profile photos in Milestone 2) rather than over plain HTTP.
 * Decoded bitmaps are kept in a small in-memory cache keyed by URL.
 */
object S3ImageLoader {

    private const val TAG = "S3ImageLoader"
    private const val MAX_DIMENSION = 600

    private val cache = object : LruCache<String, Bitmap>(
        (Runtime.getRuntime().maxMemory() / 1024 / 8).toInt()
    ) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

    /**
     * Shows the image at [url] in [imageView], or [placeholder] while loading
     * or when there is no image. Safe to call from RecyclerView adapters:
     * a recycled view never receives an image meant for a previous item.
     */
    fun load(
        imageView: ImageView,
        url: String?,
        scope: CoroutineScope,
        @DrawableRes placeholder: Int = R.drawable.ic_image_placeholder
    ) {
        imageView.setTag(R.id.tag_image_url, url)

        if (url.isNullOrBlank()) {
            imageView.setImageResource(placeholder)
            return
        }

        cache.get(url)?.let {
            imageView.setImageBitmap(it)
            return
        }

        imageView.setImageResource(placeholder)

        scope.launch {
            val bitmap = fetch(url)
            if (bitmap != null && imageView.getTag(R.id.tag_image_url) == url) {
                imageView.setImageBitmap(bitmap)
            }
        }
    }

    /** Removes a cached image, used when an object is overwritten under the same URL. */
    fun invalidate(url: String) {
        cache.remove(url)
    }

    private suspend fun fetch(url: String): Bitmap? = withContext(Dispatchers.IO) {
        try {
            val key = S3Storage.keyFromUrl(url) ?: return@withContext null
            val bytes = S3Storage.download(key) ?: return@withContext null
            ImageUtils.decodeBytes(bytes, MAX_DIMENSION)?.also { cache.put(url, it) }
        } catch (error: Exception) {
            Log.w(TAG, "Could not load image from S3: ${error.message}")
            null
        }
    }
}
