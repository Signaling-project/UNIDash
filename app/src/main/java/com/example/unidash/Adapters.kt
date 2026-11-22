package com.example.unidash

import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.unidash.databinding.ItemCartBinding
import com.example.unidash.databinding.ItemOrderBinding
import com.example.unidash.databinding.ItemProductBinding
import com.example.unidash.databinding.ItemSellerProductBinding
import com.example.unidash.databinding.ItemShopBinding
import com.google.android.material.color.MaterialColors
import kotlinx.coroutines.CoroutineScope
import java.text.DateFormat
import java.util.Date

/* RecyclerView adapters for the store screens. Images load from S3 via S3ImageLoader. */

private fun <T : Any> diff(sameItem: (T, T) -> Boolean) = object : DiffUtil.ItemCallback<T>() {
    override fun areItemsTheSame(oldItem: T, newItem: T) = sameItem(oldItem, newItem)

    @Suppress("DiffUtilEquals") // All items are Kotlin data classes.
    override fun areContentsTheSame(oldItem: T, newItem: T) = oldItem == newItem
}

internal const val LOW_STOCK_BADGE_LIMIT = 3

private fun stockText(quantity: Int): String = when {
    quantity <= 0 -> "Out of stock"
    quantity <= LOW_STOCK_BADGE_LIMIT -> "Only $quantity left"
    else -> "In stock: $quantity"
}

/** Colors a pill-shaped label using two theme color attributes. */
private fun tintBadge(view: TextView, backgroundAttr: Int, foregroundAttr: Int) {
    ViewCompat.setBackgroundTintList(
        view,
        ColorStateList.valueOf(MaterialColors.getColor(view, backgroundAttr))
    )
    view.setTextColor(MaterialColors.getColor(view, foregroundAttr))
}

/** Green-teal when stocked, amber when low, red when sold out. */
private fun styleStockBadge(view: TextView, quantity: Int) {
    when {
        quantity <= 0 -> tintBadge(
            view,
            com.google.android.material.R.attr.colorErrorContainer,
            com.google.android.material.R.attr.colorOnErrorContainer
        )
        quantity <= LOW_STOCK_BADGE_LIMIT -> tintBadge(
            view,
            com.google.android.material.R.attr.colorTertiaryContainer,
            com.google.android.material.R.attr.colorOnTertiaryContainer
        )
        else -> tintBadge(
            view,
            com.google.android.material.R.attr.colorPrimaryContainer,
            com.google.android.material.R.attr.colorOnPrimaryContainer
        )
    }
}

// ---------- Buyer: shops grid ----------

class ShopAdapter(
    private val scope: CoroutineScope,
    private val onShopClick: (Seller) -> Unit
) : ListAdapter<Seller, ShopAdapter.Holder>(diff { a, b -> a.uid == b.uid }) {

    class Holder(val binding: ItemShopBinding) : RecyclerView.ViewHolder(binding.root)

    private var photos: Map<String, Int> = emptyMap()

    /** Photos are assigned across [all] shops, so searching does not change them. */
    fun submitShops(all: List<Seller>, visible: List<Seller>) {
        photos = ShopPhotos.assign(all)
        submitList(visible)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(
        ItemShopBinding.inflate(LayoutInflater.from(parent.context), parent, false)
    )

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val shop = getItem(position)
        val photo = photos[shop.uid] ?: ShopPhotos.fallback
        holder.binding.shopName.text = ShopPhotos.prettyName(shop.displayName)
        holder.binding.shopTagline.text = ShopPhotos.tagline(photo)
        S3ImageLoader.load(
            holder.binding.shopImage,
            ShopPhotos.uploadedUrl(shop),
            scope,
            photo
        )
        holder.binding.root.setOnClickListener { onShopClick(shop) }
    }
}

// ---------- Buyer: products grid ----------

/** A product plus how many of it the buyer already has in the cart. */
data class ProductRow(
    val product: Product,
    val shopName: String,
    val inCart: Int,
    val showShopName: Boolean
)

