package com.example.unidash

import android.content.Context
import android.content.SharedPreferences
import com.google.firebase.database.ChildEventListener
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.Query
import com.google.firebase.database.ValueEventListener

/**
 * Listens to the signed-in user's orders in Firebase and raises local notifications:
 * - Seller: a new order arrives, and low-stock alerts caused by it.
 * - Buyer: the status of one of their orders changes.
 *
 * The last status seen for each order is saved on the device, so one event notifies
 * exactly once, even after an app restart. Works while the app process is alive.
 */
object OrderNotificationWatcher {

    private const val LOW_STOCK_THRESHOLD = 3
    private const val KEY_INITIALIZED = "__initialized"

    private var query: Query? = null
    private var listener: ChildEventListener? = null
    private var watchedKey: String? = null

    fun start(context: Context, uid: String, role: String) {
        val key = "$uid:$role"
        if (watchedKey == key) return // Already watching this user.
        stop()
        watchedKey = key

        val appContext = context.applicationContext
        NotificationHelper.ensureChannel(appContext)
        val seen = appContext.getSharedPreferences("order_status_$uid", Context.MODE_PRIVATE)
        val orderQuery = if (role == UserRole.SELLER) {
            StoreRepository.ordersOfSeller(uid)
        } else {
            StoreRepository.ordersOfBuyer(uid)
        }

        val childListener = object : ChildEventListener {
            override fun onChildAdded(snapshot: DataSnapshot, previousChildName: String?) =
                handleOrder(appContext, seen, role, snapshot)

            override fun onChildChanged(snapshot: DataSnapshot, previousChildName: String?) =
                handleOrder(appContext, seen, role, snapshot)

            override fun onChildRemoved(snapshot: DataSnapshot) = Unit
            override fun onChildMoved(snapshot: DataSnapshot, previousChildName: String?) = Unit
            override fun onCancelled(error: DatabaseError) = Unit
        }
        orderQuery.addChildEventListener(childListener)

        // Firebase delivers existing children first. On a device's first run those
        // become the baseline, so old orders do not all trigger notifications.
        orderQuery.addListenerForSingleValueEvent(object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                seen.edit().putBoolean(KEY_INITIALIZED, true).apply()
            }

            override fun onCancelled(error: DatabaseError) = Unit
        })

        query = orderQuery
        listener = childListener
    }

    private fun handleOrder(
        context: Context,
        seen: SharedPreferences,
        role: String,
        snapshot: DataSnapshot
    ) {
        val order = try {
            snapshot.getValue(Order::class.java)
        } catch (malformed: Exception) {
            null
        } ?: return
        if (order.orderId.isBlank()) return

        val previous = seen.getString(order.orderId, null)
        if (previous == order.orderStatus) return
        seen.edit().putString(order.orderId, order.orderStatus).apply()

        if (!seen.getBoolean(KEY_INITIALIZED, false)) return

        when {
            role == UserRole.SELLER && previous == null -> {
                NotificationHelper.notifyOrderEvent(
                    context = context,
                    notificationId = order.orderId.hashCode(),
                    title = "New order received",
                    message = "${order.buyerName.ifBlank { "A buyer" }} ordered " +
                            "${order.items.sumOf { it.quantity }} item(s) " +
                            "(${order.deliveryOption}) for ${Money.format(order.totalPrice)}."
                )
                notifyLowStock(context, order)
            }

            role == UserRole.BUYER && previous != null -> NotificationHelper.notifyOrderEvent(
                context = context,
                notificationId = order.orderId.hashCode(), // Replaces the older update.
                title = "Order update: ${order.sellerName}",
                message = "Order #${order.orderId.takeLast(6)}: " +
                        OrderWorkflow.buyerMessage(order.orderStatus)
            )
        }
    }

    /** Warns the seller when a new order leaves a product nearly sold out. */
    private fun notifyLowStock(context: Context, order: Order) {
        order.stockLines.keys.forEach { productId ->
            StoreRepository.product(productId).get().addOnSuccessListener { snapshot ->
                val product = snapshot.getValue(Product::class.java)
                    ?: return@addOnSuccessListener
                if (product.quantity > LOW_STOCK_THRESHOLD) return@addOnSuccessListener

                NotificationHelper.notifyOrderEvent(
                    context = context,
                    notificationId = "low_stock_$productId".hashCode(),
                    title = "Low stock: ${product.productName}",
                    message = if (product.quantity == 0) {
                        "${product.productName} is sold out."
                    } else {
                        "Only ${product.quantity} left of ${product.productName}."
                    }
                )
            }
        }
    }

    fun stop() {
        listener?.let { query?.removeEventListener(it) }
        query = null
        listener = null
        watchedKey = null
    }
}
