package com.i2hammad.admanagekit.billing

import android.app.Activity
import android.os.Looper
import com.android.billingclient.api.AcknowledgePurchaseResponseListener
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClient.BillingResponseCode
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingConfig
import com.android.billingclient.api.BillingConfigResponseListener
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.ConsumeResponseListener
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.ProductDetailsFactory
import com.android.billingclient.api.ProductDetailsFactory.Offer
import com.android.billingclient.api.ProductDetailsFactory.OneTimeOffer
import com.android.billingclient.api.ProductDetailsFactory.Phase
import com.android.billingclient.api.ProductDetailsResponseListener
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesResponseListener
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.QueryProductDetailsResult
import com.android.billingclient.api.QueryPurchasesParams
import com.android.billingclient.api.SubscriptionManagementActionFlowParams
import com.android.billingclient.api.SubscriptionManagementActionFlowParams.SubscriptionManagementAction
import com.android.billingclient.api.SubscriptionManagementActionFlowResponse
import com.android.billingclient.api.SubscriptionManagementActionFlowResponseListener
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** Bundles, pending purchases, typed errors, the billing country and managing a subscription. */
@RunWith(RobolectricTestRunner::class)
class AppPurchaseFeaturesTest {

    private val client = mockk<BillingClient>(relaxed = true)
    private val updates = slot<PurchasesUpdatedListener>()
    private val setup = slot<BillingClientStateListener>()
    private val errors = mutableListOf<BillingError>()
    private val pending = mutableListOf<PurchaseResult>()
    private var bought = 0
    private var owned = listOf<Purchase>()
    private var launchResult = result(BillingResponseCode.OK)
    private lateinit var billing: AppPurchase
    private lateinit var activity: Activity

    @Before
    fun setUp() {
        resetSingleton()
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val builder = mockk<BillingClient.Builder>()
        mockkStatic(BillingClient::class)
        every { BillingClient.newBuilder(any()) } returns builder
        every { builder.setListener(capture(updates)) } returns builder
        every { builder.enablePendingPurchases(any()) } returns builder
        every { builder.enableAutoServiceReconnection() } returns builder
        every { builder.build() } returns client
        every { client.isReady } returns true
        every { client.startConnection(capture(setup)) } answers {}
        every { client.launchBillingFlow(any(), any()) } answers { launchResult }
        every { client.acknowledgePurchase(any(), any()) } answers {
            secondArg<AcknowledgePurchaseResponseListener>().onAcknowledgePurchaseResponse(result(BillingResponseCode.OK))
        }
        every { client.queryPurchasesAsync(any<QueryPurchasesParams>(), any()) } answers {
            secondArg<PurchasesResponseListener>().onQueryPurchasesResponse(result(BillingResponseCode.OK), owned)
        }
        val details = listOf(
            sub("base", "P1M"), sub("addon", "P1M"), sub("yearly", "P1Y"),
            sub("prepaid", "P1M", ProductDetailsFactory.NON_RECURRING),
            oneTime("theme"), oneTime("font"), oneTime("coins"),
        )
        every { client.queryProductDetailsAsync(any(), any()) } answers {
            secondArg<ProductDetailsResponseListener>().onProductDetailsResponse(
                result(BillingResponseCode.OK), QueryProductDetailsResult.create(details, emptyList()),
            )
        }
        billing = AppPurchase.getInstance()
        billing.setBillingEventListener(object : BillingEventListener {
            override fun onBillingError(error: BillingError) { errors += error }
            override fun onPurchasePending(purchase: PurchaseResult) { pending += purchase }
        })
        billing.setPurchaseListener(object : PurchaseListener {
            override fun onProductPurchased(orderId: String?, originalJson: String?) { bought++ }
            override fun displayErrorMessage(errorMessage: String?) {}
            override fun onUserCancelBilling() {}
        })
        billing.initBilling(
            RuntimeEnvironment.getApplication(),
            listOf("base", "addon", "yearly", "prepaid").map { PurchaseItem(it, AppPurchase.TYPE_IAP.SUBSCRIPTION) } +
                listOf("theme", "font").map { PurchaseItem(it, AppPurchase.TYPE_IAP.PURCHASE) } +
                PurchaseItem("coins", AppPurchase.TYPE_IAP.PURCHASE, true),
        )
        connect()
    }

    @After
    fun tearDown() {
        unmockkAll()
        resetSingleton()
    }

    // ---- several products in one purchase

    @Test
    fun `every product of a bundle is granted, and the purchase is announced once`() {
        update(purchase("theme", "font"))
        assertTrue(billing.isProductOwned("theme"))
        assertTrue(billing.isProductOwned("font"))
        assertEquals(1, bought)
    }

