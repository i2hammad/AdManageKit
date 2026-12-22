package com.i2hammad.admanagekit.admob

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.view.animation.AnimationUtils
import android.os.Build
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.google.android.libraries.ads.mobile.sdk.common.AdLoadCallback
import com.google.android.libraries.ads.mobile.sdk.common.AdRequest
import com.google.android.libraries.ads.mobile.sdk.common.AdValue
import com.google.android.libraries.ads.mobile.sdk.common.FullScreenContentError
import com.google.android.libraries.ads.mobile.sdk.common.LoadAdError
import com.google.android.libraries.ads.mobile.sdk.interstitial.InterstitialAd
import com.google.android.libraries.ads.mobile.sdk.interstitial.InterstitialAdEventCallback
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.firebase.analytics.FirebaseAnalytics
import com.i2hammad.admanagekit.R
import com.i2hammad.admanagekit.core.BillingConfig
import com.i2hammad.admanagekit.core.ad.AdKitAdError
import com.i2hammad.admanagekit.core.ad.AdKitAdValue
import com.i2hammad.admanagekit.core.ad.AdProvider
import com.i2hammad.admanagekit.core.ad.AdProviderConfig
import com.i2hammad.admanagekit.core.ad.AdUnitMapping
import com.i2hammad.admanagekit.core.ad.InterstitialAdProvider
import com.i2hammad.admanagekit.config.AdLoadingStrategy
import com.i2hammad.admanagekit.config.AdManageKitConfig
import com.i2hammad.admanagekit.utils.AdDebugUtils
import com.i2hammad.admanagekit.utils.LoadRetrier
import com.i2hammad.admanagekit.waterfall.InterstitialWaterfall
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import androidx.core.graphics.drawable.toDrawable

/**
 * AdManager is a singleton class responsible for managing interstitial ads
 * using Google AdMob. It provides functionality to load and show ads, manage
 * display intervals, and handle ad-related callbacks.
 *
 * ## Ad Pool Feature
 * Supports multiple ad units stored in a pool. When showing an ad:
 * - Returns ANY available ad from the pool (maximizes show rate)
 * - Auto-reloads the specific unit that was shown
 * - Each unit loads independently (no blocking)
 *
 * Example:
 * ```kotlin
 * // Load multiple ad units
 * adManager.loadInterstitialAd(context, "unit_a")
 * adManager.loadInterstitialAd(context, "unit_b")
 * adManager.loadInterstitialAd(context, "unit_c")
 *
 * // Show any available ad
 * adManager.showInterstitialIfReady(activity, callback)  // Returns unit_a, unit_b, or unit_c
 * ```
 */
class AdManager() {

    // Ad pool - stores multiple ads by ad unit ID
    private val adPool = ConcurrentHashMap<String, InterstitialAd>()

    // Track which ad units are currently loading
    private val loadingAdUnits = ConcurrentHashMap.newKeySet<String>()

    // Legacy single ad reference (for backward compatibility)
    @Deprecated("Use adPool instead", ReplaceWith("adPool"))
    private var mInterstitialAd: InterstitialAd? = null

    // Primary ad unit ID (used when no specific unit is requested)
    private var adUnitId: String? = null

    @Deprecated("Use loadingAdUnits instead")
    private var isAdLoading = false
    private var isDisplayingAd = false
    private var lastAdShowTime: Long = 0
    private var adIntervalMillis: Long = AdManageKitConfig.defaultInterstitialInterval.inWholeMilliseconds
    private var adDisplayCount = 0 // Track the number of times ads have been displayed
    private lateinit var firebaseAnalytics: FirebaseAnalytics

    // Retry state
    private val retrier = LoadRetrier()

    // Call counters per ad unit (for everyNthTime feature)
    private val callCounters = mutableMapOf<String, Int>()

    // Track current loading dialog to prevent duplicates
    private var currentLoadingDialog: LoadingDialogViews? = null

    // Flag to track if we're currently fetching an ad with dialog displayed
    private var isFetchingWithDialog = false

    // Waterfall support
    private var interstitialWaterfall: InterstitialWaterfall? = null
    private var isWaterfallLoading = false
    private val useWaterfall: Boolean
        get() = AdProviderConfig.getInterstitialChain().isNotEmpty()

    companion object {
        const val PURCHASED_APP_ERROR_CODE = AdKitAdError.ERROR_CODE_PURCHASE_BLOCKED
        const val PURCHASED_APP_ERROR_DOMAIN = "com.i2hammad.admanagekit"
        const val PURCHASED_APP_ERROR_MESSAGE =
            "Ads are not shown because the app has been purchased."

        @Volatile
        private var instance: AdManager? = null

        @JvmStatic
        fun getInstance(): AdManager {
            return instance ?: synchronized(this) {
                instance ?: AdManager().also { instance = it }
            }
        }
    }

