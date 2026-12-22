package com.i2hammad.admanagekit.billing

import android.os.Looper
import com.android.billingclient.api.AcknowledgePurchaseResponseListener
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClient.BillingResponseCode
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesResponseListener
import com.android.billingclient.api.QueryPurchasesParams
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.time.Duration
import java.util.Locale

/** What the app is told about setup and ownership, with Play's answers given by hand. */
@RunWith(RobolectricTestRunner::class)
class AppPurchaseStateTest {

    private val client = mockk<BillingClient>(relaxed = true)
    private val setups = mutableListOf<BillingClientStateListener>()
    private var ackCode = BillingResponseCode.OK
    private var owned = listOf<Purchase>()
    private lateinit var billing: AppPurchase
    private val locale = Locale.getDefault()

    @Before
    fun setUp() {
        resetSingleton()
        val builder = mockk<BillingClient.Builder>()
        mockkStatic(BillingClient::class)
        every { BillingClient.newBuilder(any()) } returns builder
        every { builder.setListener(any()) } returns builder
        every { builder.enablePendingPurchases(any()) } returns builder
        every { builder.enableAutoServiceReconnection() } returns builder
        every { builder.build() } returns client
        every { client.isReady } returns true
        every { client.startConnection(any()) } answers { setups += firstArg<BillingClientStateListener>() }
        every { client.acknowledgePurchase(any(), any()) } answers {
            secondArg<AcknowledgePurchaseResponseListener>().onAcknowledgePurchaseResponse(result(ackCode))
        }
        // Every query answers with the same list; ids only match their own product type
        every { client.queryPurchasesAsync(any<QueryPurchasesParams>(), any()) } answers {
            secondArg<PurchasesResponseListener>().onQueryPurchasesResponse(result(BillingResponseCode.OK), owned)
        }
        billing = AppPurchase.getInstance()
        billing.initBilling(
            RuntimeEnvironment.getApplication(),
            listOf(
                PurchaseItem("basic", AppPurchase.TYPE_IAP.SUBSCRIPTION),
                PurchaseItem("pro", AppPurchase.TYPE_IAP.SUBSCRIPTION),
            ),
        )
    }

    @After
    fun tearDown() {
        Locale.setDefault(locale)
        unmockkAll()
        resetSingleton()
    }

    @Test
    fun `a listener set after a failed setup still hears back`() {
        val first = mutableListOf<Int>()
        val second = mutableListOf<Int>()
        billing.setBillingListener(recorder(first), 5_000)
        finishSetup(BillingResponseCode.BILLING_UNAVAILABLE)
        assertEquals(listOf(BillingResponseCode.BILLING_UNAVAILABLE), first)

        billing.setBillingListener(recorder(second), 5_000)
        advance(5_000)
        assertEquals(listOf(BillingResponseCode.SERVICE_TIMEOUT), second)
        assertEquals("the old listener is not called again", 1, first.size)
    }

    @Test
    fun `asking for products during setup does not connect twice`() {
        billing.refreshProductDetails()
        assertEquals(1, setups.size)
    }

    @Test
    fun `a paid purchase counts even when acknowledging it fails`() {
        ackCode = BillingResponseCode.SERVICE_UNAVAILABLE
        billing.handlePurchase(purchase("pro"))
        assertTrue(billing.isPurchased)
    }

    @Test
    fun `a new subscription is active as soon as it is acknowledged`() {
        billing.handlePurchase(purchase("pro"))
        assertEquals(PurchaseResult.SubscriptionState.ACTIVE, billing.getSubscriptionState("pro"))
    }

    @Test
    fun `the app is told about a purchase once it already counts`() {
        var ownedWhenTold = false
        billing.setPurchaseListener(object : PurchaseListener {
            override fun onProductPurchased(orderId: String?, originalJson: String?) { ownedWhenTold = billing.isPurchased }
            override fun displayErrorMessage(errorMessage: String?) {}
            override fun onUserCancelBilling() {}
        })
        billing.handlePurchase(purchase("pro"))
        idle()
        assertTrue(ownedWhenTold)
    }

    @Test
    fun `a subscription on account hold is reported but grants nothing`() {
        owned = listOf(purchase("pro", suspended = true))
        finishSetup(BillingResponseCode.OK)

        assertTrue(billing.hasSubscriptionOnHold())
        assertEquals(PurchaseResult.SubscriptionState.ON_HOLD, billing.getSubscriptionState("pro"))
        assertFalse(billing.isPurchased)
        assertFalse(billing.isSubscribed)
        assertFalse(billing.isSubscribed("pro"))
        assertFalse(billing.isProductOwned("pro"))
        assertTrue(billing.ownerIdSubs.isEmpty())
    }

    @Test
    fun `an active subscription wins over the same one on hold`() {
        owned = listOf(purchase("pro", token = "old", suspended = true), purchase("pro", token = "new"))
        finishSetup(BillingResponseCode.OK)
        assertTrue(billing.isPurchased)
        assertFalse(billing.hasSubscriptionOnHold())
    }

    @Test
    fun `a verified expiry survives a refresh`() {
        owned = listOf(purchase("pro"))
        finishSetup(BillingResponseCode.OK)
        val expiry = System.currentTimeMillis() + 86_400_000L
        billing.setSubscriptionVerificationCallback { _, _, _, listener ->
            listener.onVerified(
                SubscriptionVerificationCallback.SubscriptionDetails.Builder().setExpiryTimeMillis(expiry).build()
            )
        }
        billing.verifySubscription("pro", null)
        assertEquals("only the expiry was reported", PurchaseResult.SubscriptionState.ACTIVE, billing.getSubscriptionState("pro"))

        billing.refreshPurchases()
        assertEquals(expiry, billing.getSubscriptionExpiryTime("pro"))
    }

    @Test
    fun `prices use the decimals of their own currency`() {
        Locale.setDefault(Locale.JAPAN)
        assertTrue(AppPurchase.formatPrice(4_160_000, "USD").contains("4.16"))
        Locale.setDefault(Locale.US)
        assertFalse(AppPurchase.formatPrice(500_000_000, "JPY").contains("."))
    }

    private fun purchase(id: String, token: String = "token_$id", suspended: Boolean = false) = Purchase(
        """{"orderId":"o_$token","packageName":"p","productId":"$id","productIds":["$id"],"purchaseTime":1,
           "purchaseState":0,"purchaseToken":"$token","quantity":1,"autoRenewing":true,"acknowledged":false,
           "isSuspended":$suspended,"suspended":$suspended}""",
        "sig",
    )

    private fun recorder(codes: MutableList<Int>) = object : BillingListener {
        override fun onInitBillingFinished(resultCode: Int) { codes += resultCode }
    }

    private fun finishSetup(code: Int) {
        setups.last().onBillingSetupFinished(result(code))
        idle()
    }

    private fun result(code: Int) = BillingResult.newBuilder().setResponseCode(code).setDebugMessage("test").build()

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun advance(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun resetSingleton() {
        AppPurchase::class.java.getDeclaredField("appPurchase").apply { isAccessible = true }.set(null, null)
    }
}
