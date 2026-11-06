package com.example.unidash

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.unidash.databinding.FragmentCartBinding
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.launch

/**
 * The buyer's cart (carts/{uid}), updated live. Totals are recalculated on
 * every change: subtotal = unit price × quantity, total = sum of subtotals.
 */
class CartFragment : Fragment() {

    private var _binding: FragmentCartBinding? = null
    private val binding get() = _binding!!

    private lateinit var adapter: CartAdapter

    private var buyerId: String = ""
    private var cart: Cart = Cart()
    private var placingOrder = false

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentCartBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        buyerId = FirebaseAuth.getInstance().currentUser?.uid ?: return

        adapter = CartAdapter(
            scope = viewLifecycleOwner.lifecycleScope,
            onQuantityChange = ::changeQuantity,
            onRemove = { item ->
                StoreRepository.updateCartItem(buyerId, item, 0)
                    .addOnFailureListener { toast("Could not remove item: ${it.message}") }
            }
        )
        binding.cartRecyclerView.layoutManager = LinearLayoutManager(requireContext())
        binding.cartRecyclerView.adapter = adapter

        binding.clearCartButton.setOnClickListener {
            AlertDialog.Builder(requireContext())
                .setTitle("Clear cart?")
                .setMessage("All items will be removed from your cart.")
                .setPositiveButton("Clear") { _, _ ->
                    StoreRepository.clearCart(buyerId)
                        .addOnSuccessListener { toast("Cart cleared.") }
                        .addOnFailureListener { toast("Could not clear cart: ${it.message}") }
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        binding.placeOrderButton.setOnClickListener { placeOrder() }

        StoreRepository.cart(buyerId).observe(
            viewLifecycleOwner,
            onError = {
                binding.progressBar.isVisible = false
                toast("Could not load cart: ${it.message}")
            }
        ) { snapshot ->
            cart = snapshot.getValue(Cart::class.java) ?: Cart()
            render()
        }
    }

    private fun render() {
        if (_binding == null) return

        val items = cart.itemList
        adapter.submitList(items)

        binding.progressBar.isVisible = placingOrder
        binding.emptyText.isVisible = items.isEmpty() && !placingOrder
        binding.cartSummary.isVisible = items.isNotEmpty()
        binding.cartShopName.isVisible = items.isNotEmpty()
        binding.cartShopName.text = "From ${cart.sellerName}"
        binding.cartTotal.text = Money.format(cart.totalPrice)
        binding.placeOrderButton.isEnabled = items.isNotEmpty() && !placingOrder
        binding.clearCartButton.isEnabled = !placingOrder
    }

    private fun changeQuantity(item: OrderItem, requested: Int) {
        if (requested <= 0) {
            StoreRepository.updateCartItem(buyerId, item, 0)
            return
        }

        // Check current stock before increasing.
        StoreRepository.product(item.productId).get()
            .addOnSuccessListener { snapshot ->
                val product = snapshot.getValue(Product::class.java)
                when {
                    product == null || !product.isPurchasable ->
                        toast("${item.productName} is no longer available.")

                    requested > product.quantity ->
                        toast("Only ${product.quantity} of ${item.productName} in stock.")

                    else -> StoreRepository.updateCartItem(buyerId, item, requested)
                }
            }
            .addOnFailureListener { toast("Could not check stock: ${it.message}") }
    }

    /**
     * Re-checks every item against the live product data, saves the order,
     * and clears the cart only after Firebase confirms the order was saved.
     */
    private fun placeOrder() {
        val currentCart = cart
        val items = currentCart.itemList

        if (items.isEmpty() || currentCart.sellerId.isBlank()) {
            toast("Your cart is empty.")
            return
        }

        placingOrder = true
        render()

        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val sellerProducts = StoreRepository.productsOfSeller(currentCart.sellerId)
                    .get().awaitResult()
                    .children.mapNotNull { it.getValue(Product::class.java) }
                    .associateBy { it.productId }

                val problems = mutableListOf<String>()
                var pricesChanged = false

                val orderItems = items.map { item ->
                    val product = sellerProducts[item.productId]
                    when {
                        product == null || !product.isPurchasable ->
                            problems += "${item.productName} is no longer available."

                        item.quantity > product.quantity ->
                            problems += "Only ${product.quantity} of ${item.productName} left."

                        product.price != item.price -> {
                            pricesChanged = true
                            StoreRepository.setCartQuantity(
                                buyerId, product, currentCart.sellerName, item.quantity
                            )
                        }
                    }
                    // Use the current product price for the order line.
                    item.copy(
                        productName = product?.productName ?: item.productName,
                        price = product?.price ?: item.price,
                        imageUrl = product?.imageUrl ?: item.imageUrl
                    ).withQuantity(item.quantity)
                }

                if (problems.isNotEmpty()) {
                    showError("Please update your cart:\n" + problems.joinToString("\n"))
                    return@launch
                }

                if (pricesChanged) {
                    showError("Some prices changed. Your cart was updated — please review and place the order again.")
                    return@launch
                }

                val buyer = StoreRepository.user(buyerId).get().awaitResult()
                    .getValue(Buyer::class.java)

                if (buyer?.role != UserRole.BUYER) {
                    showError("Only buyer accounts can place orders.")
                    return@launch
                }

                val order = Order(
                    orderId = StoreRepository.newOrderId(),
                    buyerId = buyerId,
                    buyerName = buyer.name,
                    sellerId = currentCart.sellerId,
                    sellerName = currentCart.sellerName,
                    items = orderItems,
                    totalPrice = Money.round(orderItems.sumOf { it.subtotal }),
                    orderDate = System.currentTimeMillis(),
                    orderStatus = OrderStatus.WAITING_FOR_APPROVAL
                )

                if (order.totalPrice <= 0) {
                    showError("This order has no valid items.")
                    return@launch
                }

                StoreRepository.saveOrder(order).awaitResult()

                // The order is saved, so the cart can be emptied now.
                StoreRepository.clearCart(buyerId).awaitResult()

                placingOrder = false
                render()
                context?.let {
                    AlertDialog.Builder(it)
                        .setTitle("Order placed")
                        .setMessage(
                            "Your order of ${Money.format(order.totalPrice)} was sent to " +
                                    "${order.sellerName}. Status: ${order.orderStatus}."
                        )
                        .setPositiveButton("OK", null)
                        .show()
                }
            } catch (error: Exception) {
                showError("Could not place order: ${error.message ?: error.javaClass.simpleName}")
            }
        }
    }

    private fun showError(message: String) {
        placingOrder = false
        render()
        context?.let { Toast.makeText(it, message, Toast.LENGTH_LONG).show() }
    }

    private fun toast(message: String) {
        context?.let { Toast.makeText(it, message, Toast.LENGTH_SHORT).show() }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
