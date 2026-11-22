package com.example.unidash

import android.content.Context
import android.util.Log
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.google.android.gms.tasks.Task
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.DatabaseException
import com.google.firebase.database.DatabaseReference
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.database.MutableData
import com.google.firebase.database.Query
import com.google.firebase.database.ServerValue
import com.google.firebase.database.Transaction
import com.google.firebase.database.ValueEventListener
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Outcome of a seller's attempt to change an order's status. */
sealed class StatusChangeResult {
    object Success : StatusChangeResult()
    object Offline : StatusChangeResult()

    /** The order is no longer in a state that allows this change. */
    data class NotAllowed(val currentStatus: String?) : StatusChangeResult()
}

/**
 * All Firebase Realtime Database paths and writes for the store.
 *
 *   users/{uid}           profile + role (Milestones 1-2)
 *   shops/{sellerUid}     public shop card shown to buyers
 *   products/{productId}  grocery items, linked to a seller by sellerId
 *   carts/{buyerUid}      the buyer's current cart (one seller at a time)
 *   orders/{orderId}      placed orders, linked by buyerId and sellerId
 *
 * Fields added in Milestone 4 (all optional, so older data keeps working):
 *   shops/{id}/latitude, longitude
 *   products/{id}/restockedOrders/{orderId}
 *   orders/{id}/subtotal, deliveryDistanceKm, stockRestored, statusUpdatedAt, statusTimes
 */
object StoreRepository {

    private const val USERS = "users"
    private const val SHOPS = "shops"
    private const val PRODUCTS = "products"
    private const val CARTS = "carts"
    private const val ORDERS = "orders"
    private const val SHOP_PHOTO_FOLDER = "shop-photos"
    private const val TAG = "StoreRepository"
    private const val MAX_CHECKOUT_ATTEMPTS = 3
    private const val WRITE_TIMEOUT_MS = 15_000L
    private const val CONNECTION_WAIT_MS = 3_000L
    private const val DISTANCE_TIMEOUT_MS = 6_000L

    /** For short background work that should outlive a single screen. */
    private val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val root: DatabaseReference
        get() = FirebaseDatabase.getInstance().reference

    fun user(uid: String): DatabaseReference = root.child(USERS).child(uid)

    fun shops(): DatabaseReference = root.child(SHOPS)

    fun products(): DatabaseReference = root.child(PRODUCTS)

    fun product(productId: String): DatabaseReference = products().child(productId)

    fun productsOfSeller(sellerId: String): Query =
        products().orderByChild("sellerId").equalTo(sellerId)

    fun cart(buyerId: String): DatabaseReference = root.child(CARTS).child(buyerId)

    fun orders(): DatabaseReference = root.child(ORDERS)

    fun ordersOfSeller(sellerId: String): Query =
        orders().orderByChild("sellerId").equalTo(sellerId)

    fun ordersOfBuyer(buyerId: String): Query =
        orders().orderByChild("buyerId").equalTo(buyerId)

    // ---------- Users ----------

    /**
     * Adds any profile fields missing from an older account, so every user record has
     * the same shape. Existing values are never changed, and passwords are never stored.
     */
    fun ensureUserFields(uid: String, role: String, email: String?) {
        user(uid).get().addOnSuccessListener { snapshot ->
            if (!snapshot.exists()) return@addOnSuccessListener

            val defaults = linkedMapOf<String, Any>(
                "uid" to uid,
                "name" to "",
                "email" to email.orEmpty(),
                "phone" to "",
                "address" to "",
                "photoUrl" to ""
            )
            if (role == UserRole.SELLER) defaults["shopName"] = ""

            val missing = defaults.filterKeys { !snapshot.hasChild(it) }
            if (missing.isNotEmpty()) {
                user(uid).updateChildren(missing)
                    .addOnFailureListener { Log.w(TAG, "Could not complete the profile.", it) }
            }
        }.addOnFailureListener { Log.w(TAG, "Could not check the profile.", it) }
    }

    // ---------- Shops ----------

