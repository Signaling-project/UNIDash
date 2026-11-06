package com.example.unidash

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.GridLayoutManager
import com.example.unidash.databinding.FragmentItemListBinding

/** Buyer home: a live grid of all shops (sellers) from Firebase. */
class ShopsFragment : Fragment() {

    private var _binding: FragmentItemListBinding? = null
    private val binding get() = _binding!!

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

        binding.listTitle.text = "Shops"

        val adapter = ShopAdapter(viewLifecycleOwner.lifecycleScope) { shop ->
            findNavController().navigate(
                R.id.action_shopsFragment_to_productsFragment,
                Bundle().apply {
                    putString("sellerId", shop.uid)
                    putString("shopName", shop.displayName)
                }
            )
        }

        binding.recyclerView.layoutManager =
            GridLayoutManager(requireContext(), resources.getInteger(R.integer.grid_columns))
        binding.recyclerView.adapter = adapter

        StoreRepository.shops().observe(
            viewLifecycleOwner,
            onError = { error -> showState("Could not load shops: ${error.message}") }
        ) { snapshot ->
            val shops = snapshot.children.mapNotNull { child ->
                child.getValue(Seller::class.java)?.apply { if (uid.isBlank()) uid = child.key ?: "" }
            }
                // Only real seller accounts are listed.
                .filter { it.uid.isNotBlank() && it.role == UserRole.SELLER }
                .sortedBy { it.displayName.lowercase() }

            adapter.submitList(shops)
            showState(if (shops.isEmpty()) "No shops are open yet." else null)
        }
    }

    private fun showState(emptyMessage: String?) {
        if (_binding == null) return
        binding.progressBar.isVisible = false
        binding.emptyText.isVisible = emptyMessage != null
        binding.emptyText.text = emptyMessage
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
