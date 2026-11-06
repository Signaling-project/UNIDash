package com.example.unidash

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.unidash.databinding.ItemCartBinding
import com.example.unidash.databinding.ItemOrderBinding
import com.example.unidash.databinding.ItemProductBinding
import com.example.unidash.databinding.ItemSellerProductBinding
import com.example.unidash.databinding.ItemShopBinding
import kotlinx.coroutines.CoroutineScope
import java.text.DateFormat
import java.util.Date

/* RecyclerView adapters for the store screens. Images load from S3 via S3ImageLoader. */

private fun <T : Any> diff(sameItem: (T, T) -> Boolean) = object : DiffUtil.ItemCallback<T>() {
    override fun areItemsTheSame(oldItem: T, newItem: T) = sameItem(oldItem, newItem)

    @Suppress("DiffUtilEquals") // All items are Kotlin data classes.
    override fun areContentsTheSame(oldItem: T, newItem: T) = oldItem == newItem
}

private fun stockText(quantity: Int): String =
    if (quantity > 0) "In stock: $quantity" else "Out of stock"

// ---------- Buyer: shops grid ----------

class ShopAdapter(
    private val scope: CoroutineScope,
    private val onShopClick: (Seller) -> Unit
) : ListAdapter<Seller, ShopAdapter.Holder>(diff { a, b -> a.uid == b.uid }) {

    class Holder(val binding: ItemShopBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(
        ItemShopBinding.inflate(LayoutInflater.from(parent.context), parent, false)
    )

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val shop = getItem(position)
        holder.binding.shopName.text = shop.displayName
        S3ImageLoader.load(holder.binding.shopImage, shop.photoUrl, scope)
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
        b.productShop.text = row.shopName
        b.productShop.isVisible = row.showShopName
        b.productPrice.text = Money.format(product.price)
        b.productStock.text = stockText(product.quantity)
        S3ImageLoader.load(b.productImage, product.imageUrl, scope)

        val inCart = row.inCart > 0
        b.addToCartButton.isVisible = !inCart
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
            "Hidden from buyers · Qty: ${product.quantity}"
        }
        S3ImageLoader.load(b.productImage, product.imageUrl, scope)

        b.root.setOnClickListener { onEdit(product) }
        b.editButton.setOnClickListener { onEdit(product) }
        b.deleteButton.setOnClickListener { onDelete(product) }
    }
}

// ---------- Seller: incoming orders ----------

class OrderAdapter(
    private val onStatusChange: (Order, String) -> Unit
) : ListAdapter<Order, OrderAdapter.Holder>(diff { a, b -> a.orderId == b.orderId }) {

    class Holder(val binding: ItemOrderBinding) : RecyclerView.ViewHolder(binding.root)

    private val dateFormat = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(
        ItemOrderBinding.inflate(LayoutInflater.from(parent.context), parent, false)
    )

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val order = getItem(position)
        val b = holder.binding

        b.orderTitle.text = "Order from ${order.buyerName.ifBlank { "a buyer" }}"
        b.orderDate.text = "${dateFormat.format(Date(order.orderDate))} · #${order.orderId.takeLast(6)}"
        b.orderStatus.text = order.orderStatus
        b.orderItems.text = order.items.joinToString("\n") {
            "${it.quantity} × ${it.productName}  —  ${Money.format(it.subtotal)}"
        }
        b.orderTotal.text = "Total: ${Money.format(order.totalPrice)}"

        val waiting = order.orderStatus == OrderStatus.WAITING_FOR_APPROVAL
        b.orderActions.isVisible = waiting
        b.acceptButton.setOnClickListener { onStatusChange(order, OrderStatus.PREPARING) }
        b.rejectButton.setOnClickListener { onStatusChange(order, OrderStatus.REJECTED) }
    }
}