    /**
     * Copies the seller's public details from users/{uid} to shops/{uid}, then
     * refreshes the shop's approximate coordinates from its address.
     * Does nothing for accounts that are not sellers.
     */
    fun syncShop(uid: String, context: Context) {
        val appContext = context.applicationContext
        user(uid).get().addOnSuccessListener { snapshot ->
            val seller = snapshot.getValue(Seller::class.java) ?: return@addOnSuccessListener
            if (seller.role != UserRole.SELLER) return@addOnSuccessListener

            shops().child(uid).get().addOnSuccessListener { existing ->
                val savedName = existing.child("shopName").getValue(String::class.java).orEmpty()
                val savedPhoto = existing.child("photoUrl").getValue(String::class.java).orEmpty()

                // A storefront photo or shop name saved on the shop must survive a login,
                // because the seller's personal profile may not contain them.
                val photoUrl = if (savedPhoto.contains("/$SHOP_PHOTO_FOLDER/")) {
                    savedPhoto
                } else {
                    seller.photoUrl
                }

                // updateChildren keeps the coordinates already stored on the shop.
                shops().child(uid).updateChildren(
                    mapOf(
                        "uid" to uid,
                        "name" to seller.name,
                        "shopName" to seller.shopName.ifBlank { savedName },
                        "photoUrl" to photoUrl,
                        "role" to UserRole.SELLER
                    )
                ).addOnSuccessListener {
                    refreshShopLocation(appContext, uid, seller.address)
                }
            }.addOnFailureListener { Log.w(TAG, "Could not read the shop before syncing.", it) }
        }
    }

    private fun refreshShopLocation(context: Context, uid: String, address: String) {
        backgroundScope.launch {
            val updates: Map<String, Any?> = when (val result = AddressGeocoder.lookup(context, address)) {
                is GeocodeResult.Found -> mapOf(
                    "latitude" to GeoDistance.coarse(result.latitude),
                    "longitude" to GeoDistance.coarse(result.longitude)
                )
                GeocodeResult.NotFound -> mapOf("latitude" to null, "longitude" to null)
                GeocodeResult.Unavailable -> return@launch // Keep the last known location.
            }
            shops().child(uid).updateChildren(updates)
                .addOnFailureListener { Log.w(TAG, "Could not save shop location.", it) }
        }
    }

    /**
     * Distance from the shop to [address] in km, or null when either location is
     * unknown. A null result makes the fee use its fallback; checkout never fails here.
     */
    suspend fun deliveryDistanceKm(context: Context, sellerId: String, address: String): Double? =
        withTimeoutOrNull(DISTANCE_TIMEOUT_MS) {
            try {
                val shop = shops().child(sellerId).get().awaitResult()
                val shopLat = (shop.child("latitude").value as? Number)?.toDouble()
                val shopLon = (shop.child("longitude").value as? Number)?.toDouble()
                if (shopLat == null || shopLon == null) return@withTimeoutOrNull null

                val buyer = AddressGeocoder.lookup(context, address) as? GeocodeResult.Found
                    ?: return@withTimeoutOrNull null
                GeoDistance.kmBetween(shopLat, shopLon, buyer.latitude, buyer.longitude)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) { // get() can fail with a plain Exception.
                Log.w(TAG, "Could not read the shop location.", error)
                null
            }
        }

    // ---------- Products & Inventory ----------

    fun newProductId(): String =
        products().push().key ?: throw IllegalStateException("Could not create a product ID.")

    /** Creates a new product under its own productId. */
    fun saveProduct(product: Product): Task<Void> {
        require(product.productId.isNotBlank()) { "Product ID is missing." }
        require(product.sellerId.isNotBlank()) { "Seller ID is missing." }
        return product(product.productId).setValue(product)
    }

