package com.example.unidash

import aws.sdk.kotlin.services.s3.model.NoSuchKey

/**
 * Profile photo uploads and downloads (Milestone 2).
 * Uses the shared S3Storage client; the object key format is unchanged,
 * so photos uploaded before Milestone 3 are still found.
 */
object S3ProfilePhotoManager {

    private const val PHOTO_FOLDER = "profile-photos"

    private fun photoKey(uid: String): String {
        return "$PHOTO_FOLDER/$uid.jpg"
    }

    /** Creates the S3 object URL for a user's profile photo. */
    fun createPhotoUrl(uid: String): String = S3Storage.objectUrl(photoKey(uid))

    /** Uploads a profile photo to S3 and returns its object URL. */
    suspend fun uploadProfilePhoto(
        uid: String,
        imageBytes: ByteArray
    ): String {
        require(uid.isNotBlank()) { "User ID is missing." }

        val url = S3Storage.uploadImage(photoKey(uid), imageBytes)

        // The key never changes, so drop any cached copy of the old photo.
        S3ImageLoader.invalidate(url)
        return url
    }

    /**
     * Downloads a profile photo from S3.
     * Returns null if the user has not uploaded a photo yet, which is not an error.
     */
    suspend fun downloadProfilePhoto(uid: String): ByteArray? {
        require(uid.isNotBlank()) { "User ID is missing." }
        return try {
            S3Storage.download(photoKey(uid))
        } catch (missing: NoSuchKey) {
            null
        }
    }
}
