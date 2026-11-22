package com.example.unidash

/*
 * Pure checkout logic, kept free of Android and network calls so it can be unit tested.
 * StoreRepository.placeOrderAtomically() supplies live data and performs the write.
 */

/** The result of comparing a cart with the latest product data. */
data class CheckoutPlan(
    val items: List<OrderItem>,
    val remainingStock: Map<String, Int>,
    val problems: List<String>,
    val repricedProducts: List<Product>
)

/** Every way a checkout attempt can finish. */
sealed class CheckoutResult {
    data class Success(val order: Order) : CheckoutResult()
    data class StockProblem(val problems: List<String>) : CheckoutResult()
    object PricesChanged : CheckoutResult()
    object NotBuyer : CheckoutResult()
    object Offline : CheckoutResult()
    object Rejected : CheckoutResult()

    /** The connection dropped mid-write. Firebase finishes it, once, on reconnect. */
    object ConfirmationPending : CheckoutResult()
}

object CheckoutPlanner {

    private const val MIN_ADDRESS_LENGTH = 8
    private const val MIN_ADDRESS_LETTERS = 3

    /** Returns a message explaining why [address] is unusable, or null when it is valid. */
    fun addressError(address: String): String? {
        val trimmed = address.trim()
        return when {
            trimmed.isEmpty() -> "Please enter a delivery address."
            trimmed.length < MIN_ADDRESS_LENGTH ->
                "Please enter the full address (street and building)."
            trimmed.count { it.isLetter() } < MIN_ADDRESS_LETTERS ->
                "The address must include a street or area name."
            else -> null
        }
    }

    /** Client-side validation: stock, availability, shop ownership and current price. */
    fun plan(
        cartItems: List<OrderItem>,
        sellerId: String,
        latestProducts: Map<String, Product?>
    ): CheckoutPlan {
        val items = mutableListOf<OrderItem>()
        val remaining = linkedMapOf<String, Int>()
        val problems = mutableListOf<String>()
        val repriced = mutableListOf<Product>()

        for (item in cartItems) {
            val product = latestProducts[item.productId]
            when {
                product == null || product.sellerId != sellerId || !product.isPurchasable ->
                    problems += "${item.productName} is no longer available."

                item.quantity <= 0 ->
                    problems += "${item.productName} has an invalid quantity."

                item.quantity > product.quantity ->
                    problems += "Only ${product.quantity} of ${product.productName} left."

                product.price != item.price -> repriced += product

                else -> {
                    items += item.copy(
                        productName = product.productName,
                        price = product.price,
                        imageUrl = product.imageUrl
                    ).withQuantity(item.quantity)
                    remaining[item.productId] = product.quantity - item.quantity
                }
            }
        }
        return CheckoutPlan(items, remaining, problems, repriced)
    }

    /** Builds the order from validated items, recalculating the fee and total. */
    fun buildOrder(
        orderId: String,
        buyerId: String,
        buyerName: String,
        cart: Cart,
        plan: CheckoutPlan,
        deliveryOption: String,
        deliveryAddress: String,
        orderDate: Long,
        distanceKm: Double? = null
    ): Order {
        val subtotal = Money.round(plan.items.sumOf { it.subtotal })
        val isDelivery = deliveryOption == DeliveryOption.DELIVERY
        val fee = Money.calculateDeliveryFee(
            deliveryOption = deliveryOption,
            itemsSubtotal = subtotal,
            totalUnits = plan.items.sumOf { it.quantity },
            deliveryAddress = deliveryAddress,
            distanceKm = distanceKm
        )
        return Order(
            orderId = orderId,
            buyerId = buyerId,
            buyerName = buyerName,
            sellerId = cart.sellerId,
            sellerName = cart.sellerName,
            items = plan.items,
            deliveryOption = deliveryOption,
            deliveryAddress = if (isDelivery) deliveryAddress.trim() else "",
            deliveryFee = fee,
            totalPrice = Money.round(subtotal + fee),
            orderDate = orderDate,
            orderStatus = OrderStatus.WAITING_FOR_APPROVAL,
            stockLines = HashMap(plan.items.associate { it.productId to it.quantity }),
            subtotal = subtotal,
            deliveryDistanceKm = if (isDelivery) distanceKm?.let(Money::round) else null,
            stockRestored = false,
            statusUpdatedAt = orderDate,
            statusTimes = hashMapOf(OrderStatus.WAITING_FOR_APPROVAL to orderDate)
        )
    }

    /**
     * One multi-path Firebase update: create the order, decrease every product's
     * stock and clear the cart. Firebase applies all of these paths, or none of them.
     */
    fun databaseUpdates(order: Order, remainingStock: Map<String, Int>): HashMap<String, Any?> {
        val updates = hashMapOf<String, Any?>(
            "orders/${order.orderId}" to order,
            "carts/${order.buyerId}" to null
        )
        remainingStock.forEach { (productId, quantity) ->
            updates["products/$productId/quantity"] = quantity
            updates["products/$productId/lastOrderId"] = order.orderId
        }
        return updates
    }
}
