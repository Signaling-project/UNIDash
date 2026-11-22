package com.example.unidash

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.unidash.databinding.FragmentItemListBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Incoming orders for the signed-in seller, updated in real time. */
class SellerOrdersFragment : Fragment() {

    private var _binding: FragmentItemListBinding? = null
    private val binding get() = _binding!!

    // Orders with a status change in flight, so a double tap cannot send two.
    private val updatingOrderIds = mutableSetOf<String>()

    // Rejected orders whose stock return was already retried on this screen.
    private val restockRetried = mutableSetOf<String>()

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

        val sellerId = FirebaseAuth.getInstance().currentUser?.uid ?: return

        binding.listTitle.text = "Incoming Orders"

        listUi = ListScreenUi(binding, this)
        listUi.setFilters(OrderFilters.labels, ::render)

        adapter = OrderAdapter(UserRole.SELLER) { order, status ->
            if (order.sellerId == sellerId) confirmStatusChange(order, status)
        }
        binding.recyclerView.layoutManager = LinearLayoutManager(requireContext())
        binding.recyclerView.adapter = adapter

        StoreRepository.ordersOfSeller(sellerId).observe(
            viewLifecycleOwner,
            onError = { showState("Could not load orders: ${it.message}") }
        ) { snapshot ->
            val latest = snapshot.children
                .mapNotNull { it.getValue(Order::class.java) }
                .filter { it.sellerId == sellerId }
                .sortedByDescending { it.orderDate }

            orders = latest
            render()
            retryUnfinishedRestocks(latest)
        }
    }

    private fun render() {
        if (_binding == null) return
        val all = orders ?: return

        // Earnings count delivered items only, without the delivery fee.
        listUi.showStats(
            ListStat(all.count { it.orderStatus == OrderStatus.WAITING_FOR_APPROVAL }.toString(), "New"),
            ListStat(all.count(OrderFilters::isActive).toString(), "Active"),
            ListStat(
                ListScreenUi.compactMoney(all.filter(OrderFilters::isCompleted).sumOf { it.itemsSubtotal }),
                "Earned"
            )
        )
        val visible = all.filter { OrderFilters.matches(it, listUi.selectedFilter) }
        adapter.submitList(visible)
        if (visible.isNotEmpty()) listUi.animateFirstContent()
        showState(
            when {
                all.isEmpty() -> "No orders yet."
                visible.isEmpty() -> "No ${listUi.selectedFilter.lowercase()} orders."
                else -> null
            }
        )
    }

    /** Rejecting and completing an order cannot be undone, so those ask first. */
    private fun confirmStatusChange(order: Order, status: String) {
        val shortId = order.orderId.takeLast(6)
        when (status) {
            OrderStatus.REJECTED -> MaterialAlertDialogBuilder(requireContext())
                .setTitle("Reject order?")
                .setMessage(
                    "Reject order #$shortId from ${order.buyerName.ifBlank { "this buyer" }}? " +
                            "Its items will go back into your stock. This cannot be undone."
                )
                .setPositiveButton("Reject") { _, _ -> applyStatusChange(order, status) }
                .setNegativeButton("Keep Order", null)
                .show()

            OrderStatus.DELIVERED -> MaterialAlertDialogBuilder(requireContext())
                .setTitle("Mark as delivered?")
                .setMessage("Confirm that order #$shortId has reached the buyer.")
                .setPositiveButton("Mark Delivered") { _, _ -> applyStatusChange(order, status) }
                .setNegativeButton("Cancel", null)
                .show()

            else -> applyStatusChange(order, status)
        }
    }

    private fun applyStatusChange(order: Order, status: String) {
        if (!updatingOrderIds.add(order.orderId)) return

        viewLifecycleOwner.lifecycleScope.launch {
            try {
                when (val result = StoreRepository.changeOrderStatus(order, status)) {
                    StatusChangeResult.Success -> toast("Order is now: $status.")
                    StatusChangeResult.Offline ->
                        toast("No connection. The order was not changed.")
                    is StatusChangeResult.NotAllowed -> showAlert(
                        "Order already changed",
                        "This order is now \"${result.currentStatus ?: "unavailable"}\", " +
                                "so it cannot move to \"$status\"."
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                toast("Could not update order: ${error.message}")
            } finally {
                updatingOrderIds.remove(order.orderId)
            }
        }
    }

    /** Finishes returning stock if the app lost connection right after a rejection. */
    private fun retryUnfinishedRestocks(orders: List<Order>) {
        orders.filter {
            it.orderStatus == OrderStatus.REJECTED && it.stockRestored == false
        }.forEach { order ->
            if (!restockRetried.add(order.orderId)) return@forEach
            viewLifecycleOwner.lifecycleScope.launch {
                try {
                    StoreRepository.restoreOrderStock(order)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    restockRetried.remove(order.orderId) // Try again on the next update.
                }
            }
        }
    }

    private fun showState(emptyMessage: String?) {
        if (_binding == null) return
        binding.progressBar.isVisible = false
        binding.emptyText.isVisible = emptyMessage != null
        binding.emptyText.text = emptyMessage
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
        _binding = null
    }
}
