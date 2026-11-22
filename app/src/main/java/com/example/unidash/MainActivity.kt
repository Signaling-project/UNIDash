package com.example.unidash

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.navigation.NavController
import androidx.navigation.NavOptions
import androidx.navigation.fragment.NavHostFragment
import androidx.navigation.ui.AppBarConfiguration
import androidx.navigation.ui.navigateUp
import androidx.navigation.ui.setupActionBarWithNavController
import com.example.unidash.databinding.ActivityMainBinding
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.DatabaseReference
import com.google.firebase.database.ValueEventListener

/**
 * Main host activity for UniDash (one app, Buyer and Seller roles).
 *
 * Manages navigation, role-based bottom tabs (kept in sync with the swipeable
 * [HomePagerFragment]), role checks, session restoration and notification entry points.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var appBarConfiguration: AppBarConfiguration
    private lateinit var binding: ActivityMainBinding
    private lateinit var navController: NavController
    private lateinit var navHostFragment: NavHostFragment
    private lateinit var bottomNav: BottomNavigationView

    // Screens that show each role's bottom tabs. Everything else has no tabs.
    private val buyerDestinations = setOf(R.id.buyerHomeFragment, R.id.productsFragment)
    private val sellerDestinations = setOf(R.id.sellerHomeFragment, R.id.addProductFragment)

    // Which role's tabs are currently loaded into the bottom bar.
    private var bottomNavRole: String? = null
    private var tabsWanted = false
    private var keyboardOpen = false

    // Tab to open once the role's home screen is showing.
    private var pendingTabId: Int? = null
    private var pendingOpenOrders = false

    // Role confirmed from Firebase for the signed-in user: uid to role.
    private var verifiedRole: Pair<String, String>? = null
    private var notificationPermissionAsked = false
    private var profileCheckedUid: String? = null

    // Live item count on the buyer's Cart tab.
    private var cartBadgeRef: DatabaseReference? = null
    private var cartBadgeUid: String? = null
    private val cartBadgeListener = object : ValueEventListener {
        override fun onDataChange(snapshot: DataSnapshot) {
            val cart = snapshot.getValue(Cart::class.java) ?: Cart()
            showCartBadge(cart.itemList.sumOf { it.quantity })
        }

        override fun onCancelled(error: DatabaseError) = showCartBadge(0)
    }

    private val authStateListener = FirebaseAuth.AuthStateListener { auth ->
        // Stop listening for order notifications when the user logs out.
        if (auth.currentUser == null) {
            verifiedRole = null
            OrderNotificationWatcher.stop()
            stopCartBadge()
        }
    }

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (!granted) {
                Toast.makeText(
                    this,
                    "Notifications are off. Enable them in Settings to get order alerts.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // One place handles system bars and the keyboard for the whole app.
        ViewCompat.setOnApplyWindowInsetsListener(binding.main) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val keyboard = insets.getInsets(WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, keyboard.bottom))

            keyboardOpen = insets.isVisible(WindowInsetsCompat.Type.ime())
            updateBottomNavVisibility()
            WindowInsetsCompat.CONSUMED
        }

        setSupportActionBar(binding.toolbar)
        NotificationHelper.ensureChannel(this)
        FirebaseAuth.getInstance().addAuthStateListener(authStateListener)

        navHostFragment = supportFragmentManager.findFragmentById(
            R.id.nav_host_fragment_content_main
        ) as NavHostFragment
        navController = navHostFragment.navController

        // Home screens are top-level: no Up arrow on them.
        appBarConfiguration = AppBarConfiguration(
            setOf(
                R.id.roleSelectionFragment,
                R.id.buyerHomeFragment,
                R.id.sellerHomeFragment
            )
        )
        setupActionBarWithNavController(navController, appBarConfiguration)
        setupBottomNavigation()

        // Only on a fresh launch, so rotating the screen does not jump back to Orders.
        if (savedInstanceState == null) {
            pendingOpenOrders = intent.getBooleanExtra(EXTRA_OPEN_ORDERS, false)
            restoreUserSession()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_OPEN_ORDERS, false)) openOrdersTab()
    }

    override fun onDestroy() {
        FirebaseAuth.getInstance().removeAuthStateListener(authStateListener)
        stopCartBadge()
        super.onDestroy()
    }

    private fun startCartBadge(uid: String) {
        if (cartBadgeUid == uid) return
        stopCartBadge()
        cartBadgeUid = uid
        cartBadgeRef = StoreRepository.cart(uid).also { it.addValueEventListener(cartBadgeListener) }
    }

    private fun stopCartBadge() {
        cartBadgeRef?.removeEventListener(cartBadgeListener)
        cartBadgeRef = null
        cartBadgeUid = null
        if (::bottomNav.isInitialized) bottomNav.removeBadge(R.id.cartFragment)
    }

    private fun showCartBadge(count: Int) {
        // The Seller menu has no Cart tab.
        if (bottomNav.menu.findItem(R.id.cartFragment) == null) return
        if (count > 0) {
            bottomNav.getOrCreateBadge(R.id.cartFragment).apply {
                number = count
                isVisible = true
            }
        } else {
            bottomNav.removeBadge(R.id.cartFragment)
        }
    }

    /** Asks for notification permission once the user is signed in (Android 13+). */
    private fun requestNotificationPermissionIfNeeded() {
        if (notificationPermissionAsked || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return
        }
        notificationPermissionAsked = true
        val granted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    // ---------- Tabs ----------

    private fun setupBottomNavigation() {
        bottomNav = binding.contentMain.bottomNav

        bottomNav.setOnItemSelectedListener { item ->
            onBottomTabSelected(item.itemId)
            true
        }

        navController.addOnDestinationChangedListener { _, destination, _ ->
            when (destination.id) {
                in buyerDestinations -> {
                    showBottomNav(UserRole.BUYER)
                    // A single shop's products belong under the Shops tab.
                    if (destination.id == R.id.productsFragment) checkTab(R.id.shopsFragment)
                    enforceRole(UserRole.BUYER)
                }

                in sellerDestinations -> {
                    showBottomNav(UserRole.SELLER)
                    if (destination.id == R.id.addProductFragment) checkTab(R.id.addProductFragment)
                    enforceRole(UserRole.SELLER)
                }

                else -> {
                    tabsWanted = false
                    updateBottomNavVisibility()
                }
            }
            invalidateOptionsMenu()
        }
    }

    private fun onBottomTabSelected(itemId: Int) {
        val role = bottomNavRole ?: return
        val homeId = homeDestination(role)
        val currentId = navController.currentDestination?.id

        // Add Product is a form, so it is a screen of its own instead of a swipe page.
        if (itemId == R.id.addProductFragment) {
            val isEditing = navController.currentBackStackEntry?.arguments
                ?.getString("productId") != null
            if (currentId != itemId || isEditing) {
                navController.navigate(
                    itemId,
                    null,
                    NavOptions.Builder().setPopUpTo(homeId, false).build()
                )
            }
            return
        }

        if (currentId == homeId) {
            currentHomePager()?.showTab(itemId)
        } else {
            pendingTabId = itemId
            if (!navController.popBackStack(homeId, false)) navController.navigate(homeId)
        }
    }

    private fun homeDestination(role: String): Int =
        if (role == UserRole.SELLER) R.id.sellerHomeFragment else R.id.buyerHomeFragment

    private fun currentHomePager(): HomePagerFragment? =
        navHostFragment.childFragmentManager.primaryNavigationFragment as? HomePagerFragment

    /** Called by the pager whenever a page becomes visible. */
    fun onHomeTabShown(menuId: Int) = checkTab(menuId)

    /** The tab the pager should open now, if another screen requested one. */
    fun consumePendingTab(role: String): Int? {
        if (pendingOpenOrders) {
            pendingOpenOrders = false
            pendingTabId = null
            return ordersTab(role)
        }
        return pendingTabId.also { pendingTabId = null }
    }

    /** Opens the signed-in role's Orders tab, from a dialog or a notification. */
    fun openOrdersTab() {
        val role = bottomNavRole
        val currentId = navController.currentDestination?.id
        when {
            // Home is not showing yet, or the user must sign in first.
            role == null || FirebaseAuth.getInstance().currentUser == null ->
                pendingOpenOrders = true

            currentId == homeDestination(role) -> currentHomePager()?.showTab(ordersTab(role))
            else -> {
                pendingOpenOrders = true
                if (!navController.popBackStack(homeDestination(role), false)) {
                    navController.navigate(homeDestination(role))
                }
            }
        }
    }

    private fun ordersTab(role: String): Int =
        if (role == UserRole.SELLER) R.id.sellerOrdersFragment else R.id.buyerOrdersFragment

    private fun checkTab(menuId: Int) {
        bottomNav.menu.findItem(menuId)?.isChecked = true
    }

    private fun showBottomNav(role: String) {
        if (bottomNavRole != role) {
            bottomNav.menu.clear()
            bottomNav.inflateMenu(
                if (role == UserRole.BUYER) R.menu.menu_buyer_nav else R.menu.menu_seller_nav
            )
            bottomNavRole = role
        }
        tabsWanted = true
        updateBottomNavVisibility()
    }

    /** The tabs hide while typing, leaving more room for the form. */
    private fun updateBottomNavVisibility() {
        if (::bottomNav.isInitialized) bottomNav.isVisible = tabsWanted && !keyboardOpen
    }

    // ---------- Role checks ----------

    /**
     * Makes sure the signed-in user really has [requiredRole] before showing a
     * role-only screen. Users without a session or with the other role are
     * sent back to role selection. The role is fetched once per user.
     * Once verified, starts the order notification watcher for that user.
     */
    private fun enforceRole(requiredRole: String) {
        val auth = FirebaseAuth.getInstance()
        val user = auth.currentUser

        if (user == null) {
            verifiedRole = null
            OrderNotificationWatcher.stop()
            leaveProtectedArea("Please log in first.")
            return
        }

        val cached = verifiedRole
        if (cached != null && cached.first == user.uid) {
            if (cached.second != requiredRole) {
                auth.signOut()
                verifiedRole = null
                leaveProtectedArea("This screen is not available for your account.")
            } else {
                onRoleVerified(user.uid, requiredRole)
            }
            return
        }

        StoreRepository.user(user.uid).child("role").get()
            .addOnSuccessListener { snapshot ->
                if (isFinishing || isDestroyed) return@addOnSuccessListener

                val role = snapshot.getValue(String::class.java)

                // The user may have signed out while we waited.
                if (auth.currentUser?.uid != user.uid) return@addOnSuccessListener

                // An empty read proves nothing, so it must never end the user's session.
                if (role == null) {
                    Toast.makeText(
                        this,
                        "Could not confirm your account. Please try again.",
                        Toast.LENGTH_LONG
                    ).show()
                    return@addOnSuccessListener
                }

                if (role == UserRole.BUYER || role == UserRole.SELLER) {
                    verifiedRole = user.uid to role
                }

                if (role != requiredRole) {
                    auth.signOut()
                    verifiedRole = null
                    leaveProtectedArea("This screen is not available for your account.")
                } else {
                    onRoleVerified(user.uid, requiredRole)
                }
            }
            .addOnFailureListener { error ->
                if (isFinishing || isDestroyed) return@addOnFailureListener

                Toast.makeText(
                    this,
                    "Could not verify your account: ${error.message}",
                    Toast.LENGTH_LONG
                ).show()
            }
    }

    private fun onRoleVerified(uid: String, role: String) {
        if (profileCheckedUid != uid) {
            profileCheckedUid = uid
            StoreRepository.ensureUserFields(uid, role, FirebaseAuth.getInstance().currentUser?.email)
        }
        OrderNotificationWatcher.start(applicationContext, uid, role)
        if (role == UserRole.BUYER) startCartBadge(uid) else stopCartBadge()
        requestNotificationPermissionIfNeeded()
    }

    private fun leaveProtectedArea(message: String) {
        // Navigate after the current navigation event has finished.
        binding.root.post {
            if (isFinishing || isDestroyed) return@post
            if (navController.currentDestination?.id == R.id.roleSelectionFragment) return@post

            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            navController.navigate(R.id.action_global_roleSelection)
        }
    }

    private fun restoreUserSession() {
        val auth = FirebaseAuth.getInstance()
        val user = auth.currentUser ?: return

        StoreRepository.user(user.uid).child("role").get()
            .addOnSuccessListener { snapshot ->
                if (isFinishing || isDestroyed) return@addOnSuccessListener

                // Only redirect if the app is still on role selection.
                if (navController.currentDestination?.id != R.id.roleSelectionFragment) {
                    return@addOnSuccessListener
                }

                when (snapshot.getValue(String::class.java)) {
                    UserRole.BUYER -> navController.navigate(
                        R.id.action_roleSelectionFragment_to_buyerFragment
                    )

                    UserRole.SELLER -> navController.navigate(
                        R.id.action_roleSelectionFragment_to_sellerFragment
                    )

                    null -> Toast.makeText(
                        this,
                        "Could not confirm your account. Please reopen the app.",
                        Toast.LENGTH_LONG
                    ).show()

                    else -> {
                        auth.signOut()
                        Toast.makeText(
                            this,
                            "Please sign in again and choose the correct role.",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
            .addOnFailureListener { error ->
                if (isFinishing || isDestroyed) return@addOnFailureListener

                Toast.makeText(
                    this,
                    "Could not restore your session: ${error.message}",
                    Toast.LENGTH_LONG
                ).show()
            }
    }

    // ---------- Toolbar ----------

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_main, menu)
        return true
    }

    /** The call button only appears on signed-in screens. */
    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        val destinationId = navController.currentDestination?.id
        menu.findItem(R.id.action_voip)?.isVisible =
            FirebaseAuth.getInstance().currentUser != null &&
                    (destinationId in buyerDestinations || destinationId in sellerDestinations)
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            R.id.action_voip -> {
                if (FirebaseAuth.getInstance().currentUser == null) {
                    Toast.makeText(this, "Please log in first.", Toast.LENGTH_SHORT).show()
                } else if (navController.currentDestination?.id != R.id.voipFragment) {
                    navController.navigate(R.id.voipFragment)
                }
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    override fun onSupportNavigateUp(): Boolean {
        return if (navController.currentDestination?.id == R.id.loginFragment) {
            navController.navigate(R.id.roleSelectionFragment)
            true
        } else {
            navController.navigateUp(appBarConfiguration) || super.onSupportNavigateUp()
        }
    }

    companion object {
        const val EXTRA_OPEN_ORDERS = "com.example.unidash.OPEN_ORDERS"
    }
}