    /**
     * Saves a seller's edit in a transaction. Stock changes by the amount the seller
     * changed it, so units bought while the edit screen was open are not overwritten.
     */
    suspend fun updateProduct(product: Product, originalQuantity: Int) {
        val quantityChange = product.quantity - originalQuantity
        val (committed, snapshot) = product(product.productId).transact { data ->
            // The first pass may see an empty cache; Firebase retries with server data.
            if (data.value == null) return@transact Transaction.success(data)

            val currentQuantity = (data.child("quantity").value as? Number)?.toInt() ?: 0
            data.child("productName").value = product.productName
            data.child("description").value = product.description
            data.child("category").value = product.category
            data.child("price").value = product.price
            data.child("imageUrl").value = product.imageUrl
            data.child("availability").value = product.availability
            data.child("quantity").value = (currentQuantity + quantityChange).coerceAtLeast(0)
            Transaction.success(data)
        }
        check(committed && snapshot?.exists() == true) { "This product no longer exists." }
    }

    fun deleteProduct(productId: String): Task<Void> = product(productId).removeValue()

    /**
     * Returns a rejected order's units to stock. Each product records the order ID in
     * the same transaction, so a retry can never add the same units twice.
     */
    suspend fun restoreOrderStock(order: Order) {
        if (order.stockRestored != false) return // Already restored, or an older order.

        order.stockLines.forEach { (productId, quantity) ->
            product(productId).transact { data ->
                if (data.value == null) return@transact Transaction.success(data)

                val marker = data.child("restockedOrders").child(order.orderId)
                if (marker.value == true) return@transact Transaction.success(data)

                val current = (data.child("quantity").value as? Number)?.toInt() ?: 0
                data.child("quantity").value = current + quantity
                marker.value = true
                Transaction.success(data)
            }
        }
        orders().child(order.orderId).child("stockRestored").setValue(true).awaitResult()
    }

    // ---------- Cart ----------

    fun setCartQuantity(
        buyerId: String,
        product: Product,
        sellerName: String,
        quantity: Int
    ): Task<Void> {
        val updates = hashMapOf<String, Any?>(
            "buyerId" to buyerId,
            "sellerId" to product.sellerId,
            "sellerName" to sellerName,
            "items/${product.productId}" to
                    if (quantity > 0) OrderItem.from(product, quantity) else null
        )
        return cart(buyerId).updateChildren(updates)
    }

    fun updateCartItem(buyerId: String, item: OrderItem, quantity: Int): Task<Void> {
        val ref = cart(buyerId).child("items").child(item.productId)
        return if (quantity > 0) ref.setValue(item.withQuantity(quantity)) else ref.removeValue()
    }

    fun replaceCart(buyerId: String, product: Product, sellerName: String, quantity: Int): Task<Void> =
        cart(buyerId).setValue(
            Cart(
                buyerId = buyerId,
                sellerId = product.sellerId,
                sellerName = sellerName,
                items = hashMapOf(product.productId to OrderItem.from(product, quantity))
            )
        )

    fun clearCart(buyerId: String): Task<Void> = cart(buyerId).removeValue()

    // ---------- Orders ----------

    fun newOrderId(): String =
        orders().push().key ?: throw IllegalStateException("Could not create an order ID.")

    /**
     * Moves an order to [target] with a transaction on its status, so two devices can
     * never both apply a change and an invalid jump is refused even with stale data.
     * Rejecting an order also returns its units to stock.
     */
    suspend fun changeOrderStatus(order: Order, target: String): StatusChangeResult {
        if (!OrderWorkflow.canTransition(order.orderStatus, target, order.deliveryOption)) {
            return StatusChangeResult.NotAllowed(order.orderStatus)
        }
        // A transaction started offline would wait and could apply much later.
        if (!isConnectedToDatabase()) return StatusChangeResult.Offline

        val orderRef = orders().child(order.orderId)
        val outcome = withTimeoutOrNull(WRITE_TIMEOUT_MS) {
            orderRef.child("orderStatus").transact { data ->
                val current = data.getValue(String::class.java)
                    ?: return@transact Transaction.success(data)
                if (!OrderWorkflow.canTransition(current, target, order.deliveryOption)) {
                    return@transact Transaction.abort()
                }
                data.value = target
                Transaction.success(data)
            }
        } ?: return StatusChangeResult.Offline

        val finalStatus = outcome.second?.getValue(String::class.java)
        if (!outcome.first || finalStatus != target) {
            return StatusChangeResult.NotAllowed(finalStatus)
        }

        // Timeline details only; the status itself is already safely saved.
        orderRef.updateChildren(
            mapOf(
                "statusUpdatedAt" to ServerValue.TIMESTAMP,
                "statusTimes/$target" to ServerValue.TIMESTAMP
            )
        ).addOnFailureListener { Log.w(TAG, "Could not save the status time.", it) }

        if (target == OrderStatus.REJECTED) {
            try {
                restoreOrderStock(order)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                // SellerOrdersFragment retries orders whose stockRestored is still false.
                Log.w(TAG, "Stock restore will be retried.", error)
            }
        }
        return StatusChangeResult.Success
    }

