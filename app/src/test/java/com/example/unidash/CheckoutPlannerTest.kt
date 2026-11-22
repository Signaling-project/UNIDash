package com.example.unidash

import com.google.firebase.database.core.utilities.encoding.CustomClassMapper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Checks stock validation and the shape of the atomic checkout write. */
class CheckoutPlannerTest {

    private val milk = Product(
        productId = "p1", sellerId = "s1", productName = "Milk", price = 12.5, quantity = 5
    )
    private val bread = Product(
        productId = "p2", sellerId = "s1", productName = "Bread", price = 10.0, quantity = 2
    )

    private fun line(product: Product, quantity: Int) = OrderItem.from(product, quantity)

    private fun cartOf(vararg lines: OrderItem) = Cart(
        buyerId = "b1",
        sellerId = "s1",
        sellerName = "Shop",
        items = HashMap(lines.associateBy { it.productId })
    )

    @Test
    fun validCart_calculatesRemainingStockForEveryProduct() {
        val plan = CheckoutPlanner.plan(
            listOf(line(milk, 3), line(bread, 2)),
            "s1",
            mapOf("p1" to milk, "p2" to bread)
        )

        assertTrue(plan.problems.isEmpty())
        assertEquals(2, plan.remainingStock["p1"])
        assertEquals(0, plan.remainingStock["p2"])
    }

    @Test
    fun orderingMoreThanStock_isRejected() {
        val plan = CheckoutPlanner.plan(listOf(line(bread, 3)), "s1", mapOf("p2" to bread))

        assertEquals(listOf("Only 2 of Bread left."), plan.problems)
        assertTrue(plan.remainingStock.isEmpty())
    }

    @Test
    fun missingHiddenOrOtherShopProducts_areRejected() {
        val items = listOf(line(milk, 1))

        assertFalse(CheckoutPlanner.plan(items, "s1", mapOf("p1" to null)).problems.isEmpty())
        assertFalse(
            CheckoutPlanner.plan(items, "s1", mapOf("p1" to milk.copy(availability = false)))
                .problems.isEmpty()
        )
        assertFalse(
            CheckoutPlanner.plan(items, "s1", mapOf("p1" to milk.copy(sellerId = "s2")))
                .problems.isEmpty()
        )
    }

    @Test
    fun changedPrice_stopsCheckoutForReview() {
        val plan = CheckoutPlanner.plan(
            listOf(line(milk, 1)),
            "s1",
            mapOf("p1" to milk.copy(price = 15.0))
        )

        assertEquals(1, plan.repricedProducts.size)
        assertTrue(plan.remainingStock.isEmpty())
    }

    @Test
    fun atomicUpdate_containsOrderStockAndCartClear() {
        val items = listOf(line(milk, 3), line(bread, 1))
        val cart = cartOf(*items.toTypedArray())
        val plan = CheckoutPlanner.plan(items, "s1", mapOf("p1" to milk, "p2" to bread))
        val order = CheckoutPlanner.buildOrder(
            "o1", "b1", "Buyer", cart, plan, DeliveryOption.PICKUP, "ignored", 123L
        )

        val updates = CheckoutPlanner.databaseUpdates(order, plan.remainingStock)

        assertEquals(order, updates["orders/o1"])
        assertEquals(2, updates["products/p1/quantity"])
        assertEquals(1, updates["products/p2/quantity"])
        assertEquals("o1", updates["products/p1/lastOrderId"])
        assertEquals("o1", updates["products/p2/lastOrderId"])
        assertTrue(updates.containsKey("carts/b1"))
        assertNull(updates["carts/b1"])
        assertEquals(hashMapOf("p1" to 3, "p2" to 1), order.stockLines)
        assertEquals("", order.deliveryAddress)
        assertEquals(47.5, order.totalPrice, 0.0)
    }

    @Test
    fun deliveryOrder_includesFeeInTotal() {
        val items = listOf(line(bread, 1))
        val plan = CheckoutPlanner.plan(items, "s1", mapOf("p2" to bread))
        val order = CheckoutPlanner.buildOrder(
            "o2", "b1", "Buyer", cartOf(*items.toTypedArray()), plan,
            DeliveryOption.DELIVERY, "12 Tahrir Street", 123L
        )

        assertEquals(25.0, order.deliveryFee, 0.0)
        assertEquals(35.0, order.totalPrice, 0.0)
        assertEquals("12 Tahrir Street", order.deliveryAddress)
    }

    @Test
    fun orderWithStockLines_roundTripsThroughFirebase() {
        val order = Order(
            orderId = "o3",
            buyerId = "b1",
            sellerId = "s1",
            items = listOf(line(milk, 2)),
            totalPrice = 25.0,
            orderDate = 1L,
            stockLines = hashMapOf("p1" to 2)
        )

        val plain = CustomClassMapper.convertToPlainJavaTypes(order)
        val restored = CustomClassMapper.convertToCustomClass(plain, Order::class.java)

        assertEquals(order, restored)
    }
}
