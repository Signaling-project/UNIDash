package com.example.unidash

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.unidash.databinding.FragmentItemListBinding
import com.google.firebase.auth.FirebaseAuth

/** Incoming orders for the signed-in seller, updated in real time. */
class SellerOrdersFragment : Fragment() {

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

        val sellerId = FirebaseAuth.getInstance().currentUser?.uid ?: return

        binding.listTitle.text = "Incoming Orders"

        val adapter = OrderAdapter { order, status ->
            if (order.sellerId != sellerId) return@OrderAdapter

            StoreRepository.updateOrderStatus(order.orderId, status)
                .addOnSuccessListener { toast("Order marked as $status.") }
                .addOnFailureListener { toast("Could not update order: ${it.message}") }
        }
        binding.recyclerView.layoutManager = LinearLayoutManager(requireContext())
        binding.recyclerView.adapter = adapter

        StoreRepository.ordersOfSeller(sellerId).observe(
            viewLifecycleOwner,
            onError = { showState("Could not load orders: ${it.message}") }
        ) { snapshot ->
            val orders = snapshot.children
                .mapNotNull { it.getValue(Order::class.java) }
                .filter { it.sellerId == sellerId }
                .sortedByDescending { it.orderDate }

            adapter.submitList(orders)
            showState(if (orders.isEmpty()) "No orders yet." else null)
        }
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
        super.onDestroyView()
        _binding = null
    }
}
