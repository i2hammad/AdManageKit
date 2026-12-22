package com.i2hammad.admanagekit.admob

import android.app.Activity
import android.os.Looper
import android.view.View
import com.google.android.libraries.ads.mobile.sdk.MobileAds
import com.google.android.libraries.ads.mobile.sdk.common.LoadAdError
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAd
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAdLoader
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAdLoaderCallback
import com.google.firebase.analytics.FirebaseAnalytics
import com.i2hammad.admanagekit.config.AdLoadingStrategy
import com.i2hammad.admanagekit.config.AdManageKitConfig
import com.i2hammad.admanagekit.core.AppPurchaseProvider
import com.i2hammad.admanagekit.core.BillingConfig
import com.i2hammad.admanagekit.core.NoPurchaseProvider
import com.i2hammad.admanagekit.utils.AdRetryManager
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Native ads that answer after the view, or the reason to show one, is gone. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NativeBannerLateAdTest {

    private lateinit var activity: Activity
    private val loads = mutableListOf<NativeAdLoaderCallback>()
    private var loaded = 0
    private var failed = 0
    private val callback = object : AdLoadCallback() {
        override fun onAdLoaded() { loaded++ }
        override fun onFailedToLoad(error: LoadAdError?) { failed++ }
    }

    @Before
    fun setUp() {
        AdManageKitConfig.resetToDefaults()
        AdManageKitConfig.autoRetryFailedAds = false
        MobileAdsGate.readinessCheck = { true }
        NativeAdManager.enableCachingNativeAds = false
        mockkStatic(FirebaseAnalytics::class)
        every { FirebaseAnalytics.getInstance(any()) } returns mockk(relaxed = true)
        mockkObject(NativeAdLoader)
        every { NativeAdLoader.load(any(), any<NativeAdLoaderCallback>()) } answers { loads += secondArg<NativeAdLoaderCallback>() }
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    }

    @After
    fun tearDown() {
        AdRetryManager.getInstance().cancelAllRetries()
        BillingConfig.setPurchaseProvider(NoPurchaseProvider())
        MobileAdsGate.readinessCheck = { MobileAds.isInitialized }
        AdManageKitConfig.resetToDefaults()
        unmockkAll()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun load(view: NativeBannerSmall = NativeBannerSmall(activity)): NativeBannerSmall {
        view.loadNativeBannerAd(activity, "native-unit", callback, AdLoadingStrategy.HYBRID)
        idle()
        return view
    }

    @Test
    fun `an ad that arrives after destroy is destroyed, not shown`() {
        val view = load()
        view.destroy()
        val ad = mockk<NativeAd>(relaxed = true)
        loads.single().onNativeAdLoaded(ad)
        idle()

        verify(exactly = 1) { ad.destroy() }
        assertEquals(0, loaded)
    }

    @Test
    fun `an ad that arrives after a purchase is destroyed and the load fails once`() {
        val view = load()
        BillingConfig.setPurchaseProvider(object : AppPurchaseProvider { override fun isPurchased() = true })
        val ad = mockk<NativeAd>(relaxed = true)
        loads.single().onNativeAdLoaded(ad)
        idle()

        verify(exactly = 1) { ad.destroy() }
        assertEquals(0, loaded)
        assertEquals(1, failed)
        assertEquals(View.GONE, view.visibility)
    }

    @Test
    fun `two views on one unit both hear about the failure`() {
        AdManageKitConfig.autoRetryFailedAds = true
        AdManageKitConfig.maxRetryAttempts = 1
        load()
        load()
        val network = LoadAdError(LoadAdError.ErrorCode.NETWORK_ERROR, "offline", null)
        loads.toList().forEach { it.onAdFailedToLoad(network) }
        idle()
        assertEquals("the retry evicted by the other view's is answered", 1, failed)
    }
}
