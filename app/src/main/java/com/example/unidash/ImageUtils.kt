package com.example.unidash

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.media.ExifInterface
import java.io.ByteArrayOutputStream

/**
 * Image decoding and compression shared by profile photos and product images.
 * Guarantees uploads stay strictly below S3Storage.MAX_IMAGE_BYTES (0.5 MB).
 */
object ImageUtils {

    /**
     * Decodes an image from a content Uri, scaled down so its longest side is
     * at most [maxDimension], and rotated upright using its EXIF data.
     */
    fun decodeSampled(context: Context, uri: Uri, maxDimension: Int = 1280): Bitmap? {
        val resolver = context.contentResolver

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, maxDimension)
        }
        val bitmap = resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, options)
        } ?: return null

        val orientation = try {
            resolver.openInputStream(uri)?.use {
                ExifInterface(it).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            } ?: ExifInterface.ORIENTATION_NORMAL
        } catch (error: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }

        return rotate(bitmap, orientation)
    }

    /** Decodes downloaded bytes, scaled so the longest side is at most [maxDimension]. */
    fun decodeBytes(bytes: ByteArray, maxDimension: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, maxDimension)
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }

    /**
     * Produces JPEG bytes strictly below [maxBytes], lowering quality and then
     * size until it fits. Returns null if that is not possible.
     */
    fun compressToLimit(
        original: Bitmap,
        maxBytes: Int = S3Storage.MAX_IMAGE_BYTES
    ): ByteArray? {
        var bitmap = original
        var attempts = 0

        while (attempts < 12) {
            for (quality in listOf(90, 80, 70, 60, 50, 40, 30)) {
                val output = ByteArrayOutputStream()
                bitmap.compress(Bitmap.CompressFormat.JPEG, quality, output)
                val bytes = output.toByteArray()

                if (bytes.isNotEmpty() && bytes.size < maxBytes) {
                    return bytes
                }
            }

            if (bitmap.width <= 160 || bitmap.height <= 160) {
                break
            }

            bitmap = Bitmap.createScaledBitmap(
                bitmap,
                (bitmap.width * 0.75).toInt().coerceAtLeast(1),
                (bitmap.height * 0.75).toInt().coerceAtLeast(1),
                true
            )
            attempts++
        }

        return null
    }

    private fun sampleSize(width: Int, height: Int, maxDimension: Int): Int {
        var sample = 1
        while (width / (sample * 2) >= maxDimension || height / (sample * 2) >= maxDimension) {
            sample *= 2
        }
        return sample
    }

    private fun rotate(bitmap: Bitmap, orientation: Int): Bitmap {
        val degrees = when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> return bitmap
        }
        val matrix = Matrix().apply { postRotate(degrees) }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }
}
