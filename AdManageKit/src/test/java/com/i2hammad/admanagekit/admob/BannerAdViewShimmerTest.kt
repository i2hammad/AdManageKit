package com.i2hammad.admanagekit.admob

import android.app.Activity
import android.view.View
import com.google.android.libraries.ads.mobile.sdk.banner.AdSize
import com.google.firebase.analytics.FirebaseAnalytics
import com.i2hammad.admanagekit.R
import com.i2hammad.admanagekit.config.BannerAdSize
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The loading shimmer has the height of the ad that will replace it, from the first layout. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-420dpi")
class BannerAdViewShimmerTest {

    private lateinit var activity: Activity

    @Before
    fun setUp() {
        mockkStatic(FirebaseAnalytics::class)
        every { FirebaseAnalytics.getInstance(any()) } returns mockk(relaxed = true)
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    }

    @After
    fun tearDown() = unmockkAll()

    private fun px(dp: Int) = (dp * activity.resources.displayMetrics.density).toInt()

    private fun shimmerHeight(size: BannerAdSize, slotWidthDp: Int): Int {
        val view = BannerAdView(activity).apply { setBannerAdSize(size) }
        view.measure(
            View.MeasureSpec.makeMeasureSpec(px(slotWidthDp) + 1, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        assertEquals(view.height, view.findViewById<View>(R.id.shimmer_frame_layout).height)
        return view.height
    }

    @Test
    fun `anchored adaptive shimmers are sized to the slot, not the window`() {
        val large = AdSize.getLargeAnchoredAdaptiveBannerAdSize(activity, 300).getHeightInPixels(activity)
        val standard = AdSize.getCurrentOrientationAnchoredAdaptiveBannerAdSize(activity, 300).getHeightInPixels(activity)
        // Guard: a slot this narrow must differ from the window, or the test proves nothing
        assertNotEquals(large, AdSize.getLargeAnchoredAdaptiveBannerAdSize(activity, 411).getHeightInPixels(activity))

        assertEquals(large, shimmerHeight(BannerAdSize.ADAPTIVE_LARGE, 300))
        assertEquals(standard, shimmerHeight(BannerAdSize.ADAPTIVE, 300))
    }

    @Test
    fun `fixed and inline placeholders are not affected by the slot width`() {
        assertEquals(px(250).toFloat(), shimmerHeight(BannerAdSize.MEDIUM_RECTANGLE, 380).toFloat(), 1f)
        assertEquals(px(100).toFloat(), shimmerHeight(BannerAdSize.LARGE_BANNER, 380).toFloat(), 1f)
        assertEquals(0, shimmerHeight(BannerAdSize.INLINE_ADAPTIVE, 380))
    }
}
