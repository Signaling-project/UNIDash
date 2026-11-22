package com.example.unidash

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.GridLayoutManager
import com.example.unidash.databinding.FragmentItemListBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.firebase.auth.FirebaseAuth

/** Seller home: a live grid of the signed-in seller's own products. */
class SellerProductsFragment : Fragment() {

    private var _binding: FragmentItemListBinding? = null
    private val binding get() = _binding!!

    private var sellerId: String = ""
    private var products: List<Product>? = null
    private lateinit var listUi: ListScreenUi
    private lateinit var adapter: SellerProductAdapter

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

        sellerId = FirebaseAuth.getInstance().currentUser?.uid ?: return

        // Keep this seller's public shop card (shops/{uid}) up to date for buyers.
        if (savedInstanceState == null) {
            StoreRepository.syncShop(sellerId, requireContext())
        }

        binding.listTitle.text = "My Products"

        listUi = ListScreenUi(binding, this)
        listUi.enableSearch("Search your products", ::render)

        adapter = SellerProductAdapter(
            scope = viewLifecycleOwner.lifecycleScope,
            onEdit = ::openEditor,
            onDelete = ::confirmDelete
        )
        binding.recyclerView.layoutManager =
            GridLayoutManager(requireContext(), resources.getInteger(R.integer.grid_columns))
        binding.recyclerView.adapter = adapter

        StoreRepository.productsOfSeller(sellerId).observe(
            viewLifecycleOwner,
            onError = { showState("Could not load products: ${it.message}") }
        ) { snapshot ->
            products = snapshot.children
                .mapNotNull { it.getValue(Product::class.java) }
                .filter { it.sellerId == sellerId }
                .sortedByDescending { it.timestamp }
            render()
        }
    }

    private fun isLowStock(product: Product) =
        product.quantity in 1..LOW_STOCK_BADGE_LIMIT

    private fun matchesFilter(product: Product): Boolean = when (listUi.selectedFilter) {
        FILTER_LOW -> isLowStock(product)
        FILTER_OUT -> product.quantity <= 0
        FILTER_HIDDEN -> !product.availability
        else -> true
    }

    private fun render() {
        if (_binding == null) return
        val all = products ?: return

        listUi.showStats(
            ListStat(all.size.toString(), "Products"),
            ListStat(all.count(::isLowStock).toString(), "Low stock"),
            ListStat(all.count { it.quantity <= 0 }.toString(), "Sold out")
        )
        listUi.setFilters(listOf(FILTER_LOW, FILTER_OUT, FILTER_HIDDEN), ::render)

        val visible = all.filter {
            matchesFilter(it) && listUi.matchesQuery(it.productName, it.category)
        }
        adapter.submitList(visible)
        if (visible.isNotEmpty()) listUi.animateFirstContent()
        showState(
            when {
                all.isEmpty() -> "You have no products yet.\nUse the Add Product tab to create one."
                visible.isEmpty() -> "No products match this view."
                else -> null
            }
        )
    }

    private fun openEditor(product: Product) {
        if (product.sellerId != sellerId) return

        findNavController().navigate(
            R.id.action_sellerProductsFragment_to_addProductFragment,
            Bundle().apply { putString("productId", product.productId) }
        )
    }

    private fun confirmDelete(product: Product) {
        if (product.sellerId != sellerId) {
            toast("You can only delete your own products.")
            return
        }

        MaterialAlertDialogBuilder(requireContext())
            .setTitle("Delete product?")
            .setMessage(
                "\"${product.productName}\" will be removed from your shop and buyers will no longer see it. " +
                        "Orders that were already placed are not affected."
            )
            .setPositiveButton("Delete") { _, _ ->
                StoreRepository.deleteProduct(product.productId)
                    .addOnSuccessListener { toast("Product deleted.") }
                    .addOnFailureListener { toast("Could not delete product: ${it.message}") }
            }
            .setNegativeButton("Cancel", null)
            .show()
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

    private companion object {
        const val FILTER_LOW = "Low stock"
        const val FILTER_OUT = "Sold out"
        const val FILTER_HIDDEN = "Hidden"
    }
}