    /** The SDK reports loads on a background thread; app callbacks navigate and touch views. */
    private fun runOnMain(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) action()
        else Handler(Looper.getMainLooper()).post(action)
    }

    fun initializeFirebase(context: Context) {
        firebaseAnalytics = FirebaseAnalytics.getInstance(context)
    }


    /**
     * Data class to hold dialog and its animated views
     */
    private data class LoadingDialogViews(
        val dialog: Dialog,
        val overlay: View,
        val contentCard: View
    )

    /**
     * Creates and shows a beautiful full-screen loading dialog with animations
     */
    private fun showBeautifulLoadingDialog(activity: Activity): LoadingDialogViews {
        // Dismiss any existing dialog first to prevent duplicates
        currentLoadingDialog?.let { existing ->
            try {
                if (existing.dialog.isShowing) {
                    existing.dialog.dismiss()
                }
            } catch (e: Exception) {
                Log.w("AdManager", "Error dismissing existing dialog: ${e.message}")
            }
            currentLoadingDialog = null
        }

        // Create beautiful full-screen loading dialog
        val dialog = Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val dialogView = LayoutInflater.from(activity).inflate(R.layout.dialog_loading_ad_fullscreen, null)
        dialog.setContentView(dialogView)
        dialog.window?.apply {
            // Make truly full screen
            setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
            setBackgroundDrawable(Color.TRANSPARENT.toDrawable())

            // Full screen flags
            addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
            addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)

            // Configure edge-to-edge display using modern API
            WindowCompat.setDecorFitsSystemWindows(this, false)

            // Use WindowInsetsControllerCompat for backward-compatible immersive mode
            WindowCompat.getInsetsController(this, decorView).apply {
                // Hide system bars for immersive experience
                hide(WindowInsetsCompat.Type.systemBars())
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }


        }
        dialog.setCancelable(false)

        // Get views for animations
        val overlay = dialogView.findViewById<View>(R.id.overlay)
        val contentCard = dialogView.findViewById<View>(R.id.contentCard)
        val outerCircle = dialogView.findViewById<View>(R.id.outerCircle)
        val innerCircle = dialogView.findViewById<View>(R.id.innerCircle)
        val dot1 = dialogView.findViewById<View>(R.id.dot1)
        val dot2 = dialogView.findViewById<View>(R.id.dot2)
        val dot3 = dialogView.findViewById<View>(R.id.dot3)

        // Apply dialog customizations
        applyDialogCustomizations(dialogView, overlay, contentCard)

        // Apply custom text if configured
        AdManageKitConfig.loadingDialogTitle?.let { title ->
            dialogView.findViewById<android.widget.TextView>(R.id.loadingTitle)?.text = title
        }
        AdManageKitConfig.loadingDialogSubtitle?.let { subtitle ->
            dialogView.findViewById<android.widget.TextView>(R.id.loadingMessage)?.text = subtitle
        }

        // Show dialog. Callers guard isFinishing/isDestroyed, but the activity can
        // still die between that check and here - a thrown BadTokenException would
        // otherwise crash the app and strand isFetchingWithDialog at true.
        try {
            dialog.show()
        } catch (e: Exception) {
            Log.w("AdManager", "Loading dialog show failed (activity window gone): ${e.message}")
        }

        // Animate overlay fade in
        overlay.animate()
            .alpha(1f)
            .setDuration(300)
            .start()

        // Animate content card
        contentCard.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(400)
            .setStartDelay(100)
            .start()

        // Start rotating animations for circles
        val rotateClockwise = AnimationUtils.loadAnimation(activity, R.anim.rotate_clockwise)
        val rotateCounterClockwise = AnimationUtils.loadAnimation(activity, R.anim.rotate_counterclockwise)
        outerCircle.startAnimation(rotateClockwise)
        innerCircle.startAnimation(rotateCounterClockwise)

        // Animate dots with sequential delay
        animateDot(dot1, 0)
        animateDot(dot2, 200)
        animateDot(dot3, 400)

        val dialogViews = LoadingDialogViews(dialog, overlay, contentCard)
        currentLoadingDialog = dialogViews
        return dialogViews
    }


    /**
     * Loads an interstitial ad with a specified timeout, to be used on the splash screen.
     *
     * @param context The context in which the ad is being loaded.
     * @param adUnitId The ad unit ID for the interstitial ad.
     * @param timeoutMillis The timeout in milliseconds to wait for the ad to load.
     * @param callback The callback to handle actions after the ad loading is complete.
     */
    fun loadInterstitialAdForSplash(
        context: Context, adUnitId: String, timeoutMillis: Long = AdManageKitConfig.defaultAdTimeout.inWholeMilliseconds, callback: AdManagerCallback
    ) {
        if (useWaterfall) { loadWaterfallForSplash(context, adUnitId, timeoutMillis, callback); return }

        val purchaseProvider = BillingConfig.getPurchaseProvider()
        if (purchaseProvider.isPurchased()) {
            // User has purchased, no ads should be shown
            callback.onNextAction()
            return
        }

        // Skip if ad is already loaded and ready
        if (mInterstitialAd != null || adPool.containsKey(adUnitId)) {
            Log.d("AdManager", "Ad already loaded for splash, skipping load request")
            AdDebugUtils.logEvent(adUnitId, "skipAlreadyLoaded", "Ad already loaded for splash", true)
            this.adUnitId = adUnitId
            callback.onNextAction()
            callback.onAdLoaded()
            return
        }

        // Skip if already loading this ad unit
        if (loadingAdUnits.contains(adUnitId) || isAdLoading) {
            Log.d("AdManager", "Ad unit $adUnitId already loading for splash, waiting for in-flight load")
            AdDebugUtils.logEvent(adUnitId, "skipDuplicateLoad", "Ad already loading for splash, waiting", true)
            // Poll the in-flight load so this caller is always notified exactly once:
            // success -> onNextAction + onAdLoaded (same as the normal success path),
            // failure/timeout -> onNextAction.
            this.adUnitId = adUnitId
            var callbackCalled = false
            val checkIntervalMs = 100L
            var elapsedMs = 0L
            val handler = Handler(Looper.getMainLooper())
            val checkRunnable = object : Runnable {
                override fun run() {
                    if (callbackCalled) return
                    when {
                        // In-flight load completed successfully
                        isReady() -> {
                            callbackCalled = true
                            AdDebugUtils.logEvent(adUnitId, "onAdLoaded", "In-flight splash load completed", true)
                            callback.onNextAction()
                            callback.onAdLoaded()
                        }

                        // Timeout reached - proceed without the ad
                        elapsedMs >= timeoutMillis -> {
                            callbackCalled = true
                            AdDebugUtils.logEvent(adUnitId, "onTimeout", "In-flight splash load timed out", false)
                            callback.onNextAction()
                        }

                        // In-flight load finished without an ad (failed) - proceed
                        !loadingAdUnits.contains(adUnitId) && !isAdLoading -> {
                            callbackCalled = true
                            AdDebugUtils.logEvent(adUnitId, "onFailedToLoad", "In-flight splash load failed", false)
                            callback.onNextAction()
                        }

                        // Still loading - check again
                        else -> {
                            elapsedMs += checkIntervalMs
                            handler.postDelayed(this, checkIntervalMs)
                        }
                    }
                }
            }
            handler.post(checkRunnable)
            return
        }

        // The Next-Gen SDK throws if a request is made before MobileAds.initialize()
        // completes. Wait for it inside the splash's own timeout, then load with what is
        // left of it; if init doesn't finish in time the splash proceeds without an ad.
        if (!MobileAdsGate.isReady()) {
            val waitStart = android.os.SystemClock.uptimeMillis()
            MobileAdsGate.runWhenReady(
                timeoutMillis = timeoutMillis,
                onTimeout = {
                    callback.onNextAction()
                    callback.onFailedToLoad(MobileAdsGate.timeoutError())
                },
            ) {
                val remaining = (timeoutMillis - (android.os.SystemClock.uptimeMillis() - waitStart)).coerceAtLeast(0L)
                loadInterstitialAdForSplash(context, adUnitId, remaining, callback)
            }
            return
        }

        this.adUnitId = adUnitId
        initializeFirebase(context)
        val adRequest = AdRequest.Builder(adUnitId).build()

        retrier.onLoadStarted(adUnitId, isRetry = false)

        // Mark this unit as loading
        loadingAdUnits.add(adUnitId)
        isAdLoading = true
        // Once-only guard shared between the GMA load callbacks (background thread)
        // and the timeout below (main thread). Must be atomic: with a plain var both
        // sides can pass their check in a race and onNextAction() fires twice.
        val callbackCalled = AtomicBoolean(false)

        // Load the interstitial ad
        InterstitialAd.load(adRequest, object : AdLoadCallback<InterstitialAd> {
            override fun onAdLoaded(interstitialAd: InterstitialAd) {
                // Always save the ad (improves show rate even if timeout already fired)
                mInterstitialAd = interstitialAd
                loadingAdUnits.remove(adUnitId)
                isAdLoading = loadingAdUnits.isNotEmpty()
                Log.d("AdManager", "Interstitial ad loaded for splash")
                AdDebugUtils.logEvent(adUnitId, "onAdLoaded", "Interstitial ad loaded for splash", true)

                // Only call callback if not already called by timeout
                if (callbackCalled.compareAndSet(false, true)) {
                    runOnMain {
                        callback.onNextAction()
                        callback.onAdLoaded()
                    }
                } else {
                    // Ad loaded after timeout - it's saved for next use (not wasted!)
                    AdDebugUtils.logEvent(adUnitId, "onAdLoadedAfterTimeout", "Ad saved for next show", true)
                }
            }

            override fun onAdFailedToLoad(loadAdError: LoadAdError) {
                loadingAdUnits.remove(adUnitId)
                isAdLoading = loadingAdUnits.isNotEmpty()

                Log.e(
                    "AdManager", "Failed to load interstitial ad for splash: ${loadAdError.message}"
                )
                AdDebugUtils.logEvent(adUnitId, "onFailedToLoad", "Interstitial failed for splash: ${loadAdError.message}", false)

                // Attempt automatic retry if enabled
                // Use application context so the retry closure doesn't retain an Activity
                val appContext = context.applicationContext
                val retrying = retrier.onLoadFailed(adUnitId) {
                    // Retry purely to warm the cache for the next show.
                    // Do NOT reuse the splash callback - it fires exactly once below.
                    loadIntoPool(appContext, adUnitId, isRetry = true)
                }
                if (!retrying) mInterstitialAd = null

                // Log Firebase event for ad failed to load
                val params = Bundle().apply {
                    putString(FirebaseAnalytics.Param.AD_UNIT_NAME, adUnitId)
                    putString("ad_error_code", loadAdError.code.toString())
                    if (AdManageKitConfig.enablePerformanceMetrics) {
                        putString("error_message", loadAdError.message)
                    }
                }
                firebaseAnalytics.logEvent("ad_failed_to_load", params)

                // Only call callback if not already called by timeout
                if (callbackCalled.compareAndSet(false, true)) {
                    runOnMain {
                        callback.onNextAction()
                        callback.onFailedToLoad(loadAdError)
                    }
                }
            }
        })

        Handler(Looper.getMainLooper()).postDelayed({
            if (loadingAdUnits.contains(adUnitId) && callbackCalled.compareAndSet(false, true)) {
                Log.d("AdManager", "Ad loading timed out for splash")
                AdDebugUtils.logEvent(adUnitId, "onTimeout", "Interstitial ad loading timed out for splash", false)

                // Note: Don't remove from loadingAdUnits here - the ad callback will still fire
                // and save the ad if it arrives later. Just allow new UI flows to proceed.
                // The in-flight load callback will clean up loadingAdUnits when it completes.

                // Ensure the callback is called if the ad loading is taking too long
                callback.onNextAction()
            }
        }, timeoutMillis)
    }

    fun loadInterstitialAd(context: Context, adUnitId: String) {
        loadIntoPool(context, adUnitId, isRetry = false)
    }

    private fun loadIntoPool(context: Context, adUnitId: String, isRetry: Boolean) {
        if (useWaterfall) { loadViaWaterfall(context, adUnitId, isRetry); return }

        // Skip loading for premium users - no need to request ads
        val purchaseProvider = BillingConfig.getPurchaseProvider()
        if (purchaseProvider.isPurchased()) {
            AdDebugUtils.logEvent(adUnitId, "skipLoad", "Skipping ad load - user is premium", true)
            return
        }

        // Guard: Prevent duplicate concurrent loads for SAME ad unit
        if (loadingAdUnits.contains(adUnitId)) {
            Log.d("AdManager", "Ad unit $adUnitId already loading, skipping duplicate request")
            AdDebugUtils.logEvent(adUnitId, "skipDuplicateLoad", "Ad unit already loading", true)
            return
        }

        // Guard: Skip if THIS ad unit already has ad in pool
        if (adPool.containsKey(adUnitId)) {
            Log.d("AdManager", "Ad unit $adUnitId already in pool, skipping load request")
            AdDebugUtils.logEvent(adUnitId, "skipAlreadyLoaded", "Ad already in pool", true)
            return
        }

        if (AdManageKitConfig.testMode) {
            AdDebugUtils.logEvent(adUnitId, "testMode", "Using test mode for interstitial ads", true)
        }

        // Set primary ad unit if not set
        if (this.adUnitId == null) {
            this.adUnitId = adUnitId
        }

        // The Next-Gen SDK throws if a request is made before MobileAds.initialize()
        // completes. Hold the load (before the unit is marked as loading, so a wait that
        // times out leaves nothing stuck) and re-enter once ready; the guards above dedupe.
        if (!MobileAdsGate.isReady()) {
            MobileAdsGate.runWhenReady(
                onTimeout = {
                    AdDebugUtils.logEvent(adUnitId, "onTimeout", MobileAdsGate.TIMEOUT_MESSAGE, false)
                },
            ) { loadIntoPool(context, adUnitId, isRetry) }
            return
        }

        initializeFirebase(context)
        val adRequest = AdRequest.Builder(adUnitId).build()

        retrier.onLoadStarted(adUnitId, isRetry)

        // Mark this unit as loading
        loadingAdUnits.add(adUnitId)
        isAdLoading = true  // Legacy flag

        Log.d("AdManager", "Loading interstitial ad for unit: $adUnitId (pool size: ${adPool.size})")

        // Firebase: Log ad request
        logAdRequest(adUnitId, "interstitial")

        InterstitialAd.load(adRequest, object : AdLoadCallback<InterstitialAd> {
            override fun onAdLoaded(interstitialAd: InterstitialAd) {
                // Add to pool
                adPool[adUnitId] = interstitialAd
                loadingAdUnits.remove(adUnitId)

                // Legacy compatibility
                mInterstitialAd = interstitialAd
                isAdLoading = loadingAdUnits.isNotEmpty()

                Log.d("AdManager", "Interstitial ad loaded for unit: $adUnitId (pool size: ${adPool.size})")
                AdDebugUtils.logEvent(adUnitId, "onAdLoaded", "Ad loaded, pool size: ${adPool.size}", true)

                // Firebase: Log ad fill (successful load)
                logAdFill(adUnitId, "interstitial")

                // Reset retry attempts on success
                retrier.onLoaded(adUnitId)
            }

            override fun onAdFailedToLoad(loadAdError: LoadAdError) {
                loadingAdUnits.remove(adUnitId)
                isAdLoading = loadingAdUnits.isNotEmpty()

                Log.e("AdManager", "Failed to load interstitial ad for $adUnitId: ${loadAdError.message}")
                AdDebugUtils.logEvent(adUnitId, "onFailedToLoad", "Interstitial failed: ${loadAdError.message}", false)

                // Attempt automatic retry if enabled
                // Use application context so the retry closure doesn't retain an Activity
                val appContext = context.applicationContext
                retrier.onLoadFailed(adUnitId) {
                    loadIntoPool(appContext, adUnitId, isRetry = true)
                }

                // Log Firebase event for ad failed to load
                val params = Bundle().apply {
                    putString(FirebaseAnalytics.Param.AD_UNIT_NAME, adUnitId)
                    putString("ad_error_code", loadAdError.code.toString())
                    if (AdManageKitConfig.enablePerformanceMetrics) {
                        putString("error_message", loadAdError.message)
                    }
                }
                firebaseAnalytics.logEvent("ad_failed_to_load", params)
            }
        })
    }

    /**
     * Load multiple interstitial ad units into the pool.
     * Each unit loads independently (non-blocking).
     *
     * Example:
     * ```kotlin
     * adManager.loadMultipleAdUnits(context, listOf("unit_a", "unit_b", "unit_c"))
     * ```
     *
     * @param context The context
     * @param adUnitIds List of ad unit IDs to load
     */
    fun loadMultipleAdUnits(context: Context, adUnitIds: List<String>) {
        Log.d("AdManager", "Loading ${adUnitIds.size} ad units into pool")
        adUnitIds.forEach { unitId ->
            loadInterstitialAd(context, unitId)
        }
    }

    /**
     * Load multiple interstitial ad units into the pool (vararg version).
     *
     * Example:
     * ```kotlin
     * adManager.loadMultipleAdUnits(context, "unit_a", "unit_b", "unit_c")
     * ```
     */
    fun loadMultipleAdUnits(context: Context, vararg adUnitIds: String) {
        loadMultipleAdUnits(context, adUnitIds.toList())
    }

    /**
     * Clear all ads from the pool.
     * Useful for cleanup or when user purchases premium.
     */
    fun clearAdPool() {
        val count = adPool.size
        adPool.clear()
        mInterstitialAd = null
        Log.d("AdManager", "Cleared $count ads from pool")
        AdDebugUtils.logEvent("", "poolCleared", "Cleared $count ads", true)
    }

    /**
     * Load an interstitial ad with custom ad unit support and callbacks.
     *
     * @param context The context
     * @param adUnitId The ad unit ID (can be different from the default)
     * @param interstitialAdLoadCallback Callback for ad loading events
     */
    fun loadInterstitialAd(
        context: Context, adUnitId: String, interstitialAdLoadCallback: AdLoadCallback<InterstitialAd>
    ) {
        if (AdManageKitConfig.testMode) {
            AdDebugUtils.logEvent(adUnitId, "testMode", "Using test mode for interstitial ads with callback", true)
        }
        var purchaseProvider = BillingConfig.getPurchaseProvider()
        if (purchaseProvider.isPurchased()){
            // User has purchased, no ads should be shown.
            // Next-Gen SDK's LoadAdError.ErrorCode is a closed enum with no
            // purchase-blocked value, so this only carries the message - the
            // numeric PURCHASED_APP_ERROR_CODE (1001) contract lives on
            // AdKitAdError in the SDK-agnostic waterfall/provider path, not here.
            interstitialAdLoadCallback.onAdFailedToLoad(
                LoadAdError(
                    LoadAdError.ErrorCode.INTERNAL_ERROR,
                    PURCHASED_APP_ERROR_MESSAGE,
                    null
                )
            )
            return
        }
        // The Next-Gen SDK throws if a request is made before MobileAds.initialize()
        // completes. Hold the load until it has; a wait that times out fails to the caller.
        if (!MobileAdsGate.isReady()) {
            MobileAdsGate.runWhenReady(
                onTimeout = { interstitialAdLoadCallback.onAdFailedToLoad(MobileAdsGate.timeoutError()) },
            ) { loadInterstitialAd(context, adUnitId, interstitialAdLoadCallback) }
            return
        }
        this.adUnitId = adUnitId
        initializeFirebase(context)
        val adRequest = AdRequest.Builder(adUnitId).build()

        retrier.onLoadStarted(adUnitId, isRetry = false)

        isAdLoading = true
        InterstitialAd.load(adRequest, object : AdLoadCallback<InterstitialAd> {
            override fun onAdLoaded(interstitialAd: InterstitialAd) {
                mInterstitialAd = interstitialAd
                isAdLoading = false
                Log.d("AdManager", "Interstitial ad loaded")
                AdDebugUtils.logEvent(adUnitId, "onAdLoaded", "Interstitial ad loaded with callback", true)

                // Use the non-null local parameter, not the shared mInterstitialAd field:
                // a concurrent show/dismiss/load on another thread can null the field between
                // the assignment above and here, making mInterstitialAd!! throw an NPE.
                runOnMain { interstitialAdLoadCallback.onAdLoaded(interstitialAd) }
            }

            override fun onAdFailedToLoad(loadAdError: LoadAdError) {
                isAdLoading = false
                Log.e("AdManager", "Failed to load interstitial ad: ${loadAdError.message}")
                AdDebugUtils.logEvent(adUnitId, "onFailedToLoad", "Interstitial failed with callback: ${loadAdError.message}", false)

                // Attempt automatic retry if enabled
                // Use application context so the retry closure doesn't retain an Activity
                val appContext = context.applicationContext
                val retrying = retrier.onLoadFailed(adUnitId) {
                    // Retry purely to warm the cache.
                    // Do NOT reuse the caller's callback - it is notified exactly once below.
                    loadIntoPool(appContext, adUnitId, isRetry = true)
                }
                if (!retrying) mInterstitialAd = null

                // Log Firebase event for ad failed to load
                val params = Bundle().apply {
                    putString(FirebaseAnalytics.Param.AD_UNIT_NAME, adUnitId)
                    putString("ad_error_code", loadAdError.code.toString())
                    if (AdManageKitConfig.enablePerformanceMetrics) {
                        putString("error_message", loadAdError.message)
                    }
                }
                firebaseAnalytics.logEvent("ad_failed_to_load", params)
                runOnMain { interstitialAdLoadCallback.onAdFailedToLoad(loadAdError) }
            }
        })
    }

    /**
     * Shows an interstitial ad respecting the global loading strategy.
     *
     * Behavior based on AdManageKitConfig.interstitialLoadingStrategy:
     * - **ON_DEMAND**: Always fetch fresh ad with loading dialog
     * - **ONLY_CACHE**: Only show if cached ad is ready, skip if not
     * - **HYBRID**: Show cached if ready, otherwise fetch fresh with dialog
     *
     * @param activity The activity used to display the ad.
     * @param callback The callback to handle actions after the ad is closed.
     */
    fun forceShowInterstitial(activity: Activity, callback: AdManagerCallback) {
        val strategy = AdManageKitConfig.interstitialLoadingStrategy
        val effectiveAutoReload = AdManageKitConfig.interstitialAutoReload

        when (strategy) {
            AdLoadingStrategy.ON_DEMAND -> {
                // Always fetch fresh ad with dialog
                forceShowInterstitialAlways(activity, callback)
            }
            AdLoadingStrategy.ONLY_CACHE -> {
                // Only show if cached, skip otherwise
                if (isReady()) {
                    showInterstitialIfReady(activity, callback, effectiveAutoReload)
                } else {
                    callback.onNextAction()
                }
            }
            AdLoadingStrategy.HYBRID -> {
                // Show cached if ready, otherwise fetch fresh
                if (isReady()) {
                    showInterstitialIfReady(activity, callback, effectiveAutoReload)
                } else {
                    forceShowInterstitialAlways(activity, callback)
                }
            }
            AdLoadingStrategy.FRESH_WITH_CACHE_FALLBACK -> {
                // Try fresh first, fall back to cache if fails
                // For interstitials, this behaves like ON_DEMAND (always tries fresh)
                // but the internal loading will fall back to cache on failure
                forceShowInterstitialAlways(activity, callback)
            }
        }
    }


    /**
     * Shows an interstitial ad with loading dialog, respecting the global loading strategy.
     *
     * @param activity The activity used to display the ad.
     * @param callback The callback to handle actions after the ad is closed.
     * @see forceShowInterstitial
     */
    fun forceShowInterstitialWithDialog(
        activity: Activity, callback: AdManagerCallback
    ) {
        forceShowInterstitial(activity, callback)
    }

    /**
     * Always forces fetch and display of a fresh interstitial ad.
     * Ignores loading strategy - always loads new ad with dialog.
     * Unlike [forceShowInterstitial], this bypasses [AdManageKitConfig.interstitialLoadingStrategy].
     *
     * @param activity The activity used to display the ad.
     * @param callback The callback to handle actions after the ad is closed.
     */
    fun forceShowInterstitialAlways(activity: Activity, callback: AdManagerCallback) {
        forceShowInterstitialInternal(activity, callback, null)
    }

    /**
     * Always forces fetch and display of a fresh interstitial ad with specified ad unit.
     * Ignores loading strategy - always loads new ad with dialog.
     * Unlike [forceShowInterstitial], this bypasses [AdManageKitConfig.interstitialLoadingStrategy].
     *
     * @param activity The activity used to display the ad.
     * @param callback The callback to handle actions after the ad is closed.
     * @param adUnitId The ad unit ID to use for loading (overrides the default).
     */
    fun forceShowInterstitialAlways(activity: Activity, callback: AdManagerCallback, adUnitId: String) {
        forceShowInterstitialInternal(activity, callback, adUnitId)
    }

    /** Force show with the per-call options of [InterstitialAdBuilder]. */
    internal fun forceShowInterstitialWithOptions(
        activity: Activity,
        callback: AdManagerCallback,
        adUnitId: String,
        fallbackAdUnitIds: List<String>,
        timeoutMillis: Long,
        autoReload: Boolean
    ) {
        forceShowInterstitialInternal(activity, callback, adUnitId, timeoutMillis, autoReload, fallbackAdUnitIds)
    }

    /**
     * Shows an interstitial ad immediately if one is loaded and ready.
     * Does NOT fetch a new ad if none is available - proceeds to next action.
     * Use this when you want to show an ad opportunistically without waiting.
     *
     * @param activity The activity used to display the ad.
     * @param callback The callback to handle actions after the ad is closed.
     * @param reloadAd Whether to reload the ad after it's shown. Defaults to AdManageKitConfig.interstitialAutoReload.
     */
    fun showInterstitialIfReady(
        activity: Activity,
        callback: AdManagerCallback,
        reloadAd: Boolean = AdManageKitConfig.interstitialAutoReload
    ) {
        showAd(activity, callback, reloadAd)
    }


    /**
     * Shows an interstitial ad based on the specified time interval criteria.
     * Uses AdManageKitConfig.interstitialAutoReload to determine if ad should reload after showing.
     *
     * @param activity The activity used to display the ad.
     * @param callback The callback to handle actions after the ad is closed.
     */
    fun showInterstitialAdByTime(activity: Activity, callback: AdManagerCallback) {
        if (canShowAd()) {
            showAd(activity, callback, AdManageKitConfig.interstitialAutoReload)
        } else {
            callback.onNextAction()
        }
    }

    /**
     * Shows an interstitial ad based on the specified number of times it has been displayed.
     * Uses AdManageKitConfig.interstitialAutoReload to determine if ad should reload after showing.
     *
     * @param activity The activity used to display the ad.
     * @param callback The callback to handle actions after the ad is closed.
     * @param maxDisplayCount The maximum number of times the ad can be displayed.
     */
    fun showInterstitialAdByCount(
        activity: Activity, callback: AdManagerCallback, maxDisplayCount: Int
    ) {
        if (adDisplayCount < maxDisplayCount) {
            showAd(activity, callback, AdManageKitConfig.interstitialAutoReload)
        } else {
            callback.onNextAction()
        }
    }

    /**
     * Internal method to force fetch and display a fresh interstitial ad.
     * Tries to load a fresh ad first, falls back to cached ad on timeout/failure.
     *
     * Flow:
     * 1. Save existing cached ad as fallback (don't discard!)
     * 2. Try loading fresh ad
     * 3. On success → show fresh ad
     * 4. On timeout/failure → show cached fallback if available
     * 5. Only if both fail → onNextAction()
     *
     * @param activity The activity used to display the ad.
     * @param callback The callback to handle actions after the ad is closed.
     * @param overrideAdUnitId Optional ad unit ID to use instead of the default (used by InterstitialAdBuilder).
     * @param timeoutMillis Longest wait for a fresh ad, across all ad units tried.
     * @param autoReload Whether to load the next ad once this one is dismissed.
     * @param fallbackAdUnitIds Ad units to try in order when the first one fails to load.
     */
    private fun forceShowInterstitialInternal(
        activity: Activity,
        callback: AdManagerCallback,
        overrideAdUnitId: String? = null,
        timeoutMillis: Long = AdManageKitConfig.defaultAdTimeout.inWholeMilliseconds,
        autoReload: Boolean = AdManageKitConfig.interstitialAutoReload,
        fallbackAdUnitIds: List<String> = emptyList()
    ) {
        if (useWaterfall) {
            forceShowWaterfallInternal(activity, callback, overrideAdUnitId, timeoutMillis, autoReload)
            return
        }

        // Prevent duplicate requests if dialog is already showing or ad is being fetched/displayed
        if (isFetchingWithDialog || isDisplayingAd) {
            Log.d("AdManager", "Skipping forceShowInterstitialInternal: already fetching or showing (isFetchingWithDialog=$isFetchingWithDialog, isDisplayingAd=$isDisplayingAd)")
            callback.onNextAction()
            return
        }

        // Check if a dialog is already displayed
        if (currentLoadingDialog?.dialog?.isShowing == true) {
            Log.d("AdManager", "Skipping forceShowInterstitialInternal: dialog already showing")
            callback.onNextAction()
            return
        }

        val purchaseProvider = BillingConfig.getPurchaseProvider()
        if (purchaseProvider.isPurchased()) {
            callback.onNextAction()
            return
        }

        // Use override ad unit ID if provided, otherwise fall back to default
        val currentAdUnitId = overrideAdUnitId ?: adUnitId ?: ""
        if (currentAdUnitId.isEmpty()) {
            Log.e("AdManager", "Ad unit ID is not set. Cannot force show interstitial.")
            callback.onNextAction()
            return
        }

        // Always update AdManager's adUnitId to the one being used
        // This ensures auto-reload and other operations use the correct ad unit
        adUnitId = currentAdUnitId

        initializeFirebase(activity)

        // IMPORTANT: Save existing cached ad as fallback - DON'T discard it!
        // The pool can hold an ad after the most recent one (mInterstitialAd) was shown.
        val cachedAdFallback = mInterstitialAd ?: adPool.values.firstOrNull()
        val hasCachedFallback = cachedAdFallback != null

        if (hasCachedFallback) {
            Log.d("AdManager", "Cached ad available as fallback while loading fresh")
            AdDebugUtils.logEvent(currentAdUnitId, "cachedFallbackAvailable", "Cached ad saved as fallback", true)
        }

        // Never open the loading dialog over a finishing/destroyed activity:
        // Dialog.show() would throw BadTokenException, and isFetchingWithDialog
        // (set just below) would be left stuck true, short-circuiting every
        // future force-show to onNextAction()
        if (activity.isFinishing || activity.isDestroyed) {
            Log.d("AdManager", "Skipping forceShowInterstitialInternal: activity is finishing/destroyed")
            callback.onNextAction()
            return
        }

        isFetchingWithDialog = true

        // Show beautiful loading dialog
        val dialogViews = showBeautifulLoadingDialog(activity)

        // Once-only outcome guard shared between the GMA load callbacks (background
        // thread) and the timeout handler (main thread). Atomic because with plain
        // vars both sides can pass their checks in a race, showing two ads and/or
        // delivering onNextAction() twice. Exactly one of load-success / load-failure /
        // timeout wins this flag and drives the flow to its single terminal outcome.
        val resolved = AtomicBoolean(false)
        var dialogDismissed = false  // Main-thread-confined (only touched inside posted blocks)

        // Helper to safely dismiss dialog only once (ensures main thread execution)
        fun dismissDialogOnce(onDismissed: () -> Unit) {
            Handler(Looper.getMainLooper()).post {
                isFetchingWithDialog = false
                if (!dialogDismissed) {
                    dialogDismissed = true
                    animateDialogDismissal(dialogViews, onDismissed)
                } else {
                    onDismissed()
                }
            }
        }

        // Helper to show cached fallback ad
        fun showCachedFallback(): Boolean {
            if (cachedAdFallback != null) {
                Log.d("AdManager", "Showing cached fallback ad")
                AdDebugUtils.logEvent(currentAdUnitId, "showingCachedFallback", "Fresh load failed, showing cached fallback", true)
                mInterstitialAd = cachedAdFallback
                // The cached ad may have been loaded under a different ad unit - find its real
                // pool key so showAd's consume/analytics logic removes and attributes it correctly
                val fallbackAdUnitId = adPool.entries.firstOrNull { it.value === cachedAdFallback }?.key
                    ?: currentAdUnitId
                dismissDialogOnce {
                    // Show the specific fallback ad (bypass arbitrary pool selection)
                    showAd(activity, callback, autoReload, fallbackAdUnitId to cachedAdFallback) // Reload after showing fallback
                }
                return true
            }
            return false
        }

        val adUnitsToTry = (listOf(currentAdUnitId) + fallbackAdUnitIds).distinct()
        var tryNextAdUnit: (Int) -> Unit = {}

        fun freshLoadCallback(index: Int) = object : AdLoadCallback<InterstitialAd> {
            private val loadingAdUnitId = adUnitsToTry[index]

            override fun onAdLoaded(interstitialAd: InterstitialAd) {
                if (!resolved.compareAndSet(false, true)) {
                    mInterstitialAd = interstitialAd
                    // Timeout already triggered, but ad loaded - it's saved for next time
                    Log.d("AdManager", "Ad loaded after timeout - saved for next show")
                    AdDebugUtils.logEvent(currentAdUnitId, "onAdLoadedAfterTimeout", "Ad saved for next show", true)
                    return
                }

                // Showing the fresh ad must not cost the cached one: an ad held only by
                // mInterstitialAd (a splash load) moves to the pool, for the next show.
                if (cachedAdFallback != null && !adPool.containsValue(cachedAdFallback)) {
                    adPool.putIfAbsent(currentAdUnitId, cachedAdFallback)
                }
                mInterstitialAd = interstitialAd

                Log.d("AdManager", "Fresh interstitial ad loaded for force show")
                AdDebugUtils.logEvent(currentAdUnitId, "onAdLoaded", "Fresh interstitial loaded for force show", true)

                // Animate dialog dismissal and show the freshly loaded ad
                // (pass it explicitly so an unrelated pooled ad is never shown instead)
                dismissDialogOnce {
                    showAd(activity, callback, autoReload, loadingAdUnitId to interstitialAd)
                }
            }

            override fun onAdFailedToLoad(loadAdError: LoadAdError) {
                if (resolved.get()) return
                Log.e("AdManager", "Failed to load fresh interstitial ad: ${loadAdError.message}")
                AdDebugUtils.logEvent(loadingAdUnitId, "onFailedToLoad", "Fresh interstitial failed: ${loadAdError.message}", false)

                // Log Firebase event
                val params = Bundle().apply {
                    putString(FirebaseAnalytics.Param.AD_UNIT_NAME, loadingAdUnitId)
                    putString("ad_error_code", loadAdError.code.toString())
                    if (AdManageKitConfig.enablePerformanceMetrics) {
                        putString("error_message", loadAdError.message)
                    }
                }
                firebaseAnalytics.logEvent("ad_failed_to_load", params)

                if (index + 1 < adUnitsToTry.size) {
                    Handler(Looper.getMainLooper()).post { tryNextAdUnit(index + 1) }
                    return
                }
                if (!resolved.compareAndSet(false, true)) return

                // Try cached fallback before giving up
                if (!showCachedFallback()) {
                    dismissDialogOnce {
                        callback.onNextAction()
                    }
                }
            }
        }

        tryNextAdUnit = { index ->
            if (!resolved.get()) {
                InterstitialAd.load(AdRequest.Builder(adUnitsToTry[index]).build(), freshLoadCallback(index))
            }
        }

        // The Next-Gen SDK throws if a request is made before MobileAds.initialize() completes.
        // Hold the load until it has; if it hasn't by timeoutMillis, the timeout below shows the
        // cached fallback or moves on, and this wait has nothing left to do.
        MobileAdsGate.runWhenReady(timeoutMillis = timeoutMillis, onTimeout = {}) {
            tryNextAdUnit(0)
        }

        // Timeout handler
        Handler(Looper.getMainLooper()).postDelayed({
            if (resolved.compareAndSet(false, true)) {
                Log.d("AdManager", "Force show interstitial timed out")
                AdDebugUtils.logEvent(currentAdUnitId, "onTimeout", "Force show interstitial timed out", false)

                // Try cached fallback on timeout
                if (!showCachedFallback()) {
                    dismissDialogOnce {
                        callback.onNextAction()
                    }
                }
            }
        }, timeoutMillis)
    }

    /**
     * Apply dialog customizations from config
     */
    private fun applyDialogCustomizations(dialogView: View, overlay: View, contentCard: View) {
        // Apply background color
        if (AdManageKitConfig.dialogBackgroundColor != 0) {
            dialogView.setBackgroundColor(AdManageKitConfig.dialogBackgroundColor)
        }

        // Apply overlay color
        if (AdManageKitConfig.dialogOverlayColor != 0) {
            overlay.setBackgroundColor(AdManageKitConfig.dialogOverlayColor)
            overlay.visibility = View.VISIBLE
        } else {
            // Hide overlay if color is 0
            overlay.visibility = View.GONE
        }

        // Apply card background color
        if (AdManageKitConfig.dialogCardBackgroundColor != 0) {
            contentCard.setBackgroundColor(AdManageKitConfig.dialogCardBackgroundColor)
        }
    }

    /**
     * Helper function to animate loading dots
     */
    private fun animateDot(dot: View, startDelay: Long) {
        dot.animate()
            .alpha(1f)
            .setDuration(600)
            .setStartDelay(startDelay)
            .withEndAction {
                dot.animate()
                    .alpha(0.3f)
                    .setDuration(600)
                    .withEndAction {
                        // Stop with the dialog, or the animation runs on and keeps its views alive
                        if (dot.isAttachedToWindow) animateDot(dot, 0)
                    }
                    .start()
            }
            .start()
    }

    /**
     * Helper function to animate dialog dismissal
     */
    private fun animateDialogDismissal(dialogViews: LoadingDialogViews, onComplete: () -> Unit) {
        // Animate content card out
        dialogViews.contentCard.animate()
            .alpha(0f)
            .translationY(50f)
            .setDuration(250)
            .start()

        // Animate overlay out
        dialogViews.overlay.animate()
            .alpha(0f)
            .setDuration(300)
            .withEndAction {
                dismissDialogSafely(dialogViews.dialog)
                // Clear the reference if this is the current dialog
                if (currentLoadingDialog?.dialog == dialogViews.dialog) {
                    currentLoadingDialog = null
                }
                onComplete()
            }
            .start()
    }

    /**
     * Safely dismiss dialog handling window detachment
     */
    private fun dismissDialogSafely(dialog: Dialog) {
        try {
            if (dialog.isShowing) {
                dialog.dismiss()
            }
        } catch (e: IllegalArgumentException) {
            // View not attached to window manager - activity was destroyed
            Log.w("AdManager", "Dialog dismiss failed - window not attached: ${e.message}")
        } catch (e: Exception) {
            Log.e("AdManager", "Error dismissing dialog: ${e.message}")
        }
    }

    /**
     * Shows an interstitial ad based on the specified time interval criteria.
     *
     * @param activity The activity used to display the ad.
     * @param callback The callback to handle actions after the ad is closed.
     * @param reloadAd A boolean indicating whether to reload the ad after it's shown.
     */
    fun showInterstitialAdByTime(
        activity: Activity, callback: AdManagerCallback, reloadAd: Boolean
    ) {
        if (canShowAd()) {
            showAd(activity, callback, reloadAd)
        } else {
            callback.onNextAction()
        }
    }

    /**
     * Shows an interstitial ad based on the specified number of times it has been displayed.
     *
     * @param activity The activity used to display the ad.
     * @param callback The callback to handle actions after the ad is closed.
     * @param maxDisplayCount The maximum number of times the ad can be displayed.
     * @param reloadAd A boolean indicating whether to reload the ad after it's shown.
     */
    fun showInterstitialAdByCount(
        activity: Activity, callback: AdManagerCallback, maxDisplayCount: Int, reloadAd: Boolean
    ) {
        if (adDisplayCount < maxDisplayCount) {
            showAd(activity, callback, reloadAd)
        } else {
            callback.onNextAction()
        }
    }

    /**
     * Check if ANY interstitial ad is ready in the pool.
     * @return true if at least one ad is available to show
     */
    fun isReady(): Boolean {
        val purchaseProvider = BillingConfig.getPurchaseProvider()
        if (purchaseProvider.isPurchased()) return false
        if (useWaterfall) return interstitialWaterfall?.isAdReady() == true

        // Check pool first, then legacy single ad
        return adPool.isNotEmpty() || mInterstitialAd != null
    }

    /**
     * Check if a specific ad unit has an ad ready.
     * @param adUnitId The ad unit ID to check
     * @return true if this specific ad unit has an ad ready
     */
    fun isReady(adUnitId: String): Boolean {
        val purchaseProvider = BillingConfig.getPurchaseProvider()
        if (purchaseProvider.isPurchased()) return false
        if (useWaterfall) return interstitialWaterfall?.isAdReady() == true

        return adPool.containsKey(adUnitId)
    }

    /**
     * Get the number of ads currently in the pool.
     * @return Number of ready ads
     */
    fun getPoolSize(): Int {
        if (useWaterfall) return if (interstitialWaterfall?.isAdReady() == true) 1 else 0
        return adPool.size
    }

    /**
     * Get all ad unit IDs that currently have ads ready.
     * @return Set of ad unit IDs with ready ads
     */
    fun getReadyAdUnits(): Set<String> = adPool.keys.toSet()

    fun isDisplayingAd(): Boolean {
        return isDisplayingAd
    }

    /**
     * Check if the loading dialog is currently showing.
     * Used to prevent other UI (like app open ads) from appearing on top.
     */
    fun isLoadingDialogShowing(): Boolean {
        return try {
            currentLoadingDialog?.dialog?.isShowing == true
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Check if either an ad is displaying OR the loading dialog is showing.
     * Useful for preventing app open ads from appearing during interstitial flow.
     */
    fun isAdOrDialogShowing(): Boolean {
        return isDisplayingAd || isLoadingDialogShowing() || isFetchingWithDialog
    }

    fun setAdInterval(intervalMillis: Long) {
        this.adIntervalMillis = intervalMillis
        if (AdManageKitConfig.debugMode) {
            AdDebugUtils.logEvent("", "setAdInterval", "Ad interval set to ${intervalMillis}ms", true)
        }
    }

    /**
     * Set the primary ad unit ID directly.
     * Used by InterstitialAdBuilder to ensure AdManager has the correct ad unit
     * before force loading operations.
     *
     * @param adUnitId The ad unit ID to set
     */
    fun setAdUnitId(adUnitId: String?) {
        this.adUnitId = adUnitId
    }

    fun getAdDisplayCount(): Int {
        return adDisplayCount
    }

    fun setAdDisplayCount(count: Int) {
        this.adDisplayCount = count
    }

    /**
     * Increment and return the call counter for a specific ad unit.
     * Used by InterstitialAdBuilder for everyNthTime feature.
     *
     * @param adUnitId The ad unit ID
     * @return The new call count after incrementing
     */
    fun incrementCallCount(adUnitId: String): Int {
        val newCount = (callCounters[adUnitId] ?: 0) + 1
        callCounters[adUnitId] = newCount
        return newCount
    }

    /**
     * Get the current call count for a specific ad unit.
     *
     * @param adUnitId The ad unit ID
     * @return The current call count (0 if never called)
     */
    fun getCallCount(adUnitId: String): Int {
        return callCounters[adUnitId] ?: 0
    }

    /**
     * Reset the call counter for a specific ad unit.
     *
     * @param adUnitId The ad unit ID
     */
    fun resetCallCount(adUnitId: String) {
        callCounters.remove(adUnitId)
    }

    /**
     * Reset all call counters.
     */
    fun resetAllCallCounts() {
        callCounters.clear()
    }

    private fun canShowAd(): Boolean {
        val elapsed = System.currentTimeMillis() - lastAdShowTime
        Log.d("AdManager", "Time since last ad: $elapsed milliseconds")
        
        // Use adaptive intervals if enabled
        val effectiveInterval = if (AdManageKitConfig.enableAdaptiveIntervals) {
            // Increase interval if recent failures, decrease if recent successes
            // This is a simplified adaptive logic
            adIntervalMillis
        } else {
            adIntervalMillis
        }
        
        return elapsed > effectiveInterval
    }
    
    /**
     * Get any available ad from the pool.
     * Returns the ad and its ad unit ID, or null if no ad is available.
     */
    private fun getAnyAvailableAd(): Pair<String, InterstitialAd>? {
        // Try pool first
        for ((unitId, ad) in adPool) {
            return Pair(unitId, ad)
        }

        // Fallback to legacy single ad
        mInterstitialAd?.let { ad ->
            adUnitId?.let { unitId ->
                return Pair(unitId, ad)
            }
        }

        return null
    }

    private fun showAd(
        activity: Activity,
        callback: AdManagerCallback,
        reloadAd: Boolean,
        specificAd: Pair<String, InterstitialAd>? = null
    ) {
        if (useWaterfall) { showWaterfallAd(activity, callback, reloadAd); return }

        // Guard: never call show() while another interstitial is on screen
        if (isDisplayingAd) {
            Log.d("AdManager", "Interstitial ad is already displaying, skipping duplicate show request")
            AdDebugUtils.logEvent(adUnitId ?: "", "skipAlreadyDisplaying", "Interstitial already displaying", false)
            callback.onNextAction()
            return
        }

        // specificAd skips isReady(), and a purchase can be restored while it was loading.
        if (BillingConfig.getPurchaseProvider().isPurchased() || (specificAd == null && !isReady())) {
            callback.onNextAction()
            return
        }

        // Use the specific ad if provided (force/fresh path), otherwise any available ad from the pool
        val adPair = specificAd ?: getAnyAvailableAd()
        if (adPair == null) {
            Log.w("AdManager", "No ad available in pool")
            callback.onNextAction()
            return
        }

        val (shownAdUnitId, interstitialAd) = adPair

        // Remove from pool (it's being shown) - only if the pool entry is this exact ad
        adPool.remove(shownAdUnitId, interstitialAd)

        // Clear legacy mirror if it points at the consumed ad so it can't be shown twice
        if (mInterstitialAd === interstitialAd) {
            mInterstitialAd = null
        }

        Log.d("AdManager", "Showing ad from unit: $shownAdUnitId (remaining in pool: ${adPool.size})")
        AdDebugUtils.logEvent(shownAdUnitId, "showingFromPool", "Pool size after: ${adPool.size}", true)

        interstitialAd.adEventCallback = object : InterstitialAdEventCallback {
            override fun onAdDismissedFullScreenContent() {
                isDisplayingAd = false
                // Only clear the mirror if it still points at this ad (a newer ad may have loaded meanwhile)
                if (mInterstitialAd === interstitialAd) {
                    mInterstitialAd = null
                }
                AdDebugUtils.logEvent(shownAdUnitId, "onAdDismissed", "Interstitial ad dismissed", true)
                // GMA fires this dismiss callback on a background thread, and app onNextAction
                // handlers touch views — always deliver it on the main thread to avoid
                // CalledFromWrongThreadException across every InterstitialAdBuilder.show { } site.
                if (Looper.myLooper() == Looper.getMainLooper()) callback.onNextAction()
                else Handler(Looper.getMainLooper()).post { callback.onNextAction() }

                // Log Firebase event for ad dismissed
                val params = Bundle().apply {
                    putString(FirebaseAnalytics.Param.AD_UNIT_NAME, shownAdUnitId)
                }
                firebaseAnalytics.logEvent("ad_dismissed", params)

                // CRITICAL: Reload the SPECIFIC unit that was shown
                if (reloadAd) {
                    retrier.onLoaded(shownAdUnitId)
                    Log.d("AdManager", "Auto-reloading ad unit: $shownAdUnitId")
                    loadInterstitialAd(activity, shownAdUnitId)
                }
            }

            override fun onAdFailedToShowFullScreenContent(adError: FullScreenContentError) {
                isDisplayingAd = false
                // Only clear the mirror if it still points at this ad (a newer ad may have loaded meanwhile)
                if (mInterstitialAd === interstitialAd) {
                    mInterstitialAd = null
                }
                Log.e("AdManager", "Failed to show full-screen content: ${adError.message}")
                AdDebugUtils.logEvent(shownAdUnitId, "onFailedToShow", "Interstitial failed to show: ${adError.message}", false)
                // Deliver on the main thread (GMA callback runs on a background thread).
                if (Looper.myLooper() == Looper.getMainLooper()) callback.onNextAction()
                else Handler(Looper.getMainLooper()).post { callback.onNextAction() }

                // Log Firebase event for ad failed to show
                val params = Bundle().apply {
                    putString(FirebaseAnalytics.Param.AD_UNIT_NAME, shownAdUnitId)
                    putString("ad_error_code", adError.code.toString())
                    if (AdManageKitConfig.enablePerformanceMetrics) {
                        putString("error_message", adError.message)
                    }
                }
                firebaseAnalytics.logEvent("ad_failed_to_show", params)

                // Still try to reload on show failure
                if (reloadAd) {
                    retrier.onLoaded(shownAdUnitId)
                    loadInterstitialAd(activity, shownAdUnitId)
                }
            }

            override fun onAdShowedFullScreenContent() {
                isDisplayingAd = true
                lastAdShowTime = System.currentTimeMillis()
                adDisplayCount++
                AdDebugUtils.logEvent(shownAdUnitId, "onAdImpression", "Interstitial ad shown", true)

                // Notify callback that ad is now showing. GMA fires this on a background
                // thread and onAdShowed is documented for UI work ("pause app content,
                // mute audio") - deliver on main like the dismiss/fail paths below.
                if (Looper.myLooper() == Looper.getMainLooper()) callback.onAdShowed()
                else Handler(Looper.getMainLooper()).post { callback.onAdShowed() }

                // Log Firebase event for ad impression (standard event)
                val params = Bundle().apply {
                    putString(FirebaseAnalytics.Param.AD_UNIT_NAME, shownAdUnitId)
                }
                firebaseAnalytics.logEvent(FirebaseAnalytics.Event.AD_IMPRESSION, params)

                // Log detailed impression with per-user tracking
                logAdImpression(shownAdUnitId, "interstitial")
            }

            override fun onAdPaid(value: AdValue) {
                val adValueInStandardUnits = value.valueMicros / 1000000.0

                // Log Firebase event for paid event
                val params = Bundle()
                params.putString(FirebaseAnalytics.Param.AD_UNIT_NAME, shownAdUnitId)
                params.putDouble(FirebaseAnalytics.Param.VALUE, adValueInStandardUnits)
                params.putString(FirebaseAnalytics.Param.CURRENCY, value.currencyCode)
                firebaseAnalytics.logEvent("ad_paid_event", params)
            }
        }

        interstitialAd.show(activity)
    }
    
    /**
     * Proactively preload an interstitial ad to improve show rate.
     * Call this during natural pauses in your app (after user actions, screen loads, etc.)
     *
     * @param context The context
     * @param adUnitId The ad unit ID to preload
     */
    fun preloadAd(context: Context, adUnitId: String) {
        if (!isReady()) {
            loadInterstitialAd(context, adUnitId)
            if (AdManageKitConfig.debugMode) {
                AdDebugUtils.logEvent(adUnitId, "preload", "Preloading interstitial ad", true)
            }
        }
    }

    /**
     * Reset ad display counters and intervals for fresh start.
     * Useful when you want to show ads more frequently.
     */
    fun resetAdThrottling() {
        lastAdShowTime = 0
        adDisplayCount = 0
        retrier.reset()
        if (AdManageKitConfig.debugMode) {
            AdDebugUtils.logEvent("", "resetThrottling", "Ad throttling reset", true)
        }
    }

    /**
     * Configure more aggressive ad loading for maximum show rate.
     * Call this in Application onCreate() or before first ad load.
     */
    fun enableAggressiveAdLoading() {
        // Reduce interval to minimum (5 seconds)
        setAdInterval(5000L)

        if (AdManageKitConfig.debugMode) {
            AdDebugUtils.logEvent("", "aggressiveMode", "Aggressive ad loading enabled (5s interval)", true)
        }
    }

    /**
     * Get timestamp of last ad show
     */
    fun getLastAdShowTime(): Long {
        return lastAdShowTime
    }

    /**
     * Get time elapsed since last ad show in milliseconds
     */
    fun getTimeSinceLastAd(): Long {
        return System.currentTimeMillis() - lastAdShowTime
    }

    /**
     * Check if an ad is currently being loaded
     */
    fun isLoading(): Boolean {
        if (useWaterfall) return isWaterfallLoading
        return isAdLoading
    }

    /**
     * Smart show method for splash screens and critical moments.
     *
     * Behavior:
     * 1. If ad is READY → Shows immediately
     * 2. If ad is LOADING → Waits for it with timeout, then shows
     * 3. If NEITHER → Force loads with dialog
     *
     * Perfect for splash screens where you want to:
     * - Preload ad in Application.onCreate()
     * - Show on splash with smart waiting
     *
     * @param activity The activity to show the ad
     * @param callback Callback for ad events
     * @param timeoutMillis Maximum time to wait for loading ad (default: 5 seconds)
     * @param showDialogIfLoading Whether to show loading dialog while waiting (default: true)
     */
    fun showOrWaitForAd(
        activity: Activity,
        callback: AdManagerCallback,
        timeoutMillis: Long = AdManageKitConfig.defaultAdTimeout.inWholeMilliseconds,
        showDialogIfLoading: Boolean = true
    ) {
        showOrWaitForAd(
            activity, callback, timeoutMillis, showDialogIfLoading,
            AdManageKitConfig.interstitialAutoReload, emptyList()
        )
    }

    internal fun showOrWaitForAd(
        activity: Activity,
        callback: AdManagerCallback,
        timeoutMillis: Long,
        showDialogIfLoading: Boolean,
        autoReload: Boolean,
        fallbackAdUnitIds: List<String>
    ) {
        if (useWaterfall) {
            waterfallShowOrWait(activity, callback, timeoutMillis, showDialogIfLoading, autoReload)
            return
        }

        val purchaseProvider = BillingConfig.getPurchaseProvider()
        if (purchaseProvider.isPurchased()) {
            callback.onNextAction()
            return
        }

        val currentAdUnitId = adUnitId ?: ""
        if (currentAdUnitId.isEmpty()) {
            Log.e("AdManager", "Ad unit ID is not set. Call loadInterstitialAd first or use forceShowInterstitial.")
            callback.onNextAction()
            return
        }

        when {
            // Case 1: Ad is ready - show immediately
            isReady() -> {
                AdDebugUtils.logEvent(currentAdUnitId, "showOrWait", "Ad ready, showing immediately", true)
                showAd(activity, callback, autoReload)
            }

            // Case 2: Ad is loading - wait for it with timeout
            isAdLoading -> {
                AdDebugUtils.logEvent(currentAdUnitId, "showOrWait", "Ad loading, waiting with timeout ${timeoutMillis}ms", true)
                waitForLoadingAd(activity, callback, timeoutMillis, showDialogIfLoading, autoReload)
            }

            // Case 3: Neither ready nor loading - force load
            else -> {
                AdDebugUtils.logEvent(currentAdUnitId, "showOrWait", "Ad not loaded/loading, force fetching", true)
                forceShowInterstitialInternal(
                    activity, callback,
                    timeoutMillis = timeoutMillis,
                    autoReload = autoReload,
                    fallbackAdUnitIds = fallbackAdUnitIds
                )
            }
        }
    }

    /**
     * Wait for a currently loading ad with timeout
     */
    private fun waitForLoadingAd(
        activity: Activity,
        callback: AdManagerCallback,
        timeoutMillis: Long,
        showDialog: Boolean,
        reloadAd: Boolean = AdManageKitConfig.interstitialAutoReload
    ) {
        val checkIntervalMs = 100L
        var elapsedMs = 0L
        val handler = Handler(Looper.getMainLooper())

        // Show dialog if requested (never over a finishing/destroyed activity)
        var dialogViews: LoadingDialogViews? = null
        if (showDialog && !activity.isFinishing && !activity.isDestroyed) {
            dialogViews = showBeautifulLoadingDialog(activity)
        }

        val checkRunnable = object : Runnable {
            override fun run() {
                when {
                    // Ad became ready - show it
                    isReady() -> {
                        AdDebugUtils.logEvent(adUnitId ?: "", "waitForAd", "Ad loaded after ${elapsedMs}ms, showing", true)
                        if (dialogViews != null) {
                            animateDialogDismissal(dialogViews) {
                                showAd(activity, callback, reloadAd)
                            }
                        } else {
                            showAd(activity, callback, reloadAd)
                        }
                    }

                    // Timeout reached
                    elapsedMs >= timeoutMillis -> {
                        AdDebugUtils.logEvent(adUnitId ?: "", "waitForAd", "Timeout after ${elapsedMs}ms, proceeding", false)
                        if (dialogViews != null) {
                            animateDialogDismissal(dialogViews) {
                                callback.onNextAction()
                            }
                        } else {
                            callback.onNextAction()
                        }
                    }

                    // Still loading and not timed out - check again
                    isAdLoading -> {
                        elapsedMs += checkIntervalMs
                        handler.postDelayed(this, checkIntervalMs)
                    }

                    // Loading failed (not loading anymore, not ready) - force fetch or proceed
                    else -> {
                        AdDebugUtils.logEvent(adUnitId ?: "", "waitForAd", "Loading failed, proceeding", false)
                        if (dialogViews != null) {
                            animateDialogDismissal(dialogViews) {
                                callback.onNextAction()
                            }
                        } else {
                            callback.onNextAction()
                        }
                    }
                }
            }
        }

        handler.post(checkRunnable)
    }

    // =================== WATERFALL HELPERS ===================

    private fun resolveAdUnit(logicalName: String): (com.i2hammad.admanagekit.core.ad.AdProvider) -> String? = { provider ->
        AdUnitMapping.getAdUnitId(logicalName, provider)
            ?: logicalName.takeIf { provider == AdProvider.ADMOB }
    }

    private fun createWaterfall(adUnitId: String): InterstitialWaterfall {
        return InterstitialWaterfall(
            providers = AdProviderConfig.getInterstitialChain(),
            adUnitResolver = resolveAdUnit(adUnitId)
        )
    }

    /**
     * Settles a waterfall load. A splash or force-show load can replace one that is still
     * running, and the replaced chain keeps reporting: it must not clear the newer load's
     * flags or drop its waterfall. If the replaced chain filled and nothing else is ready or
     * loading, its ad is kept for the next show.
     *
     * @return true if [waterfall] is the one the manager now holds
     */
    private fun settleWaterfallLoad(waterfall: InterstitialWaterfall, loaded: Boolean): Boolean {
        if (interstitialWaterfall === waterfall) {
            isWaterfallLoading = false
            isAdLoading = false
            if (!loaded) interstitialWaterfall = null
            return true
        }
        if (loaded && !isWaterfallLoading && interstitialWaterfall?.isAdReady() != true) {
            interstitialWaterfall = waterfall
            return true
        }
        return false
    }

    private fun loadViaWaterfall(context: Context, adUnitId: String, isRetry: Boolean) {
        val purchaseProvider = BillingConfig.getPurchaseProvider()
        if (purchaseProvider.isPurchased()) return
        if (isWaterfallLoading) return
        if (interstitialWaterfall?.isAdReady() == true) return

        if (this.adUnitId == null) this.adUnitId = adUnitId
        initializeFirebase(context)
        isWaterfallLoading = true
        isAdLoading = true
        retrier.onLoadStarted(adUnitId, isRetry)
        logAdRequest(adUnitId, "interstitial")

        val waterfall = createWaterfall(adUnitId)
        interstitialWaterfall = waterfall

        waterfall.load(context, object : InterstitialAdProvider.InterstitialAdCallback {
            override fun onAdLoaded() {
                if (!settleWaterfallLoad(waterfall, loaded = true)) return
                retrier.onLoaded(adUnitId)
                AdDebugUtils.logEvent(adUnitId, "onAdLoaded", "Interstitial waterfall ad loaded", true)
                logAdFill(adUnitId, "interstitial")
            }

            override fun onAdFailedToLoad(error: AdKitAdError) {
                if (!settleWaterfallLoad(waterfall, loaded = false)) return
                AdDebugUtils.logEvent(adUnitId, "onFailedToLoad", "Interstitial waterfall failed: ${error.message}", false)

                val params = Bundle().apply {
                    putString(FirebaseAnalytics.Param.AD_UNIT_NAME, adUnitId)
                    putString("ad_error_code", error.code.toString())
                    if (AdManageKitConfig.enablePerformanceMetrics) {
                        putString("error_message", error.message)
                    }
                }
                firebaseAnalytics.logEvent("ad_failed_to_load", params)

                retrier.onLoadFailed(adUnitId) { loadViaWaterfall(context, adUnitId, isRetry = true) }
            }
        })
    }

    private fun loadWaterfallForSplash(
        context: Context,
        adUnitId: String,
        timeoutMillis: Long,
        callback: AdManagerCallback
    ) {
        val purchaseProvider = BillingConfig.getPurchaseProvider()
        if (purchaseProvider.isPurchased()) { callback.onNextAction(); return }
        if (interstitialWaterfall?.isAdReady() == true) {
            this.adUnitId = adUnitId
            callback.onNextAction(); callback.onAdLoaded(); return
        }

        this.adUnitId = adUnitId
        initializeFirebase(context)
        isWaterfallLoading = true
        isAdLoading = true
        var callbackCalled = false

        val waterfall = createWaterfall(adUnitId)
        interstitialWaterfall = waterfall

        waterfall.load(context, object : InterstitialAdProvider.InterstitialAdCallback {
            override fun onAdLoaded() {
                settleWaterfallLoad(waterfall, loaded = true)
                if (!callbackCalled) {
                    callbackCalled = true
                    callback.onNextAction(); callback.onAdLoaded()
                }
            }

            override fun onAdFailedToLoad(error: AdKitAdError) {
                settleWaterfallLoad(waterfall, loaded = false)
                if (!callbackCalled) {
                    callbackCalled = true
                    callback.onNextAction()
                    // AdKitAdError's numeric code (from the waterfall/provider path) has no
                    // equivalent in the Next-Gen SDK's closed LoadAdError.ErrorCode enum -
                    // the message carries the real detail here.
                    callback.onFailedToLoad(
                        LoadAdError(LoadAdError.ErrorCode.INTERNAL_ERROR, error.message, null)
                    )
                }
            }
        })

        Handler(Looper.getMainLooper()).postDelayed({
            if (!callbackCalled) {
                callbackCalled = true
                callback.onNextAction()
            }
        }, timeoutMillis)
    }

    private fun showWaterfallAd(activity: Activity, callback: AdManagerCallback, reloadAd: Boolean) {
        // The ad may have been loaded before the user bought the app.
        if (isDisplayingAd || BillingConfig.getPurchaseProvider().isPurchased()) {
            callback.onNextAction()
            return
        }

        val waterfall = interstitialWaterfall
        if (waterfall == null || !waterfall.isAdReady()) {
            callback.onNextAction()
            return
        }

        waterfall.show(activity, object : InterstitialAdProvider.InterstitialShowCallback {
            override fun onAdShowed() {
                isDisplayingAd = true
                lastAdShowTime = System.currentTimeMillis()
                adDisplayCount++
                // Providers marshal to main today; keep the same defensive delivery as the
                // direct path in case a future provider does not.
                if (Looper.myLooper() == Looper.getMainLooper()) callback.onAdShowed()
                else Handler(Looper.getMainLooper()).post { callback.onAdShowed() }
                logAdImpression(adUnitId ?: "", "interstitial")
                val params = Bundle().apply {
                    putString(FirebaseAnalytics.Param.AD_UNIT_NAME, adUnitId ?: "")
                }
                firebaseAnalytics.logEvent(FirebaseAnalytics.Event.AD_IMPRESSION, params)
            }

            override fun onAdDismissed() {
                isDisplayingAd = false
                // A preload started while the ad was up belongs to the next show.
                if (interstitialWaterfall === waterfall) interstitialWaterfall = null
                callback.onNextAction()
                val params = Bundle().apply {
                    putString(FirebaseAnalytics.Param.AD_UNIT_NAME, adUnitId ?: "")
                }
                firebaseAnalytics.logEvent("ad_dismissed", params)
                if (reloadAd) {
                    adUnitId?.let { loadViaWaterfall(activity, it, isRetry = false) }
                }
            }

            override fun onAdFailedToShow(error: AdKitAdError) {
                isDisplayingAd = false
                // A preload started while the ad was up belongs to the next show.
                if (interstitialWaterfall === waterfall) interstitialWaterfall = null
                callback.onNextAction()
                val params = Bundle().apply {
                    putString(FirebaseAnalytics.Param.AD_UNIT_NAME, adUnitId ?: "")
                    putString("ad_error_code", error.code.toString())
                }
                firebaseAnalytics.logEvent("ad_failed_to_show", params)
                if (reloadAd) {
                    adUnitId?.let { loadViaWaterfall(activity, it, isRetry = false) }
                }
            }

            override fun onAdImpression() {}
            override fun onAdClicked() {}

            override fun onPaidEvent(adValue: AdKitAdValue) {
                val adValueInStandardUnits = adValue.valueMicros / 1000000.0
                val params = Bundle().apply {
                    putString(FirebaseAnalytics.Param.AD_UNIT_NAME, adUnitId ?: "")
                    putDouble(FirebaseAnalytics.Param.VALUE, adValueInStandardUnits)
                    putString(FirebaseAnalytics.Param.CURRENCY, adValue.currencyCode)
                }
                firebaseAnalytics.logEvent("ad_paid_event", params)
            }
        })
    }

    private fun forceShowWaterfallInternal(
        activity: Activity,
        callback: AdManagerCallback,
        overrideAdUnitId: String? = null,
        timeoutMillis: Long = AdManageKitConfig.defaultAdTimeout.inWholeMilliseconds,
        autoReload: Boolean = AdManageKitConfig.interstitialAutoReload
    ) {
        if (isFetchingWithDialog || isDisplayingAd) { callback.onNextAction(); return }
        if (currentLoadingDialog?.dialog?.isShowing == true) { callback.onNextAction(); return }
        // Never open the loading dialog over a finishing/destroyed activity (see
        // forceShowInterstitialInternal for the failure mode)
        if (activity.isFinishing || activity.isDestroyed) { callback.onNextAction(); return }

        val purchaseProvider = BillingConfig.getPurchaseProvider()
        if (purchaseProvider.isPurchased()) { callback.onNextAction(); return }

        val currentAdUnitId = overrideAdUnitId ?: adUnitId ?: ""
        if (currentAdUnitId.isEmpty()) { callback.onNextAction(); return }
        adUnitId = currentAdUnitId

        initializeFirebase(activity)

        // Check if waterfall ad is already ready
        if (interstitialWaterfall?.isAdReady() == true) {
            showWaterfallAd(activity, callback, autoReload)
            return
        }

        isFetchingWithDialog = true
        val dialogViews = showBeautifulLoadingDialog(activity)
        var resolved = false
        var dialogDismissed = false

        fun dismissDialogOnce(onDismissed: () -> Unit) {
            Handler(Looper.getMainLooper()).post {
                isFetchingWithDialog = false
                if (!dialogDismissed) {
                    dialogDismissed = true
                    animateDialogDismissal(dialogViews, onDismissed)
                } else {
                    onDismissed()
                }
            }
        }

        val waterfall = createWaterfall(currentAdUnitId)
        interstitialWaterfall = waterfall
        isWaterfallLoading = true
        isAdLoading = true

        waterfall.load(activity, object : InterstitialAdProvider.InterstitialAdCallback {
            override fun onAdLoaded() {
                settleWaterfallLoad(waterfall, loaded = true)
                if (resolved) return
                resolved = true
                dismissDialogOnce {
                    showWaterfallAd(activity, callback, autoReload)
                }
            }

            override fun onAdFailedToLoad(error: AdKitAdError) {
                settleWaterfallLoad(waterfall, loaded = false)
                if (resolved) return
                resolved = true
                dismissDialogOnce { callback.onNextAction() }
            }
        })

        Handler(Looper.getMainLooper()).postDelayed({
            if (!resolved) {
                resolved = true
                dismissDialogOnce { callback.onNextAction() }
            }
        }, timeoutMillis)
    }

    private fun waterfallShowOrWait(
        activity: Activity,
        callback: AdManagerCallback,
        timeoutMillis: Long,
        showDialogIfLoading: Boolean,
        autoReload: Boolean
    ) {
        val purchaseProvider = BillingConfig.getPurchaseProvider()
        if (purchaseProvider.isPurchased()) { callback.onNextAction(); return }

        val currentAdUnitId = adUnitId ?: ""
        if (currentAdUnitId.isEmpty()) { callback.onNextAction(); return }

        when {
            interstitialWaterfall?.isAdReady() == true -> {
                showWaterfallAd(activity, callback, autoReload)
            }
            isWaterfallLoading -> {
                // Wait for current load with timeout
                val checkIntervalMs = 100L
                var elapsedMs = 0L
                val handler = Handler(Looper.getMainLooper())
                var dialogViews: LoadingDialogViews? = null
                if (showDialogIfLoading) {
                    dialogViews = showBeautifulLoadingDialog(activity)
                }
                val checkRunnable = object : Runnable {
                    override fun run() {
                        when {
                            interstitialWaterfall?.isAdReady() == true -> {
                                if (dialogViews != null) {
                                    animateDialogDismissal(dialogViews) {
                                        showWaterfallAd(activity, callback, autoReload)
                                    }
                                } else {
                                    showWaterfallAd(activity, callback, autoReload)
                                }
                            }
                            elapsedMs >= timeoutMillis -> {
                                if (dialogViews != null) {
                                    animateDialogDismissal(dialogViews) { callback.onNextAction() }
                                } else { callback.onNextAction() }
                            }
                            isWaterfallLoading -> {
                                elapsedMs += checkIntervalMs
                                handler.postDelayed(this, checkIntervalMs)
                            }
                            else -> {
                                if (dialogViews != null) {
                                    animateDialogDismissal(dialogViews) { callback.onNextAction() }
                                } else { callback.onNextAction() }
                            }
                        }
                    }
                }
                handler.post(checkRunnable)
            }
            else -> {
                forceShowWaterfallInternal(activity, callback, null, timeoutMillis, autoReload)
            }
        }
    }

    // =================== FIREBASE ANALYTICS TRACKING ===================

    // Counters for session-level tracking
    private var sessionAdRequests = 0
    private var sessionAdFills = 0
    private var sessionAdImpressions = 0

    /**
     * Log when an ad is requested (load initiated).
     * Use this to calculate fill rate = fills / requests
     */
    private fun logAdRequest(adUnitId: String, adType: String) {
        if (!::firebaseAnalytics.isInitialized) return

        sessionAdRequests++

        val params = Bundle().apply {
            putString(FirebaseAnalytics.Param.AD_UNIT_NAME, adUnitId)
            putString("ad_type", adType)
            putLong("session_requests", sessionAdRequests.toLong())
            putInt("pool_size", adPool.size)
        }
        firebaseAnalytics.logEvent("ad_request", params)

        // Update user property for total lifetime requests
        firebaseAnalytics.setUserProperty("total_ad_requests", sessionAdRequests.toString())
    }

    /**
     * Log when an ad is successfully loaded (fill).
     * Fill rate = fills / requests
     */
    private fun logAdFill(adUnitId: String, adType: String) {
        if (!::firebaseAnalytics.isInitialized) return

        sessionAdFills++

        val fillRate = if (sessionAdRequests > 0) {
            (sessionAdFills.toFloat() / sessionAdRequests * 100).toInt()
        } else 0

        val params = Bundle().apply {
            putString(FirebaseAnalytics.Param.AD_UNIT_NAME, adUnitId)
            putString("ad_type", adType)
            putLong("session_fills", sessionAdFills.toLong())
            putLong("session_requests", sessionAdRequests.toLong())
            putInt("fill_rate_percent", fillRate)
            putInt("pool_size", adPool.size)
        }
        firebaseAnalytics.logEvent("ad_fill", params)

        // Update user properties
        firebaseAnalytics.setUserProperty("total_ad_fills", sessionAdFills.toString())
        firebaseAnalytics.setUserProperty("ad_fill_rate", "$fillRate%")
    }

    /**
     * Log when an ad is actually shown to the user (impression).
     * Show rate = impressions / fills
     */
    private fun logAdImpression(adUnitId: String, adType: String) {
        if (!::firebaseAnalytics.isInitialized) return

        sessionAdImpressions++

        val showRate = if (sessionAdFills > 0) {
            (sessionAdImpressions.toFloat() / sessionAdFills * 100).toInt()
        } else 0

        val fillRate = if (sessionAdRequests > 0) {
            (sessionAdFills.toFloat() / sessionAdRequests * 100).toInt()
        } else 0

        val params = Bundle().apply {
            putString(FirebaseAnalytics.Param.AD_UNIT_NAME, adUnitId)
            putString("ad_type", adType)
            putLong("session_impressions", sessionAdImpressions.toLong())
            putLong("session_fills", sessionAdFills.toLong())
            putLong("session_requests", sessionAdRequests.toLong())
            putInt("show_rate_percent", showRate)
            putInt("fill_rate_percent", fillRate)
            putLong("total_ads_shown", adDisplayCount.toLong())
        }
        firebaseAnalytics.logEvent("ad_impression_detailed", params)

        // Update user properties for segmentation
        firebaseAnalytics.setUserProperty("total_ads_shown", adDisplayCount.toString())
        firebaseAnalytics.setUserProperty("ad_show_rate", "$showRate%")
    }

    /**
     * Log when an ad is not shown (skipped, no fill, timeout, etc.)
     */
    private fun logAdNotShown(adUnitId: String, reason: String) {
        if (!::firebaseAnalytics.isInitialized) return

        val params = Bundle().apply {
            putString(FirebaseAnalytics.Param.AD_UNIT_NAME, adUnitId)
            putString("reason", reason)
            putInt("pool_size", adPool.size)
            putLong("session_requests", sessionAdRequests.toLong())
            putLong("session_fills", sessionAdFills.toLong())
        }
        firebaseAnalytics.logEvent("ad_not_shown", params)
    }

    /**
     * Get current session ad statistics.
     * Useful for debugging and in-app analytics display.
     */
    fun getAdStats(): Map<String, Any> {
        val fillRate = if (sessionAdRequests > 0) {
            (sessionAdFills.toFloat() / sessionAdRequests * 100)
        } else 0f

        val showRate = if (sessionAdFills > 0) {
            (sessionAdImpressions.toFloat() / sessionAdFills * 100)
        } else 0f

        return mapOf(
            "session_requests" to sessionAdRequests,
            "session_fills" to sessionAdFills,
            "session_impressions" to sessionAdImpressions,
            "fill_rate_percent" to fillRate,
            "show_rate_percent" to showRate,
            "total_ads_shown" to adDisplayCount,
            "pool_size" to adPool.size,
            "ready_units" to getReadyAdUnits()
        )
    }

    /**
     * Reset session ad statistics.
     * Call this at the start of a new session if needed.
     */
    fun resetAdStats() {
        sessionAdRequests = 0
        sessionAdFills = 0
        sessionAdImpressions = 0
    }
}
