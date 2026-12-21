package com.i2hammad.admanagekit.sample

import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.i2hammad.admanagekit.admob.BannerAdView
import com.i2hammad.admanagekit.config.BannerAdSize

/**
 * Compares each banner size's loading shimmer with the ad that replaces it. The slots stay in
 * their loading state until "Load all" is tapped; every height change is shown and logged, so a
 * placeholder that doesn't match its ad shows up as a jump.
 *
 * "size at load" rows attach the view first and pass the size only to `loadBanner()`, the way an
 * app that waits for MobileAds before loading does.
 */
class BannerShimmerTestActivity : AppCompatActivity() {

    private class Case(val name: String, val size: BannerAdSize, val sizeUpFront: Boolean = true, val shimmer: Boolean = false)

    private val cases = listOf(
        Case("ADAPTIVE", BannerAdSize.ADAPTIVE),
        Case("ADAPTIVE_LARGE", BannerAdSize.ADAPTIVE_LARGE),
        Case("LARGE_BANNER", BannerAdSize.LARGE_BANNER),
        Case("MEDIUM_RECTANGLE", BannerAdSize.MEDIUM_RECTANGLE),
        Case("MEDIUM_RECTANGLE, size at load", BannerAdSize.MEDIUM_RECTANGLE, sizeUpFront = false),
        Case("INLINE", BannerAdSize.INLINE_ADAPTIVE),
        Case("INLINE, size at load", BannerAdSize.INLINE_ADAPTIVE, sizeUpFront = false),
        Case("INLINE + shimmer", BannerAdSize.INLINE_ADAPTIVE, shimmer = true),
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val density = resources.displayMetrics.density
        val pad = (16 * density).toInt()
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        val loads = mutableListOf<() -> Unit>()
        list.addView(Button(this).apply {
            text = "Load all"
            setOnClickListener { isEnabled = false; loads.forEach { it() } }
        })
        cases.forEach { case ->
            val label = TextView(this).apply { text = case.name; setPadding(0, pad / 2, 0, pad / 4) }
            val banner = BannerAdView(this).apply {
                if (case.sizeUpFront) setBannerAdSize(case.size)
                if (case.shimmer) setInlineShimmerEnabled(true)
            }
            val heights = mutableListOf<Int>()
            banner.addOnLayoutChangeListener { v: View, _, _, _, _, _, _, _, _ ->
                val dp = Math.round(v.height / density)
                if (heights.lastOrNull() != dp) {
                    heights += dp
                    Log.d("BannerShimmerTest", "${case.name}: ${heights.joinToString(" -> ")}dp")
                    label.post { label.text = "${case.name}: ${heights.joinToString(" → ")}dp" }
                }
            }
            loads += { banner.loadBanner(this, "ca-app-pub-3940256099942544/9214589741", case.size) }
            list.addView(label)
            list.addView(banner, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        setContentView(ScrollView(this).apply { fitsSystemWindows = true; addView(list) })
    }
}