class ProductAdapter(
    private val scope: CoroutineScope,
    private val onQuantityChange: (ProductRow, Int) -> Unit
) : ListAdapter<ProductRow, ProductAdapter.Holder>(diff { a, b -> a.product.productId == b.product.productId }) {

    class Holder(val binding: ItemProductBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(
        ItemProductBinding.inflate(LayoutInflater.from(parent.context), parent, false)
    )

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val row = getItem(position)
        val product = row.product
        val b = holder.binding

        b.productName.text = product.productName
        b.productShop.text = ShopPhotos.prettyName(row.shopName)
        b.productShop.isVisible = row.showShopName
        b.productPrice.text = Money.format(product.price)
        b.productStock.text = stockText(product.quantity)
        styleStockBadge(b.productStock, product.quantity)
        S3ImageLoader.load(b.productImage, product.imageUrl, scope)

        val inCart = row.inCart > 0
        b.addToCartButton.isVisible = !inCart
        b.addToCartButton.isEnabled = product.isPurchasable
        b.addToCartButton.text = if (product.isPurchasable) "Add to Cart" else "Unavailable"
        b.quantityStepper.isVisible = inCart
        b.quantityText.text = row.inCart.toString()
        b.increaseButton.isEnabled = row.inCart < product.quantity

        b.addToCartButton.setOnClickListener { onQuantityChange(row, 1) }
        b.increaseButton.setOnClickListener { onQuantityChange(row, row.inCart + 1) }
        b.decreaseButton.setOnClickListener { onQuantityChange(row, row.inCart - 1) }
    }
}

// ---------- Buyer: cart list ----------

class CartAdapter(
    private val scope: CoroutineScope,
    private val onQuantityChange: (OrderItem, Int) -> Unit,
    private val onRemove: (OrderItem) -> Unit
) : ListAdapter<OrderItem, CartAdapter.Holder>(diff { a, b -> a.productId == b.productId }) {

    class Holder(val binding: ItemCartBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(
        ItemCartBinding.inflate(LayoutInflater.from(parent.context), parent, false)
    )

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val item = getItem(position)
        val b = holder.binding

        b.itemName.text = item.productName
        b.itemUnitPrice.text = "Unit price: ${Money.format(item.price)}"
        b.itemSubtotal.text = "Subtotal: ${Money.format(Money.round(item.price * item.quantity))}"
        b.quantityText.text = item.quantity.toString()
        S3ImageLoader.load(b.itemImage, item.imageUrl, scope)

        b.increaseButton.setOnClickListener { onQuantityChange(item, item.quantity + 1) }
        b.decreaseButton.setOnClickListener { onQuantityChange(item, item.quantity - 1) }
        b.removeButton.setOnClickListener { onRemove(item) }
    }
}

// ---------- Seller: own products grid ----------

class SellerProductAdapter(
    private val scope: CoroutineScope,
    private val onEdit: (Product) -> Unit,
    private val onDelete: (Product) -> Unit
) : ListAdapter<Product, SellerProductAdapter.Holder>(diff { a, b -> a.productId == b.productId }) {

    class Holder(val binding: ItemSellerProductBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(
        ItemSellerProductBinding.inflate(LayoutInflater.from(parent.context), parent, false)
    )

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val product = getItem(position)
        val b = holder.binding

        b.productName.text = product.productName
        b.productPrice.text = Money.format(product.price)
        b.productStock.text = if (product.availability) {
            stockText(product.quantity)
        } else {
            "Hidden · Qty: ${product.quantity}"
        }
        if (product.availability) {
            styleStockBadge(b.productStock, product.quantity)
        } else {
            tintBadge(
                b.productStock,
                com.google.android.material.R.attr.colorSecondaryContainer,
                com.google.android.material.R.attr.colorOnSecondaryContainer
            )
        }
        S3ImageLoader.load(b.productImage, product.imageUrl, scope)

        b.root.setOnClickListener { onEdit(product) }
        b.editButton.setOnClickListener { onEdit(product) }
        b.deleteButton.setOnClickListener { onDelete(product) }
    }
}

