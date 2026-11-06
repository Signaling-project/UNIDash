package com.example.unidash

import com.google.firebase.database.core.utilities.encoding.CustomClassMapper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Checks that the store models survive Firebase's own serializer
 * (the same code used by setValue / getValue) and that cart math is right.
 */
class ModelsTest {

    private inline fun <reified T> roundTrip(value: T): Pair<Any?, T> {
        val plain = CustomClassMapper.convertToPlainJavaTypes(value)
        return plain to CustomClassMapper.convertToCustomClass(plain, T::class.java)
    }

    private val product = Product(
        productId = "p1",
        sellerId = "seller1",
        productName = "Milk",
        description = "1 L",
        price = 12.5,
        quantity = 4,
        imageUrl = "https://bucket.s3.eu-north-1.amazonaws.com/product-images/seller1/p1_1.jpg",
        category = "Dairy",
        availability = true,
        timestamp = 1000L
    )

    @Test
    fun product_roundTripsThroughFirebase_withoutComputedFields() {
        val (plain, restored) = roundTrip(product)

        assertEquals(product, restored)
        val map = plain as Map<*, *>
        assertFalse("computed property must not be stored", map.containsKey("purchasable"))
        assertTrue(map.containsKey("availability"))
    }

    @Test
    fun product_readsWholeNumberPriceStoredAsLong() {
        val stored = mapOf("productId" to "p2", "sellerId" to "s", "productName" to "Eggs",
            "price" to 20L, "quantity" to 3L)
        val restored = CustomClassMapper.convertToCustomClass(stored, Product::class.java)
        assertEquals(20.0, restored.price, 0.0)
        assertEquals(3, restored.quantity)
    }

    @Test
    fun cart_roundTripsAndCalculatesTotals() {
        val cart = Cart(
            buyerId = "buyer1",
            sellerId = "seller1",
            sellerName = "Shop",
            items = hashMapOf(
                "p1" to OrderItem.from(product, 3),
                "p2" to OrderItem(productId = "p2", productName = "Bread", price = 0.1).withQuantity(3)
            )
        )

        val (plain, restored) = roundTrip(cart)

        assertEquals(cart, restored)
        assertFalse((plain as Map<*, *>).containsKey("totalPrice"))
        assertEquals(37.5, restored.items["p1"]!!.subtotal, 0.0)
        assertEquals(0.3, restored.items["p2"]!!.subtotal, 0.0)
        assertEquals(37.8, restored.totalPrice, 0.0)
        assertEquals(3, restored.quantityOf("p1"))
        assertEquals(0, restored.quantityOf("missing"))
    }

    @Test
    fun emptyCart_isEmpty() {
        val restored = CustomClassMapper.convertToCustomClass(
            mapOf("buyerId" to "b", "sellerId" to "s"), Cart::class.java
        )
        assertTrue(restored.isEmpty)
        assertEquals(0.0, restored.totalPrice, 0.0)
    }

    @Test
    fun order_roundTripsWithItemList() {
        val order = Order(
            orderId = "o1",
            buyerId = "buyer1",
            buyerName = "Buyer",
            sellerId = "seller1",
            sellerName = "Shop",
            items = listOf(OrderItem.from(product, 2)),
            totalPrice = 25.0,
            orderDate = 123L,
            orderStatus = OrderStatus.WAITING_FOR_APPROVAL
        )

        val (_, restored) = roundTrip(order)

        assertEquals(order, restored)
        assertEquals("Waiting for Seller Approval", restored.orderStatus)
    }

    @Test
    fun seller_usesShopNameThenName() {
        val stored = mapOf("uid" to "s1", "name" to "Sara", "role" to "seller", "email" to "x@y.z")
        val seller = CustomClassMapper.convertToCustomClass(stored, Seller::class.java)
        assertEquals("Sara", seller.displayName)
        assertEquals("Fresh Mart", seller.copy(shopName = "Fresh Mart").displayName)
    }

    @Test
    fun outOfStockOrHiddenProducts_areNotPurchasable() {
        assertTrue(product.isPurchasable)
        assertFalse(product.copy(quantity = 0).isPurchasable)
        assertFalse(product.copy(availability = false).isPurchasable)
    }
}
