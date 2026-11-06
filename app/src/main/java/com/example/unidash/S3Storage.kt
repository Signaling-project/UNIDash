package com.example.unidash

import aws.sdk.kotlin.runtime.auth.credentials.StaticCredentialsProvider
import aws.sdk.kotlin.services.s3.S3Client
import aws.sdk.kotlin.services.s3.model.GetObjectRequest
import aws.sdk.kotlin.services.s3.model.PutObjectRequest
import aws.smithy.kotlin.runtime.content.ByteStream
import aws.smithy.kotlin.runtime.content.toByteArray
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * Shared access to the team's existing S3 bucket.
 *
 * Bucket, region and credentials come from BuildConfig, which is generated
 * from the git-ignored aws.properties file (see app/build.gradle.kts).
 * Profile photos and product images both go through this object.
 */
object S3Storage {

    /** Every upload must be strictly smaller than 0.5 MB. */
    const val MAX_IMAGE_BYTES = 500_000

    const val PRODUCT_IMAGE_FOLDER = "product-images"

    // One client for the whole app; S3Client is thread-safe.
    private val client: S3Client by lazy {
        S3Client {
            region = BuildConfig.AWS_REGION
            credentialsProvider = StaticCredentialsProvider {
                accessKeyId = BuildConfig.AWS_ACCESS_KEY_ID
                secretAccessKey = BuildConfig.AWS_SECRET_ACCESS_KEY
            }
        }
    }

    private val bucketHost: String
        get() = "${BuildConfig.AWS_S3_BUCKET}.s3.${BuildConfig.AWS_REGION}.amazonaws.com"

    /** Builds the object URL that is saved in Firebase. */
    fun objectUrl(key: String): String {
        val encodedKey = key.split("/").joinToString("/") { segment ->
            URLEncoder.encode(segment, StandardCharsets.UTF_8.name()).replace("+", "%20")
        }
        return "https://$bucketHost/$encodedKey"
    }

    /**
     * Turns a URL saved in Firebase back into an object key in our bucket.
     * Returns null for URLs that do not point at our bucket.
     */
    fun keyFromUrl(url: String): String? {
        if (url.isBlank()) return null
        return try {
            val uri = URI(url)
            if (!uri.host.equals(bucketHost, ignoreCase = true)) return null
            uri.rawPath
                .removePrefix("/")
                .split("/")
                .joinToString("/") { URLDecoder.decode(it, StandardCharsets.UTF_8.name()) }
                .ifBlank { null }
        } catch (error: Exception) {
            null
        }
    }

    /** Builds a unique key for a product image so an updated image gets a new URL. */
    fun productImageKey(sellerId: String, productId: String): String =
        "$PRODUCT_IMAGE_FOLDER/$sellerId/${productId}_${System.currentTimeMillis()}.jpg"

    /** Uploads a JPEG to S3 and returns its object URL. */
    suspend fun uploadImage(key: String, imageBytes: ByteArray): String =
        withContext(Dispatchers.IO) {
            require(key.isNotBlank()) { "The image key is missing." }
            require(imageBytes.isNotEmpty()) { "Please select a valid image." }
            require(imageBytes.size < MAX_IMAGE_BYTES) { "The image must be smaller than 0.5 MB." }

            client.putObject(
                PutObjectRequest {
                    bucket = BuildConfig.AWS_S3_BUCKET
                    this.key = key
                    body = ByteStream.fromBytes(imageBytes)
                    contentType = "image/jpeg"
                }
            )

            objectUrl(key)
        }

    /** Downloads an object's bytes, or null if it has no body. */
    suspend fun download(key: String): ByteArray? = withContext(Dispatchers.IO) {
        require(key.isNotBlank()) { "The image key is missing." }

        client.getObject(
            GetObjectRequest {
                bucket = BuildConfig.AWS_S3_BUCKET
                this.key = key
            }
        ) { response ->
            response.body?.toByteArray()
        }
    }
}
