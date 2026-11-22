package com.example.unidash

import androidx.annotation.DrawableRes
import java.util.Locale

/**
 * Photos and display names for shop cards. Everything here is display-only:
 * nothing is written to Firebase or S3, and orders keep the shop's real name.
 * A photo a seller uploads still takes priority, except for the shops listed in
 * [fixedPhotos], whose uploaded images are placeholders or logos.
 */
object ShopPhotos {

    private val pool = listOf(
        R.drawable.shop_photo_produce,
        R.drawable.shop_photo_market,
        R.drawable.shop_photo_deli,
        R.drawable.shop_photo_bakery,
        R.drawable.shop_photo_spices,
        R.drawable.shop_photo_fresh
    )

    private val fixedPhotos = mapOf(
        "test green grocer" to R.drawable.shop_photo_produce,
        "test fresh market" to R.drawable.shop_photo_market,
        // Names saved in the database; the originals above still apply if a seller's
        // next login copies the old name back from their profile.
        "green grocer" to R.drawable.shop_photo_produce,
        "fresh market" to R.drawable.shop_photo_market,
        "brandforu" to R.drawable.shop_photo_deli
    )

    private val taglines = mapOf(
        R.drawable.shop_photo_produce to "Fruit & Vegetables",
        R.drawable.shop_photo_market to "Everyday Groceries",
        R.drawable.shop_photo_deli to "Cheese & Deli",
        R.drawable.shop_photo_bakery to "Fresh Bakery",
        R.drawable.shop_photo_spices to "Spices & Herbs",
        R.drawable.shop_photo_fresh to "Fresh Market"
    )

    private fun fixedPhoto(shop: Seller): Int? = fixedPhotos[shop.displayName.trim().lowercase()]

    /** The uploaded photo to load, or null when the bundled photo should be shown. */
    fun uploadedUrl(shop: Seller): String? =
        if (fixedPhoto(shop) != null) null else shop.photoUrl

    /** Gives each shop its own photo for as long as there are enough photos. */
    fun assign(shops: List<Seller>): Map<String, Int> {
        val assigned = linkedMapOf<String, Int>()
        shops.forEach { shop -> fixedPhoto(shop)?.let { assigned[shop.uid] = it } }

        val unused = pool.filterNot { it in assigned.values }.ifEmpty { pool }
        shops.filter { it.uid !in assigned }
            .sortedBy { it.uid }
            .forEachIndexed { index, shop -> assigned[shop.uid] = unused[index % unused.size] }
        return assigned
    }

    fun tagline(@DrawableRes photo: Int): String = taglines[photo] ?: "Local Shop"

    /**
     * "test fresh market" becomes "Fresh Market" and "iyad" becomes "Iyad".
     * Words with their own capitals, such as "BrandForU", are left as written.
     */
    fun prettyName(name: String): String {
        val trimmed = name.trim().replace(Regex("\\s+"), " ")
        val withoutPrefix = trimmed.replace(Regex("^test\\s+", RegexOption.IGNORE_CASE), "")
        return withoutPrefix.ifBlank { trimmed }.split(' ').joinToString(" ") { word ->
            if (word == word.lowercase()) {
                word.replaceFirstChar { it.titlecase(Locale.getDefault()) }
            } else {
                word
            }
        }
    }

    @DrawableRes
    val fallback: Int = R.drawable.shop_photo_market
}
