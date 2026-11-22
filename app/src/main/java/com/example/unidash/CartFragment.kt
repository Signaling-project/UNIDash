package com.example.unidash

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.unidash.databinding.FragmentCartBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * The buyer's cart and checkout (carts/{uid}), updated live.
 * Handles Pickup or Delivery, address validation, the dynamic delivery fee,
 * stock checks before confirming, and safe, retryable order placement.
 */
class CartFragment : Fragment() {

    private var _binding: FragmentCartBinding? = null
    private val binding get() = _binding!!

    private lateinit var adapter: CartAdapter

    private var buyerId: String = ""
    private var savedBuyerAddress: String = ""
    private var cart: Cart = Cart()
    private var cartLoaded = false
    private var placingOrder = false

    // Kept across retries of one checkout so it can never create a second order.
    private var pendingOrderId: String? = null

    // Distance for the shop + address in distanceKey; null means use the fallback fee.
    private var distanceKm: Double? = null
    private var distanceKey: String = ""
    private var distanceJob: Job? = null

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
        pendingOrderId = savedInstanceState?.getString(KEY_PENDING_ORDER_ID)

        loadSavedAddress()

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

        binding.deliveryOptionGroup.addOnButtonCheckedListener { _, _, isChecked ->
            if (isChecked) onDeliveryOptionChanged()
        }
        binding.deliveryAddressEditText.doAfterTextChanged {
            binding.deliveryAddressLayout.error = null
            if (isDeliverySelected()) scheduleDistanceLookup()
        }
        // Swiping while editing the address would fight with text selection.
        binding.deliveryAddressEditText.setOnFocusChangeListener { _, hasFocus ->
            (parentFragment as? HomePagerFragment)?.setSwipeEnabled(!hasFocus)
        }

        binding.clearCartButton.setOnClickListener { confirmClearCart() }
        binding.placeOrderButton.setOnClickListener { reviewAndConfirmOrder() }

        onDeliveryOptionChanged()

