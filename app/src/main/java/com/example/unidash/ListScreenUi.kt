package com.example.unidash

import android.annotation.SuppressLint
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import com.example.unidash.databinding.FragmentItemListBinding
import com.google.android.material.chip.Chip
import java.util.Calendar
import java.util.Locale

/** One number in a list screen's summary row. */
data class ListStat(val value: String, val label: String)

/**
 * The search box, filter chips, banner and summary numbers shared by every list
 * screen. Each screen supplies its own data and decides what a filter means.
 */
class ListScreenUi(
    private val binding: FragmentItemListBinding,
    private val fragment: Fragment
) {

    /** Lowercase search text, or empty when not searching. */
    var query: String = ""
        private set

    var selectedFilter: String = FILTER_ALL
        private set

    private var filterLabels: List<String> = emptyList()
    private var hasAnimated = false

    fun matchesQuery(vararg fields: String): Boolean =
        query.isEmpty() || fields.any { it.lowercase(Locale.getDefault()).contains(query) }

    fun enableSearch(hint: String, onChanged: () -> Unit) {
        binding.searchLayout.isVisible = true
        binding.searchEditText.hint = hint
        binding.searchEditText.doAfterTextChanged { text ->
            query = text?.toString()?.trim()?.lowercase(Locale.getDefault()).orEmpty()
            onChanged()
        }
        binding.searchEditText.setOnEditorActionListener { view, actionId, _ ->
            if (actionId != EditorInfo.IME_ACTION_SEARCH) return@setOnEditorActionListener false
            view.context.getSystemService(InputMethodManager::class.java)
                ?.hideSoftInputFromWindow(view.windowToken, 0)
            view.clearFocus()
            true
        }
        // Horizontal swipes should move the cursor, not change tabs, while typing.
        binding.searchEditText.setOnFocusChangeListener { _, hasFocus ->
            (fragment.parentFragment as? HomePagerFragment)?.setSwipeEnabled(!hasFocus)
        }
    }

    /** Shows "All" plus [labels]. The row hides when there is nothing to choose from. */
    @SuppressLint("ClickableViewAccessibility")
    fun setFilters(labels: List<String>, onChanged: () -> Unit) {
        val all = listOf(FILTER_ALL) + labels
        if (selectedFilter !in all) selectedFilter = FILTER_ALL
        binding.filterScroll.isVisible = labels.size > 1
        if (all == filterLabels) return
        filterLabels = all

        // The chips scroll sideways inside a swipeable page, so they keep the gesture.
        binding.filterScroll.setOnTouchListener { view, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN ||
                event.actionMasked == MotionEvent.ACTION_MOVE
            ) {
                val canScroll = view.canScrollHorizontally(1) || view.canScrollHorizontally(-1)
                view.parent?.requestDisallowInterceptTouchEvent(canScroll)
            }
            false
        }

        val inflater = LayoutInflater.from(binding.root.context)
        binding.filterChips.removeAllViews()
        all.forEach { label ->
            val chip = inflater.inflate(
                R.layout.item_filter_chip,
                binding.filterChips,
                false
            ) as Chip
            chip.id = android.view.View.generateViewId()
            chip.text = label
            binding.filterChips.addView(chip)
            chip.isChecked = label == selectedFilter
            chip.setOnClickListener {
                selectedFilter = label
                onChanged()
            }
        }
    }

    fun showHero(eyebrow: String, title: String, subtitle: String) {
        binding.listTitle.isVisible = false
        binding.heroCard.isVisible = true
        binding.heroEyebrow.text = eyebrow
        binding.heroTitle.text = title
        binding.heroSubtitle.text = subtitle
    }

    /** Shows exactly three numbers. */
    fun showStats(first: ListStat, second: ListStat, third: ListStat) {
        binding.statsRow.isVisible = true
        binding.stat1Value.text = first.value
        binding.stat1Label.text = first.label
        binding.stat2Value.text = second.value
        binding.stat2Label.text = second.label
        binding.stat3Value.text = third.value
        binding.stat3Label.text = third.label
    }

    /** Plays the entrance animation once, the first time content arrives. */
    fun animateFirstContent() {
        if (hasAnimated) return
        hasAnimated = true
        binding.recyclerView.scheduleLayoutAnimation()
    }

    companion object {
        const val FILTER_ALL = "All"

        fun greeting(): String = when (Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) {
            in 5..11 -> "Good morning"
            in 12..16 -> "Good afternoon"
            else -> "Good evening"
        }

        /** Short money value that fits a small summary tile. */
        fun compactMoney(value: Double): String =
            String.format(Locale.US, "EGP %,.0f", value)
    }
}

/** Order groupings used by both the buyer's and the seller's filter chips. */
object OrderFilters {
    const val ACTIVE = "Active"
    const val COMPLETED = "Completed"
    const val REJECTED = "Rejected"
    val labels = listOf(ACTIVE, COMPLETED, REJECTED)

    fun isCompleted(order: Order) = order.orderStatus == OrderStatus.DELIVERED
    fun isRejected(order: Order) = order.orderStatus == OrderStatus.REJECTED
    fun isActive(order: Order) = !isCompleted(order) && !isRejected(order)

    fun matches(order: Order, filter: String): Boolean = when (filter) {
        ACTIVE -> isActive(order)
        COMPLETED -> isCompleted(order)
        REJECTED -> isRejected(order)
        else -> true
    }
}
