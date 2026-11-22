package com.example.unidash

/**
 * The order state machine shared by the Buyer and Seller screens.
 * Pure Kotlin, so every allowed and forbidden transition can be unit tested.
 */
object OrderWorkflow {

    /** The third step depends on how the buyer receives the order. */
    fun fulfillmentStatus(deliveryOption: String): String =
        if (deliveryOption == DeliveryOption.DELIVERY) {
            OrderStatus.DELIVERING
        } else {
            OrderStatus.READY_FOR_PICKUP
        }

    /** The next forward step, or null when the order is finished. */
    fun nextStatus(current: String, deliveryOption: String): String? = when (current) {
        OrderStatus.WAITING_FOR_APPROVAL -> OrderStatus.PREPARING
        OrderStatus.PREPARING -> fulfillmentStatus(deliveryOption)
        OrderStatus.READY_FOR_PICKUP,
        OrderStatus.DELIVERING,
        OrderStatus.READY_FOR_PICKUP_OR_DELIVERING -> OrderStatus.DELIVERED
        else -> null
    }

    /** Only the next step is allowed, plus rejection while waiting for approval. */
    fun canTransition(from: String, to: String, deliveryOption: String): Boolean =
        to == nextStatus(from, deliveryOption) ||
                (from == OrderStatus.WAITING_FOR_APPROVAL && to == OrderStatus.REJECTED)

    fun isFinished(status: String): Boolean =
        status == OrderStatus.DELIVERED || status == OrderStatus.REJECTED

    /** The steps shown on the order progress timeline. */
    fun timeline(deliveryOption: String): List<String> = listOf(
        OrderStatus.WAITING_FOR_APPROVAL,
        OrderStatus.PREPARING,
        fulfillmentStatus(deliveryOption),
        OrderStatus.DELIVERED
    )

    /** Position of [status] on the timeline, or -1 for a rejected or unknown status. */
    fun timelineIndex(status: String, deliveryOption: String): Int =
        if (status == OrderStatus.READY_FOR_PICKUP_OR_DELIVERING) {
            2
        } else {
            timeline(deliveryOption).indexOf(status)
        }

    /** Label of the seller's button that moves the order forward. */
    fun advanceActionLabel(status: String, deliveryOption: String): String? =
        when (nextStatus(status, deliveryOption)) {
            OrderStatus.READY_FOR_PICKUP -> "Mark Ready for Pickup"
            OrderStatus.DELIVERING -> "Start Delivering"
            OrderStatus.DELIVERED -> "Mark Delivered"
            else -> null
        }

    /** Short sentence used in buyer notifications. */
    fun buyerMessage(status: String): String = when (status) {
        OrderStatus.PREPARING -> "Your order was accepted and is being prepared."
        OrderStatus.READY_FOR_PICKUP -> "Your order is ready for pickup."
        OrderStatus.DELIVERING -> "Your order is on the way."
        OrderStatus.READY_FOR_PICKUP_OR_DELIVERING -> "Your order is ready or on the way."
        OrderStatus.DELIVERED -> "Your order was delivered. Enjoy!"
        OrderStatus.REJECTED -> "The shop could not accept your order."
        else -> "Your order status is now: $status."
    }
}
