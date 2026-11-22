package com.example.unidash

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Checks the order state machine, delivery pricing and address validation. */
class OrderWorkflowTest {

    private val pickup = DeliveryOption.PICKUP
    private val delivery = DeliveryOption.DELIVERY

    @Test
    fun pickupOrder_followsPickupPath() {
        var status = OrderStatus.WAITING_FOR_APPROVAL
        val visited = mutableListOf(status)
        while (true) {
            status = OrderWorkflow.nextStatus(status, pickup) ?: break
            visited += status
        }
        assertEquals(
            listOf("Waiting for Seller Approval", "Preparing", "Ready for Pickup", "Delivered"),
            visited
        )
    }

    @Test
    fun deliveryOrder_followsDeliveryPath() {
        assertEquals(OrderStatus.DELIVERING, OrderWorkflow.nextStatus(OrderStatus.PREPARING, delivery))
        assertEquals(OrderStatus.DELIVERED, OrderWorkflow.nextStatus(OrderStatus.DELIVERING, delivery))
    }

    @Test
    fun invalidTransitions_areRefused() {
        val w = OrderStatus.WAITING_FOR_APPROVAL
        assertFalse(OrderWorkflow.canTransition(w, OrderStatus.DELIVERED, delivery))
        assertFalse(OrderWorkflow.canTransition(w, OrderStatus.DELIVERING, delivery))
        assertFalse(OrderWorkflow.canTransition(OrderStatus.PREPARING, OrderStatus.DELIVERED, pickup))
        assertFalse(OrderWorkflow.canTransition(OrderStatus.PREPARING, OrderStatus.DELIVERING, pickup))
        assertFalse(OrderWorkflow.canTransition(OrderStatus.PREPARING, OrderStatus.READY_FOR_PICKUP, delivery))
        assertFalse(OrderWorkflow.canTransition(OrderStatus.PREPARING, OrderStatus.REJECTED, pickup))
        assertFalse(OrderWorkflow.canTransition(OrderStatus.DELIVERED, OrderStatus.PREPARING, pickup))
        assertFalse(OrderWorkflow.canTransition(OrderStatus.REJECTED, OrderStatus.PREPARING, pickup))
        assertTrue(OrderWorkflow.canTransition(w, OrderStatus.REJECTED, pickup))
    }

    @Test
    fun finishedOrders_haveNoNextStep() {
        assertNull(OrderWorkflow.nextStatus(OrderStatus.DELIVERED, pickup))
        assertNull(OrderWorkflow.nextStatus(OrderStatus.REJECTED, delivery))
    }

    @Test
    fun legacyCombinedStatus_canStillFinish() {
        val legacy = OrderStatus.READY_FOR_PICKUP_OR_DELIVERING
        assertTrue(OrderWorkflow.canTransition(legacy, OrderStatus.DELIVERED, delivery))
        assertEquals(2, OrderWorkflow.timelineIndex(legacy, delivery))
    }

    @Test
    fun pickupFee_isAlwaysZero() {
        assertEquals(0.0, Money.calculateDeliveryFee(pickup, 100.0, 3, "Any address", 9.0), 0.0)
    }

    @Test
    fun deliveryFee_growsWithDistance() {
        val near = Money.calculateDeliveryFee(delivery, 100.0, 1, distanceKm = 1.0)
        val far = Money.calculateDeliveryFee(delivery, 100.0, 1, distanceKm = 7.0)
        assertEquals(25.0, near, 0.0)  // 15 base + 10 small-order, within the free 2 km.
        assertEquals(40.0, far, 0.0)   // Adds 5 km x 3.
    }

    @Test
    fun distanceCharge_isCapped() {
        val fee = Money.calculateDeliveryFee(delivery, 600.0, 1, distanceKm = 5000.0)
        assertEquals(DeliveryPricing.BASE_FEE + DeliveryPricing.MAX_DISTANCE_FEE, fee, 0.0)
    }

    @Test
    fun unknownDistance_usesFallbackFee() {
        assertEquals(25.0, Money.calculateDeliveryFee(delivery, 100.0, 1, "12 Tahrir Street"), 0.0)
    }

    @Test
    fun distance_isCalculatedCorrectly() {
        // Cairo Tower to the Giza pyramids is roughly 11 km.
        val km = GeoDistance.kmBetween(30.0459, 31.2243, 29.9792, 31.1342)
        assertTrue("was $km", km in 10.0..13.0)
        assertEquals(0.0, GeoDistance.kmBetween(30.0, 31.0, 30.0, 31.0), 0.0001)
    }

    @Test
    fun invalidAddresses_areRefused() {
        assertTrue(CheckoutPlanner.addressError("   ") != null)
        assertTrue(CheckoutPlanner.addressError("abc") != null)
        assertTrue(CheckoutPlanner.addressError("12345678") != null)
        assertNull(CheckoutPlanner.addressError("12 Tahrir Street"))
    }

    @Test
    fun orderBreakdown_isStoredAndTotalAddsUp() {
        val product = Product("p1", "s1", "Milk", price = 50.0, quantity = 5)
        val items = listOf(OrderItem.from(product, 2))
        val cart = Cart("b1", "s1", "Shop", hashMapOf("p1" to items[0]))
        val plan = CheckoutPlanner.plan(items, "s1", mapOf("p1" to product))

        val order = CheckoutPlanner.buildOrder(
            "o1", "b1", "Buyer", cart, plan, delivery, "12 Tahrir Street", 5L, distanceKm = 4.0
        )

        assertEquals(100.0, order.subtotal, 0.0)
        assertEquals(33.5, order.deliveryFee, 0.0) // 15 + 2.5 + 10 + (2 km x 3)
        assertEquals(order.subtotal + order.deliveryFee, order.totalPrice, 0.0)
        assertEquals(false, order.stockRestored)
        assertEquals(5L, order.statusTimes[OrderStatus.WAITING_FOR_APPROVAL])
    }

    @Test
    fun olderOrderWithoutSubtotal_derivesIt() {
        val old = Order(totalPrice = 45.0, deliveryFee = 15.0)
        assertEquals(30.0, old.itemsSubtotal, 0.0)
        assertNull(old.stockRestored)
    }
}
