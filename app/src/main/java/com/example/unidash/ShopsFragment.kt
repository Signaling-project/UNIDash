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
import com.google.firebase.auth.FirebaseAuth

/** Buyer home: a greeting, shop search and a live grid of all shops from Firebase. */
class ShopsFragment : Fragment() {

    private var _binding: FragmentItemListBinding? = null
    private val binding get() = _binding!!

    private lateinit var listUi: ListScreenUi
    private lateinit var adapter: ShopAdapter

    private var shops: List<Seller>? = null
    private var buyerName: String = ""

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
        listUi = ListScreenUi(binding, this)
        listUi.enableSearch("Search shops", ::render)
        updateHero()

        FirebaseAuth.getInstance().currentUser?.uid?.let { uid ->
            StoreRepository.user(uid).child("name").get().addOnSuccessListener { snapshot ->
                if (_binding == null) return@addOnSuccessListener
                buyerName = snapshot.getValue(String::class.java).orEmpty()
                updateHero()
            }
        }

        adapter = ShopAdapter(viewLifecycleOwner.lifecycleScope) { shop ->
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
            shops = snapshot.children.mapNotNull { child ->
                child.getValue(Seller::class.java)?.apply { if (uid.isBlank()) uid = child.key ?: "" }
            }
                // Only real seller accounts are listed.
                .filter { it.uid.isNotBlank() && it.role == UserRole.SELLER }
                .sortedBy { it.displayName.lowercase() }
            updateHero()
            render()
        }
    }

    private fun updateHero() {
        val count = shops?.size
        val name = buyerName.trim().substringBefore(' ')
        listUi.showHero(
            eyebrow = if (name.isEmpty()) "${ListScreenUi.greeting()}!" else "${ListScreenUi.greeting()}, $name",
            title = "What do you need today?",
            subtitle = when (count) {
                null -> "Finding shops for you…"
                1 -> "1 shop ready for your order"
                else -> "$count shops ready for your order"
            }
        )
    }

    private fun render() {
        if (_binding == null) return
        val all = shops ?: return
        val visible = all.filter {
            listUi.matchesQuery(it.displayName, ShopPhotos.prettyName(it.displayName))
        }

        adapter.submitShops(all, visible)
        if (visible.isNotEmpty()) listUi.animateFirstContent()
        showState(
            when {
                all.isEmpty() -> "No shops are open yet."
                visible.isEmpty() -> "No shops match your search."
                else -> null
            }
        )
    }

    private fun showState(emptyMessage: String?) {
        if (_binding == null) return
        binding.progressBar.isVisible = false
        binding.emptyText.isVisible = emptyMessage != null
        binding.emptyText.text = emptyMessage
    }

    override fun onDestroyView() {
        (parentFragment as? HomePagerFragment)?.setSwipeEnabled(true)
        super.onDestroyView()
        _binding = null
    }
}
