package com.i2hammad.admanagekit.admob

import android.app.Activity
import android.os.Looper
import com.google.android.libraries.ads.mobile.sdk.MobileAds
import com.google.android.libraries.ads.mobile.sdk.common.AdLoadCallback as GmaLoadCallback
import com.google.android.libraries.ads.mobile.sdk.common.AdRequest
import com.google.android.libraries.ads.mobile.sdk.common.LoadAdError
import com.google.android.libraries.ads.mobile.sdk.interstitial.InterstitialAd
import com.google.firebase.analytics.FirebaseAnalytics
import com.i2hammad.admanagekit.config.AdManageKitConfig
import com.i2hammad.admanagekit.core.ad.AdProviderConfig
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
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration

/** The InterstitialAdBuilder options that show() used to drop: fallbacks and timeout. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ForceShowOptionsTest {

    private lateinit var activity: Activity
    private val units = mutableListOf<String>()
    private val loads = mutableListOf<GmaLoadCallback<InterstitialAd>>()
    private var next = 0

    @Before
    fun setUp() {
        // Animation frames follow the test's clock instead of running it ahead
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        AdManageKitConfig.resetToDefaults()
        MobileAdsGate.readinessCheck = { true }
        AdProviderConfig.reset()
        AdManager.getInstance().resetAdThrottling()
        AdManager.getInstance().clearAdPool()
        mockkStatic(FirebaseAnalytics::class)
        every { FirebaseAnalytics.getInstance(any()) } returns mockk(relaxed = true)
        mockkObject(InterstitialAd.Companion)
        every { InterstitialAd.load(any(), any<GmaLoadCallback<InterstitialAd>>()) } answers {
            units += firstArg<AdRequest>().adUnitId
            loads += secondArg<GmaLoadCallback<InterstitialAd>>()
        }
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        activity.setTheme(com.google.android.material.R.style.Theme_MaterialComponents_Light) // the loading dialog needs it
    }

    @After
    fun tearDown() {
        ShadowChoreographer.reset()
        AdRetryManager.getInstance().cancelAllRetries()
        AdManager.getInstance().clearAdPool()
        AdManager.getInstance().resetAdThrottling()
        MobileAdsGate.readinessCheck = { MobileAds.isInitialized }
        AdManageKitConfig.resetToDefaults()
        unmockkAll()
    }

    /** In small steps: animation frames do not run during one large jump of the clock. */
    private fun advance(ms: Long) = repeat((ms / 50).toInt()) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
    }

    private fun builder() = InterstitialAdBuilder.with(activity).adUnit("primary").force()

    @Test
    fun `a fallback unit is tried and shown when the primary does not fill`() {
        builder().fallback("backup").show { next++ }
        advance(50)
        loads[0].onAdFailedToLoad(LoadAdError(LoadAdError.ErrorCode.NO_FILL, "no fill", null))
        advance(50)
        assertEquals(listOf("primary", "backup"), units)

        val ad = mockk<InterstitialAd>(relaxed = true)
        loads[1].onAdLoaded(ad)
        advance(2_000)
        verify(exactly = 1) { ad.show(any()) }
        assertEquals("still on screen", 0, next)
    }

    @Test
    fun `show gives up after the builder timeout, once`() {
        builder().timeout(2_000).show { next++ }
        advance(1_900)
        assertEquals(0, next)
        advance(1_500)
        assertEquals(1, next)
        advance(2_000)
        assertEquals(1, next)
    }
}
