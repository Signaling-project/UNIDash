package com.example.unidash

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.OnBackPressedCallback
import androidx.fragment.app.Fragment
import androidx.viewpager2.adapter.FragmentStateAdapter
import androidx.viewpager2.widget.ViewPager2
import com.example.unidash.databinding.FragmentHomePagerBinding

/**
 * A role's main tabs in a ViewPager2, so they can be swiped horizontally.
 * MainActivity keeps the bottom navigation bar and the pager in sync.
 * Add Product is a form, so it stays a separate screen outside the pager.
 */
class HomePagerFragment : Fragment() {

    private class Tab(val menuId: Int, val create: () -> Fragment)

    private var _binding: FragmentHomePagerBinding? = null
    private val binding get() = _binding!!

    private val role: String
        get() = arguments?.getString("role") ?: UserRole.BUYER

    private val tabs: List<Tab> by lazy {
        if (role == UserRole.SELLER) {
            listOf(
                Tab(R.id.sellerProductsFragment) { SellerProductsFragment() },
                Tab(R.id.sellerOrdersFragment) { SellerOrdersFragment() },
                Tab(R.id.sellerFragment) { SellerFragment() }
            )
        } else {
            listOf(
                Tab(R.id.shopsFragment) { ShopsFragment() },
                Tab(R.id.productsFragment) { ProductsFragment() },
                Tab(R.id.cartFragment) { CartFragment() },
                Tab(R.id.buyerOrdersFragment) { BuyerOrdersFragment() },
                Tab(R.id.buyerFragment) { BuyerFragment() }
            )
        }
    }

    /** Back returns to the first tab before leaving the app. */
    private val backToFirstTab = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            _binding?.homePager?.currentItem = 0
        }
    }

    private val pageListener = object : ViewPager2.OnPageChangeCallback() {
        override fun onPageSelected(position: Int) {
            backToFirstTab.isEnabled = position > 0
            tabs.getOrNull(position)?.let { (activity as? MainActivity)?.onHomeTabShown(it.menuId) }
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentHomePagerBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.homePager.adapter = object : FragmentStateAdapter(
            childFragmentManager,
            viewLifecycleOwner.lifecycle
        ) {
            override fun getItemCount() = tabs.size
            override fun createFragment(position: Int) = tabs[position].create()
        }
        binding.homePager.offscreenPageLimit = 1
        // Pages softly fade and scale as they are swiped.
        binding.homePager.setPageTransformer { page, position ->
            val distance = kotlin.math.abs(position).coerceAtMost(1f)
            page.alpha = 1f - 0.35f * distance
            page.scaleX = 1f - 0.05f * distance
            page.scaleY = 1f - 0.05f * distance
        }
        binding.homePager.registerOnPageChangeCallback(pageListener)

        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, backToFirstTab)
    }

    override fun onResume() {
        super.onResume()
        // Applied here because the pager restores its saved page before onResume.
        (activity as? MainActivity)?.consumePendingTab(role)?.let { showTab(it, animate = false) }
        tabs.getOrNull(binding.homePager.currentItem)?.let {
            (activity as? MainActivity)?.onHomeTabShown(it.menuId)
        }
    }

    /** Opens the tab for a bottom navigation item. */
    fun showTab(menuId: Int, animate: Boolean = true) {
        val index = tabs.indexOfFirst { it.menuId == menuId }
        if (index >= 0) _binding?.homePager?.setCurrentItem(index, animate)
    }

    /** Lets a page pause swiping, for example while its text field is focused. */
    fun setSwipeEnabled(enabled: Boolean) {
        _binding?.homePager?.isUserInputEnabled = enabled
    }

    override fun onDestroyView() {
        binding.homePager.unregisterOnPageChangeCallback(pageListener)
        binding.homePager.adapter = null // The adapter must not outlive this view.
        super.onDestroyView()
        _binding = null
    }
}
