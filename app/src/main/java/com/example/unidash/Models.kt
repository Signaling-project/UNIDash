package com.example.unidash

import com.google.firebase.database.Exclude
import com.google.firebase.database.IgnoreExtraProperties
import java.util.Locale
import kotlin.math.roundToLong

/*
 * Firebase Realtime Database models.
 *
 * Every property is a `var` with a default value so Firebase can create the
 * object with a no-argument constructor and fill it through setters.
 * Computed helpers are marked @Exclude so they are never written to Firebase.
 */

/** Values saved in users/{uid}/role. */
object UserRole {
    const val BUYER = "buyer"
    const val SELLER = "seller"
}

/** Values saved in orders/{orderId}/orderStatus. */
object OrderStatus {
    const val WAITING_FOR_APPROVAL = "Waiting for Seller Approval"
    const val PREPARING = "Preparing"
    const val REJECTED = "Rejected"
}

/** A buyer account, stored at users/{uid}. */
@IgnoreExtraProperties
data class Buyer(
    var uid: String = "",
    var name: String = "",
    var email: String = "",
    var phone: String = "",
    var address: String = "",
    var role: String = UserRole.BUYER,
    var photoUrl: String = ""
)

/**
 * A seller account, stored at users/{uid}.
 *
 * A public copy (uid, name, shopName, photoUrl, role) is kept at shops/{uid}
 * so buyers can browse shops without reading other users' private details.
 */
@IgnoreExtraProperties
data class Seller(
    var uid: String = "",
    var name: String = "",
    var shopName: String = "",
    var email: String = "",
    var phone: String = "",
    var address: String = "",
    var role: String = UserRole.SELLER,
    var photoUrl: String = ""
) {
    /** The name shown to buyers: the shop name if set, otherwise the seller's name. */
    @get:Exclude
    val displayName: String
        get() = shopName.ifBlank { name }.ifBlank { "Shop" }
}

/** A grocery item, stored at products/{productId}. */
@IgnoreExtraProperties
data class Product(
    var productId: String = "",
    var sellerId: String = "",
    var productName: String = "",
    var description: String = "",
    var price: Double = 0.0,
    var quantity: Int = 0,
    var imageUrl: String = "",
    var category: String = "",
    var availability: Boolean = true,
    var timestamp: Long = 0L
) {
    /** A buyer can only order products that are available and in stock. */
    @get:Exclude
    val isPurchasable: Boolean
        get() = availability && quantity > 0 && price > 0
}

/** One line of a cart or an order. Price and name are copied at the time of adding. */
@IgnoreExtraProperties
data class OrderItem(
    var productId: String = "",
    var productName: String = "",
    var price: Double = 0.0,
    var quantity: Int = 0,
    var imageUrl: String = "",
    var subtotal: Double = 0.0
) {
    /** Returns a copy with a new quantity and a recalculated subtotal. */
    fun withQuantity(newQuantity: Int): OrderItem =
        copy(quantity = newQuantity, subtotal = Money.round(price * newQuantity))

    companion object {
        fun from(product: Product, quantity: Int): OrderItem =
            OrderItem(
                productId = product.productId,
                productName = product.productName,
                price = product.price,
                imageUrl = product.imageUrl
            ).withQuantity(quantity)
    }
}

/**
 * The buyer's cart, stored at carts/{buyerUid}.
 * A cart only ever holds products from one seller.
 */
@IgnoreExtraProperties
data class Cart(
    var buyerId: String = "",
    var sellerId: String = "",
    var sellerName: String = "",
    var items: HashMap<String, OrderItem> = HashMap()
) {
    @get:Exclude
    val itemList: List<OrderItem>
        get() = items.values.filter { it.quantity > 0 }.sortedBy { it.productName.lowercase() }

    @get:Exclude
    val totalPrice: Double
        get() = Money.round(itemList.sumOf { it.price * it.quantity })

    @get:Exclude
    val isEmpty: Boolean
        get() = itemList.isEmpty()

    /** Quantity of a product in this cart, or 0. */
    fun quantityOf(productId: String): Int = items[productId]?.quantity ?: 0
}

/** A placed order, stored at orders/{orderId}. */
@IgnoreExtraProperties
data class Order(
    var orderId: String = "",
    var buyerId: String = "",
    var buyerName: String = "",
    var sellerId: String = "",
    var sellerName: String = "",
    var items: List<OrderItem> = emptyList(),
    var totalPrice: Double = 0.0,
    var orderDate: Long = 0L,
    var orderStatus: String = OrderStatus.WAITING_FOR_APPROVAL
)

/** Small helpers for prices. */
object Money {
    fun round(value: Double): Double = (value * 100).roundToLong() / 100.0

    fun format(value: Double): String = String.format(Locale.US, "EGP %.2f", value)
}
