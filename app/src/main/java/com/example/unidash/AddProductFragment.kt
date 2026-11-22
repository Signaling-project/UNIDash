package com.example.unidash

import android.content.ActivityNotFoundException
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import com.example.unidash.databinding.FragmentAddProductBinding
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Add a new product, or edit an existing one when a productId argument is passed.
 *
 * Flow: pick/take a photo -> compress below 0.5 MB -> upload to S3 ->
 * save the product (with the S3 URL) to products/{productId} in Firebase.
 */
class AddProductFragment : Fragment() {

    private var _binding: FragmentAddProductBinding? = null
    private val binding get() = _binding!!

    private var sellerId: String = ""

    // The product being edited, or null when adding.
    private var existingProduct: Product? = null

    // Compressed JPEG ready to upload, if the seller picked a new image.
    private var selectedImageBytes: ByteArray? = null

    private var cameraImageUri: Uri? = null

    private val galleryPicker =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
            if (uri != null) useImage(uri)
        }

    private val cameraLauncher =
        registerForActivityResult(ActivityResultContracts.TakePicture()) { saved ->
            val uri = cameraImageUri
            if (saved && uri != null) useImage(uri)
        }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentAddProductBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        sellerId = FirebaseAuth.getInstance().currentUser?.uid ?: return

        binding.galleryButton.setOnClickListener { galleryPicker.launch("image/*") }
        binding.cameraButton.setOnClickListener { openCamera() }
        binding.saveProductButton.setOnClickListener { saveProduct() }
        binding.cancelButton.setOnClickListener { close() }

        val productId = arguments?.getString("productId")
        if (productId.isNullOrBlank()) {
            binding.formTitle.text = "Add Product"
        } else {
            binding.formTitle.text = "Edit Product"
            (activity as? androidx.appcompat.app.AppCompatActivity)?.supportActionBar?.title = "Edit Product"
            loadProduct(productId)
        }
    }

    private fun loadProduct(productId: String) {
        setBusy(true)
        StoreRepository.product(productId).get()
            .addOnSuccessListener { snapshot ->
                if (_binding == null) return@addOnSuccessListener
                setBusy(false)

                val product = snapshot.getValue(Product::class.java)

                if (product == null) {
                    toast("This product no longer exists.")
                    close()
                    return@addOnSuccessListener
                }

                // A seller may only edit their own products.
                if (product.sellerId != sellerId) {
                    toast("You can only edit your own products.")
                    close()
                    return@addOnSuccessListener
                }

                existingProduct = product
                binding.nameEditText.setText(product.productName)
                binding.descriptionEditText.setText(product.description)
                binding.categoryEditText.setText(product.category)
                binding.priceEditText.setText(
                    BigDecimal.valueOf(product.price).setScale(2, RoundingMode.HALF_UP).toPlainString()
                )
                binding.quantityEditText.setText(product.quantity.toString())
                binding.availabilitySwitch.isChecked = product.availability

                if (selectedImageBytes == null) {
                    S3ImageLoader.load(
                        binding.productImageView,
                        product.imageUrl,
                        viewLifecycleOwner.lifecycleScope
                    )
                }
            }
            .addOnFailureListener {
                if (_binding == null) return@addOnFailureListener
                setBusy(false)
                toast("Could not load product: ${it.message}")
            }
    }

    private fun openCamera() {
        try {
            val folder = File(requireContext().cacheDir, "camera").apply { mkdirs() }
            val file = File(folder, "product_${System.currentTimeMillis()}.jpg")
            val uri = FileProvider.getUriForFile(
                requireContext(),
                "${requireContext().packageName}.fileprovider",
                file
            )
            cameraImageUri = uri
            cameraLauncher.launch(uri)
        } catch (error: ActivityNotFoundException) {
            toast("No camera app is available. Use Gallery instead.")
        } catch (error: Exception) {
            toast("Could not open the camera: ${error.message}")
        }
    }

    /** Decodes, rotates and compresses the image below 0.5 MB, then previews it. */
    private fun useImage(uri: Uri) {
        val context = context ?: return
        setBusy(true)

        viewLifecycleOwner.lifecycleScope.launch {
            val bytes = withContext(Dispatchers.Default) {
                try {
                    ImageUtils.decodeSampled(context, uri)?.let { ImageUtils.compressToLimit(it) }
                } catch (error: Exception) {
                    null
                }
            }

            if (_binding == null) return@launch
            setBusy(false)

            if (bytes == null) {
                toast("That image could not be used. Please choose another photo.")
                return@launch
            }

            selectedImageBytes = bytes
            binding.productImageView.setTag(R.id.tag_image_url, null)
            binding.productImageView.setImageBitmap(
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            )
            toast("Image ready (${bytes.size / 1024} KB).")
        }
    }

    private fun saveProduct() {
        val name = binding.nameEditText.text?.toString()?.trim().orEmpty()
        val description = binding.descriptionEditText.text?.toString()?.trim().orEmpty()
        val category = binding.categoryEditText.text?.toString()?.trim().orEmpty()
        val priceText = binding.priceEditText.text?.toString()?.trim().orEmpty()
        val quantityText = binding.quantityEditText.text?.toString()?.trim().orEmpty()

        if (name.isEmpty()) {
            binding.nameEditText.error = "Product name is required"
            return
        }

        val price = priceText.toBigDecimalOrNull()
        if (price == null || price <= BigDecimal.ZERO) {
            binding.priceEditText.error = "Enter a price greater than 0"
            return
        }

        val quantity = quantityText.toIntOrNull()
        if (quantity == null || quantity < 0) {
            binding.quantityEditText.error = "Enter a quantity of 0 or more"
            return
        }

        val existing = existingProduct
        val imageBytes = selectedImageBytes

        if (existing == null && imageBytes == null) {
            toast("Please choose a product image.")
            return
        }

        if (imageBytes != null && imageBytes.size >= S3Storage.MAX_IMAGE_BYTES) {
            toast("The image must be smaller than 0.5 MB.")
            return
        }

        // Read the form now; the view may be gone by the time the upload finishes.
        val available = binding.availabilitySwitch.isChecked

        setBusy(true)

        viewLifecycleOwner.lifecycleScope.launch {
            try {
                // Editing keeps the same ID, so the record is updated instead of duplicated.
                val productId = existing?.productId ?: StoreRepository.newProductId()

                val imageUrl = if (imageBytes != null) {
                    S3Storage.uploadImage(S3Storage.productImageKey(sellerId, productId), imageBytes)
                } else {
                    existing?.imageUrl.orEmpty()
                }

                val product = Product(
                    productId = productId,
                    sellerId = sellerId,
                    productName = name,
                    description = description,
                    price = price.setScale(2, RoundingMode.HALF_UP).toDouble(),
                    quantity = quantity,
                    imageUrl = imageUrl,
                    category = category,
                    availability = available,
                    timestamp = existing?.timestamp?.takeIf { it > 0 } ?: System.currentTimeMillis()
                )

                if (existing == null) {
                    StoreRepository.saveProduct(product).awaitResult()
                } else {
                    StoreRepository.updateProduct(product, existing.quantity)
                }

                toast(if (existing == null) "Product added." else "Product updated.")
                selectedImageBytes = null
                close()
            } catch (error: Exception) {
                if (_binding != null) setBusy(false)
                toast("Could not save product: ${error.message ?: error.javaClass.simpleName}")
            }
        }
    }

    /** Returns to My Products. */
    private fun close() {
        if (!isAdded) return
        val nav = findNavController()
        if (!nav.popBackStack(R.id.sellerHomeFragment, false)) {
            nav.navigate(R.id.action_global_sellerHome)
        }
    }

    private fun setBusy(busy: Boolean) {
        if (_binding == null) return
        binding.progressBar.isVisible = busy
        binding.saveProductButton.isEnabled = !busy
        binding.galleryButton.isEnabled = !busy
        binding.cameraButton.isEnabled = !busy
    }

    private fun toast(message: String) {
        context?.let { Toast.makeText(it, message, Toast.LENGTH_SHORT).show() }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