    @Test
    fun `add-ons are subscribed together with their base`() {
        assertEquals("Billing flow started", billing.subscribeWithAddOns(activity, offer("base"), listOf(offer("addon"))))
        update(purchase("base", "addon"))
        assertTrue(billing.isSubscribed("base"))
        assertTrue(billing.isSubscribed("addon"))
        assertEquals("one purchase, not two", 1, billing.activeSubscriptions.size)
    }

    @Test
    fun `combinations Play refuses are not launched`() {
        billing.subscribeWithAddOns(activity, offer("base"), listOf(offer("yearly")))
        billing.subscribeWithAddOns(activity, offer("base"), listOf(offer("prepaid")))
        billing.subscribeWithAddOns(activity, offer("base"), listOf(offer("base")))
        billing.purchaseTogether(activity, billing.getOneTimeOffers("theme") + billing.getOneTimeOffers("coins"))
        billing.purchaseTogether(activity, emptyList())
        verify(exactly = 0) { client.launchBillingFlow(any(), any()) }

        billing.purchaseTogether(activity, billing.getOneTimeOffers("theme") + billing.getOneTimeOffers("font"))
        verify(exactly = 1) { client.launchBillingFlow(any(), any()) }
    }

    @Test
    fun `only a non-renewing plan is prepaid`() {
        assertTrue(offer("prepaid").isPrepaid)
        assertFalse(offer("base").isPrepaid)
    }

    // ---- pending

    @Test
    fun `a pending purchase is reported but grants nothing until it is paid`() {
        update(purchase("theme", state = PENDING))
        assertEquals(listOf("theme"), pending.map { it.firstProductId })
        assertTrue(billing.hasPendingPurchase("theme"))
        assertFalse(billing.isPurchased)
        assertEquals(0, bought)

        update(purchase("theme"))
        assertFalse(billing.hasPendingPurchase("theme"))
        assertTrue(billing.isPurchased)
    }

    @Test
    fun `pending purchases are restored, and dropped when Play drops them`() {
        owned = listOf(purchase("theme", state = PENDING))
        billing.verifyPurchased(false)
        assertTrue(billing.hasPendingPurchase("theme"))
        owned = emptyList()
        billing.verifyPurchased(false)
        assertTrue(billing.pendingPurchases.isEmpty())
    }

    @Test
    fun `an unpaid purchase is not consumed`() {
        owned = listOf(purchase("coins", state = PENDING))
        billing.consumePurchase("coins")
        verify(exactly = 0) { client.consumeAsync(any(), any()) }
    }

    // ---- errors

    @Test
    fun `a failed launch Play reports twice is one error with its reason`() {
        launchResult = result(BillingResponseCode.ERROR, INSUFFICIENT_FUNDS)
        every { client.launchBillingFlow(any(), any()) } answers {
            updates.captured.onPurchasesUpdated(launchResult, null)
            launchResult
        }
        billing.purchase(activity, "theme")
        idle()
        assertEquals(1, errors.size)
        assertTrue(errors[0].isInsufficientFunds)
        assertFalse(errors[0].isRetryable)
        assertEquals("theme", errors[0].productId)
    }

    @Test
    fun `closing the purchase sheet is not an error`() {
        billing.purchase(activity, "theme")
        updates.captured.onPurchasesUpdated(result(BillingResponseCode.USER_CANCELED), null)
        idle()
        assertTrue(errors.isEmpty())
    }

    @Test
    fun `a failed consumption is reported`() {
        owned = listOf(purchase("coins"))
        every { client.consumeAsync(any(), any()) } answers {
            secondArg<ConsumeResponseListener>().onConsumeResponse(result(BillingResponseCode.NETWORK_ERROR), "t")
        }
        billing.consumePurchase("coins")
        idle()
        assertEquals(BillingError.Operation.CONSUME, errors.single().operation)
        assertTrue(errors.single().isRetryable)
    }

    // ---- country

    @Test
    fun `the billing country is passed on, or null when Play is unavailable`() {
        val config = mockk<BillingConfig> { every { countryCode } returns "PK" }
        every { client.getBillingConfigAsync(any(), any()) } answers {
            secondArg<BillingConfigResponseListener>().onBillingConfigResponse(result(BillingResponseCode.OK), config)
        }
        var country: String? = "none"
        billing.getBillingCountry { country = it }
        idle()
        assertEquals("PK", country)

        every { client.isReady } returns false
        billing.getBillingCountry { country = it }
        idle()
        assertNull(country)
    }

    // ---- managing a subscription

