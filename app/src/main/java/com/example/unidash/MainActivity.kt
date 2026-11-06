package com.example.unidash

import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.activity.enableEdgeToEdge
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
import com.google.firebase.database.FirebaseDatabase

class MainActivity : AppCompatActivity() {

    private lateinit var appBarConfiguration: AppBarConfiguration
    private lateinit var binding: ActivityMainBinding
    private lateinit var navController: NavController
    private lateinit var bottomNav: BottomNavigationView

    // Screens each role may open. Everything else (login, sign-up, ...) has no tabs.
    private val buyerDestinations = setOf(
        R.id.shopsFragment,
        R.id.productsFragment,
        R.id.cartFragment,
        R.id.buyerFragment
    )
    private val sellerDestinations = setOf(
        R.id.sellerProductsFragment,
        R.id.addProductFragment,
        R.id.sellerOrdersFragment,
        R.id.sellerFragment
    )

    // Which role's tabs are currently loaded into the bottom bar.
    private var bottomNavRole: String? = null

    // Role confirmed from Firebase for the signed-in user: uid to role.
    private var verifiedRole: Pair<String, String>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.main) { v, insets ->
            val systemBars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars()
            )

            v.setPadding(
                systemBars.left,
                systemBars.top,
                systemBars.right,
                systemBars.bottom
            )

            insets
        }

        setSupportActionBar(binding.toolbar)

        val navHostFragment =
            supportFragmentManager.findFragmentById(
                R.id.nav_host_fragment_content_main
            ) as NavHostFragment

        // Use the NavController from the NavHostFragment.
        navController = navHostFragment.navController

        // Tab screens are top-level: no Up arrow on them.
        appBarConfiguration = AppBarConfiguration(
            setOf(
                R.id.roleSelectionFragment,
                R.id.shopsFragment,
                R.id.cartFragment,
                R.id.buyerFragment,
                R.id.sellerProductsFragment,
                R.id.sellerOrdersFragment,
                R.id.sellerFragment
            )
        )
        setupActionBarWithNavController(
            navController,
            appBarConfiguration
        )

        setupBottomNavigation()

        if (savedInstanceState == null) {
            restoreUserSession()
        }
    }

    private fun setupBottomNavigation() {
        bottomNav = binding.contentMain.bottomNav

        // The root view already pads for the system bars; stop the bar adding it twice.
        ViewCompat.setOnApplyWindowInsetsListener(bottomNav) { _, insets -> insets }

        bottomNav.setOnItemSelectedListener { item ->
            // Already on this tab — unless it is showing one shop or editing a
            // product, in which case open the tab's normal screen.
            val currentArgs = navController.currentBackStackEntry?.arguments
            val isTabRoot = currentArgs?.getString("sellerId") == null &&
                    currentArgs?.getString("productId") == null

            if (navController.currentDestination?.id == item.itemId && isTabRoot) {
                return@setOnItemSelectedListener true
            }

            val home = if (bottomNavRole == UserRole.SELLER) {
                R.id.sellerProductsFragment
            } else {
                R.id.shopsFragment
            }

            val options = NavOptions.Builder()
                .setLaunchSingleTop(true)
                .setPopUpTo(home, false)
                .build()

            navController.navigate(item.itemId, null, options)
            true
        }


        navController.addOnDestinationChangedListener { _, destination, _ ->
            when (destination.id) {
                in buyerDestinations -> {
                    showBottomNav(UserRole.BUYER, destination.id)
                    enforceRole(UserRole.BUYER)
                }

                in sellerDestinations -> {
                    showBottomNav(UserRole.SELLER, destination.id)
                    enforceRole(UserRole.SELLER)
                }

                else -> bottomNav.isVisible = false
            }
        }
    }

    private fun showBottomNav(role: String, destinationId: Int) {
        if (bottomNavRole != role) {
            bottomNav.menu.clear()
            bottomNav.inflateMenu(
                if (role == UserRole.BUYER) R.menu.menu_buyer_nav else R.menu.menu_seller_nav
            )
            bottomNavRole = role
        }

        bottomNav.menu.findItem(destinationId)?.isChecked = true
        bottomNav.isVisible = true
    }

    /**
     * Makes sure the signed-in user really has [requiredRole] before showing a
     * role-only screen. Users without a session or with the other role are
     * sent back to role selection. The role is fetched once per user.
     */
    private fun enforceRole(requiredRole: String) {
        val auth = FirebaseAuth.getInstance()
        val user = auth.currentUser

        if (user == null) {
            verifiedRole = null
            leaveProtectedArea("Please log in first.")
            return
        }

        val cached = verifiedRole
        if (cached != null && cached.first == user.uid) {
            if (cached.second != requiredRole) {
                auth.signOut()
                verifiedRole = null
                leaveProtectedArea("This screen is not available for your account.")
            }
            return
        }

        StoreRepository.user(user.uid).child("role").get()
            .addOnSuccessListener { snapshot ->
                if (isFinishing || isDestroyed) return@addOnSuccessListener

                val role = snapshot.getValue(String::class.java)

                // The user may have signed out while we waited.
                if (auth.currentUser?.uid != user.uid) return@addOnSuccessListener

                if (role == UserRole.BUYER || role == UserRole.SELLER) {
                    verifiedRole = user.uid to role
                }

                if (role != requiredRole) {
                    auth.signOut()
                    verifiedRole = null
                    leaveProtectedArea("This screen is not available for your account.")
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

        FirebaseDatabase.getInstance().reference
            .child("users")
            .child(user.uid)
            .child("role")
            .get()
            .addOnSuccessListener { snapshot ->

                if (isFinishing || isDestroyed) {
                    return@addOnSuccessListener
                }

                // Only redirect if the app is still on role selection.
                if (navController.currentDestination?.id !=
                    R.id.roleSelectionFragment
                ) {
                    return@addOnSuccessListener
                }

                when (snapshot.getValue(String::class.java)) {
                    "buyer" -> {
                        navController.navigate(
                            R.id.action_roleSelectionFragment_to_buyerFragment
                        )
                    }

                    "seller" -> {
                        navController.navigate(
                            R.id.action_roleSelectionFragment_to_sellerFragment
                        )
                    }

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
                if (isFinishing || isDestroyed) {
                    return@addOnFailureListener
                }

                Toast.makeText(
                    this,
                    "Could not restore your session: ${error.message}",
                    Toast.LENGTH_LONG
                ).show()
            }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_main, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            R.id.action_settings -> true
            else -> super.onOptionsItemSelected(item)
        }
    }

    override fun onSupportNavigateUp(): Boolean {
        return if (
            navController.currentDestination?.id == R.id.loginFragment
        ) {
            navController.navigate(R.id.roleSelectionFragment)
            true
        } else {
            navController.navigateUp(appBarConfiguration) ||
                    super.onSupportNavigateUp()
        }
    }
}
