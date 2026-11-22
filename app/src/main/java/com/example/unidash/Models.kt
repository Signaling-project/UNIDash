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

/** Values saved in orders/{orderId}/deliveryOption. */
object DeliveryOption {
    const val PICKUP = "Pickup"
    const val DELIVERY = "Delivery"
}

/**
 * Values saved in orders/{orderId}/orderStatus.
 *
 * Standard progression (rules live in [OrderWorkflow]):
 * Waiting for Seller Approval -> Preparing -> Ready for Pickup (pickup) or
 * Delivering (delivery) -> Delivered.
 * A seller may also reject an order while it is waiting for approval.
 */
object OrderStatus {
    const val WAITING_FOR_APPROVAL = "Waiting for Seller Approval"
    const val PREPARING = "Preparing"
    const val READY_FOR_PICKUP = "Ready for Pickup"
    const val DELIVERING = "Delivering"

    /** Combined status written by older app versions. Still readable; never written now. */
    const val READY_FOR_PICKUP_OR_DELIVERING = "Ready for Pickup / Delivering"
    const val DELIVERED = "Delivered"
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
    var photoUrl: String = "",
    /** Approximate shop location (about 100 m precision), used for the delivery fee. */
    var latitude: Double? = null,
    var longitude: Double? = null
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
    var deliveryOption: String = DeliveryOption.PICKUP,
    var deliveryAddress: String = "",
    var deliveryFee: Double = 0.0,
    var totalPrice: Double = 0.0,
    var orderDate: Long = 0L,
    var orderStatus: String = OrderStatus.WAITING_FOR_APPROVAL,
    /**
     * productId -> quantity bought. Firebase rules cannot loop over the items list,
     * so they use this map to verify each product's stock decrease during checkout.
     */
    var stockLines: HashMap<String, Int> = HashMap(),
    /** Items total before the delivery fee. Missing on orders from older app versions. */
    var subtotal: Double = 0.0,
    /** Shop-to-buyer distance used for the fee, or null when the fallback fee was used. */
    var deliveryDistanceKm: Double? = null,
    /**
     * false = stock was taken and must be returned if the order is rejected.
     * true = already returned. null = older order, whose stock is never changed.
     */
    var stockRestored: Boolean? = null,
    var statusUpdatedAt: Long = 0L,
    /** Status name -> time it was reached, used by the order timeline. */
    var statusTimes: HashMap<String, Long> = HashMap()
) {
    /** Subtotal that also works for older orders that did not store one. */
    @get:Exclude
    val itemsSubtotal: Double
        get() = if (subtotal > 0.0) subtotal else Money.round(totalPrice - deliveryFee)
}

/** Every number used by the delivery fee, in one place so it is easy to change. */
object DeliveryPricing {
    const val BASE_FEE = 15.0
    const val PER_EXTRA_UNIT_FEE = 2.5

    // Distance pricing, used when both shop and buyer coordinates are known.
    const val INCLUDED_KM = 2.0
    const val PER_KM_FEE = 3.0
    const val MAX_DISTANCE_FEE = 60.0

    // Larger orders pay a smaller handling fee.
    const val MEDIUM_ORDER_MIN = 200.0
    const val LARGE_ORDER_MIN = 500.0
    const val SMALL_ORDER_FEE = 10.0
    const val MEDIUM_ORDER_FEE = 5.0

    // Fallback when the distance is unknown.
    const val LONG_ADDRESS_LENGTH = 35
    const val LONG_ADDRESS_FEE = 5.0
}

/** Small helpers for prices and dynamic delivery fee calculation. */
object Money {
    fun round(value: Double): Double = (value * 100).roundToLong() / 100.0

    fun format(value: Double): String = String.format(Locale.US, "EGP %.2f", value)

    /**
     * Delivery fee for an order (0.0 for pickup):
     * base + extra units + order-size tier + distance charge.
     * When [distanceKm] is null the distance charge falls back to an address-based one.
     */
    fun calculateDeliveryFee(
        deliveryOption: String,
        itemsSubtotal: Double,
        totalUnits: Int,
        deliveryAddress: String = "",
        distanceKm: Double? = null
    ): Double {
        if (deliveryOption != DeliveryOption.DELIVERY || itemsSubtotal <= 0.0) {
            return 0.0
        }
        val perItemFee = (totalUnits.coerceAtLeast(1) - 1) * DeliveryPricing.PER_EXTRA_UNIT_FEE
        val orderTierFee = when {
            itemsSubtotal >= DeliveryPricing.LARGE_ORDER_MIN -> 0.0
            itemsSubtotal >= DeliveryPricing.MEDIUM_ORDER_MIN -> DeliveryPricing.MEDIUM_ORDER_FEE
            else -> DeliveryPricing.SMALL_ORDER_FEE
        }
        val locationFee = if (distanceKm != null) {
            val chargedKm = (distanceKm - DeliveryPricing.INCLUDED_KM).coerceAtLeast(0.0)
            (chargedKm * DeliveryPricing.PER_KM_FEE).coerceAtMost(DeliveryPricing.MAX_DISTANCE_FEE)
        } else if (deliveryAddress.trim().length > DeliveryPricing.LONG_ADDRESS_LENGTH) {
            DeliveryPricing.LONG_ADDRESS_FEE
        } else {
            0.0
        }
        return round(DeliveryPricing.BASE_FEE + perItemFee + orderTierFee + locationFee)
    }
}