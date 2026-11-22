package com.example.unidash

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.unidash.databinding.FragmentItemListBinding
import com.google.firebase.auth.FirebaseAuth

/** The buyer's placed orders with live status, price breakdown and progress timeline. */
class BuyerOrdersFragment : Fragment() {

    private var _binding: FragmentItemListBinding? = null
    private val binding get() = _binding!!

    private var orders: List<Order>? = null
    private lateinit var listUi: ListScreenUi
    private lateinit var adapter: OrderAdapter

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

        val buyerId = FirebaseAuth.getInstance().currentUser?.uid ?: return

        binding.listTitle.text = "My Orders"

        listUi = ListScreenUi(binding, this)
        listUi.setFilters(OrderFilters.labels, ::render)

        adapter = OrderAdapter(UserRole.BUYER)
        binding.recyclerView.layoutManager = LinearLayoutManager(requireContext())
        binding.recyclerView.adapter = adapter

        StoreRepository.ordersOfBuyer(buyerId).observe(
            viewLifecycleOwner,
            onError = { showState("Could not load your orders: ${it.message}") }
        ) { snapshot ->
            orders = snapshot.children
                .mapNotNull { it.getValue(Order::class.java) }
                .filter { it.buyerId == buyerId }
                .sortedByDescending { it.orderDate }
            render()
        }
    }

    private fun render() {
        if (_binding == null) return
        val all = orders ?: return

        // Rejected orders were not fulfilled, so they do not count as spending.
        listUi.showStats(
            ListStat(all.count(OrderFilters::isActive).toString(), "Active"),
            ListStat(all.count(OrderFilters::isCompleted).toString(), "Completed"),
            ListStat(
                ListScreenUi.compactMoney(all.filterNot(OrderFilters::isRejected).sumOf { it.totalPrice }),
                "Spent"
            )
        )
        val visible = all.filter { OrderFilters.matches(it, listUi.selectedFilter) }
        adapter.submitList(visible)
        if (visible.isNotEmpty()) listUi.animateFirstContent()
        showState(
            when {
                all.isEmpty() -> "You have no orders yet."
                visible.isEmpty() -> "No ${listUi.selectedFilter.lowercase()} orders."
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
        super.onDestroyView()
        _binding = null
    }
}