    /** Reads current stock and prices, so the buyer sees problems before confirming. */
    suspend fun validateCart(cart: Cart): CheckoutPlan =
        CheckoutPlanner.plan(cart.itemList, cart.sellerId, latestProducts(cart.itemList))

    /** Updates cart lines whose price changed, keeping their quantities. */
    suspend fun applyLatestPrices(buyerId: String, cart: Cart, repriced: List<Product>) {
        repriced.forEach { product ->
            setCartQuantity(buyerId, product, cart.sellerName, cart.quantityOf(product.productId))
                .awaitResult()
        }
    }

    private suspend fun latestProducts(items: List<OrderItem>): Map<String, Product?> =
        items.associate { item ->
            item.productId to product(item.productId).get().awaitResult()
                .getValue(Product::class.java)
        }

    /** Reads an order if it exists. Rules deny reads of missing orders, so that means null. */
    private suspend fun existingOrder(orderId: String): Order? = try {
        orders().child(orderId).get().awaitResult().getValue(Order::class.java)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) { // get() reports "Permission denied" as a plain Exception.
        null
    }

    /**
     * Places an order with one atomic multi-path update.
     *
     * Concurrency uses optimistic locking: the client reads stock and submits the new
     * value, and Firebase rules accept it only if newStock == currentStock - orderedQty.
     * If another buyer got there first, the write is rejected with nothing changed,
     * so stock is read again and the order is retried or reported as unavailable.
     *
     * [orderId] stays the same across retries of one checkout. The rules refuse a second
     * write to an existing order, so stock can never be decremented twice.
     */
    suspend fun placeOrderAtomically(
        buyerId: String,
        cart: Cart,
        deliveryOption: String,
        deliveryAddress: String,
        distanceKm: Double?,
        orderId: String
    ): CheckoutResult {
        val cartItems = cart.itemList
        if (cartItems.isEmpty() || cart.sellerId.isBlank()) {
            return CheckoutResult.StockProblem(listOf("Your cart is empty."))
        }

        // An earlier attempt may have succeeded even though its reply was lost.
        existingOrder(orderId)?.takeIf { it.buyerId == buyerId }?.let {
            return CheckoutResult.Success(it)
        }

        val buyer = user(buyerId).get().awaitResult().getValue(Buyer::class.java)
        if (buyer?.role != UserRole.BUYER) return CheckoutResult.NotBuyer

        repeat(MAX_CHECKOUT_ATTEMPTS) { attempt ->
            val plan = CheckoutPlanner.plan(cartItems, cart.sellerId, latestProducts(cartItems))

            if (plan.problems.isNotEmpty()) return CheckoutResult.StockProblem(plan.problems)

            if (plan.repricedProducts.isNotEmpty()) {
                applyLatestPrices(buyerId, cart, plan.repricedProducts)
                return CheckoutResult.PricesChanged
            }

            // Firebase queues offline writes, which could place an order much later.
            if (!isConnectedToDatabase()) return CheckoutResult.Offline

            val order = CheckoutPlanner.buildOrder(
                orderId = orderId,
                buyerId = buyerId,
                buyerName = buyer.name,
                cart = cart,
                plan = plan,
                deliveryOption = deliveryOption,
                deliveryAddress = deliveryAddress,
                orderDate = System.currentTimeMillis(),
                distanceKm = distanceKm
            )

            try {
                withTimeout(WRITE_TIMEOUT_MS) {
                    root.updateChildren(CheckoutPlanner.databaseUpdates(order, plan.remainingStock))
                        .awaitResult()
                }
                return CheckoutResult.Success(order)
            } catch (timeout: TimeoutCancellationException) {
                // The write stays queued in Firebase and applies at most once.
                return CheckoutResult.ConfirmationPending
            } catch (error: DatabaseException) {
                if (error.message?.contains("Permission denied", ignoreCase = true) != true) throw error
                existingOrder(orderId)?.takeIf { it.buyerId == buyerId }?.let {
                    return CheckoutResult.Success(it)
                }
                // If every attempt lands here, check that database.rules.json is published.
                Log.w(TAG, "Checkout attempt ${attempt + 1} was rejected by database rules.", error)
                delay(250L * (attempt + 1))
            }
        }
        return CheckoutResult.Rejected
    }

