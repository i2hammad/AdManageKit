package com.i2hammad.admanagekit.admob

import android.app.Activity
import android.os.Looper
import android.view.View
import com.google.android.libraries.ads.mobile.sdk.MobileAds
import com.google.android.libraries.ads.mobile.sdk.common.LoadAdError
import com.google.firebase.analytics.FirebaseAnalytics
import com.i2hammad.admanagekit.config.AdManageKitConfig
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
import java.time.Duration

/** How often [BannerAdView] retries a failed load, and that cleanup stops it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BannerAdViewRetryTest {

    private lateinit var banner: BannerAdView
    private var failures = 0
    private val callback = object : AdLoadCallback() {
        override fun onFailedToLoad(error: LoadAdError?) { failures++ }
    }

    @Before
    fun setUp() {
        AdManageKitConfig.resetToDefaults()
        AdManageKitConfig.autoRetryFailedAds = true
        // Hold retried loads at the init gate, so a retry does not fail again at once
        MobileAdsGate.readinessCheck = { false }
        mockkStatic(FirebaseAnalytics::class)
        every { FirebaseAnalytics.getInstance(any()) } returns mockk(relaxed = true)
        banner = BannerAdView(Robolectric.buildActivity(Activity::class.java).setup().get())
    }

    @After
    fun tearDown() {
        banner.destroyAd()
        MobileAdsGate.readinessCheck = { MobileAds.isInitialized }
        AdManageKitConfig.resetToDefaults()
        unmockkAll()
    }

    private fun failLoad() {
        BannerAdView::class.java.getDeclaredMethod(
            "handleAdLoadFailure", String::class.java, LoadAdError::class.java,
            AdLoadCallback::class.java, String::class.java, Boolean::class.javaPrimitiveType
        ).apply { isAccessible = true }
            .invoke(banner, "unit", LoadAdError(LoadAdError.ErrorCode.NO_FILL, "no fill", null), callback, "test", false)
    }

    private fun retryPending(): Boolean =
        BannerAdView::class.java.getDeclaredField("pendingRetry").apply { isAccessible = true }.get(banner) != null

    private fun advance(seconds: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds))

    @Test
    fun `banner attempts override the shared setting`() {
        AdManageKitConfig.maxRetryAttempts = 4
        AdManageKitConfig.bannerMaxRetryAttempts = 1

        failLoad()
        assertTrue("first failure is retried", retryPending())
        assertEquals(0, failures)

        banner.destroyAd()
        failLoad()
        assertFalse("second failure gives up", retryPending())
        assertEquals(1, failures)
        assertEquals(View.GONE, banner.visibility)
    }

    @Test
    fun `without banner settings the shared attempts apply`() {
        AdManageKitConfig.maxRetryAttempts = 2

        failLoad()
        failLoad()
        assertTrue("second failure is still retried", retryPending())
        assertEquals(0, failures)

        banner.destroyAd()
        failLoad()
        assertFalse("third failure gives up", retryPending())
        assertEquals(1, failures)
    }

    @Test
    fun `without banner settings a retry waits two seconds when backoff is off`() {
        AdManageKitConfig.enableExponentialBackoff = false

        failLoad()
        advance(1)
        assertTrue(retryPending())
        advance(1)
        assertFalse(retryPending())
    }

    @Test
    fun `zero banner attempts turns banner retries off`() {
        AdManageKitConfig.maxRetryAttempts = 4
        AdManageKitConfig.bannerMaxRetryAttempts = 0

        failLoad()

        assertFalse(retryPending())
        assertEquals(1, failures)
        assertEquals(View.GONE, banner.visibility)
    }

    @Test
    fun `destroying the banner cancels its retry`() {
        failLoad()
        assertTrue(retryPending())

        banner.destroyAd()

        assertFalse(retryPending())
    }
}
