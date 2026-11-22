package com.example.unidash

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import com.google.android.material.color.MaterialColors

/**
 * Horizontal progress indicator for an order:
 * Waiting -> Preparing -> Ready or Delivering -> Delivered.
 * Hidden for rejected orders, where the status badge already says everything.
 */
class OrderTimelineView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    private val density = resources.displayMetrics.density
    private val activeColor by lazy {
        MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary)
    }
    private val inactiveColor by lazy {
        MaterialColors.getColor(this, com.google.android.material.R.attr.colorOutlineVariant)
    }
    private val mutedTextColor by lazy {
        MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant)
    }
    private val textColor by lazy {
        MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface)
    }

    init {
        orientation = HORIZONTAL
    }

    fun bind(status: String, deliveryOption: String) {
        removeAllViews()
        val currentIndex = OrderWorkflow.timelineIndex(status, deliveryOption)
        isVisible = currentIndex >= 0
        if (currentIndex < 0) return

        val steps = OrderWorkflow.timeline(deliveryOption)
        steps.forEachIndexed { index, step ->
            addView(
                buildStep(step, index, steps.lastIndex, currentIndex),
                LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
            )
        }
        contentDescription = "Order progress: step ${currentIndex + 1} of ${steps.size}, $status"
    }

    private fun buildStep(status: String, index: Int, lastIndex: Int, currentIndex: Int): View {
        val reached = index <= currentIndex
        val column = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        val track = FrameLayout(context)
        val connector = LinearLayout(context).apply { orientation = HORIZONTAL }
        connector.addView(
            segment(if (index == 0) null else if (reached) activeColor else inactiveColor),
            LayoutParams(0, dp(2), 1f)
        )
        connector.addView(
            segment(if (index == lastIndex) null else if (index < currentIndex) activeColor else inactiveColor),
            LayoutParams(0, dp(2), 1f)
        )
        track.addView(
            connector,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dp(2), Gravity.CENTER_VERTICAL)
        )

        val dotSize = dp(if (index == currentIndex) 16 else 12)
        track.addView(
            View(context).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(if (reached) activeColor else inactiveColor)
                }
            },
            FrameLayout.LayoutParams(dotSize, dotSize, Gravity.CENTER)
        )
        column.addView(track, LayoutParams(LayoutParams.MATCH_PARENT, dp(18)))

        column.addView(
            TextView(context).apply {
                text = shortLabel(status)
                textSize = 11f
                gravity = Gravity.CENTER
                maxLines = 2
                setTextColor(if (reached) textColor else mutedTextColor)
            },
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(4)
            }
        )
        return column
    }

    private fun segment(color: Int?): View = View(context).apply {
        if (color != null) setBackgroundColor(color)
    }

    private fun shortLabel(status: String): String = when (status) {
        OrderStatus.WAITING_FOR_APPROVAL -> "Waiting"
        OrderStatus.READY_FOR_PICKUP -> "Ready"
        else -> status
    }

    private fun dp(value: Int): Int = (value * density).toInt()
}
