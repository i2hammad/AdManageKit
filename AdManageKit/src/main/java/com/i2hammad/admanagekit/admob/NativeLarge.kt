package com.i2hammad.admanagekit.admob

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import com.facebook.shimmer.ShimmerFrameLayout
import com.google.android.libraries.ads.mobile.sdk.common.AdValue
import com.google.android.libraries.ads.mobile.sdk.common.LoadAdError
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAd
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAdEventCallback
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAdLoader
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAdLoaderCallback
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAdRequest
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAdView
import com.google.firebase.analytics.FirebaseAnalytics
import com.i2hammad.admanagekit.R
import com.i2hammad.admanagekit.core.BillingConfig
import com.i2hammad.admanagekit.core.ad.AdKitAdError
import com.i2hammad.admanagekit.core.ad.AdKitAdValue
import com.i2hammad.admanagekit.core.ad.AdProvider
import com.i2hammad.admanagekit.core.ad.AdProviderConfig
import com.i2hammad.admanagekit.core.ad.AdUnitMapping
import com.i2hammad.admanagekit.core.ad.NativeAdProvider
import com.i2hammad.admanagekit.core.ad.NativeAdSize
import com.i2hammad.admanagekit.config.AdManageKitConfig
import com.i2hammad.admanagekit.config.NativeMediaAspect
import com.i2hammad.admanagekit.utils.AdDebugUtils
import com.i2hammad.admanagekit.waterfall.NativeWaterfall
import com.i2hammad.admanagekit.databinding.LayoutNativeLargeBinding