    @Test
    fun `cancelling in the app updates the state without announcing a purchase`() {
        owned = listOf(purchase("base", actions = listOf("CANCEL")))
        billing.verifyPurchased(false)
        assertEquals(setOf(SubscriptionManagementAction.CANCEL), billing.getSubscriptionActions("base"))
        answerManagementWith(BillingResponseCode.OK)

        val cancelled = purchase("base", renewing = false, actions = listOf("RESTORE"))
        owned = listOf(cancelled)
        var code = -1
        assertTrue(billing.manageSubscription(activity, "base", SubscriptionManagementAction.CANCEL) { code = it })
        update(cancelled)

        assertEquals(BillingResponseCode.OK, code)
        assertEquals(0, bought)
        assertTrue("active until it expires", billing.isSubscribed("base"))
        assertEquals(PurchaseResult.SubscriptionState.CANCELLED, billing.getSubscriptionState("base"))
        assertEquals(setOf(SubscriptionManagementAction.RESTORE), billing.getSubscriptionActions("base"))
    }

    @Test
    fun `without an in-app screen the Play page opens`() {
        owned = listOf(purchase("base"))
        billing.verifyPurchased(false)
        var code = -1
        assertTrue(billing.manageSubscription(activity, "base", SubscriptionManagementAction.CANCEL) { code = it })
        idle()
        assertEquals(BillingResponseCode.FEATURE_NOT_SUPPORTED, code)
        assertEquals(
            "https://play.google.com/store/account/subscriptions?sku=base&package=${activity.packageName}",
            shadowOf(activity).nextStartedActivity.dataString,
        )
        verify(exactly = 0) { client.launchSubscriptionManagementActionFlow(any(), any(), any()) }
    }

    @Test
    fun `a subscription the user does not own cannot be managed`() {
        assertFalse(billing.manageSubscription(activity, "base", SubscriptionManagementAction.CANCEL, null))
        assertTrue(billing.getSubscriptionActions("base").isEmpty())
    }

    // ---- helpers

    private fun answerManagementWith(code: Int) {
        val response = mockk<SubscriptionManagementActionFlowResponse> { every { billingResult } returns result(code) }
        every {
            client.launchSubscriptionManagementActionFlow(any(), any<SubscriptionManagementActionFlowParams>(), any())
        } answers {
            thirdArg<SubscriptionManagementActionFlowResponseListener>().onSubscriptionManagementActionFlowResponse(response)
        }
    }

    private fun connect() {
        setup.captured.onBillingSetupFinished(result(BillingResponseCode.OK))
        idle()
    }

    private fun update(vararg purchases: Purchase) {
        updates.captured.onPurchasesUpdated(result(BillingResponseCode.OK), purchases.toList())
        idle()
    }

    private fun offer(id: String): OfferInfo = billing.getOffers(id).single()

    private fun sub(id: String, period: String, recurrence: Int = ProductDetailsFactory.INFINITE_RECURRING): ProductDetails =
        ProductDetailsFactory.subscription(
            id,
            listOf(
                Offer(
                    basePlanId = "plan", offerToken = "token_$id",
                    phases = listOf(Phase(1_000_000, formattedPrice = "$1", billingPeriod = period, recurrenceMode = recurrence)),
                ),
            ),
        )

    private fun oneTime(id: String): ProductDetails = ProductDetailsFactory.oneTime(
        id, listOf(OneTimeOffer(offerToken = "token_$id", priceMicros = 1_000_000, formattedPrice = "$1")),
    )

    private fun purchase(
        vararg ids: String,
        state: Int = PURCHASED,
        renewing: Boolean = true,
        actions: List<String> = emptyList(),
    ) = Purchase(
        """{"orderId":"o","packageName":"p","productId":"${ids[0]}",
           "productIds":[${ids.joinToString(",") { "\"$it\"" }}],"purchaseTime":1,"purchaseState":$state,
           "purchaseToken":"token_${ids[0]}","quantity":1,"autoRenewing":$renewing,"acknowledged":true,
           "subscriptionClientActions":[${actions.joinToString(",") { "\"$it\"" }}]}""",
        "sig",
    ).apply { a(SubscriptionManagementAction.values().toSet()) } // the real client sets what the device supports

    private fun result(code: Int, sub: Int = 0): BillingResult =
        if (sub == 0) {
            BillingResult.newBuilder().setResponseCode(code).setDebugMessage("test").build()
        } else {
            mockk {
                every { responseCode } returns code
                every { onPurchasesUpdatedSubResponseCode } returns sub
                every { debugMessage } returns "test"
            }
        }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun resetSingleton() {
        AppPurchase::class.java.getDeclaredField("appPurchase").apply { isAccessible = true }.set(null, null)
    }

    private companion object {
        /** Values in Play's JSON: 4 is pending, anything else is purchased. */
        const val PURCHASED = 0
        const val PENDING = 4
        const val INSUFFICIENT_FUNDS =
            BillingClient.OnPurchasesUpdatedSubResponseCode.PAYMENT_DECLINED_DUE_TO_INSUFFICIENT_FUNDS
    }
}