// ---------- Orders (Buyer and Seller) ----------

/**
 * Shows orders to either role. Sellers get the action buttons;
 * pass a null [onStatusChange] for the buyer's read-only list.
 */
class OrderAdapter(
    private val viewerRole: String,
    private val onStatusChange: ((Order, String) -> Unit)? = null
) : ListAdapter<Order, OrderAdapter.Holder>(diff { a, b -> a.orderId == b.orderId }) {

    class Holder(val binding: ItemOrderBinding) : RecyclerView.ViewHolder(binding.root)

    private val dateFormat = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(
        ItemOrderBinding.inflate(LayoutInflater.from(parent.context), parent, false)
    )

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val order = getItem(position)
        val b = holder.binding
        val isDelivery = order.deliveryOption == DeliveryOption.DELIVERY

        b.orderTitle.text = if (viewerRole == UserRole.SELLER) {
            "Order from ${order.buyerName.ifBlank { "a buyer" }}"
        } else {
            order.sellerName.ifBlank { "Shop order" }
        }
        b.orderDate.text = "${dateFormat.format(Date(order.orderDate))} · #${order.orderId.takeLast(6)}"
        b.orderStatus.text = order.orderStatus
        styleStatusBadge(b.orderStatus, order.orderStatus)
        b.orderTimeline.bind(order.orderStatus, order.deliveryOption)

        b.orderMethod.text = if (isDelivery) "Delivery" else "Pickup from the shop"
        b.orderAddress.isVisible = isDelivery && order.deliveryAddress.isNotBlank()
        b.orderAddress.text = order.deliveryAddress
        b.orderItems.text = order.items.joinToString("\n") {
            "${it.quantity} × ${it.productName}  —  ${Money.format(it.subtotal)}"
        }
        b.orderSubtotal.text = "Subtotal: ${Money.format(order.itemsSubtotal)}"
        b.orderFee.text = "Delivery fee: ${Money.format(order.deliveryFee)}"
        b.orderTotal.text = "Total: ${Money.format(order.totalPrice)}"

        bindSellerActions(b, order)
    }

    private fun bindSellerActions(b: ItemOrderBinding, order: Order) {
        val onChange = onStatusChange
        if (onChange == null) {
            b.orderActions.isVisible = false
            return
        }

        val isWaiting = order.orderStatus == OrderStatus.WAITING_FOR_APPROVAL
        val nextStatus = OrderWorkflow.nextStatus(order.orderStatus, order.deliveryOption)

        b.rejectButton.isVisible = isWaiting
        b.acceptButton.isVisible = isWaiting
        b.advanceStatusButton.isVisible = !isWaiting && nextStatus != null
        b.advanceStatusButton.text =
            OrderWorkflow.advanceActionLabel(order.orderStatus, order.deliveryOption)
        b.orderActions.isVisible = nextStatus != null

        b.acceptButton.setOnClickListener { onChange(order, OrderStatus.PREPARING) }
        b.rejectButton.setOnClickListener { onChange(order, OrderStatus.REJECTED) }
        b.advanceStatusButton.setOnClickListener {
            if (nextStatus != null) onChange(order, nextStatus)
        }
    }

    private fun styleStatusBadge(view: TextView, status: String) {
        val (background, foreground) = when (status) {
            OrderStatus.REJECTED -> com.google.android.material.R.attr.colorErrorContainer to
                    com.google.android.material.R.attr.colorOnErrorContainer
            OrderStatus.DELIVERED -> com.google.android.material.R.attr.colorPrimaryContainer to
                    com.google.android.material.R.attr.colorOnPrimaryContainer
            OrderStatus.WAITING_FOR_APPROVAL -> com.google.android.material.R.attr.colorTertiaryContainer to
                    com.google.android.material.R.attr.colorOnTertiaryContainer
            else -> com.google.android.material.R.attr.colorSecondaryContainer to
                    com.google.android.material.R.attr.colorOnSecondaryContainer
        }
        tintBadge(view, background, foreground)
    }
}
