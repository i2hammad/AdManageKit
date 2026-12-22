package com.i2hammad.admanagekit.admob

import android.app.Activity
import android.os.Looper
import android.view.View
import com.google.firebase.analytics.FirebaseAnalytics
import com.i2hammad.admanagekit.config.AdManageKitConfig
import com.i2hammad.admanagekit.core.AppPurchaseProvider
import com.i2hammad.admanagekit.core.BillingConfig
import com.i2hammad.admanagekit.core.NoPurchaseProvider
import com.i2hammad.admanagekit.core.ad.AdProviderConfig
import com.i2hammad.admanagekit.core.ad.AdUnitMapping
import com.i2hammad.admanagekit.waterfall.FakeBannerProvider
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
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Waterfall banners in [BannerAdView]: visibility helpers, and releasing what was shown. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BannerAdViewTeardownTest {

    private lateinit var activity: Activity
    private lateinit var banner: BannerAdView
    private val provider = FakeBannerProvider()

    @Before
    fun setUp() {
        AdManageKitConfig.resetToDefaults()
        mockkStatic(FirebaseAnalytics::class)
        every { FirebaseAnalytics.getInstance(any()) } returns mockk(relaxed = true)
        AdUnitMapping.register("unit", mapOf(provider.provider.name to "fake-unit"))
        AdProviderConfig.setBannerChain(listOf(provider))
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        banner = BannerAdView(activity)
    }

    @After
    fun tearDown() {
        banner.destroyAd()
        BillingConfig.setPurchaseProvider(NoPurchaseProvider())
        AdProviderConfig.reset()
        AdUnitMapping.clear()
        AdManageKitConfig.resetToDefaults()
        unmockkAll()
    }

    private fun fill(): View {
        banner.loadBanner(activity, "unit")
        shadowOf(Looper.getMainLooper()).idle()
        return View(activity).also {
            provider.triggerLoadSuccess(it)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun `a waterfall banner counts as loaded and can be hidden and shown`() {
        val view = fill()
        assertTrue(banner.isAdLoaded())
        banner.hideAd()
        assertEquals(View.GONE, view.visibility)
        banner.showAd()
        assertEquals(View.VISIBLE, view.visibility)
    }

    @Test
    fun `replaced and destroyed banners are released`() {
        val first = fill()
        val second = fill()
        assertEquals(listOf(first), provider.releasedViews)
        banner.destroyAd()
        assertEquals(listOf(first, second), provider.releasedViews)
        assertFalse(banner.isAdLoaded())
    }

    @Test
    fun `showAd shows nothing to a user who bought the app`() {
        fill()
        BillingConfig.setPurchaseProvider(object : AppPurchaseProvider { override fun isPurchased() = true })
        banner.showAd()
        assertEquals(View.GONE, banner.visibility)
    }
}
