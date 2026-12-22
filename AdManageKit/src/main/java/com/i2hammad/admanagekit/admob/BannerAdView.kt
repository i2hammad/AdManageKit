package com.i2hammad.admanagekit.admob

import android.app.Activity
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.WindowMetrics
import android.view.Gravity
import android.widget.FrameLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.facebook.shimmer.ShimmerFrameLayout
import com.google.android.libraries.ads.mobile.sdk.banner.AdSize
import com.google.android.libraries.ads.mobile.sdk.banner.AdView
import com.google.android.libraries.ads.mobile.sdk.banner.BannerAd
import com.google.android.libraries.ads.mobile.sdk.banner.BannerAdEventCallback
import com.google.android.libraries.ads.mobile.sdk.banner.BannerAdRefreshCallback
import com.google.android.libraries.ads.mobile.sdk.banner.BannerAdRequest
import com.google.android.libraries.ads.mobile.sdk.common.AdValue
import com.google.android.libraries.ads.mobile.sdk.common.LoadAdError
import com.google.firebase.analytics.FirebaseAnalytics
import com.i2hammad.admanagekit.R
import com.i2hammad.admanagekit.core.BillingConfig
import com.i2hammad.admanagekit.core.ad.AdKitAdError
import com.i2hammad.admanagekit.core.ad.AdKitAdValue
import com.i2hammad.admanagekit.core.ad.AdProvider
import com.i2hammad.admanagekit.core.ad.AdProviderConfig
import com.i2hammad.admanagekit.core.ad.AdUnitMapping
import com.i2hammad.admanagekit.core.ad.BannerAdProvider
import com.i2hammad.admanagekit.config.AdManageKitConfig
import com.i2hammad.admanagekit.config.BannerAdSize
import com.i2hammad.admanagekit.config.CollapsibleBannerPlacement
import com.i2hammad.admanagekit.utils.AdDebugUtils
import com.i2hammad.admanagekit.waterfall.BannerWaterfall
import com.i2hammad.admanagekit.core.ad.InlineBannerSize
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Enhanced BannerAdView with improved reliability, performance, and lifecycle management.
 * 
 * This view provides advanced banner ad functionality including:
 * - Memory leak prevention with WeakReference holders
 * - Automatic retry logic
 * - Lifecycle-aware ad refresh
 * - Performance monitoring and debug integration
 * - Thread-safe operations
 * 
 * @since 1.0.0 (Enhanced in 2.1.0)
 */
class BannerAdView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr), LifecycleEventObserver {

    private var firebaseAnalytics: FirebaseAnalytics? = null
    private var adView: AdView? = null
    private var shimmerFrameLayout: ShimmerFrameLayout
    private var layBannerAd: FrameLayout
    
    // Enhanced memory management with WeakReference
    private var activityRef: WeakReference<Activity>? = null 
    var callback: AdLoadCallback? = null
    
    // Enhanced features
    private var currentAdUnitId: String? = null
    // Original load configuration, preserved so auto-refresh reloads keep the same behavior
    private var currentCollapsible: Boolean = false
    private var currentPlacement: CollapsibleBannerPlacement = CollapsibleBannerPlacement.BOTTOM
    private var currentBannerSize: BannerAdSize = BannerAdSize.ADAPTIVE
    private var isAdLoading = AtomicBoolean(false)

    // A load held until MobileAds.initialize() completes; cancelled by cleanup().
    private var pendingInitWait: MobileAdsGate.Wait? = null
    private val lateInitReload = LateInitReload("BannerAdView")
    private var loadAttempt = AtomicInteger(0)
    private var refreshHandler: Handler? = null
    private var refreshRunnable: Runnable? = null
    private var autoRefreshEnabled = false
    private var customRefreshIntervalSeconds: Int? = null // Per-view interval set via enableAutoRefresh()
    private val refreshIntervalSeconds get() = customRefreshIntervalSeconds
        ?: AdManageKitConfig.defaultBannerRefreshInterval.inWholeSeconds.toInt()
    
    // Waterfall support
    private var bannerWaterfall: BannerWaterfall? = null
    /** Releases the waterfall banner on display. Providers leave that to whoever shows it. */
    private var releaseShownBanner: (() -> Unit)? = null
    /** Bumped by [cleanup]; a load started before it must not touch the view afterwards. */
    private var loadGeneration = 0
    private val useWaterfall: Boolean
        get() = AdProviderConfig.getBannerChain().isNotEmpty()

    // Lifecycle we registered this view on, kept so cleanup() can unregister.
    // A Lifecycle holds a strong reference to its observers, so a view removed from
    // a still-living activity would otherwise be retained by it.
    private var registeredLifecycle: Lifecycle? = null

    // Performance tracking
    private var loadStartTime: Long = 0
    private val maxRetryAttempts
        get() = AdManageKitConfig.bannerMaxRetryAttempts ?: AdManageKitConfig.maxRetryAttempts

    // A failed load waiting to be retried; cancelled by cleanup() and replaced by any newer load
    private val retryHandler = Handler(Looper.getMainLooper())
    private var pendingRetry: Runnable? = null

    // Inline adaptive (BannerAdSize.INLINE_ADAPTIVE) configuration and state
    private var inlineMaxHeightDp: Int = DEFAULT_INLINE_MAX_HEIGHT_DP
    private var inlineShimmerEnabled: Boolean = false
    // A load held until this view has a measured width; removed by cleanup()
    private var pendingInlineLayout: View.OnLayoutChangeListener? = null
    // Tracks the inline banner's rendered height on the waterfall path, where only a View comes back
    private var inlineHeightWatcher: Pair<View, View.OnLayoutChangeListener>? = null
    private var lastReportedInlineHeightDp: Int = 0

    /**
     * Called on the main thread with the inline adaptive banner's height in dp once it is
     * known (after load) and again whenever a refresh changes it. Only fires for
     * [BannerAdSize.INLINE_ADAPTIVE]. The height is never above the configured max height.
     * @since 4.4.14
     */
    var onInlineAdHeightChanged: ((heightDp: Int) -> Unit)? = null

    private val isInline: Boolean get() = currentBannerSize == BannerAdSize.INLINE_ADAPTIVE

    init {
        attrs?.let {
            val typedArray = context.obtainStyledAttributes(it, R.styleable.BannerAdView, defStyleAttr, 0)
            val sizeOrdinal = typedArray.getInt(R.styleable.BannerAdView_bannerAdSize, BannerAdSize.ADAPTIVE.ordinal)
            currentBannerSize = BannerAdSize.entries.getOrElse(sizeOrdinal) { BannerAdSize.ADAPTIVE }
            val maxHeightPx = typedArray.getDimensionPixelSize(R.styleable.BannerAdView_bannerInlineMaxHeight, -1)
            if (maxHeightPx > 0) {
                inlineMaxHeightDp = clampInlineMaxHeightDp((maxHeightPx / resources.displayMetrics.density).toInt())
            }
            typedArray.recycle()
        }
        LayoutInflater.from(context).inflate(R.layout.banner_ad_view, this, true)
        shimmerFrameLayout = findViewById(R.id.shimmer_frame_layout)
        layBannerAd = findViewById(R.id.fl_ad_container)
        // Reserve the real ad height on the shimmer up front - in the design preview
        // and on the first runtime frame (before a load resizes it) the template
        // otherwise collapses to its natural ~50dp, showing a small banner shimmer
        // with empty space around it until the taller adaptive ad arrives.
        adjustShimmerLayout()
        if (!isInEditMode) {
            shimmerFrameLayout.startShimmer()
            firebaseAnalytics = FirebaseAnalytics.getInstance(context)
            refreshHandler = Handler(Looper.getMainLooper())
        }
    }