    /**
     * Waits briefly for a live connection. The first value of .info/connected is often
     * false while the socket is still opening, so one read alone is not reliable.
     */
    private suspend fun isConnectedToDatabase(): Boolean {
        val connectedRef = FirebaseDatabase.getInstance().getReference(".info/connected")
        var listener: ValueEventListener? = null
        return try {
            withTimeoutOrNull(CONNECTION_WAIT_MS) {
                suspendCancellableCoroutine<Boolean> { continuation ->
                    listener = object : ValueEventListener {
                        override fun onDataChange(snapshot: DataSnapshot) {
                            if (snapshot.value == true && continuation.isActive) {
                                continuation.resume(true)
                            }
                        }

                        override fun onCancelled(error: DatabaseError) {
                            if (continuation.isActive) continuation.resume(false)
                        }
                    }
                    connectedRef.addValueEventListener(listener!!)
                }
            } ?: false
        } finally {
            listener?.let { connectedRef.removeEventListener(it) }
        }
    }

    /** Runs a Firebase transaction and returns (committed, final data). */
    private suspend fun DatabaseReference.transact(
        update: (MutableData) -> Transaction.Result
    ): Pair<Boolean, DataSnapshot?> = suspendCancellableCoroutine { continuation ->
        runTransaction(object : Transaction.Handler {
            override fun doTransaction(currentData: MutableData): Transaction.Result =
                update(currentData)

            override fun onComplete(
                error: DatabaseError?,
                committed: Boolean,
                currentData: DataSnapshot?
            ) {
                if (!continuation.isActive) return
                if (error != null) {
                    continuation.resumeWithException(error.toException())
                } else {
                    continuation.resume(committed to currentData)
                }
            }
        })
    }
}

/** Waits for a Firebase/Play Services task without blocking the main thread. */
suspend fun <T> Task<T>.awaitResult(): T = suspendCancellableCoroutine { continuation ->
    addOnSuccessListener { continuation.resume(it) }
    addOnFailureListener { continuation.resumeWithException(it) }
    addOnCanceledListener { continuation.cancel() }
}

/**
 * Listens to a query in real time while [owner] is alive and removes the
 * listener automatically when it is destroyed (prevents leaks and duplicates).
 */
fun Query.observe(
    owner: LifecycleOwner,
    onError: (DatabaseError) -> Unit = {},
    onData: (DataSnapshot) -> Unit
) {
    val listener = object : ValueEventListener {
        override fun onDataChange(snapshot: DataSnapshot) = onData(snapshot)
        override fun onCancelled(error: DatabaseError) = onError(error)
    }
    addValueEventListener(listener)
    owner.lifecycle.addObserver(object : DefaultLifecycleObserver {
        override fun onDestroy(owner: LifecycleOwner) {
            removeEventListener(listener)
        }
    })
}