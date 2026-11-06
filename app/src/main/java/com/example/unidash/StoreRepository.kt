package com.example.unidash

import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.google.android.gms.tasks.Task
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.DatabaseReference
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.database.Query
import com.google.firebase.database.ValueEventListener
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * All Firebase Realtime Database paths and writes for the store.
 *
 *   users/{uid}           profile + role (Milestones 1-2)
 *   shops/{sellerUid}     public shop card shown to buyers
 *   products/{productId}  grocery items, linked to a seller by sellerId
 *   carts/{buyerUid}      the buyer's current cart (one seller at a time)
 *   orders/{orderId}      placed orders, linked by buyerId and sellerId
 */
object StoreRepository {

    private const val USERS = "users"
    private const val SHOPS = "shops"
    private const val PRODUCTS = "products"
    private const val CARTS = "carts"
    private const val ORDERS = "orders"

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

    // ---------- Shops ----------

    /**
     * Copies the seller's public details from users/{uid} to shops/{uid}.
     * Does nothing for accounts that are not sellers.
     */
    fun syncShop(uid: String) {
        user(uid).get().addOnSuccessListener { snapshot ->
            val seller = snapshot.getValue(Seller::class.java) ?: return@addOnSuccessListener
            if (seller.role != UserRole.SELLER) return@addOnSuccessListener

            shops().child(uid).setValue(
                mapOf(
                    "uid" to uid,
                    "name" to seller.name,
                    "shopName" to seller.shopName,
                    "photoUrl" to seller.photoUrl,
                    "role" to UserRole.SELLER
                )
            )
        }
    }

    // ---------- Products ----------

    fun newProductId(): String =
        products().push().key ?: throw IllegalStateException("Could not create a product ID.")

    /** Creates or replaces a product under its own productId, so edits never duplicate. */
    fun saveProduct(product: Product): Task<Void> {
        require(product.productId.isNotBlank()) { "Product ID is missing." }
        require(product.sellerId.isNotBlank()) { "Seller ID is missing." }
        return product(product.productId).setValue(product)
    }

    fun deleteProduct(productId: String): Task<Void> = product(productId).removeValue()

    // ---------- Cart ----------

    /**
     * Sets how many of [product] are in the buyer's cart. A quantity of 0 removes it.
     * The caller must make sure the cart is empty or belongs to the same seller.
     */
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

    /** Changes the quantity of an item that is already in the cart. */
    fun updateCartItem(buyerId: String, item: OrderItem, quantity: Int): Task<Void> {
        val ref = cart(buyerId).child("items").child(item.productId)
        return if (quantity > 0) ref.setValue(item.withQuantity(quantity)) else ref.removeValue()
    }

    /** Empties the cart and starts a new one with a single product. */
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

    fun saveOrder(order: Order): Task<Void> = orders().child(order.orderId).setValue(order)

    fun updateOrderStatus(orderId: String, status: String): Task<Void> =
        orders().child(orderId).child("orderStatus").setValue(status)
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
