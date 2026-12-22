package com.i2hammad.admanagekit.admob

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.google.android.libraries.ads.mobile.sdk.MobileAds
import com.google.android.libraries.ads.mobile.sdk.appopen.AppOpenAd
import com.google.android.libraries.ads.mobile.sdk.common.AdLoadCallback as GmaLoadCallback
import com.google.android.libraries.ads.mobile.sdk.common.LoadAdError
import com.google.android.libraries.ads.mobile.sdk.interstitial.InterstitialAd
import com.google.android.libraries.ads.mobile.sdk.rewarded.RewardedAd
import com.google.firebase.analytics.FirebaseAnalytics
import com.i2hammad.admanagekit.config.AdManageKitConfig
import com.i2hammad.admanagekit.core.ad.AdKitAdError
import com.i2hammad.admanagekit.core.ad.AdProviderConfig
import com.i2hammad.admanagekit.core.ad.AdUnitMapping
import com.i2hammad.admanagekit.core.ad.AppOpenAdProvider
import com.i2hammad.admanagekit.core.ad.InterstitialAdProvider
import com.i2hammad.admanagekit.core.ad.RewardedAdProvider
import com.i2hammad.admanagekit.utils.AdRetryManager
import com.i2hammad.admanagekit.core.ad.AdProvider
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * An ad unit that never fills must be requested once plus `maxRetryAttempts` times, then left
 * alone until the app asks again. A retry used to start the count over, so a unit with no fill
 * was requested about once a second for as long as the process lived.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LoadRetryLimitTest {

    private companion object {
        const val UNIT = "retry-limit-unit"
        const val RETRIES = 3
    }

    private lateinit var context: Context
    private var requests = 0

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        mockkStatic(FirebaseAnalytics::class)
        every { FirebaseAnalytics.getInstance(any()) } returns mockk(relaxed = true)
        AdManageKitConfig.resetToDefaults()
        AdManageKitConfig.autoRetryFailedAds = true
        AdManageKitConfig.maxRetryAttempts = RETRIES
        MobileAdsGate.readinessCheck = { true }
        AdProviderConfig.reset()
        AdRetryManager.getInstance().cancelAllRetries()
        AdManager.getInstance().resetAdThrottling()
    }

    @After
    fun tearDown() {
        AdRetryManager.getInstance().cancelAllRetries()
        AdManager.getInstance().resetAdThrottling()
        AdProviderConfig.reset()
        AdUnitMapping.clear()
        MobileAdsGate.readinessCheck = { MobileAds.isInitialized }
        AdManageKitConfig.resetToDefaults()
        unmockkAll()
    }

    private fun waitTenMinutes() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(10))

    /** [load] twice, with long waits: each one gets its own full set of retries, and no more. */
    private fun assertLimited(load: () -> Unit) {
        load()
        waitTenMinutes()
        assertEquals("first load plus its retries", 1 + RETRIES, requests)

        load()
        waitTenMinutes()
        assertEquals("a new load gets its retries again", 2 * (1 + RETRIES), requests)
    }

    private fun noFill() = LoadAdError(LoadAdError.ErrorCode.NO_FILL, "no fill", null)

    private fun failInterstitials() {
        mockkObject(InterstitialAd.Companion)
        every { InterstitialAd.load(any(), any<GmaLoadCallback<InterstitialAd>>()) } answers {
            requests++
            secondArg<GmaLoadCallback<InterstitialAd>>().onAdFailedToLoad(noFill())
        }
    }

    @Test
    fun `interstitial`() {
        failInterstitials()
        assertLimited { AdManager.getInstance().loadInterstitialAd(context, UNIT) }
    }

    @Test
    fun `interstitial with a callback`() {
        failInterstitials()
        var failures = 0
        assertLimited {
            AdManager.getInstance().loadInterstitialAd(context, UNIT, object : GmaLoadCallback<InterstitialAd> {
                override fun onAdFailedToLoad(adError: LoadAdError) { failures++ }
            })
        }
        assertEquals("the caller hears back once per load", 2, failures)
    }

    @Test
    fun `splash interstitial`() {
        failInterstitials()
        var next = 0
        assertLimited {
            AdManager.getInstance().loadInterstitialAdForSplash(context, UNIT, 5_000L, object : AdManagerCallback() {
                override fun onNextAction() { next++ }
            })
        }
        assertEquals("the splash moves on once per load", 2, next)
    }

    @Test
    fun `no retries when they are off`() {
        AdManageKitConfig.autoRetryFailedAds = false
        failInterstitials()
        AdManager.getInstance().loadInterstitialAd(context, UNIT)
        waitTenMinutes()
        assertEquals(1, requests)
    }

    @Test
    fun `rewarded`() {
        mockkObject(RewardedAd.Companion)
        every { RewardedAd.load(any(), any<GmaLoadCallback<RewardedAd>>()) } answers {
            requests++
            secondArg<GmaLoadCallback<RewardedAd>>().onAdFailedToLoad(noFill())
        }
        setRewardedUnit()
        assertLimited { RewardedAdManager.loadRewardedAd(context) }
    }

    @Test
    fun `interstitial waterfall`() {
        val provider = mockk<InterstitialAdProvider>(relaxed = true)
        every { provider.provider } returns AdProvider("fake", "Fake")
        every { provider.isAdReady() } returns false
        every { provider.isAdReady(any()) } returns false
        every { provider.loadAd(any(), any(), any()) } answers {
            requests++
            thirdArg<InterstitialAdProvider.InterstitialAdCallback>().onAdFailedToLoad(waterfallNoFill())
        }
        AdUnitMapping.register(UNIT, mapOf("fake" to "fake-unit"))
        AdProviderConfig.setInterstitialChain(listOf(provider))
        assertLimited { AdManager.getInstance().loadInterstitialAd(context, UNIT) }
    }

    @Test
    fun `rewarded waterfall`() {
        val provider = mockk<RewardedAdProvider>(relaxed = true)
        every { provider.provider } returns AdProvider("fake", "Fake")
        every { provider.isAdReady() } returns false
        every { provider.loadAd(any(), any(), any()) } answers {
            requests++
            thirdArg<RewardedAdProvider.RewardedAdCallback>().onAdFailedToLoad(waterfallNoFill())
        }
        AdUnitMapping.register(UNIT, mapOf("fake" to "fake-unit"))
        AdProviderConfig.setRewardedChain(listOf(provider))
        setRewardedUnit()
        assertLimited { RewardedAdManager.loadRewardedAd(context) }
    }

    @Test
    fun `app open waterfall`() {
        val provider = mockk<AppOpenAdProvider>(relaxed = true)
        every { provider.provider } returns AdProvider("fake", "Fake")
        every { provider.isAdReady() } returns false
        every { provider.loadAd(any(), any(), any()) } answers {
            requests++
            thirdArg<AppOpenAdProvider.AppOpenAdCallback>().onAdFailedToLoad(waterfallNoFill())
        }
        AdUnitMapping.register(UNIT, mapOf("fake" to "fake-unit"))
        AdProviderConfig.setAppOpenChain(listOf(provider))
        val manager = AppOpenManager(context as Application, UNIT)
        waitTenMinutes()
        requests = 0
        assertLimited { manager.fetchAd() }
    }

    private fun failAppOpens() {
        mockkObject(AppOpenAd.Companion)
        every { AppOpenAd.load(any(), any<GmaLoadCallback<AppOpenAd>>()) } answers {
            requests++
            secondArg<GmaLoadCallback<AppOpenAd>>().onAdFailedToLoad(noFill())
        }
    }

    @Test
    fun `app open still loads when no retries are allowed`() {
        AdManageKitConfig.maxRetryAttempts = 0
        failAppOpens()
        val manager = AppOpenManager(context as Application, UNIT)
        waitTenMinutes()
        requests = 0
        manager.fetchAd()
        waitTenMinutes()
        assertEquals("the load itself is not a retry", 1, requests)
    }

    @Test
    fun `everyone waiting on one app open load is answered once`() {
        mockkObject(AppOpenAd.Companion)
        val loads = mutableListOf<GmaLoadCallback<AppOpenAd>>()
        every { AppOpenAd.load(any(), any<GmaLoadCallback<AppOpenAd>>()) } answers { loads += secondArg<GmaLoadCallback<AppOpenAd>>() }
        AdManageKitConfig.autoRetryFailedAds = false
        val manager = AppOpenManager(context as Application, UNIT)
        val answers = IntArray(3)
        fun waiter(i: Int) = object : AdLoadCallback() {
            override fun onFailedToLoad(error: LoadAdError?) { answers[i]++ }
            override fun onAdLoaded() { answers[i]++ }
        }
        manager.fetchAd(waiter(0), 5_000L)
        manager.fetchAd(waiter(1), 60_000L)
        manager.fetchAd(waiter(2), 60_000L)
        assertEquals(1, loads.size)

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(6))
        assertEquals("only the first caller's wait is over", listOf(1, 0, 0), answers.toList())
        loads[0].onAdFailedToLoad(noFill())
        waitTenMinutes()
        assertEquals(listOf(1, 1, 1), answers.toList())
    }

    private fun waterfallNoFill() = AdKitAdError(AdKitAdError.ERROR_CODE_NO_FILL, "no fill", "fake")

    private fun setRewardedUnit() {
        RewardedAdManager::class.java.getDeclaredField("adUnitId").apply { isAccessible = true }
            .set(null, UNIT)
    }
}
