package com.example.unidash

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import com.example.unidash.databinding.FragmentItemListBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.firebase.auth.FirebaseAuth

/**
 * Buyer product grid. Opened from a shop it shows only that seller's products;
 * opened from the Products tab it shows every shop's products.
 * Products, shop names and the cart are all live Firebase listeners.
 */
class ProductsFragment : Fragment() {

    private var _binding: FragmentItemListBinding? = null
    private val binding get() = _binding!!

    private lateinit var adapter: ProductAdapter
    private lateinit var listUi: ListScreenUi

    private var sellerId: String? = null
    private var buyerId: String = ""

    // Latest data from the three listeners.
    private var products: List<Product>? = null
    private var shopNames: Map<String, String> = emptyMap()
    private var cart: Cart = Cart()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentItemListBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        // MainActivity sends signed-out users back to role selection.
        buyerId = FirebaseAuth.getInstance().currentUser?.uid ?: return

        sellerId = arguments?.getString("sellerId")?.takeIf { it.isNotBlank() }
        val shopName = arguments?.getString("shopName")

        binding.listTitle.text = shopName?.let(ShopPhotos::prettyName) ?: "All Products"
        if (sellerId == null) {
            binding.listSubtitle.text = "Products from every shop"
            binding.listSubtitle.isVisible = true
        }
        listUi = ListScreenUi(binding, this)
        listUi.enableSearch("Search products", ::render)

        adapter = ProductAdapter(viewLifecycleOwner.lifecycleScope, ::onQuantityChange)
        binding.recyclerView.layoutManager =
            GridLayoutManager(requireContext(), resources.getInteger(R.integer.grid_columns))
        binding.recyclerView.adapter = adapter

        val productQuery = sellerId?.let { StoreRepository.productsOfSeller(it) }
            ?: StoreRepository.products()

        productQuery.observe(
            viewLifecycleOwner,
            onError = { showState("Could not load products: ${it.message}") }
        ) { snapshot ->
            products = snapshot.children
                .mapNotNull { it.getValue(Product::class.java) }
                .filter { it.productId.isNotBlank() }
            render()
        }

        StoreRepository.shops().observe(viewLifecycleOwner) { snapshot ->
            shopNames = snapshot.children.mapNotNull { child ->
                val shop = child.getValue(Seller::class.java) ?: return@mapNotNull null
                (child.key ?: return@mapNotNull null) to shop.displayName
            }.toMap()
            render()
        }

        StoreRepository.cart(buyerId).observe(viewLifecycleOwner) { snapshot ->
            cart = snapshot.getValue(Cart::class.java) ?: Cart()
            render()
        }
    }

    private fun render() {
        if (_binding == null) return
        val loaded = products ?: return

        // Unavailable, out-of-stock and deleted products are not shown to buyers.
        val available = loaded
            .filter { it.isPurchasable && (sellerId == null || it.sellerId == sellerId) }

        // All Products filters by shop; a single shop filters by its categories.
        fun filterValue(product: Product): String =
            if (sellerId == null) {
                ShopPhotos.prettyName(shopNames[product.sellerId].orEmpty())
            } else {
                product.category.trim()
            }

        listUi.setFilters(
            available.map(::filterValue).filter { it.isNotBlank() }.distinct().sorted(),
            ::render
        )

        val rows = available
            .filter { product ->
                (listUi.selectedFilter == ListScreenUi.FILTER_ALL ||
                        filterValue(product) == listUi.selectedFilter) &&
                        listUi.matchesQuery(
                            product.productName,
                            product.category,
                            shopNames[product.sellerId].orEmpty()
                        )
            }
            .sortedBy { it.productName.lowercase() }
            .map { product ->
                ProductRow(
                    product = product,
                    shopName = shopNames[product.sellerId] ?: "",
                    inCart = if (cart.sellerId == product.sellerId) cart.quantityOf(product.productId) else 0,
                    showShopName = sellerId == null
                )
            }

        adapter.submitList(rows)
        if (rows.isNotEmpty()) listUi.animateFirstContent()
        showState(
            when {
                available.isEmpty() -> "No products are available right now."
                rows.isEmpty() -> "No products match your search."
                else -> null
            }
        )
    }

    private fun onQuantityChange(row: ProductRow, requested: Int) {
        val product = row.product
        val shopName = row.shopName.ifBlank { arguments?.getString("shopName") ?: "Shop" }

        if (requested < 0) return

        if (requested > product.quantity) {
            toast("Only ${product.quantity} of ${product.productName} in stock.")
            return
        }

        // The cart holds one shop at a time.
        val cartHasOtherShop = !cart.isEmpty && cart.sellerId.isNotBlank() &&
                cart.sellerId != product.sellerId

        if (cartHasOtherShop) {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle("Start a new cart?")
                .setMessage(
                    "Your cart has items from ${cart.sellerName.ifBlank { "another shop" }}. " +
                            "An order can only contain products from one shop. " +
                            "Clear the cart and add ${product.productName}?"
                )
                .setPositiveButton("Start new cart") { _, _ ->
                    StoreRepository.replaceCart(buyerId, product, shopName, requested.coerceAtLeast(1))
                        .addOnSuccessListener { toast("Added to cart.") }
                        .addOnFailureListener { toast("Could not update cart: ${it.message}") }
                }
                .setNegativeButton("Cancel", null)
                .show()
            return
        }

        StoreRepository.setCartQuantity(buyerId, product, shopName, requested)
            .addOnSuccessListener {
                if (row.inCart == 0 && requested > 0) toast("Added to cart.")
            }
            .addOnFailureListener { toast("Could not update cart: ${it.message}") }
    }

    private fun showState(emptyMessage: String?) {
        if (_binding == null) return
        binding.progressBar.isVisible = false
        binding.emptyText.isVisible = emptyMessage != null
        binding.emptyText.text = emptyMessage
    }

    private fun toast(message: String) {
        context?.let { Toast.makeText(it, message, Toast.LENGTH_SHORT).show() }
    }

    override fun onDestroyView() {
        (parentFragment as? HomePagerFragment)?.setSwipeEnabled(true)
        super.onDestroyView()
        _binding = null
    }
}