class NativeLarge @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    private val TAG = "NativeAds"
    private var callback: AdLoadCallback? = null
    private val binding: LayoutNativeLargeBinding =
        LayoutNativeLargeBinding.inflate(LayoutInflater.from(context), this)
    private var firebaseAnalytics: FirebaseAnalytics? = null
    private var adUnitId: String = ""

    // Currently displayed native ad, destroyed when replaced or via destroy()
    private var currentNativeAd: NativeAd? = null

    // An ad load held until MobileAds.initialize() completes; cancelled by destroy().
    private var pendingInitWait: MobileAdsGate.Wait? = null
    private val lateInitReload = LateInitReload("NativeLarge")

    // Waterfall support
    private var nativeWaterfall: NativeWaterfall? = null
    private var waterfallNativeAdRef: Any? = null
    private val useWaterfall: Boolean
        get() = AdProviderConfig.getNativeChain().isNotEmpty()

    // =================== DEPRECATED METHODS (use loadingStrategy instead) ===================

    @Deprecated(
        message = "Use loadNativeAds with loadingStrategy parameter instead",
        replaceWith = ReplaceWith("loadNativeAds(activity, adNativeLarge, loadingStrategy = AdLoadingStrategy.HYBRID)")
    )
    fun loadNativeAds(
        activity: Context,
        adNativeLarge: String,
        useCachedAd: Boolean = false
    ) {
        loadAd(activity, adNativeLarge, useCachedAd, callback, null)
    }

    @Deprecated(
        message = "Use loadNativeAds with loadingStrategy parameter instead",
        replaceWith = ReplaceWith("loadNativeAds(activity, adNativeLarge, callback, loadingStrategy = AdLoadingStrategy.HYBRID)")
    )
    fun loadNativeAds(
        activity: Context,
        adNativeLarge: String,
        useCachedAd: Boolean = false,
        callback: AdLoadCallback
    ) {
        this.callback = callback
        loadAd(activity, adNativeLarge, useCachedAd, callback, null)
    }

    // =================== NEW METHODS (recommended) ===================

    /**
     * Load native ad using default global strategy from AdManageKitConfig.nativeLoadingStrategy
     */
    fun loadNativeAds(
        activity: Context,
        adNativeLarge: String
    ) {
        loadAd(activity, adNativeLarge, false, callback, AdManageKitConfig.nativeLoadingStrategy)
    }

    /**
     * Load native ad with custom loading strategy override
     *
     * @param loadingStrategy Strategy to use. All four strategies are supported for native ads;
     *        ONLY_CACHE serves a cached ad if one is ready and otherwise hides the container
     *        without issuing a network request.
     */
    fun loadNativeAds(
        activity: Context,
        adNativeLarge: String,
        loadingStrategy: com.i2hammad.admanagekit.config.AdLoadingStrategy
    ) {
        loadAd(activity, adNativeLarge, false, callback, loadingStrategy)
    }

    /**
     * Load native ad with custom loading strategy and callback
     *
     * @param loadingStrategy Strategy to use. All four strategies are supported for native ads;
     *        ONLY_CACHE serves a cached ad if one is ready and otherwise hides the container
     *        without issuing a network request.
     */
    fun loadNativeAds(
        activity: Context,
        adNativeLarge: String,
        callback: AdLoadCallback,
        loadingStrategy: com.i2hammad.admanagekit.config.AdLoadingStrategy? = null
    ) {
        this.callback = callback
        loadAd(activity, adNativeLarge, false, callback, loadingStrategy ?: AdManageKitConfig.nativeLoadingStrategy)
    }

    /**
     * Every public load funnels through here. Wraps the callback so that a load which fails
     * because MobileAds.initialize() had not finished is retried once init completes
     * (see [LateInitReload]).
     */
    private fun loadAd(
        context: Context,
        adUnitId: String,
        useCachedAd: Boolean,
        callback: AdLoadCallback?,
        loadingStrategy: com.i2hammad.admanagekit.config.AdLoadingStrategy? = null
    ) {
        lateInitReload.cancel()
        val wrapped = lateInitReload.wrap(context, callback) {
            loadAd(context, adUnitId, useCachedAd, callback, loadingStrategy)
        }
        loadAdNow(context, adUnitId, useCachedAd, wrapped, loadingStrategy)
    }

    /** Bumped by [destroy]; an ad requested before it must not be shown or kept afterwards. */
    private var loadGeneration = 0

    /**
     * True when the user bought the app since the load started: drops [ad], collapses the view
     * and fails [callback] once.
     */
    private fun blockedByPurchase(ad: NativeAd?, callback: AdLoadCallback?): Boolean {
        if (!BillingConfig.getPurchaseProvider().isPurchased()) return false
        ad?.destroy()
        binding.shimmerContainerNative.visibility = View.GONE
        binding.root.visibility = View.GONE
        callback?.onFailedToLoad(
            LoadAdError(LoadAdError.ErrorCode.INTERNAL_ERROR, AdManager.PURCHASED_APP_ERROR_MESSAGE, null)
        )
        return true
    }

    private fun loadAdNow(
        context: Context,
        adUnitId: String,
        useCachedAd: Boolean,
        callback: AdLoadCallback?,
        loadingStrategy: com.i2hammad.admanagekit.config.AdLoadingStrategy? = null
    ) {
        this.adUnitId = adUnitId
        val generation = loadGeneration

        // Reset container visibility in case a previous load failed and hid it
        binding.adUnit.visibility = View.VISIBLE

        // Reset root visibility in case a previous load failed (or was premium-blocked)
        // and collapsed it - otherwise a later successful load stays invisible.
        binding.root.visibility = View.VISIBLE

        if (useWaterfall) { loadViaWaterfall(context, adUnitId, callback); return }

        val nativeAdView: NativeAdView = binding.nativeAdView
        val viewGroup = binding.adUnit
        val shimmerFrameLayout: ShimmerFrameLayout = binding.shimmerContainerNative
        val purchaseProvider = BillingConfig.getPurchaseProvider()
        if (purchaseProvider.isPurchased()) {
            shimmerFrameLayout.visibility = View.GONE
            // Premium user: collapse the slot entirely so no blank gap is left behind.
            binding.root.visibility = View.GONE
            callback?.onFailedToLoad(
                LoadAdError(
                    LoadAdError.ErrorCode.INTERNAL_ERROR,
                    AdManager.PURCHASED_APP_ERROR_MESSAGE,
                    null
                )
            )
            return
        }

        firebaseAnalytics = FirebaseAnalytics.getInstance(context)

        // Use enhanced integration manager for smart caching
        if (context is Activity) {
            val screenKey = "${context.javaClass.simpleName}_LARGE"

            com.i2hammad.admanagekit.utils.NativeAdIntegrationManager.loadNativeAdWithCaching(
                activity = context,
                baseAdUnitId = adUnitId,
                screenType = com.i2hammad.admanagekit.utils.NativeAdIntegrationManager.ScreenType.LARGE,
                useCachedAd = useCachedAd,
                loadingStrategy = loadingStrategy,
                callback = object : AdLoadCallback() {
                    override fun onAdLoaded() {
                        // Show a cached ad before telling the app: a view it loads from
                        // onAdLoaded() shares this screen's slot and would take the ad.
                        com.i2hammad.admanagekit.utils.NativeAdIntegrationManager.getAndClearTemporaryCachedAd(screenKey)?.let {
                            AdDebugUtils.logEvent(adUnitId, "foundCachedAd", "Displaying cached ad from integration manager", true)
                            displayAd(it)
                        }
                        callback?.onAdLoaded()
                    }

                    override fun onFailedToLoad(error: LoadAdError?) {
                        // Hide shimmer and container when ad fails to load (e.g., ONLY_CACHE with no cache)
                        binding.shimmerContainerNative.visibility = View.GONE
                        binding.adUnit.visibility = View.GONE
                        binding.nativeAdView.visibility = View.GONE
                        callback?.onFailedToLoad(error)
                    }

                    override fun onAdClicked() {
                        callback?.onAdClicked()
                    }

                    override fun onAdClosed() {
                        callback?.onAdClosed()
                    }

                    override fun onAdImpression() {
                        callback?.onAdImpression()
                    }

                    override fun onAdOpened() {
                        callback?.onAdOpened()
                    }

                    override fun onPaidEvent(adValue: AdValue) {
                        callback?.onPaidEvent(adValue)
                    }
                }
            ) { enhancedAdUnitId, enhancedCallback ->
                // Load new ad if cache miss
                loadNewAdInternal(context, enhancedAdUnitId, enhancedCallback, useCachedAd, generation)
            }

        } else {
            // Fallback to original loading for non-Activity contexts
            loadNewAdInternal(context, adUnitId, callback, useCachedAd, generation)
        }
    }
    
    /**
     * Internal method to load a new ad from the network.
     */
    private fun loadNewAdInternal(
        context: Context,
        adUnitId: String,
        callback: AdLoadCallback?,
        useCachedAd: Boolean = false,
        generation: Int = loadGeneration
    ) {
        if (generation != loadGeneration) return // a retry that outlived destroy()
        val nativeAdView: NativeAdView = binding.nativeAdView
        val viewGroup = binding.adUnit
        val shimmerFrameLayout: ShimmerFrameLayout = binding.shimmerContainerNative

        nativeAdView.headlineView = nativeAdView.findViewById(R.id.primary)
        nativeAdView.bodyView = nativeAdView.findViewById(R.id.secondary)
        nativeAdView.callToActionView = nativeAdView.findViewById(R.id.cta)
        nativeAdView.iconView = nativeAdView.findViewById(R.id.icon)
        nativeAdView.advertiserView = nativeAdView.findViewById(R.id.tertiary)
        nativeAdView.adChoicesView = nativeAdView.findViewById(R.id.ad_choices_view)
        // NativeAdView.mediaView has no setter anymore - it's auto-discovered from the
        // already-inflated hierarchy (binding.mediaView is a descendant) and used directly
        // at registerNativeAd() time inside populateNativeAdView().

        val nativeAdRequest = NativeAdRequest.Builder(adUnitId, listOf(NativeAd.NativeAdType.NATIVE))
            .applyMediaConfig(NativeMediaAspect.LANDSCAPE)
            .build()

        val loaderCallback = object : NativeAdLoaderCallback {
            override fun onNativeAdLoaded(nativeAd: NativeAd) {
                // Next-Gen SDK callbacks fire on a background thread; everything below
                // touches views, so it must run on the main thread.
                Handler(Looper.getMainLooper()).post {
                    if (generation != loadGeneration) {
                        nativeAd.destroy() // nobody would, now that the view is torn down
                        return@post
                    }
                    if (blockedByPurchase(nativeAd, callback)) return@post
                    trackDisplayedAd(nativeAd)
                    // Remove any provider view left over from a previous waterfall load
                    removeWaterfallProviderViews()
                    viewGroup.visibility = View.VISIBLE
                    nativeAdView.visibility = View.VISIBLE
                    shimmerFrameLayout.visibility = View.GONE
                    binding.root.visibility = View.VISIBLE

                    // NOTE: Do NOT cache ad here - it's being displayed immediately
                    // Caching is only for preloaded ads that will be shown later
                    // Ads expire after 1 hour, so caching displayed ads wastes memory

                    populateNativeAdView(nativeAd, nativeAdView)

                    // Click/impression/paid reporting is no longer a separate AdListener -
                    // it is delivered through the loaded NativeAd's own adEventCallback.
                    // NOTE: onAdOpened()/onAdClosed() have no Next-Gen native equivalent and
                    // are no longer forwarded (see migration report).
                    nativeAd.adEventCallback = object : NativeAdEventCallback {
                        override fun onAdImpression() {
                            val params = Bundle().apply {
                                putString(FirebaseAnalytics.Param.AD_UNIT_NAME, adUnitId)
                            }
                            firebaseAnalytics?.logEvent(FirebaseAnalytics.Event.AD_IMPRESSION, params)
                            AdDebugUtils.logEvent(adUnitId, "onAdImpression", "NativeLarge impression", true)
                            mainHandler.post { callback?.onAdImpression() }
                        }

                        override fun onAdClicked() {
                            AdDebugUtils.logEvent(adUnitId, "onAdClicked", "NativeLarge clicked", true)
                            mainHandler.post { callback?.onAdClicked() }
                        }

                        override fun onAdPaid(value: AdValue) {
                            val adValueInStandardUnits = value.valueMicros / 1_000_000.0
                            val params = Bundle().apply {
                                putString(FirebaseAnalytics.Param.AD_UNIT_NAME, adUnitId)
                                putDouble(FirebaseAnalytics.Param.VALUE, adValueInStandardUnits)
                                putString(FirebaseAnalytics.Param.CURRENCY, value.currencyCode)
                            }
                            firebaseAnalytics!!.logEvent("ad_paid_event", params)
                        }
                    }

                    AdDebugUtils.logEvent(adUnitId, "onAdLoaded", "NativeLarge loaded successfully", true)
                    callback?.onAdLoaded()
                }
            }

            override fun onAdFailedToLoad(adError: LoadAdError) {
                Handler(Looper.getMainLooper()).post {
                    // Checked before the cache fallback, which would use up a cached ad
                    if (generation != loadGeneration) return@post
                    if (blockedByPurchase(null, callback)) return@post
                    // Try to use cached ad if available and not explicitly requesting a new ad
                    if (NativeAdManager.enableCachingNativeAds && !useCachedAd) {
                        // First try specific ad unit, then fallback to any cached ad
                        val cachedAd = NativeAdManager.getCachedNativeAd(adUnitId, enableFallbackToAnyAd = true)
                        if (cachedAd != null) {
                            AdDebugUtils.logEvent(adUnitId, "usedFallbackCache", "Used fallback cached ad after network failure", true)
                            displayAd(cachedAd)
                            callback?.onAdLoaded()
                            return@post
                        }
                    }

                    AdDebugUtils.logEvent(adUnitId, "onFailedToLoad", "NativeLarge failed: ${adError.message}", false)
                    viewGroup.visibility = View.GONE
                    nativeAdView.visibility = View.GONE
                    shimmerFrameLayout.visibility = View.GONE

                    val params = Bundle().apply {
                        putString(FirebaseAnalytics.Param.AD_UNIT_NAME, adUnitId)
                        putString("ad_error_code", adError.code.toString())
                        if (AdManageKitConfig.enablePerformanceMetrics) {
                            putString("error_message", adError.message)
                        }
                    }
                    firebaseAnalytics?.logEvent("ad_failed_to_load", params)
                    callback?.onFailedToLoad(adError)
                }
            }
        }

        // The Next-Gen SDK throws if a request is made before MobileAds.initialize() completes,
        // so hold the load until it has. A wait that times out fails through the path above.
        pendingInitWait?.cancel()
        pendingInitWait = MobileAdsGate.runWhenReady(
            onTimeout = { loaderCallback.onAdFailedToLoad(MobileAdsGate.timeoutError()) },
        ) { NativeAdLoader.load(nativeAdRequest, loaderCallback) }
    }

    fun displayAd(preloadedNativeAd: NativeAd) {
        val nativeAdView: NativeAdView = binding.nativeAdView
        val viewGroup = binding.adUnit
        val shimmerFrameLayout: ShimmerFrameLayout = binding.shimmerContainerNative
        val purchaseProvider = BillingConfig.getPurchaseProvider()
        if (purchaseProvider.isPurchased()) {
            shimmerFrameLayout.visibility = View.GONE
            // Premium user: collapse the slot entirely so no blank gap is left behind.
            binding.root.visibility = View.GONE
            callback?.onFailedToLoad(
                LoadAdError(
                    LoadAdError.ErrorCode.INTERNAL_ERROR,
                    AdManager.PURCHASED_APP_ERROR_MESSAGE,
                    null
                )
            )
            return
        }

        trackDisplayedAd(preloadedNativeAd)
        // Remove any provider view left over from a previous waterfall load
        removeWaterfallProviderViews()

        firebaseAnalytics = FirebaseAnalytics.getInstance(context)
        nativeAdView.headlineView = nativeAdView.findViewById(R.id.primary)
        nativeAdView.bodyView = nativeAdView.findViewById(R.id.secondary)
        nativeAdView.callToActionView = nativeAdView.findViewById(R.id.cta)
        nativeAdView.iconView = nativeAdView.findViewById(R.id.icon)
        nativeAdView.advertiserView = nativeAdView.findViewById(R.id.tertiary)
        nativeAdView.adChoicesView = nativeAdView.findViewById(R.id.ad_choices_view)
        // NativeAdView.mediaView has no setter anymore - see loadNewAdInternal().

        // setOnPaidEventListener() no longer exists - paid reporting moves to adEventCallback.
        // Matches the original scope exactly: only onAdPaid is forwarded here (no
        // click/impression forwarding was ever wired for displayAd()-shown ads).
        preloadedNativeAd.adEventCallback = object : NativeAdEventCallback {
            override fun onAdPaid(value: AdValue) {
                val adValueInStandardUnits = value.valueMicros / 1_000_000.0
                val params = Bundle().apply {
                    putString(FirebaseAnalytics.Param.AD_UNIT_NAME, adUnitId)
                    putDouble(FirebaseAnalytics.Param.VALUE, adValueInStandardUnits)
                    putString(FirebaseAnalytics.Param.CURRENCY, value.currencyCode)
                }
                firebaseAnalytics!!.logEvent("ad_paid_event", params)
            }
        }

        populateNativeAdView(preloadedNativeAd, nativeAdView)
        binding.root.visibility = View.VISIBLE
        viewGroup.visibility = View.VISIBLE
        nativeAdView.visibility = View.VISIBLE
        shimmerFrameLayout.visibility = View.GONE
    }

    private fun populateNativeAdView(nativeAd: NativeAd, nativeAdView: NativeAdView) {
        Log.d(TAG, "AdChoices info: ${nativeAd.adChoicesInfo}")
        nativeAdView.headlineView?.let { headlineView ->
            (headlineView as TextView).text = nativeAd.headline ?: ""
        }

        nativeAdView.bodyView?.let { bodyView ->
            (bodyView as TextView).text = nativeAd.body ?: ""
        }

        nativeAdView.callToActionView?.let { callToActionView ->
            (callToActionView as TextView).text = nativeAd.callToAction ?: ""
        }

        nativeAdView.iconView?.let { iconView ->
            val icon = nativeAd.icon
            if (icon == null) {
                iconView.visibility = View.INVISIBLE
            } else {
                (iconView as ImageView).setImageDrawable(icon.drawable)
                iconView.visibility = View.VISIBLE
            }
        }

        nativeAdView.advertiserView?.let { advertiserView ->
            val advertiser = nativeAd.advertiser
            if (advertiser == null) {
                advertiserView.visibility = View.INVISIBLE
            } else {
                (advertiserView as TextView).text = advertiser
                advertiserView.visibility = View.VISIBLE
            }
        }

        nativeAdView.adChoicesView?.let { adChoicesView ->
            if (nativeAd.adChoicesInfo == null) {
                adChoicesView.visibility = View.GONE
            } else {
                adChoicesView.visibility = View.VISIBLE
            }
        }

        // setNativeAd() no longer exists on NativeAdView - registerNativeAd() both binds
        // the ad's assets/tracking to this view AND associates the MediaView in one call.
        nativeAdView.registerNativeAd(nativeAd, binding.mediaView)
    }

    // =================== WATERFALL METHODS ===================

    private fun resolveAdUnit(logicalName: String): (AdProvider) -> String? = { provider ->
        AdUnitMapping.getAdUnitId(logicalName, provider)
            ?: logicalName.takeIf { provider == AdProvider.ADMOB }
    }

    private fun loadViaWaterfall(context: Context, adUnitId: String, callback: AdLoadCallback?) {
        val shimmerFrameLayout: ShimmerFrameLayout = binding.shimmerContainerNative
        val viewGroup = binding.adUnit as FrameLayout
        val purchaseProvider = BillingConfig.getPurchaseProvider()
        if (purchaseProvider.isPurchased()) {
            shimmerFrameLayout.visibility = View.GONE
            // Premium user: collapse the slot entirely so no blank gap is left behind.
            binding.root.visibility = View.GONE
            callback?.onFailedToLoad(
                LoadAdError(LoadAdError.ErrorCode.INTERNAL_ERROR, AdManager.PURCHASED_APP_ERROR_MESSAGE, null)
            )
            return
        }

        firebaseAnalytics = FirebaseAnalytics.getInstance(context)

        val waterfall = NativeWaterfall(
            providers = AdProviderConfig.getNativeChain(),
            adUnitResolver = resolveAdUnit(adUnitId)
        )
        nativeWaterfall = waterfall

        waterfall.load(context, callback = object : NativeAdProvider.NativeAdCallback {
            override fun onNativeAdLoaded(adView: android.view.View, nativeAdRef: Any) {
                if (blockedByPurchase(nativeAdRef as? NativeAd, callback)) return
                waterfallNativeAdRef = nativeAdRef

                // AdMob returns raw NativeAd — use existing layout and population logic
                if (nativeAdRef is NativeAd) {
                    // displayAd() installs its own callback; the provider's one carries the
                    // impression, click and paid events of this load
                    val events = nativeAdRef.adEventCallback
                    displayAd(nativeAdRef)
                    nativeAdRef.adEventCallback = events
                } else {
                    // Non-AdMob provider (e.g. Yandex) returns a pre-built view.
                    // Destroy the previously displayed AdMob ad it replaces (if any).
                    currentNativeAd?.destroy()
                    currentNativeAd = null
                    // Remove only previously added provider views — keep binding.nativeAdView
                    // and the shimmer in the hierarchy (hidden) so a later AdMob load can
                    // still render into them
                    removeWaterfallProviderViews()
                    val parent = adView.parent as? android.view.ViewGroup
                    parent?.removeView(adView)
                    viewGroup.addView(adView)
                    binding.root.visibility = View.VISIBLE
                    viewGroup.visibility = View.VISIBLE
                    binding.nativeAdView.visibility = View.GONE
                    shimmerFrameLayout.visibility = View.GONE
                }

                AdDebugUtils.logEvent(adUnitId, "onAdLoaded", "NativeLarge waterfall loaded", true)
                callback?.onAdLoaded()
            }

            override fun onNativeAdFailedToLoad(error: AdKitAdError) {
                if (nativeWaterfall === waterfall) nativeWaterfall = null
                viewGroup.visibility = View.GONE
                binding.nativeAdView.visibility = View.GONE
                shimmerFrameLayout.visibility = View.GONE

                AdDebugUtils.logEvent(adUnitId, "onFailedToLoad", "NativeLarge waterfall failed: ${error.message}", false)
                val params = Bundle().apply {
                    putString(FirebaseAnalytics.Param.AD_UNIT_NAME, adUnitId)
                    putString("ad_error_code", error.code.toString())
                }
                firebaseAnalytics?.logEvent("ad_failed_to_load", params)
                callback?.onFailedToLoad(LoadAdError(LoadAdError.ErrorCode.INTERNAL_ERROR, error.message, null))
            }

            override fun onNativeAdClicked() { callback?.onAdClicked() }
            override fun onNativeAdImpression() {
                val params = Bundle().apply { putString(FirebaseAnalytics.Param.AD_UNIT_NAME, adUnitId) }
                firebaseAnalytics?.logEvent(FirebaseAnalytics.Event.AD_IMPRESSION, params)
                callback?.onAdImpression()
            }
            override fun onPaidEvent(adValue: AdKitAdValue) {
                val adValueInStandardUnits = adValue.valueMicros / 1_000_000.0
                val params = Bundle().apply {
                    putString(FirebaseAnalytics.Param.AD_UNIT_NAME, adUnitId)
                    putDouble(FirebaseAnalytics.Param.VALUE, adValueInStandardUnits)
                    putString(FirebaseAnalytics.Param.CURRENCY, adValue.currencyCode)
                }
                firebaseAnalytics?.logEvent("ad_paid_event", params)
            }
        }, sizeHint = NativeAdSize.LARGE)
    }

    fun hideAd() {
        binding.root.visibility = View.GONE
    }

    fun setAdManagerCallback(callback: AdLoadCallback) {
        this.callback = callback
    }

    fun showAd() {
        binding.root.visibility = View.VISIBLE
    }

    /**
     * Removes provider views added by a previous waterfall load while keeping the
     * permanent children (the AdMob NativeAdView and the shimmer) in the hierarchy,
     * so later AdMob loads can still render into [LayoutNativeLargeBinding.nativeAdView].
     */
    private fun removeWaterfallProviderViews() {
        val viewGroup = binding.adUnit
        for (i in viewGroup.childCount - 1 downTo 0) {
            val child = viewGroup.getChildAt(i)
            if (child !== binding.nativeAdView && child !== binding.shimmerContainerNative) {
                viewGroup.removeViewAt(i)
            }
        }
    }

    // =================== LIFECYCLE / CLEANUP ===================

    /** SDK ad events arrive on a background thread; app handlers commonly touch views. */
    private val mainHandler = Handler(Looper.getMainLooper())

    /**
     * Tracks the currently displayed NativeAd, destroying the previously displayed
     * one when it is replaced. Never destroys the ad that was just handed to us
     * (guards against re-displaying the same instance).
     */
    private fun trackDisplayedAd(newAd: NativeAd) {
        val previous = currentNativeAd
        if (previous !== newAd) {
            previous?.destroy()
        }
        currentNativeAd = newAd
    }

    /**
     * Destroys the currently displayed native ad and clears waterfall state.
     *
     * Call this from your screen's teardown (e.g. Activity.onDestroy / Fragment.onDestroyView)
     * when the ad is no longer needed. It is also invoked automatically from
     * [onDetachedFromWindow] when the host Activity is finishing or destroyed.
     * It is intentionally NOT called on plain detach, so the view survives
     * RecyclerView detach/reattach cycles with its ad intact.
     */
    fun destroy() {
        loadGeneration++
        lateInitReload.cancel()
        pendingInitWait?.cancel()
        pendingInitWait = null
        val displayedAd = currentNativeAd
        currentNativeAd = null
        displayedAd?.destroy()

        // Destroy the waterfall AdMob ad if it is distinct from the displayed one.
        // Non-AdMob refs (e.g. Yandex) expose no destroy API; dropping the reference is enough.
        val waterfallRef = waterfallNativeAdRef
        waterfallNativeAdRef = null
        if (waterfallRef is NativeAd && waterfallRef !== displayedAd) {
            waterfallRef.destroy()
        }

        // Cancels an in-flight chain. The shared providers themselves are left alone.
        nativeWaterfall?.destroy()
        nativeWaterfall = null
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        // Auto-destroy only when the host Activity is going away. A plain detach
        // (e.g. RecyclerView recycling) must keep the displayed ad alive.
        val activity = findHostActivity()
        if (activity != null && (activity.isFinishing || activity.isDestroyed)) {
            destroy()
        }
    }

    private fun findHostActivity(): Activity? {
        var ctx: Context? = context
        while (ctx is android.content.ContextWrapper) {
            if (ctx is Activity) return ctx
            ctx = ctx.baseContext
        }
        return null
    }
}