        StoreRepository.cart(buyerId).observe(
            viewLifecycleOwner,
            onError = {
                cartLoaded = true
                render()
                toast("Could not load cart: ${it.message}")
            }
        ) { snapshot ->
            cart = snapshot.getValue(Cart::class.java) ?: Cart()
            cartLoaded = true
            render()
            if (isDeliverySelected()) scheduleDistanceLookup()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_PENDING_ORDER_ID, pendingOrderId)
    }

    private fun loadSavedAddress() {
        StoreRepository.user(buyerId).child("address").get()
            .addOnSuccessListener { snapshot ->
                // The buyer may have left this screen before the address arrived.
                if (_binding == null) return@addOnSuccessListener
                savedBuyerAddress = snapshot.getValue(String::class.java).orEmpty()
                if (isDeliverySelected() && binding.deliveryAddressEditText.text.isNullOrBlank()) {
                    binding.deliveryAddressEditText.setText(savedBuyerAddress)
                }
            }
    }

    private fun isDeliverySelected(): Boolean =
        binding.deliveryOptionGroup.checkedButtonId == R.id.deliveryButton

    private fun selectedDeliveryOption(): String =
        if (isDeliverySelected()) DeliveryOption.DELIVERY else DeliveryOption.PICKUP

    private fun currentDeliveryAddress(): String =
        binding.deliveryAddressEditText.text?.toString()?.trim().orEmpty()

    private fun onDeliveryOptionChanged() {
        val isDelivery = isDeliverySelected()
        binding.deliveryAddressLayout.isVisible = isDelivery
        if (isDelivery) {
            if (binding.deliveryAddressEditText.text.isNullOrBlank() && savedBuyerAddress.isNotBlank()) {
                binding.deliveryAddressEditText.setText(savedBuyerAddress)
            }
            scheduleDistanceLookup()
        } else {
            binding.deliveryAddressEditText.clearFocus()
            distanceJob?.cancel()
        }
        updatePricingSummary()
    }

    // ---------- Delivery fee ----------

    /** Looks up the distance shortly after the buyer stops typing. */
    private fun scheduleDistanceLookup() {
        distanceJob?.cancel()
        val address = currentDeliveryAddress()
        val sellerId = cart.sellerId

        if (sellerId.isBlank() || CheckoutPlanner.addressError(address) != null) {
            distanceKm = null
            distanceKey = ""
            updatePricingSummary()
            return
        }
        val key = "$sellerId|$address"
        if (key == distanceKey) return

        val appContext = requireContext().applicationContext
        distanceJob = viewLifecycleOwner.lifecycleScope.launch {
            delay(DISTANCE_DEBOUNCE_MS)
            distanceKm = StoreRepository.deliveryDistanceKm(appContext, sellerId, address)
            distanceKey = key
            updatePricingSummary()
        }
    }

    /** Gets the distance for exactly this address, so the fee shown is the fee charged. */
    private suspend fun resolveDistance(sellerId: String, address: String): Double? {
        distanceJob?.cancel()
        val key = "$sellerId|$address"
        if (key != distanceKey) {
            distanceKm = StoreRepository.deliveryDistanceKm(requireContext(), sellerId, address)
            distanceKey = key
        }
        return distanceKm
    }

    /** Distance only counts while it belongs to the current shop and address. */
    private fun currentDistance(): Double? =
        distanceKm.takeIf { distanceKey == "${cart.sellerId}|${currentDeliveryAddress()}" }

    private fun computeDeliveryFee(subtotal: Double, totalUnits: Int, km: Double?): Double =
        Money.calculateDeliveryFee(
            deliveryOption = selectedDeliveryOption(),
            itemsSubtotal = subtotal,
            totalUnits = totalUnits,
            deliveryAddress = currentDeliveryAddress(),
            distanceKm = km
        )

    private fun updatePricingSummary() {
        if (_binding == null) return
        val items = cart.itemList
        val subtotal = cart.totalPrice
        val km = currentDistance()
        val fee = if (items.isEmpty()) 0.0 else computeDeliveryFee(subtotal, items.sumOf { it.quantity }, km)

        binding.subtotalText.text = Money.format(subtotal)
        binding.deliveryFeeText.text = Money.format(fee)
        binding.cartTotal.text = Money.format(Money.round(subtotal + fee))
        binding.fulfillmentHint.text = when {
            !isDeliverySelected() ->
                "Pickup: collect your order from ${cart.sellerName.ifBlank { "the shop" }}. No delivery fee."
            km != null ->
                String.format(Locale.US, "Delivery fee based on about %.1f km from the shop.", km)
            else -> "Standard delivery fee (shop distance is not available)."
        }
    }

    // ---------- Rendering ----------

    private fun render() {
        if (_binding == null) return

        val items = cart.itemList
        adapter.submitList(items)

        binding.progressBar.isVisible = placingOrder || !cartLoaded
        binding.emptyText.isVisible = cartLoaded && items.isEmpty() && !placingOrder
        binding.contentScroll.isVisible = items.isNotEmpty()
        binding.checkoutBar.isVisible = items.isNotEmpty()
        binding.cartShopName.text = "From ${cart.sellerName}"
        updatePricingSummary()
        binding.placeOrderButton.isEnabled = items.isNotEmpty() && !placingOrder
        binding.clearCartButton.isEnabled = !placingOrder
    }

    private fun confirmClearCart() {
        MaterialAlertDialogBuilder(requireContext())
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

    private fun changeQuantity(item: OrderItem, requested: Int) {
        if (requested <= 0) {
            StoreRepository.updateCartItem(buyerId, item, 0)
                .addOnFailureListener { toast("Could not update cart: ${it.message}") }
            return
        }

        StoreRepository.product(item.productId).get()
            .addOnSuccessListener { snapshot ->
                val product = snapshot.getValue(Product::class.java)
                when {
                    product == null || !product.isPurchasable ->
                        toast("${item.productName} is no longer available.")

                    requested > product.quantity ->
                        toast("Only ${product.quantity} of ${item.productName} in stock.")

                    else -> StoreRepository.updateCartItem(buyerId, item, requested)
                        .addOnFailureListener { toast("Could not update cart: ${it.message}") }
                }
            }
            .addOnFailureListener { toast("Could not check stock. Check your connection.") }
    }

    // ---------- Checkout ----------

    /** Validates the form and live stock, then asks the buyer to confirm the final price. */
    private fun reviewAndConfirmOrder() {
        if (placingOrder) return

        val currentCart = cart
        if (currentCart.itemList.isEmpty() || currentCart.sellerId.isBlank()) {
            toast("Your cart is empty.")
            return
        }

        val option = selectedDeliveryOption()
        val address = currentDeliveryAddress()
        if (option == DeliveryOption.DELIVERY) {
            CheckoutPlanner.addressError(address)?.let { message ->
                binding.deliveryAddressLayout.error = message
                binding.deliveryAddressEditText.requestFocus()
                return
            }
        }

        setPlacing(true)
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val plan = StoreRepository.validateCart(currentCart)
                when {
                    plan.problems.isNotEmpty() -> {
                        setPlacing(false)
                        showAlert("Not enough stock", plan.problems.joinToString("\n"))
                    }

                    plan.repricedProducts.isNotEmpty() -> {
                        StoreRepository.applyLatestPrices(buyerId, currentCart, plan.repricedProducts)
                        setPlacing(false)
                        showCheckoutResult(CheckoutResult.PricesChanged)
                    }

                    else -> {
                        val km = if (option == DeliveryOption.DELIVERY) {
                            resolveDistance(currentCart.sellerId, address)
                        } else {
                            null
                        }
                        setPlacing(false)
                        showConfirmation(currentCart, option, address, km)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                setPlacing(false)
                showAlert(
                    "Could not check your cart",
                    "Please check your internet connection and try again."
                )
            }
        }
    }

    private fun showConfirmation(currentCart: Cart, option: String, address: String, km: Double?) {
        val context = context ?: return
        val subtotal = currentCart.totalPrice
        val fee = computeDeliveryFee(subtotal, currentCart.itemList.sumOf { it.quantity }, km)
        val total = Money.round(subtotal + fee)
        val destination = if (option == DeliveryOption.DELIVERY) {
            "Deliver to: $address"
        } else {
            "Pickup from: ${currentCart.sellerName}"
        }

        MaterialAlertDialogBuilder(context)
            .setTitle("Confirm your order")
            .setMessage(
                "Shop: ${currentCart.sellerName}\n$destination\n\n" +
                        "Subtotal: ${Money.format(subtotal)}\n" +
                        "Delivery fee: ${Money.format(fee)}\n" +
                        "Total: ${Money.format(total)}"
            )
            .setPositiveButton("Place Order") { _, _ -> placeOrder(currentCart, option, address, km) }
            .setNegativeButton("Back", null)
            .show()
    }

    /** Submits the cart as one atomic write and shows the outcome to the buyer. */
    private fun placeOrder(currentCart: Cart, option: String, address: String, km: Double?) {
        if (placingOrder) return // A second tap must never submit a second order.

        val orderId = pendingOrderId ?: StoreRepository.newOrderId().also { pendingOrderId = it }
        setPlacing(true)

        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val result = StoreRepository.placeOrderAtomically(
                    buyerId = buyerId,
                    cart = currentCart,
                    deliveryOption = option,
                    deliveryAddress = address,
                    distanceKm = km,
                    orderId = orderId
                )
                // Only an unconfirmed write must keep its ID for a safe retry.
                if (result !is CheckoutResult.ConfirmationPending) pendingOrderId = null
                setPlacing(false)
                showCheckoutResult(result)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                setPlacing(false)
                showAlert(
                    "Order not placed",
                    "Please check your internet connection and try again. " +
                            "You will not be charged twice or receive a duplicate order."
                )
            }
        }
    }

    private fun setPlacing(placing: Boolean) {
        placingOrder = placing
        render()
    }

    private fun showCheckoutResult(result: CheckoutResult) {
        when (result) {
            is CheckoutResult.Success -> showOrderPlaced(result.order)

            is CheckoutResult.StockProblem -> showAlert(
                "Not enough stock",
                result.problems.joinToString("\n")
            )

            CheckoutResult.PricesChanged -> showAlert(
                "Prices changed",
                "Your cart was updated with the latest prices. Please review it and place the order again."
            )

            CheckoutResult.NotBuyer -> showAlert(
                "Order not placed",
                "Only buyer accounts can place orders."
            )

            CheckoutResult.Offline -> showAlert(
                "No connection",
                "Your order was not placed. Check your internet connection and try again."
            )

            CheckoutResult.Rejected -> showAlert(
                "Order not placed",
                "The server could not confirm this order, so your cart and stock were not changed. " +
                        "Please try again."
            )

            CheckoutResult.ConfirmationPending -> showAlert(
                "Waiting for connection",
                "Your connection dropped while placing the order. It will finish automatically " +
                        "when you are back online. Check the Orders tab before ordering again."
            )
        }
    }

    private fun showOrderPlaced(order: Order) {
        // A first delivery address also becomes the buyer's saved profile address.
        if (order.deliveryOption == DeliveryOption.DELIVERY &&
            savedBuyerAddress.isBlank() && order.deliveryAddress.isNotBlank()
        ) {
            savedBuyerAddress = order.deliveryAddress
            StoreRepository.user(buyerId).child("address").setValue(order.deliveryAddress)
        }

        val context = context ?: return
        NotificationHelper.notifyOrderEvent(
            context = context,
            notificationId = order.orderId.hashCode(),
            title = "Order placed: ${order.sellerName}",
            message = "Order #${order.orderId.takeLast(6)} (${order.deliveryOption}) for " +
                    "${Money.format(order.totalPrice)} is waiting for seller approval."
        )
        MaterialAlertDialogBuilder(context)
            .setTitle("Order placed")
            .setMessage(
                "Your ${order.deliveryOption.lowercase()} order of ${Money.format(order.totalPrice)} " +
                        "was sent to ${order.sellerName}. Follow its progress in the Orders tab."
            )
            .setPositiveButton("View Orders") { _, _ ->
                (activity as? MainActivity)?.openOrdersTab()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showAlert(title: String, message: String) {
        context?.let {
            MaterialAlertDialogBuilder(it)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton("OK", null)
                .show()
        }
    }

    private fun toast(message: String) {
        context?.let { Toast.makeText(it, message, Toast.LENGTH_SHORT).show() }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        (parentFragment as? HomePagerFragment)?.setSwipeEnabled(true)
        _binding = null
    }

    private companion object {
        const val KEY_PENDING_ORDER_ID = "pending_order_id"
        const val DISTANCE_DEBOUNCE_MS = 700L
    }
}