    /**
     * Stop the auto-refresh loop as soon as this view leaves the window.
     *
     * Without this, a pending refresh Runnable keeps the view (and therefore its
     * Activity context) reachable from the main-thread Handler, and each refresh
     * schedules the next one - so a detached banner would keep requesting ads
     * forever. That is both a leak and an invalid-traffic risk. The host's
     * ON_DESTROY only covers the case where the whole Activity goes away; views
     * inside a RecyclerView/ViewPager/fragment are detached long before that,
     * and a non-LifecycleOwner context gets no lifecycle callbacks at all.
     */
    override fun onDetachedFromWindow() {
        stopAutoRefresh()
        super.onDetachedFromWindow()
    }

    /**
     * Resume the refresh loop when the view comes back on screen (e.g. a recycled
     * RecyclerView row or a returning ViewPager page). [autoRefreshEnabled] is the
     * user's intent and survives detach, so honoring it here restores the previous
     * behavior for views that are merely detached rather than destroyed.
     */
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (autoRefreshEnabled && currentAdUnitId != null) {
            scheduleNextRefresh()
        }
    }

    override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
        when (event) {
            Lifecycle.Event.ON_RESUME -> {
                resumeAd()
                if (autoRefreshEnabled) {
                    startAutoRefresh()
                }
            }
            Lifecycle.Event.ON_PAUSE -> {
                pauseAd()
                stopAutoRefresh()
            }
            Lifecycle.Event.ON_DESTROY -> {
                destroyAd()
            }
            else -> { /* Handle other events if needed */ }
        }
    }


    fun loadBanner(context: Activity?, adUnitId: String?, adLoadCallback: AdLoadCallback? = null) {
        loadCollapsibleBanner(context, adUnitId, false, CollapsibleBannerPlacement.BOTTOM, adLoadCallback)
    }

    fun loadBanner(context: Activity?, adUnitId: String?) {
        loadCollapsibleBanner(context, adUnitId, false, CollapsibleBannerPlacement.BOTTOM, callback)
    }

    /**
     * Load a banner ad with an explicit size.
     *
     * @param context Activity context
     * @param adUnitId Ad unit ID
     * @param adSize Banner size to request; [BannerAdSize.ADAPTIVE] matches the default
     *        full-width adaptive behavior of the other overloads
     * @param adLoadCallback Optional callback for ad lifecycle events
     * @since 4.3.0
     */
    @JvmOverloads
    fun loadBanner(
        context: Activity?,
        adUnitId: String?,
        adSize: BannerAdSize,
        adLoadCallback: AdLoadCallback? = null
    ) {
        loadCollapsibleBanner(context, adUnitId, false, CollapsibleBannerPlacement.BOTTOM, adLoadCallback, adSize)
    }

    /**
     * Sets the banner size used by subsequent loads that don't pass an explicit size.
     * Can also be set from XML via the `bannerAdSize` attribute.
     *
     * @since 4.3.0
     */
    fun setBannerAdSize(adSize: BannerAdSize) {
        currentBannerSize = adSize
        // Reflect the new size on the placeholder immediately so a shimmer that is
        // already visible resizes to the requested height instead of waiting for load.
        adjustShimmerLayout()
    }

    /**
     * Sets the maximum height, in dp, of an [BannerAdSize.INLINE_ADAPTIVE] banner (default
     * [DEFAULT_INLINE_MAX_HEIGHT_DP]). Values below [MIN_INLINE_MAX_HEIGHT_DP] are raised to it.
     * Applies to the next load. Can also be set from XML via `bannerInlineMaxHeight`.
     *
     * @since 4.4.14
     */
    fun setInlineMaxHeight(dp: Int) {
        val clamped = clampInlineMaxHeightDp(dp)
        if (clamped != dp) {
            AdDebugUtils.logDebug("BannerAdView", "Inline max height ${dp}dp is below the minimum; using ${clamped}dp")
        }
        inlineMaxHeightDp = clamped
    }

    /**
     * Shows a small shimmer while an [BannerAdSize.INLINE_ADAPTIVE] banner loads. Off by
     * default: an inline slot reserves no height until the ad arrives. The shimmer is never
     * shown to purchased users.
     *
     * @since 4.4.14
     */
    fun setInlineShimmerEnabled(enabled: Boolean) {
        if (inlineShimmerEnabled == enabled) return
        inlineShimmerEnabled = enabled
        adjustShimmerLayout()
    }

    fun setAdCallback(callback: AdLoadCallback?) {
        this.callback = callback
    }

    // =================== DEPRECATED METHODS (kept for backward compatibility) ===================

    @Deprecated(
        message = "Use loadCollapsibleBanner with CollapsibleBannerPlacement parameter instead",
        replaceWith = ReplaceWith("loadCollapsibleBanner(context, adUnitId, collapsible, CollapsibleBannerPlacement.BOTTOM)")
    )
    fun loadCollapsibleBanner(
        context: Activity?, adUnitId: String?, collapsible: Boolean
    ) {
        loadCollapsibleBanner(context, adUnitId, collapsible, CollapsibleBannerPlacement.BOTTOM, callback)
    }

    @Deprecated(
        message = "Use loadCollapsibleBanner with CollapsibleBannerPlacement parameter instead",
        replaceWith = ReplaceWith("loadCollapsibleBanner(context, adUnitId, collapsible, CollapsibleBannerPlacement.BOTTOM, callback)")
    )
    fun loadCollapsibleBanner(
        context: Activity?,
        adUnitId: String?,
        collapsible: Boolean,
        callback: AdLoadCallback? = null
    ) {
        loadCollapsibleBanner(context, adUnitId, collapsible, CollapsibleBannerPlacement.BOTTOM, callback)
    }

    // =================== NEW METHODS (recommended) ===================

    /**
     * Load a collapsible banner ad with custom placement direction.
     *
     * @param context Activity context
     * @param adUnitId Ad unit ID
     * @param collapsible Whether the banner should be collapsible
     * @param placement Direction from which the banner collapses (TOP or BOTTOM)
     * @param callback Optional callback for ad lifecycle events
     * @param adSize Banner size to request; null keeps the current size
     *        (XML `bannerAdSize` attribute, [setBannerAdSize], or ADAPTIVE default).
     *        Collapsible banners require an adaptive size per AdMob policy.
     */
    fun loadCollapsibleBanner(
        context: Activity?,
        adUnitId: String?,
        collapsible: Boolean,
        placement: CollapsibleBannerPlacement,
        callback: AdLoadCallback? = null,
        adSize: BannerAdSize? = null
    ) {
        if (isInEditMode || context == null || adUnitId == null) return

        // Enhanced memory management
        this.activityRef = WeakReference(context)
        this.currentAdUnitId = adUnitId
        this.currentPlacement = placement
        adSize?.let { this.currentBannerSize = it }
        this.callback = callback
        lastReportedInlineHeightDp = 0
        loadAttempt.set(0) // a new load gets its own retries, as for the other formats
        // Reflect a size passed here (e.g. INLINE_ADAPTIVE) on the placeholder straight away
        if (adSize != null) adjustShimmerLayout()

        if (collapsible && isInline) {
            // AdMob serves collapsible banners only for anchored sizes. Load a plain inline
            // banner rather than a request AdMob would not honor.
            AdDebugUtils.logDebug(
                "BannerAdView",
                "Collapsible banners are not supported for INLINE_ADAPTIVE; loading a plain inline banner"
            )
        }
        val effectiveCollapsible = collapsible && !isInline
        this.currentCollapsible = effectiveCollapsible

        if (effectiveCollapsible && !currentBannerSize.isAdaptive) {
            // AdMob only serves collapsible banners for anchored adaptive requests;
            // a fixed size would silently drop the collapsible behavior.
            AdDebugUtils.logDebug(
                "BannerAdView",
                "Collapsible banners require ADAPTIVE size; requested $currentBannerSize may not collapse"
            )
        }

        // Register lifecycle observer if possible. Note this is best-effort: the context
        // may not be a LifecycleOwner, and a view can be detached long before its host is
        // destroyed (RecyclerView / ViewPager / fragment view recreation), so
        // onDetachedFromWindow below is what actually bounds the refresh loop.
        if (context is LifecycleOwner) {
            registeredLifecycle = context.lifecycle
            context.lifecycle.addObserver(this)
        }

        // A load that fails because MobileAds.initialize() had not finished is retried once
        // init completes (see LateInitReload).
        lateInitReload.cancel()
        val wrapped = lateInitReload.wrap(context, callback) {
            loadCollapsibleBanner(context, adUnitId, collapsible, placement, callback, adSize)
        }
        loadBannerInternal(adUnitId, effectiveCollapsible, placement, wrapped)
    }

    /** Inline banners are sized to this view's own laid-out content width, in px. */
    private fun inlineContentWidthPx(): Int =
        if (layBannerAd.width > 0) layBannerAd.width else width - paddingLeft - paddingRight

    /**
     * Holds [load] until this view has been laid out with a real width. Returns true when the
     * load was deferred. An inline banner sized from the window would be too wide for a padded
     * card or list row, so it must not load before the view is measured.
     */
    private fun deferInlineLoadUntilLaidOut(load: () -> Unit): Boolean {
        if (!isInline || inlineContentWidthPx() > 0) return false
        // Premium users fail fast through the normal purchase-blocked path instead of waiting
        // for a layout that may never come (and nothing is made visible for them)
        if (BillingConfig.getPurchaseProvider().isPurchased()) return false
        pendingInlineLayout?.let { removeOnLayoutChangeListener(it) }
        val listener = object : View.OnLayoutChangeListener {
            override fun onLayoutChange(
                v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, orr: Int, ob: Int
            ) {
                if (inlineContentWidthPx() <= 0) return
                removeOnLayoutChangeListener(this)
                if (pendingInlineLayout === this) pendingInlineLayout = null
                load()
            }
        }
        pendingInlineLayout = listener
        addOnLayoutChangeListener(listener)
        // A GONE view (e.g. hidden after an earlier failure) is never laid out. The inline
        // placeholder takes no height (or a small opt-in shimmer), so this shows nothing early.
        if (visibility == View.GONE) visibility = View.VISIBLE
        AdDebugUtils.logDebug("BannerAdView", "Inline banner load deferred until the view is laid out")
        return true
    }

    /** The inline adaptive size for this view's width and the configured max height. */
    private fun inlineAdSize(): AdSize {
        val widthDp = (inlineContentWidthPx() / resources.displayMetrics.density).toInt()
        return AdSize.getInlineAdaptiveBannerAdSize(widthDp, inlineMaxHeightDp)
    }

    /** Reports a new inline height (dp, capped at the max height) if it changed. */
    private fun reportInlineHeight(heightDp: Int) {
        if (!isInline || heightDp <= 0) return
        val capped = heightDp.coerceAtMost(inlineMaxHeightDp)
        if (capped == lastReportedInlineHeightDp) return
        lastReportedInlineHeightDp = capped
        AdDebugUtils.logDebug("BannerAdView", "Inline banner height: ${capped}dp (max ${inlineMaxHeightDp}dp)")
        onInlineAdHeightChanged?.invoke(capped)
    }

    /** Sizes the loaded AdView to the inline ad's real height (it may change on refresh). */
    private fun applyInlineAdHeight(heightDp: Int) {
        val view = adView ?: return
        val capped = heightDp.coerceAtMost(inlineMaxHeightDp)
        val params = (view.layoutParams as? FrameLayout.LayoutParams) ?: centeredBannerLayoutParams()
        params.height = (capped * resources.displayMetrics.density).toInt()
        params.gravity = Gravity.CENTER_HORIZONTAL
        view.layoutParams = params
    }

    /**
     * Waterfall path: only a View comes back, so follow its laid-out height to learn the
     * inline ad's height - initially and after every refresh.
     */
    private fun watchInlineHeight(bannerView: View) {
        clearInlineHeightWatcher()
        if (!isInline) return
        val listener = View.OnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            if (v.height > 0) reportInlineHeight((v.height / resources.displayMetrics.density).toInt())
        }
        bannerView.addOnLayoutChangeListener(listener)
        inlineHeightWatcher = bannerView to listener
    }

    private fun clearInlineHeightWatcher() {
        inlineHeightWatcher?.let { (view, listener) -> view.removeOnLayoutChangeListener(listener) }
        inlineHeightWatcher = null
    }
    
    /**
     * Internal method that handles the actual ad loading with enhanced features.
     */
    private fun loadBannerInternal(
        adUnitId: String,
        collapsible: Boolean,
        placement: CollapsibleBannerPlacement = CollapsibleBannerPlacement.BOTTOM,
        callback: AdLoadCallback? = null
    ) {
        cancelPendingRetry()

        // Inline banners are sized to this view's own width, so wait until it is laid out
        if (deferInlineLoadUntilLaidOut { loadBannerInternal(adUnitId, collapsible, placement, callback) }) return

        if (useWaterfall) { loadBannerViaWaterfall(adUnitId, collapsible, placement, callback); return }

        // The Next-Gen SDK throws if a request is made before MobileAds.initialize() completes.
        // Hold the load until it has, before claiming isAdLoading, so a wait that times out
        // leaves nothing stuck; it then fails through the normal failure path.
        if (!MobileAdsGate.isReady()) {
            pendingInitWait?.cancel()
            pendingInitWait = MobileAdsGate.runWhenReady(
                onTimeout = {
                    handleAdLoadFailure(adUnitId, MobileAdsGate.timeoutError(), callback, MobileAdsGate.TIMEOUT_MESSAGE)
                },
            ) { loadBannerInternal(adUnitId, collapsible, placement, callback) }
            return
        }

        // Prevent concurrent loads
        if (!isAdLoading.compareAndSet(false, true)) {
            AdDebugUtils.logDebug("BannerAdView", "Ad loading already in progress for $adUnitId")
            return
        }
        
        val attempt = loadAttempt.get()
        loadStartTime = System.currentTimeMillis()
        
        // Check purchase status
        val purchaseProvider = BillingConfig.getPurchaseProvider()
        if (purchaseProvider.isPurchased()) {
            // Next-Gen SDK's LoadAdError.ErrorCode is a closed enum with no
            // purchase-blocked value, so this only carries the message - the
            // numeric PURCHASED_APP_ERROR_CODE (1001) contract lives on
            // AdKitAdError in the SDK-agnostic waterfall/provider path, not here.
            handleAdLoadFailure(
                adUnitId,
                LoadAdError(LoadAdError.ErrorCode.INTERNAL_ERROR, AdManager.PURCHASED_APP_ERROR_MESSAGE, null),
                callback,
                "User has purchased app",
                isPurchaseBlocked = true
            )
            return
        }

        // Use activity safely with WeakReference
        val activity = activityRef?.get()
        if (activity == null || activity.isFinishing || activity.isDestroyed) {
            handleAdLoadFailure(
                adUnitId,
                LoadAdError(LoadAdError.ErrorCode.INTERNAL_ERROR, "Activity not available", null),
                callback,
                "Activity reference is null or invalid"
            )
            return
        }
        
        try {
            // Make sure the banner is visible during loading
            visibility = View.VISIBLE
            shimmerFrameLayout.visibility = View.VISIBLE
            shimmerFrameLayout.startShimmer()
            
            // Destroy the previous AdView (if any) before replacing it to avoid
            // leaking a WebView-backed view on every reload/auto-refresh
            adView?.let { old ->
                (old.parent as? ViewGroup)?.removeView(old)
                old.destroy()
            }
            releaseWaterfallBanner()

            // Create AdView (Next-Gen SDK: ad unit id and size are no longer set
            // on the AdView itself - setAdUnitId()/setAdSize() are gone - both are
            // now supplied via the request below)
            val calculatedAdSize = getAdSize()
            adView = AdView(activity)

            // Build ad request
            val requestBuilder = BannerAdRequest.Builder(adUnitId, calculatedAdSize)

            // Add collapsible extras if needed (never for inline - AdMob only collapses anchored banners)
            if (shouldRequestCollapsible(collapsible, AdManageKitConfig.enableCollapsibleBannersByDefault, isInline)) {
                val extras = Bundle()
                extras.putString("collapsible", placement.value)
                requestBuilder.setGoogleExtrasBundle(extras)

                AdDebugUtils.logDebug("BannerAdView", "Loading collapsible banner with placement: ${placement.value}")
            }

            // Adjust shimmer to match ad size
            adjustShimmerLayout()

            // Load the ad. Click/impression/open/close/paid events are wired onto
            // the BannerAd handed back in onAdLoaded (see createEnhancedAdLoadCallback) -
            // Next-Gen SDK exposes them there, not on the AdView and not via a
            // separate AdListener/OnPaidEventListener.
            val adRequest = requestBuilder.build()
            adView?.loadAd(adRequest, createEnhancedAdLoadCallback(adUnitId, callback))

            // Notify callback of load start
            callback?.onAdLoadStarted()

        } catch (e: Exception) {
            handleAdLoadFailure(
                adUnitId,
                LoadAdError(LoadAdError.ErrorCode.INTERNAL_ERROR, "Exception during ad load: ${e.message}", null),
                callback,
                "Exception occurred: ${e.message}"
            )
        }
    }

    /**
     * Before the first layout the anchored adaptive placeholder can only be sized from the
     * window, but the ad is sized from this view's own width. In a padded slot the shimmer
     * was therefore too tall until the load corrected it, and the content below jumped. The
     * real width is known here, so the very first frame already has the ad's height.
     */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
            fitAnchoredShimmerTo(MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight)
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun fitAnchoredShimmerTo(slotWidthPx: Int) {
        if (slotWidthPx <= 0 || isInline || !currentBannerSize.isAdaptive) return
        if (shimmerFrameLayout.visibility == View.GONE || shimmerFrameLayout.parent == null) return
        try {
            val ctx = activityRef?.get() ?: context
            val height = getAdSize(ctx, slotWidthPx).getHeightInPixels(ctx)
            val params = shimmerFrameLayout.layoutParams
            if (height <= 0 || params.height == height) return
            params.height = height
            // Already inside a measure pass: flag the chain so it is re-measured now, rather
            // than requesting another layout
            var view: View? = shimmerFrameLayout
            while (view != null && view !== this) {
                view.forceLayout()
                view = view.parent as? View
            }
        } catch (e: Exception) {
            AdDebugUtils.logDebug("BannerAdView", "fitAnchoredShimmerTo skipped: ${e.message}")
        }
    }

    private fun adjustShimmerLayout() {
        try {
            val ctx = activityRef?.get() ?: context
            val params = shimmerFrameLayout.layoutParams as? FrameLayout.LayoutParams
                ?: FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT
                )

            if (isInline) {
                // An inline slot's height is unknown until the ad loads, so it reserves nothing -
                // or only a small optional shimmer, never for purchased users.
                val showShimmer = inlineShimmerEnabled &&
                    (isInEditMode || !BillingConfig.getPurchaseProvider().isPurchased())
                params.width = FrameLayout.LayoutParams.MATCH_PARENT
                params.height = if (showShimmer) {
                    (INLINE_SHIMMER_HEIGHT_DP * resources.displayMetrics.density).toInt()
                } else 0
                params.gravity = Gravity.CENTER_HORIZONTAL
                shimmerFrameLayout.layoutParams = params
                return
            }

            val adSize = getAdSize(ctx)

            // Use the SDK's own resolved pixel height rather than density * adSize.height:
            // for an anchored-adaptive banner the nominal dp height under-reports the real
            // slot, which left the shimmer at ~50dp with empty space below while the taller
            // ad loaded in. getHeightInPixels() is exactly what the rendered banner occupies.
            val density = resources.displayMetrics.density
            params.height = adSize.getHeightInPixels(ctx).takeIf { it > 0 }
                ?: (density * adSize.height).toInt()

            if (currentBannerSize.isAdaptive) {
                // Anchored adaptive spans the full width; let the shimmer fill it too so it
                // lines up edge-to-edge with the loaded ad.
                params.width = FrameLayout.LayoutParams.MATCH_PARENT
            } else {
                // Fixed sizes (e.g. 300x250) are narrower than the container; center the
                // placeholder to match the centered ad (see centeredBannerLayoutParams).
                params.width = adSize.getWidthInPixels(ctx).takeIf { it > 0 }
                    ?: (density * adSize.width).toInt()
            }
            params.gravity = Gravity.CENTER_HORIZONTAL
            shimmerFrameLayout.layoutParams = params
        } catch (e: Exception) {
            // Never let placeholder sizing (e.g. an SDK call in the design preview before
            // MobileAds is initialized) break rendering; the shimmer keeps its XML height.
            AdDebugUtils.logDebug("BannerAdView", "adjustShimmerLayout skipped: ${e.message}")
        }
    }

    /**
     * Creates the enhanced ad load callback with improved error handling.
     *
     * Next-Gen SDK splits what used to be a single AdListener into two pieces:
     * load success/failure arrive here via [com.google.android.libraries.ads.mobile.sdk.common.AdLoadCallback],
     * while click/open/close/impression/paid events are only available on the
     * loaded [BannerAd] itself (wired up inside [onAdLoaded] below) - there is no
     * longer a single listener object that covers both.
     */
    private fun createEnhancedAdLoadCallback(
        adUnitId: String,
        callback: AdLoadCallback?
    ): com.google.android.libraries.ads.mobile.sdk.common.AdLoadCallback<BannerAd> {
        val generation = loadGeneration
        return object : com.google.android.libraries.ads.mobile.sdk.common.AdLoadCallback<BannerAd> {
            override fun onAdLoaded(bannerAd: BannerAd) {
                if (generation != loadGeneration) return // cleanup() already destroyed the AdView
                // Wire click/open/close/impression/paid events on the BannerAd -
                // Next-Gen SDK callbacks fire on a background thread, so each
                // dispatch to the (possibly UI-touching) external callback is
                // wrapped on the main thread, matching the old SDK's guarantee.
                bannerAd.adEventCallback = object : BannerAdEventCallback {
                    override fun onAdClicked() {
                        ensureMainThread {
                            AdDebugUtils.logEvent(adUnitId, "onAdClicked", "Banner ad clicked", true)
                            callback?.onAdClicked()
                        }
                    }

                    override fun onAdDismissedFullScreenContent() {
                        ensureMainThread {
                            AdDebugUtils.logEvent(adUnitId, "onAdClosed", "Banner ad closed", true)
                            callback?.onAdClosed()
                        }
                    }

                    override fun onAdShowedFullScreenContent() {
                        ensureMainThread {
                            AdDebugUtils.logEvent(adUnitId, "onAdOpened", "Banner ad opened", true)
                            callback?.onAdOpened()
                        }
                    }

                    override fun onAdImpression() {
                        ensureMainThread {
                            val loadTime = System.currentTimeMillis() - loadStartTime
                            val params = Bundle().apply {
                                putString(FirebaseAnalytics.Param.AD_UNIT_NAME, adUnitId)
                                if (AdManageKitConfig.enablePerformanceMetrics) {
                                    putLong("load_time_ms", loadTime)
                                    putInt("attempt_number", loadAttempt.get())
                                }
                            }
                            firebaseAnalytics?.logEvent(FirebaseAnalytics.Event.AD_IMPRESSION, params)

                            AdDebugUtils.logEvent(adUnitId, "onAdImpression", "Banner ad impression (load time: ${loadTime}ms)", true)
                            AdDebugUtils.logPerformance(adUnitId, "AdImpression", loadTime)
                            callback?.onAdImpression()
                        }
                    }

                    override fun onAdPaid(value: AdValue) {
                        handlePaidEvent(adUnitId, value, callback)
                    }
                }

                // Inline adaptive: the real height (<= max height) is only known now, and a
                // refresh can change it - follow it so the slot always wraps the ad.
                val inlineHeightDp = if (isInline) bannerAd.getAdSize().height else 0
                if (isInline) {
                    bannerAd.bannerAdRefreshCallback = object : BannerAdRefreshCallback {
                        override fun onAdRefreshed() {
                            ensureMainThread {
                                val heightDp = bannerAd.getAdSize().height
                                AdDebugUtils.logEvent(adUnitId, "onAdRefreshed", "Inline banner refreshed (${heightDp}dp)", true)
                                applyInlineAdHeight(heightDp)
                                reportInlineHeight(heightDp)
                                forceRelayoutAfterAdSwap()
                            }
                        }
                    }
                }

                ensureMainThread {
                    if (generation == loadGeneration) handleAdLoadSuccess(adUnitId, callback, inlineHeightDp)
                }
            }

            override fun onAdFailedToLoad(adError: LoadAdError) {
                // A failure after destroyAd() must not schedule a retry for a banner that is gone
                ensureMainThread {
                    if (generation == loadGeneration) {
                        handleAdLoadFailure(adUnitId, adError, callback, "AdMob load failure")
                    }
                }
            }
        }
    }
    
    /**
     * Handles successful ad loading with enhanced features.
     */
    private fun handleAdLoadSuccess(adUnitId: String, callback: AdLoadCallback?, inlineHeightDp: Int = 0) {
        ensureMainThread {
            // Update UI
            clearInlineHeightWatcher()
            layBannerAd.removeAllViews()
            adView?.let { adView ->
                val parent = adView.parent as? ViewGroup
                parent?.removeView(adView)
                layBannerAd.addView(adView, centeredBannerLayoutParams())
            }
            if (isInline && inlineHeightDp > 0) {
                // Wrap the ad's real height and report it before onAdLoaded, so a host that
                // sizes the slot from it (e.g. Compose) already has the height
                applyInlineAdHeight(inlineHeightDp)
                reportInlineHeight(inlineHeightDp)
            }
            shimmerFrameLayout.stopShimmer()
            shimmerFrameLayout.visibility = View.GONE
            
            // Update state
            isAdLoading.set(false)
            loadAttempt.set(0) // Reset attempt counter on success
            
            // Make sure the banner is visible after successful load
            visibility = View.VISIBLE

            // The AdView was attached after the last layout pass - force a fresh one, or it
            // stays at 0x0 inside a container still sized for the shimmer (blank banner).
            forceRelayoutAfterAdSwap()

            // Start auto-refresh if enabled
            if (autoRefreshEnabled) {
                scheduleNextRefresh()
            }
            
            val loadTime = System.currentTimeMillis() - loadStartTime
            AdDebugUtils.logEvent(adUnitId, "onAdLoaded", "Banner ad loaded successfully in ${loadTime}ms", true)
            AdDebugUtils.logPerformance(adUnitId, "AdLoad", loadTime)
            
            callback?.onAdLoaded()
        }
    }
    
    /**
     * Handles ad loading failure with basic retry logic.
     */
    private fun handleAdLoadFailure(
        adUnitId: String,
        error: LoadAdError,
        callback: AdLoadCallback?,
        reason: String,
        isPurchaseBlocked: Boolean = false
    ) {
        ensureMainThread {
            // Update UI - stop shimmer but keep view visible for retries
            shimmerFrameLayout.stopShimmer()
            shimmerFrameLayout.visibility = View.GONE
            
            // Update state
            isAdLoading.set(false)
            val attempt = loadAttempt.incrementAndGet()
            
            // Log failure analytics
            val params = Bundle().apply {
                putString(FirebaseAnalytics.Param.AD_UNIT_NAME, adUnitId)
                putString("ad_error_code", error.code.toString())
                putString("failure_reason", reason)
                if (AdManageKitConfig.enablePerformanceMetrics) {
                    putInt("attempt_number", attempt)
                }
            }
            firebaseAnalytics?.logEvent("ad_failed_to_load", params)
            
            AdDebugUtils.logEvent(adUnitId, "onFailedToLoad", "$reason (attempt $attempt)", false)

            // Purchase-blocked loads should fail fast - retrying can never succeed for premium users.
            // Next-Gen SDK's LoadAdError.ErrorCode is a closed enum with no purchase-blocked
            // value, so this is signalled explicitly by the caller rather than inferred from error.code.
            if (isPurchaseBlocked) {
                visibility = View.GONE
                callback?.onFailedToLoad(error)
                return@ensureMainThread
            }

            // Retry logic based on configuration
            if (attempt <= maxRetryAttempts && AdManageKitConfig.autoRetryFailedAds) {
                val retryDelay = if (AdManageKitConfig.enableExponentialBackoff) {
                    minOf(
                        AdManageKitConfig.baseRetryDelay.inWholeMilliseconds * (1L shl (attempt - 1)),
                        AdManageKitConfig.maxRetryDelay.inWholeMilliseconds
                    )
                } else {
                    2000L // Default 2 second delay
                }
                
                cancelPendingRetry()
                val retry = Runnable {
                    AdDebugUtils.logEvent(adUnitId, "RetryAttempt", "Retrying ad load (attempt $attempt) after ${retryDelay}ms", true)
                    loadBannerInternal(adUnitId, false, CollapsibleBannerPlacement.BOTTOM, callback) // Retry without collapsible
                }
                pendingRetry = retry
                retryHandler.postDelayed(retry, retryDelay)
            } else {
                // Max retries reached or retry disabled - hide the entire banner view
                AdDebugUtils.logEvent(adUnitId, "MaxRetriesReached", "Max retries reached for $adUnitId", false)
                visibility = View.GONE
                callback?.onFailedToLoad(error)
                // One unfilled refresh must not end auto-refresh for good
                if (autoRefreshEnabled && isAttachedToWindow) scheduleNextRefresh()
            }
        }
    }
    
    /**
     * Handles paid event with enhanced tracking.
     */
    private fun handlePaidEvent(adUnitId: String, adValue: AdValue, callback: AdLoadCallback?) {
        // Next-Gen SDK's onAdPaid fires on a background thread; wrap to preserve
        // the old SDK's main-thread guarantee for this (possibly UI-touching) callback.
        ensureMainThread {
            val adValueInStandardUnits = adValue.valueMicros / 1_000_000.0
            val params = Bundle().apply {
                putString(FirebaseAnalytics.Param.AD_UNIT_NAME, adUnitId)
                putDouble(FirebaseAnalytics.Param.VALUE, adValueInStandardUnits)
                putString(FirebaseAnalytics.Param.CURRENCY, adValue.currencyCode)
                putString("ad_format", "banner")
                if (AdManageKitConfig.enablePerformanceMetrics) {
                    putLong("session_time", System.currentTimeMillis() - loadStartTime)
                }
            }
            firebaseAnalytics?.logEvent("ad_paid_event", params)

            AdDebugUtils.logEvent(adUnitId, "onPaidEvent", "Ad revenue: $adValueInStandardUnits ${adValue.currencyCode}", true)

            callback?.onPaidEvent(adValue)
        }
    }

    /**
     * Force a real measure/layout pass after the loaded ad view replaces the shimmer.
     *
     * Swapping the children of [layBannerAd] raises an ordinary [requestLayout], but that
     * request only travels up while each ancestor reports `isLayoutRequested == false`
     * (see `View.requestLayout`). Inside Compose's `AndroidView` interop the request has to
     * reach `AndroidViewsHandler`, which is the ONLY place that turns a View layout request
     * into a `LayoutNode.requestRemeasure()`; if any ancestor - the `ViewFactoryHolder`
     * included - still carries a pending layout flag, the request stops there and Compose
     * never re-measures the interop subtree. The banner then keeps the measurement it had
     * while the shimmer was mounted and the freshly attached AdView is left at 0x0: the ad
     * loads, reports success, and the slot renders blank until something unrelated
     * (rotation, a resize) forces a full traversal.
     *
     * Recomposition alone does not fix it either - a semantics/testTag change does not
     * invalidate measurement - so the pass has to be forced from here.
     */
    private fun forceRelayoutAfterAdSwap() {
        // Walk up flagging every ancestor, stopping at Compose's interop holder when there
        // is one. forceLayout() makes View.measure() re-run even though the MeasureSpecs
        // are unchanged, which is exactly what a swapped-in child needs.
        // The request must be raised from ABOVE the flagged chain. requestLayout() stops
        // climbing at the first parent that already reports isLayoutRequested, so asking from
        // inside the chain never reaches ViewRootImpl: with no traversal already pending (an
        // inline refresh) the flags then stay set, every later requestLayout() in the window
        // stops at them, and views added afterwards (a new fragment or tab) stay 0x0.
        // The chain is walked on each call: by the next frame the view may have moved to
        // another parent (e.g. a list row or a slot reused on another screen).
        fun flagAndRequest() {
            val chain = ArrayList<View>()
            var current: View? = this
            var composeHolder: View? = null
            while (current != null) {
                chain.add(current)
                if (current.javaClass.name.startsWith("androidx.compose.ui.viewinterop.")) {
                    composeHolder = current
                    break
                }
                current = current.parent as? View
            }
            chain.forEach { it.forceLayout() }
            if (composeHolder != null) {
                // AndroidViewsHandler.requestLayout() checks `child.isLayoutRequested` (now
                // true) and requests the node remeasure, which re-measures and re-lays out
                // the holder and everything under it.
                (composeHolder.parent as? View)?.requestLayout()
            } else {
                // Plain View host: the chain's top is the window's root, whose parent is
                // ViewRootImpl. Detached, it has no parent and nothing beyond the chain is
                // touched; attaching it later lays it out.
                chain.last().requestLayout()
            }
            invalidate()
        }

        flagAndRequest()

        // A request raised while a layout pass is already running can still be dropped
        // (ViewRootImpl.requestLayoutDuringLayout); repeat once on the next frame.
        post {
            flagAndRequest()
            AdDebugUtils.logDebug(
                "BannerAdView",
                "post-swap layout: container=${layBannerAd.width}x${layBannerAd.height} " +
                    "ad=${layBannerAd.getChildAt(0)?.width}x${layBannerAd.getChildAt(0)?.height}"
            )
        }
    }

    /**
     * The adaptive ad's width is computed in whole dp, so the rendered ad can
     * be slightly narrower than the container — center it instead of letting
     * it sit at the start edge.
     */
    private fun centeredBannerLayoutParams() = FrameLayout.LayoutParams(
        FrameLayout.LayoutParams.WRAP_CONTENT,
        FrameLayout.LayoutParams.WRAP_CONTENT,
        Gravity.CENTER_HORIZONTAL
    )

    private fun getAdSize(
        context: Context = activityRef?.get() ?: this.context,
        slotWidthPx: Int = layBannerAd.width
    ): AdSize {
        // Fixed sizes (BANNER, MEDIUM_RECTANGLE, ...) don't depend on the window width
        currentBannerSize.toFixedAdMobAdSize()?.let { return it }

        // Inline adaptive uses this view's own width (loads are deferred until it is laid out)
        if (isInline) return inlineAdSize()

        // Prefer the laid-out container width; before layout (init / design preview)
        // fall back to the window/display width. A plain Context works here, so the
        // adaptive size resolves even without an Activity (no 50dp BANNER fallback).
        val adWidthPixels = if (slotWidthPx > 0) {
            slotWidthPx.toFloat()
        } else {
            val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && windowManager != null) {
                val windowMetrics: WindowMetrics = windowManager.currentWindowMetrics
                windowMetrics.bounds.width().toFloat()
            } else {
                resources.displayMetrics.widthPixels.toFloat()
            }
        }

        val density = resources.displayMetrics.density
        val adWidth = (adWidthPixels / density).toInt()
        // ADAPTIVE keeps the pre-4.2.0 standard anchored adaptive height (~50-90dp);
        // the taller Next-Gen large variant is opt-in via ADAPTIVE_LARGE.
        return if (currentBannerSize == BannerAdSize.ADAPTIVE_LARGE) {
            AdSize.getLargeAnchoredAdaptiveBannerAdSize(context, adWidth)
        } else {
            AdSize.getCurrentOrientationAnchoredAdaptiveBannerAdSize(context, adWidth)
        }
    }
    
    /**
     * Ensures code runs on the main thread.
     */
    private fun ensureMainThread(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            action()
        } else {
            Handler(Looper.getMainLooper()).post(action)
        }
    }
    
    // =================== WATERFALL METHODS ===================

    private fun resolveAdUnit(logicalName: String): (com.i2hammad.admanagekit.core.ad.AdProvider) -> String? = { provider ->
        AdUnitMapping.getAdUnitId(logicalName, provider)
            ?: logicalName.takeIf { provider == AdProvider.ADMOB }
    }

    private fun loadBannerViaWaterfall(
        adUnitId: String,
        collapsible: Boolean = false,
        placement: CollapsibleBannerPlacement = CollapsibleBannerPlacement.BOTTOM,
        callback: AdLoadCallback?
    ) {
        if (!isAdLoading.compareAndSet(false, true)) return

        val purchaseProvider = BillingConfig.getPurchaseProvider()
        if (purchaseProvider.isPurchased()) {
            isAdLoading.set(false)
            shimmerFrameLayout.stopShimmer()
            shimmerFrameLayout.visibility = View.GONE
            // Next-Gen SDK's LoadAdError.ErrorCode is a closed enum with no
            // purchase-blocked value, so this only carries the message.
            callback?.onFailedToLoad(
                LoadAdError(LoadAdError.ErrorCode.INTERNAL_ERROR, AdManager.PURCHASED_APP_ERROR_MESSAGE, null)
            )
            return
        }

        visibility = View.VISIBLE
        shimmerFrameLayout.visibility = View.VISIBLE
        shimmerFrameLayout.startShimmer()
        // Reserve the requested ad size so tall formats (e.g. MEDIUM_RECTANGLE)
        // don't jump from the ~56dp default placeholder when the ad arrives
        adjustShimmerLayout()
        loadStartTime = System.currentTimeMillis()

        bannerWaterfall?.destroy()
        val providers = AdProviderConfig.getBannerChain()

        // Configure collapsible and size on AdMob providers before loading
        providers.filterIsInstance<com.i2hammad.admanagekit.admob.provider.AdMobBannerProvider>()
            .forEach {
                it.collapsible = collapsible && !isInline
                it.collapsiblePlacement = placement
                // null (ADAPTIVE) lets the provider compute its own standard adaptive
                // size; ADAPTIVE_LARGE and INLINE_ADAPTIVE must be resolved here since the
                // provider's own fallback is the standard variant sized to the window.
                // Other providers get the inline size per load, through the waterfall below.
                it.adSize = if (currentBannerSize == BannerAdSize.ADAPTIVE_LARGE || isInline) getAdSize()
                else currentBannerSize.toFixedAdMobAdSize()
            }

        val waterfall = BannerWaterfall(
            providers = providers,
            adUnitResolver = resolveAdUnit(adUnitId),
            // Inline: every provider (e.g. Yandex) is asked for its adaptive inline size at
            // this view's laid-out width, capped at the configured max height.
            inlineSize = if (isInline) InlineBannerSize(
                widthDp = (inlineContentWidthPx() / resources.displayMetrics.density).toInt(),
                maxHeightDp = inlineMaxHeightDp
            ) else null
        )
        bannerWaterfall = waterfall

        waterfall.load(activityRef?.get() ?: context, object : BannerAdProvider.BannerAdCallback {
            override fun onBannerLoaded(bannerView: View) {
                ensureMainThread {
                    layBannerAd.removeAllViews()
                    releaseWaterfallBanner()
                    releaseShownBanner = { waterfall.releaseBanner(bannerView) }
                    val parent = bannerView.parent as? ViewGroup
                    parent?.removeView(bannerView)
                    layBannerAd.addView(bannerView, centeredBannerLayoutParams())
                    // Inline: follow the rendered height (the provider hands back only a View)
                    watchInlineHeight(bannerView)
                    shimmerFrameLayout.stopShimmer()
                    shimmerFrameLayout.visibility = View.GONE
                    isAdLoading.set(false)
                    loadAttempt.set(0)
                    visibility = View.VISIBLE

                    // Same reason as the AdMob path: the swapped-in banner view needs a
                    // forced measure/layout pass or it is left at 0x0 under Compose interop.
                    forceRelayoutAfterAdSwap()

                    if (autoRefreshEnabled) { scheduleNextRefresh() }

                    val loadTime = System.currentTimeMillis() - loadStartTime
                    AdDebugUtils.logEvent(adUnitId, "onAdLoaded", "Banner waterfall ad loaded in ${loadTime}ms", true)
                    callback?.onAdLoaded()
                }
            }

            override fun onBannerFailedToLoad(error: AdKitAdError) {
                ensureMainThread {
                    shimmerFrameLayout.stopShimmer()
                    shimmerFrameLayout.visibility = View.GONE
                    isAdLoading.set(false)
                    bannerWaterfall = null
                    visibility = View.GONE

                    AdDebugUtils.logEvent(adUnitId, "onFailedToLoad", "Banner waterfall failed: ${error.message}", false)
                    val params = Bundle().apply {
                        putString(FirebaseAnalytics.Param.AD_UNIT_NAME, adUnitId)
                        putString("ad_error_code", error.code.toString())
                    }
                    firebaseAnalytics?.logEvent("ad_failed_to_load", params)
                    // AdKitAdError.code is an arbitrary SDK-agnostic Int (see AdKitAdError.Companion);
                    // Next-Gen SDK's LoadAdError.ErrorCode is a closed enum, so it's mapped rather
                    // than passed through - see waterfallErrorCodeToLoadAdErrorCode().
                    callback?.onFailedToLoad(
                        LoadAdError(error.waterfallErrorCodeToLoadAdErrorCode(), error.message, null)
                    )
                }
            }

            // Waterfall provider callbacks (e.g. AdMobBannerProvider) may now fire on a
            // background thread under the Next-Gen SDK; wrap dispatch to the (possibly
            // UI-touching) external callback to preserve the old SDK's main-thread guarantee.
            override fun onBannerClicked() { ensureMainThread { callback?.onAdClicked() } }
            override fun onBannerImpression() {
                ensureMainThread {
                    val params = Bundle().apply {
                        putString(FirebaseAnalytics.Param.AD_UNIT_NAME, adUnitId)
                    }
                    firebaseAnalytics?.logEvent(FirebaseAnalytics.Event.AD_IMPRESSION, params)
                    callback?.onAdImpression()
                }
            }
            override fun onPaidEvent(adValue: AdKitAdValue) {
                ensureMainThread {
                    val adValueInStandardUnits = adValue.valueMicros / 1_000_000.0
                    val params = Bundle().apply {
                        putString(FirebaseAnalytics.Param.AD_UNIT_NAME, adUnitId)
                        putDouble(FirebaseAnalytics.Param.VALUE, adValueInStandardUnits)
                        putString(FirebaseAnalytics.Param.CURRENCY, adValue.currencyCode)
                    }
                    firebaseAnalytics?.logEvent("ad_paid_event", params)
                }
            }
        })
    }

    /**
     * Maps the SDK-agnostic waterfall error code (see [AdKitAdError.Companion]) to the
     * Next-Gen SDK's closed [LoadAdError.ErrorCode] enum, since [AdLoadCallback.onFailedToLoad]
     * requires a real LoadAdError for its network-agnostic AdKitError alias.
     */
    private fun AdKitAdError.waterfallErrorCodeToLoadAdErrorCode(): LoadAdError.ErrorCode = when (code) {
        AdKitAdError.ERROR_CODE_INVALID_REQUEST -> LoadAdError.ErrorCode.INVALID_REQUEST
        AdKitAdError.ERROR_CODE_NETWORK -> LoadAdError.ErrorCode.NETWORK_ERROR
        AdKitAdError.ERROR_CODE_NO_FILL -> LoadAdError.ErrorCode.NO_FILL
        AdKitAdError.ERROR_CODE_TIMEOUT -> LoadAdError.ErrorCode.TIMEOUT
        else -> LoadAdError.ErrorCode.INTERNAL_ERROR
    }

    // =================== AUTO-REFRESH METHODS ===================
    
    /**
     * Enables automatic ad refresh with the specified interval.
     * 
     * @param intervalSeconds Refresh interval in seconds (minimum 30 seconds)
     */
    fun enableAutoRefresh(intervalSeconds: Int = 30) {
        this.autoRefreshEnabled = true
        val configuredInterval = maxOf(intervalSeconds, 30) // Minimum 30 seconds per AdMob policy
        this.customRefreshIntervalSeconds = configuredInterval

        AdDebugUtils.logDebug("BannerAdView", "Auto-refresh enabled with ${configuredInterval}s interval")
        scheduleNextRefresh()
    }
    
    /**
     * Disables automatic ad refresh.
     */
    fun disableAutoRefresh() {
        this.autoRefreshEnabled = false
        stopAutoRefresh()
        
        AdDebugUtils.logDebug("BannerAdView", "Auto-refresh disabled")
    }
    
    private fun startAutoRefresh() {
        if (autoRefreshEnabled) {
            scheduleNextRefresh()
        }
    }
    
    private fun stopAutoRefresh() {
        refreshRunnable?.let { runnable ->
            refreshHandler?.removeCallbacks(runnable)
        }
        refreshRunnable = null
    }
    
    private fun scheduleNextRefresh() {
        if (!autoRefreshEnabled) return
        // A load that ends while the host is paused must not refresh in the background;
        // ON_RESUME schedules again.
        if (registeredLifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) == false) return
        
        stopAutoRefresh() // Clear any existing scheduled refresh
        
        refreshRunnable = Runnable {
            currentAdUnitId?.let { adUnitId ->
                AdDebugUtils.logEvent(adUnitId, "AutoRefresh", "Auto-refreshing banner ad", true)
                // Reuse the original collapsible configuration so refreshes don't silently
                // convert a collapsible banner into a regular one
                loadBannerInternal(adUnitId, currentCollapsible, currentPlacement, callback)
            }
        }
        
        refreshHandler?.postDelayed(refreshRunnable!!, refreshIntervalSeconds * 1000L)
    }
    
    // =================== LIFECYCLE METHODS ===================
    
    private fun cancelPendingRetry() {
        pendingRetry?.let { retryHandler.removeCallbacks(it) }
        pendingRetry = null
    }

    private fun cleanup() {
        try {
            stopAutoRefresh()
            cancelPendingRetry()
            pendingInitWait?.cancel()
            pendingInitWait = null
            lateInitReload.cancel()
            pendingInlineLayout?.let { removeOnLayoutChangeListener(it) }
            pendingInlineLayout = null
            clearInlineHeightWatcher()
            loadGeneration++
            isAdLoading.set(false) // or the view could never load again
            adView?.destroy()
            adView = null
            releaseWaterfallBanner()
            layBannerAd.removeAllViews() // the destroyed banner must not count as loaded

            // Unregister from the host lifecycle - it holds a strong reference to this
            // view, which would otherwise outlive the view itself on a long-lived host
            registeredLifecycle?.removeObserver(this)
            registeredLifecycle = null

            AdDebugUtils.logDebug("BannerAdView", "Cleanup completed for ad: $currentAdUnitId")
        } catch (e: Exception) {
            AdDebugUtils.logError("BannerAdView", "Error during cleanup: ${e.message}", e)
        }
    }

    private fun releaseWaterfallBanner() {
        releaseShownBanner?.invoke()
        releaseShownBanner = null
    }

    /** The banner on display: the AdMob view, or whichever view the waterfall filled with. */
    private val shownBanner: View? get() = layBannerAd.getChildAt(0)

    fun hideAd() {
        shownBanner?.visibility = View.GONE
        shimmerFrameLayout.visibility = View.GONE
    }

    fun showAd() {
        if (BillingConfig.getPurchaseProvider().isPurchased()) {
            shimmerFrameLayout.stopShimmer()
            shimmerFrameLayout.visibility = View.GONE
            visibility = View.GONE
            return
        }
        visibility = View.VISIBLE
        if (isAdLoaded()) {
            // Ad is loaded, show the ad
            shownBanner?.visibility = View.VISIBLE
            shimmerFrameLayout.visibility = View.GONE
        } else {
            // No ad loaded or loading in progress, show shimmer
            shownBanner?.visibility = View.GONE
            shimmerFrameLayout.visibility = View.VISIBLE
            shimmerFrameLayout.startShimmer()
        }
    }

    fun destroyAd() {
        bannerWaterfall?.destroy()
        bannerWaterfall = null
        cleanup()
    }

    fun resumeAd() {
        if (useWaterfall) { bannerWaterfall?.resume(); return }
        // Next-Gen SDK's AdView has no resume() - banner lifecycle is managed
        // internally by the SDK now.
        Log.d("BannerAdView", "resumeAd: no-op under Next-Gen SDK (AdView.resume() no longer exists)")
    }

    fun pauseAd() {
        if (useWaterfall) { bannerWaterfall?.pause(); return }
        // Next-Gen SDK's AdView has no pause() - banner lifecycle is managed
        // internally by the SDK now.
        Log.d("BannerAdView", "pauseAd: no-op under Next-Gen SDK (AdView.pause() no longer exists)")
    }
    
    // =================== NEW CONVENIENCE METHODS ===================
    
    /**
     * Refreshes the current ad manually.
     */
    fun refreshAd() {
        currentAdUnitId?.let { adUnitId ->
            AdDebugUtils.logEvent(adUnitId, "ManualRefresh", "Manual refresh triggered", true)
            // Reuse the original collapsible configuration so manual refreshes don't silently
            // convert a collapsible banner into a regular one
            loadBannerInternal(adUnitId, currentCollapsible, currentPlacement, callback)
        }
    }
    
    /**
     * Checks if an ad is currently loaded and ready to display.
     */
    fun isAdLoaded(): Boolean {
        return shownBanner != null && !isAdLoading.get()
    }
    
    /**
     * Gets current loading state.
     */
    fun isLoading(): Boolean {
        return isAdLoading.get()
    }
    
    /**
     * Gets the current load attempt number.
     */
    fun getCurrentAttempt(): Int {
        return loadAttempt.get()
    }

    companion object {
        /** Default max height of an [BannerAdSize.INLINE_ADAPTIVE] banner, in dp. @since 4.4.14 */
        const val DEFAULT_INLINE_MAX_HEIGHT_DP = 250

        /** Smallest inline max height accepted; lower values are raised to it. @since 4.4.14 */
        const val MIN_INLINE_MAX_HEIGHT_DP = 32

        /** Height of the optional inline loading shimmer, in dp. @since 4.4.14 */
        const val INLINE_SHIMMER_HEIGHT_DP = 50
    }
}
