package com.example.unidash

import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentContainerView
import androidx.navigation.fragment.NavHostFragment
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.textfield.TextInputLayout
import com.google.firebase.FirebaseApp
import com.google.firebase.database.FirebaseDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Opens the app's real screens with its real theme, to catch crashes that only happen
 * at runtime. Firebase stays offline and nobody signs in, so no live data is touched.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class UiSmokeTest {

    /** Minimal host with the real navigation graph, without MainActivity's role redirect. */
    class HostActivity : AppCompatActivity() {
        lateinit var navHost: NavHostFragment

        override fun onCreate(savedInstanceState: Bundle?) {
            setTheme(R.style.Theme_UNIDash)
            super.onCreate(savedInstanceState)
            setContentView(FragmentContainerView(this).apply { id = HOST_ID })
            navHost = NavHostFragment.create(R.navigation.nav_graph)
            supportFragmentManager.beginTransaction()
                .replace(HOST_ID, navHost)
                .setPrimaryNavigationFragment(navHost)
                .commitNow()
        }
    }

    @Before
    fun keepFirebaseOffline() {
        val context = RuntimeEnvironment.getApplication()
        if (FirebaseApp.getApps(context).isEmpty()) FirebaseApp.initializeApp(context)
        FirebaseDatabase.getInstance().goOffline()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun layOut(view: View) {
        view.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY)
        )
        view.layout(0, 0, 1080, 1920)
        idle()
    }

    private fun openHost() = Robolectric.buildActivity(HostActivity::class.java).setup().get()

    private fun visitedPages(activity: HostActivity, destination: Int, count: Int): Set<Class<out Fragment>> {
        activity.navHost.navController.navigate(destination)
        activity.navHost.childFragmentManager.executePendingTransactions()
        idle()

        val home = activity.navHost.childFragmentManager.primaryNavigationFragment as HomePagerFragment
        val root = activity.window.decorView
        val pager = home.requireView() as ViewPager2
        assertEquals(count, pager.adapter?.itemCount)

        val seen = linkedSetOf<Class<out Fragment>>()
        for (index in 0 until count) {
            pager.setCurrentItem(index, false)
            layOut(root)
            home.childFragmentManager.fragments.forEach { seen += it.javaClass }
        }
        return seen
    }

    @Test
    fun everyLayout_inflatesWithTheAppTheme() {
        val activity = openHost()
        val parent = FrameLayout(activity)
        val skipped = setOf("activity_main", "content_main") // Covered by the launch test.

        val layouts = R.layout::class.java.fields.filter { it.name !in skipped }
        assertTrue(layouts.size >= 15)
        layouts.forEach { field ->
            val view = activity.layoutInflater.inflate(field.getInt(null), parent, false)
            assertNotNull(field.name, view)
        }
    }

    @Test
    fun mainActivity_launchesOnRoleSelectionWithoutTabs() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        idle()
        assertNotNull(activity.findViewById<View>(R.id.buyerButton))
        assertFalse(activity.findViewById<View>(R.id.bottomNav).isVisible)
    }

    @Test
    fun buyerHome_hasSwipeablePagesIncludingOrders() {
        val seen = visitedPages(openHost(), R.id.buyerHomeFragment, 5)
        assertTrue(ShopsFragment::class.java in seen)
        assertTrue(ProductsFragment::class.java in seen)
        assertTrue(CartFragment::class.java in seen)
        assertTrue(BuyerOrdersFragment::class.java in seen)
        assertTrue(BuyerFragment::class.java in seen)
    }

    @Test
    fun sellerHome_hasSwipeablePages() {
        val seen = visitedPages(openHost(), R.id.sellerHomeFragment, 3)
        assertTrue(SellerProductsFragment::class.java in seen)
        assertTrue(SellerOrdersFragment::class.java in seen)
        assertTrue(SellerFragment::class.java in seen)
    }

    @Test
    fun returningFromAShop_restoresTheSwipePager() {
        val activity = openHost()
        val nav = activity.navHost.navController
        val fragments = activity.navHost.childFragmentManager
        nav.navigate(R.id.buyerHomeFragment)
        fragments.executePendingTransactions()
        idle()

        val firstHome = fragments.primaryNavigationFragment as HomePagerFragment
        (firstHome.requireView() as ViewPager2).setCurrentItem(1, false)
        layOut(activity.window.decorView)

        nav.navigate(
            R.id.action_shopsFragment_to_productsFragment,
            Bundle().apply {
                putString("sellerId", "seller1")
                putString("shopName", "Shop")
            }
        )
        fragments.executePendingTransactions()
        idle()
        assertEquals(R.id.productsFragment, nav.currentDestination?.id)

        assertTrue(nav.popBackStack())
        fragments.executePendingTransactions()
        layOut(activity.window.decorView)

        assertEquals(R.id.buyerHomeFragment, nav.currentDestination?.id)
        val home = fragments.primaryNavigationFragment as HomePagerFragment
        assertEquals(1, (home.requireView() as ViewPager2).currentItem)
    }

    @Test
    fun voipScreen_opensAndRejectsInvalidInput() {
        val controller = Robolectric.buildActivity(HostActivity::class.java).setup()
        val activity = controller.get()
        activity.navHost.navController.navigate(R.id.voipFragment)
        activity.navHost.childFragmentManager.executePendingTransactions()
        idle()

        val ip = activity.findViewById<EditText>(R.id.ipEditText)
        val port = activity.findViewById<EditText>(R.id.portEditText)
        val call = activity.findViewById<Button>(R.id.callButton)
        val ipLayout = activity.findViewById<TextInputLayout>(R.id.ipLayout)
        val portLayout = activity.findViewById<TextInputLayout>(R.id.portLayout)
        val status = activity.findViewById<TextView>(R.id.statusTitle)

        assertEquals("5060", port.text.toString())
        assertEquals("Ready", status.text.toString())

        ip.setText("999.1.1.1")
        port.setText("70000")
        call.performClick()
        idle()

        assertNotNull(ipLayout.error)
        assertNotNull(portLayout.error)
        assertEquals("Ready", status.text.toString())

        ip.setText("192.168.1.20")
        port.setText("5060")
        idle()
        assertNull(ipLayout.error)
        assertNull(portLayout.error)

        controller.pause().stop().destroy()
    }

    private fun bindOrder(role: String, order: Order, onChange: ((Order, String) -> Unit)?): View {
        val activity = openHost()
        val adapter = OrderAdapter(role, onChange)
        adapter.submitList(listOf(order))
        val parent = FrameLayout(activity) as ViewGroup
        val holder = adapter.onCreateViewHolder(parent, 0)
        adapter.onBindViewHolder(holder, 0)
        return holder.itemView
    }

    private val sampleOrder = Order(
        orderId = "order123456",
        buyerName = "Buyer",
        sellerName = "Shop",
        items = listOf(OrderItem("p1", "Milk", 10.0, 2, "", 20.0)),
        deliveryOption = DeliveryOption.DELIVERY,
        deliveryAddress = "12 Tahrir Street",
        deliveryFee = 25.0,
        subtotal = 20.0,
        totalPrice = 45.0,
        orderDate = 1L
    )

    @Test
    fun sellerCard_showsTheCorrectNextAction() {
        val changes = mutableListOf<String>()
        val card = bindOrder(
            UserRole.SELLER,
            sampleOrder.copy(orderStatus = OrderStatus.PREPARING)
        ) { _, status -> changes += status }

        val advance = card.findViewById<Button>(R.id.advanceStatusButton)
        assertTrue(advance.isVisible)
        assertEquals("Start Delivering", advance.text.toString())
        assertFalse(card.findViewById<View>(R.id.acceptButton).isVisible)

        advance.performClick()
        assertEquals(listOf(OrderStatus.DELIVERING), changes)
    }

    @Test
    fun buyerCard_isReadOnlyAndShowsBreakdown() {
        val card = bindOrder(UserRole.BUYER, sampleOrder, null)

        assertFalse(card.findViewById<View>(R.id.orderActions).isVisible)
        assertTrue(card.findViewById<View>(R.id.orderTimeline).isVisible)
        assertEquals("12 Tahrir Street", card.findViewById<TextView>(R.id.orderAddress).text.toString())
        assertEquals("Total: EGP 45.00", card.findViewById<TextView>(R.id.orderTotal).text.toString())
    }

    @Test
    fun rejectedCard_hidesTimelineAndActions() {
        val card = bindOrder(
            UserRole.SELLER,
            sampleOrder.copy(orderStatus = OrderStatus.REJECTED)
        ) { _, _ -> }

        assertFalse(card.findViewById<View>(R.id.orderTimeline).isVisible)
        assertFalse(card.findViewById<View>(R.id.orderActions).isVisible)
    }

    private companion object {
        const val HOST_ID = 0x7f0f0001
    }
}
