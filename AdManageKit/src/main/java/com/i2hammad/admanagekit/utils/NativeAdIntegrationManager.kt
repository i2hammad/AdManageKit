package com.i2hammad.admanagekit.utils

import android.app.Activity
import android.util.Log
import com.google.android.libraries.ads.mobile.sdk.common.AdValue
import com.google.android.libraries.ads.mobile.sdk.common.LoadAdError
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAd
import com.i2hammad.admanagekit.admob.AdLoadCallback
import com.i2hammad.admanagekit.admob.NativeAdManager
import com.i2hammad.admanagekit.config.AdLoadingStrategy
import com.i2hammad.admanagekit.core.BillingConfig
import com.i2hammad.admanagekit.config.AdManageKitConfig
import com.i2hammad.admanagekit.utils.AdRetryManager
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Enhanced integration manager for NativeBanner components with smart caching.
 * 
 * This manager addresses multi-screen resource sharing by:
 * - Creating screen-specific cache keys
 * - Managing ad distribution across different UI contexts
 * - Providing intelligent preloading strategies
 * - Preventing cache collisions between screens
 * 
 * @since 2.1.0
 */
object NativeAdIntegrationManager {
    
    // Screen type identifiers
    enum class ScreenType(val suffix: String) {
        SMALL("_small"),
        MEDIUM("_medium"),
        LARGE("_large"),
        GENERIC("_generic")
    }

    // Error codes
    /** Error code for cache miss when using ONLY_CACHE strategy */
    const val ERROR_CODE_CACHE_MISS = 1002

    // Ad request tracking
    private val screenAdRequests = ConcurrentHashMap<String, AtomicLong>()
    private val activeScreens = ConcurrentHashMap<String, ScreenContext>()

    // Thread-safe temporary cache for passing cached ads to callers
    // Uses ConcurrentHashMap to prevent race conditions in concurrent scenarios (e.g., RecyclerView)
    private val temporarilyCachedAds = ConcurrentHashMap<String, NativeAd>()

    /**
     * Stores a temporarily cached ad for a specific screen key.
     * Thread-safe for concurrent access from multiple screens/RecyclerView items.
     */
    private fun setTemporaryCachedAd(screenKey: String, ad: NativeAd) {
        temporarilyCachedAds[screenKey] = ad
        logDebug("Stored temporarily cached ad for $screenKey")
    }

    /**
     * Retrieves and clears a temporarily cached ad if available.
     * This is used when the integration manager finds a cached ad and needs to pass it to the caller.
     * Thread-safe: Uses ConcurrentHashMap.remove() which is atomic.
     */
    fun getAndClearTemporaryCachedAd(screenKey: String): NativeAd? {
        val ad = temporarilyCachedAds.remove(screenKey)
        if (ad != null) {
            logDebug("Retrieved temporarily cached ad for $screenKey")
        }
        return ad
    }

    /**
     * Clears all temporarily cached ads.
     * Useful for cleanup on low memory or activity destruction.
     */
    fun clearAllTemporaryCachedAds() {
        val count = temporarilyCachedAds.size
        temporarilyCachedAds.clear()
        logDebug("Cleared $count temporarily cached ads")
    }
    
    /**
     * Context information for each screen using native ads.
     */
    private data class ScreenContext(
        val screenType: ScreenType,
        val adUnitId: String,
        val lastRequestTime: Long = System.currentTimeMillis(),
        var requestCount: Long = 0
    )
    
    /**
     * Enhanced ad loading with screen-aware caching and retry support.
     *
     * @param activity The activity context
     * @param baseAdUnitId The base ad unit ID (without screen suffix)
     * @param screenType The screen type requesting the ad
     * @param useCachedAd Whether to use cached ads (used for HYBRID strategy)
     * @param loadingStrategy Optional strategy override. If null, uses AdManageKitConfig.nativeLoadingStrategy
     * @param callback Ad loading callback
     * @param loadNewAd Function to load a new ad if cache miss
     * @param retryAttempt Current retry attempt (0-based, internal use)
     */
    fun loadNativeAdWithCaching(
        activity: Activity,
        baseAdUnitId: String,
        screenType: ScreenType,
        useCachedAd: Boolean = true,
        loadingStrategy: AdLoadingStrategy? = null,
        callback: AdLoadCallback?,
        retryAttempt: Int = 0,
        loadNewAd: (String, AdLoadCallback?) -> Unit
    ) {
        val screenKey = "${activity.javaClass.simpleName}_${screenType.name}"
        val enhancedAdUnitId = createScreenSpecificAdUnitId(baseAdUnitId, screenType, screenKey)
        
        // Track screen usage
        trackScreenUsage(screenKey, baseAdUnitId, screenType)

        // Determine behavior based on loading strategy (use override if provided, otherwise use global config)
        val effectiveStrategy = loadingStrategy ?: AdManageKitConfig.nativeLoadingStrategy
        logDebug("Loading ad for screen: $screenKey, adUnit: $enhancedAdUnitId, strategy: $effectiveStrategy, useCachedAd: $useCachedAd")

        when (effectiveStrategy) {
            AdLoadingStrategy.ON_DEMAND -> {
                // Always load fresh ad, skip cache check
                logDebug("ON_DEMAND strategy: loading fresh ad for $screenKey")
                val enhancedCallback = createEnhancedCallbackWithRetry(
                    activity, baseAdUnitId, screenType, enhancedAdUnitId, screenKey,
                    callback, loadNewAd, retryAttempt, loadingStrategy
                )
                loadNewAd(enhancedAdUnitId, enhancedCallback)
            }

            AdLoadingStrategy.ONLY_CACHE -> {
                // Only show if cached, fail immediately if not (no network call)
                // Ideal for smooth UX where showing nothing is better than waiting
                if (NativeAdManager.enableCachingNativeAds) {
                    val cachedAd = tryGetCachedAd(enhancedAdUnitId, baseAdUnitId, screenType)

                    if (cachedAd != null) {
                        logDebug("ONLY_CACHE strategy: cache hit for $screenKey, serving cached ad")
                        setTemporaryCachedAd(screenKey, cachedAd)
                        callback?.onAdLoaded()
                        return
                    }
                }

                // No cached ad - fail immediately (no network call)
                logDebug("ONLY_CACHE strategy: cache miss for $screenKey, failing immediately (no network)")
                callback?.onFailedToLoad(
                    LoadAdError(
                        LoadAdError.ErrorCode.INTERNAL_ERROR,
                        "No cached ad available (ONLY_CACHE strategy)",
                        null
                    )
                )
            }

            AdLoadingStrategy.HYBRID -> {
                // Try cache first, load fresh if not available
                // A strategy passed by the caller means cache-first even without the older
                // useCachedAd flag. Retries always go to the network.
                val cacheFirst = useCachedAd || loadingStrategy == AdLoadingStrategy.HYBRID
                if (retryAttempt == 0 && cacheFirst && NativeAdManager.enableCachingNativeAds) {
                    val cachedAd = tryGetCachedAd(enhancedAdUnitId, baseAdUnitId, screenType)

                    if (cachedAd != null) {
                        logDebug("HYBRID strategy: cache hit for $screenKey, serving cached ad")
                        setTemporaryCachedAd(screenKey, cachedAd)
                        callback?.onAdLoaded()
                        return // Let the caller handle displaying the cached ad
                    } else {
                        logDebug("HYBRID strategy: cache miss for $screenKey, loading new ad")
                    }
                }

                // Load new ad with enhanced callback that includes retry logic
                val enhancedCallback = createEnhancedCallbackWithRetry(
                    activity, baseAdUnitId, screenType, enhancedAdUnitId, screenKey,
                    callback, loadNewAd, retryAttempt, loadingStrategy
                )
                loadNewAd(enhancedAdUnitId, enhancedCallback)
            }

            AdLoadingStrategy.FRESH_WITH_CACHE_FALLBACK -> {
                // Load fresh ad first, fall back to cache if loading fails
                // Ideal for RecyclerView scenarios
                logDebug("FRESH_WITH_CACHE_FALLBACK strategy: loading fresh ad for $screenKey")
                val freshWithFallbackCallback = createFreshWithCacheFallbackCallback(
                    activity, baseAdUnitId, screenType, enhancedAdUnitId, screenKey,
                    callback, loadNewAd, retryAttempt, loadingStrategy
                )
                loadNewAd(enhancedAdUnitId, freshWithFallbackCallback)
            }
        }
    }
    
    /**
     * Creates screen-specific ad unit ID to prevent cache collisions.
     */
    private fun createScreenSpecificAdUnitId(
        baseAdUnitId: String, 
        screenType: ScreenType, 
        screenKey: String
    ): String {
        // For production ad units, use base ID directly
        // For caching, we'll use a composite key that includes screen context
        return when {
            // Test ad units - keep as is
            baseAdUnitId.contains("ca-app-pub-3940256099942544") -> baseAdUnitId
            
            // Production ad units - create screen-aware cache key but use original for AdMob
            else -> baseAdUnitId // We'll handle screen differentiation in cache key
        }
    }
    
    /**
     * Tries to get a cached ad with fallback strategies.
     */
    private fun tryGetCachedAd(
        enhancedAdUnitId: String, 
        baseAdUnitId: String, 
        screenType: ScreenType
    ): NativeAd? {
        // Strategy 1: Try screen-specific cache first
        val screenSpecificKey = "${baseAdUnitId}${screenType.suffix}"
        var cachedAd = NativeAdManager.getCachedNativeAd(screenSpecificKey)
        
        if (cachedAd != null) {
            logDebug("Found screen-specific cached ad for $screenSpecificKey")
            return cachedAd
        }
        
        // Strategy 2: Try base ad unit cache (shared across screens)
        cachedAd = NativeAdManager.getCachedNativeAd(baseAdUnitId)
        
        if (cachedAd != null) {
            logDebug("Found shared cached ad for $baseAdUnitId")
            return cachedAd
        }
        
        // Strategy 3: Try generic cache for same screen type
        val genericKey = "generic${screenType.suffix}"
        cachedAd = NativeAdManager.getCachedNativeAd(genericKey)
        
        if (cachedAd != null) {
            logDebug("Found generic cached ad for screen type ${screenType.name}")
            return cachedAd
        }
        
        return null
    }
    
    /**
     * Creates enhanced callback that handles caching with screen awareness.
     */
    private fun createEnhancedCallback(
        enhancedAdUnitId: String,
        screenKey: String,
        originalCallback: AdLoadCallback?
    ): AdLoadCallback {
        return object : AdLoadCallback() {
            override fun onAdLoaded() {
                logDebug("Ad loaded successfully for $screenKey")
                originalCallback?.onAdLoaded()
            }
            
            override fun onFailedToLoad(error: LoadAdError?) {
                logDebug("Ad failed to load for $screenKey: ${error?.message}")
                originalCallback?.onFailedToLoad(error)
            }
            
            override fun onAdClicked() {
                logDebug("Ad clicked for $screenKey")
                originalCallback?.onAdClicked()
            }
            
            override fun onAdClosed() {
                originalCallback?.onAdClosed()
            }
            
            override fun onAdImpression() {
                logDebug("Ad impression for $screenKey")
                originalCallback?.onAdImpression()
            }
            
            override fun onAdOpened() {
                originalCallback?.onAdOpened()
            }
            
            override fun onPaidEvent(adValue: AdValue) {
                logDebug("Paid event for $screenKey: ${adValue.valueMicros}")
                originalCallback?.onPaidEvent(adValue)
            }
        }
    }
    
    /**
     * Creates enhanced callback that handles caching with screen awareness and retry logic.
     */
    private fun createEnhancedCallbackWithRetry(
        activity: Activity,
        baseAdUnitId: String,
        screenType: ScreenType,
        enhancedAdUnitId: String,
        screenKey: String,
        originalCallback: AdLoadCallback?,
        loadNewAd: (String, AdLoadCallback?) -> Unit,
        retryAttempt: Int,
        loadingStrategy: AdLoadingStrategy?
    ): AdLoadCallback {
        return object : AdLoadCallback() {
            override fun onAdLoaded() {
                // Cancel any pending retry for this ad unit
                AdRetryManager.getInstance().cancelRetry(enhancedAdUnitId)
                
                logDebug("Ad loaded successfully for $screenKey (attempt ${retryAttempt + 1})")
                originalCallback?.onAdLoaded()
            }
            
            override fun onFailedToLoad(error: LoadAdError?) {
                logDebug("Ad failed to load for $screenKey (attempt ${retryAttempt + 1}): ${error?.message}")

                // NOTE: Do NOT consume a cached ad as fallback here. This callback fires
                // asynchronously, after the caller's single synchronous read of the temporary
                // cache, so a cached ad taken at this point could never be displayed and
                // would leak. The views already perform their own cache fallback (with
                // display) in their AdListener before propagating the failure here.

                // Check if we should retry (only for network errors, not for no fill or invalid requests)
                val isRetryableError = when (error) {
                    is LoadAdError -> {
                        // Retry for network errors and internal errors, but not for no fill or invalid requests
                        error.code == LoadAdError.ErrorCode.INTERNAL_ERROR || error.code == LoadAdError.ErrorCode.NETWORK_ERROR
                    }
                    else -> false
                }

                // Mirror AdRetryManager's gating: if retries are disabled or attempts are
                // exhausted, scheduleRetry() silently no-ops and the failure would be swallowed.
                val shouldRetry = isRetryableError &&
                        AdManageKitConfig.autoRetryFailedAds &&
                        !BillingConfig.getPurchaseProvider().isPurchased() &&
                        retryAttempt < AdManageKitConfig.maxRetryAttempts

                if (shouldRetry) {
                    // Schedule retry using AdRetryManager
                    AdRetryManager.getInstance().scheduleRetry(
                        adUnitId = enhancedAdUnitId,
                        attempt = retryAttempt,
                        // See the FRESH_WITH_CACHE_FALLBACK callback: a dropped retry must still answer
                        onDropped = { originalCallback?.onFailedToLoad(error) }
                    ) {
                        // Recursive call with incremented retry attempt
                        loadNativeAdWithCaching(
                            activity = activity,
                            baseAdUnitId = baseAdUnitId,
                            screenType = screenType,
                            useCachedAd = false, // Don't use cache on retry
                            loadingStrategy = loadingStrategy, // Pass through the strategy override
                            callback = originalCallback,
                            retryAttempt = retryAttempt + 1,
                            loadNewAd = loadNewAd
                        )
                    }
                } else {
                    // No retry - pass the error to original callback
                    originalCallback?.onFailedToLoad(error)
                }
            }
            
            override fun onAdClicked() {
                logDebug("Ad clicked for $screenKey")
                originalCallback?.onAdClicked()
            }
            
            override fun onAdClosed() {
                originalCallback?.onAdClosed()
            }
            
            override fun onAdImpression() {
                logDebug("Ad impression for $screenKey")
                originalCallback?.onAdImpression()
            }
            
            override fun onAdOpened() {
                originalCallback?.onAdOpened()
            }
            
            override fun onPaidEvent(adValue: AdValue) {
                logDebug("Paid event for $screenKey: ${adValue.valueMicros}")
                originalCallback?.onPaidEvent(adValue)
            }
        }
    }

    /**
     * Creates callback for FRESH_WITH_CACHE_FALLBACK strategy.
     * - Tries to load fresh ad first
     * - On success: caches the ad and notifies callback
     * - On failure: falls back to cached ad if available
     *
     * Ideal for RecyclerView scenarios where ads may be requested multiple times.
     */
    private fun createFreshWithCacheFallbackCallback(
        activity: Activity,
        baseAdUnitId: String,
        screenType: ScreenType,
        enhancedAdUnitId: String,
        screenKey: String,
        originalCallback: AdLoadCallback?,
        loadNewAd: (String, AdLoadCallback?) -> Unit,
        retryAttempt: Int,
        loadingStrategy: AdLoadingStrategy?
    ): AdLoadCallback {
        return object : AdLoadCallback() {
            override fun onAdLoaded() {
                // Cancel any pending retry for this ad unit
                AdRetryManager.getInstance().cancelRetry(enhancedAdUnitId)

                logDebug("FRESH_WITH_CACHE_FALLBACK: Ad loaded successfully for $screenKey (attempt ${retryAttempt + 1})")

                // The caller (NativeTemplateView, NativeBanner views) handles caching the ad
                // when FRESH_WITH_CACHE_FALLBACK strategy is used - see forNativeAd callback
                originalCallback?.onAdLoaded()
            }

            override fun onFailedToLoad(error: LoadAdError?) {
                logDebug("FRESH_WITH_CACHE_FALLBACK: Fresh load failed for $screenKey (attempt ${retryAttempt + 1}): ${error?.message}")

                // NOTE: Do NOT consume a cached ad into the temporary cache here. This
                // callback fires asynchronously, after the caller's single synchronous read
                // of the temporary cache, so the ad would never be picked up and would leak.
                // The views already perform the cache fallback (with display) in their
                // AdListener before propagating the failure here.

                // Check if we should retry (only for network errors, not for no fill or invalid requests)
                val isRetryableError = when (error) {
                    is LoadAdError -> {
                        // Retry for network errors and internal errors
                        error.code == LoadAdError.ErrorCode.INTERNAL_ERROR || error.code == LoadAdError.ErrorCode.NETWORK_ERROR
                    }
                    else -> false
                }

                // Mirror AdRetryManager's gating: if retries are disabled or attempts are
                // exhausted, scheduleRetry() silently no-ops and the failure would be swallowed.
                val shouldRetry = isRetryableError &&
                        AdManageKitConfig.autoRetryFailedAds &&
                        !BillingConfig.getPurchaseProvider().isPurchased() &&
                        retryAttempt < AdManageKitConfig.maxRetryAttempts

                if (shouldRetry) {
                    // Retries are keyed by ad unit id globally, and enhancedAdUnitId is just
                    // the base id - so two views sharing one ad unit (e.g. a SMALL and a
                    // MEDIUM native on the same screen) collide, and the second schedule
                    // evicts the first. onDropped propagates the original failure in that
                    // case; without it the evicted view never hears back and holds its
                    // shimmer forever.
                    AdRetryManager.getInstance().scheduleRetry(
                        adUnitId = enhancedAdUnitId,
                        attempt = retryAttempt,
                        onDropped = { originalCallback?.onFailedToLoad(error) }
                    ) {
                        loadNativeAdWithCaching(
                            activity = activity,
                            baseAdUnitId = baseAdUnitId,
                            screenType = screenType,
                            useCachedAd = false,
                            loadingStrategy = loadingStrategy,
                            callback = originalCallback,
                            retryAttempt = retryAttempt + 1,
                            loadNewAd = loadNewAd
                        )
                    }
                } else {
                    // No retry, no cache - pass error to callback
                    originalCallback?.onFailedToLoad(error)
                }
            }

            override fun onAdClicked() {
                logDebug("Ad clicked for $screenKey")
                originalCallback?.onAdClicked()
            }

            override fun onAdClosed() {
                originalCallback?.onAdClosed()
            }

            override fun onAdImpression() {
                logDebug("Ad impression for $screenKey")
                originalCallback?.onAdImpression()
            }

            override fun onAdOpened() {
                originalCallback?.onAdOpened()
            }

            override fun onPaidEvent(adValue: AdValue) {
                logDebug("Paid event for $screenKey: ${adValue.valueMicros}")
                originalCallback?.onPaidEvent(adValue)
            }
        }
    }

    /**
     * Caches a native ad with screen-aware strategy.
     *
     * NOTE: Only use this for PRELOADING ads that will be displayed later.
     * Do NOT cache ads that are being displayed immediately - they should be consumed, not cached.
     * Ads expire after 1 hour, so caching displayed ads wastes memory and causes stale references.
     *
     * @since 2.1.0
     * @suppress This is an advanced API for custom preloading scenarios.
     */
    @Suppress("unused")
    fun cacheNativeAdWithScreenContext(
        baseAdUnitId: String,
        screenType: ScreenType,
        screenKey: String,
        nativeAd: NativeAd
    ) {
        if (!NativeAdManager.enableCachingNativeAds || !AdManageKitConfig.enableSmartPreloading) return

        // Cache with screen-specific key ONLY (not both keys to avoid duplicate references)
        // This prevents the same ad from appearing in multiple cache entries
        val screenSpecificKey = "${baseAdUnitId}${screenType.suffix}"
        NativeAdManager.setCachedNativeAd(screenSpecificKey, nativeAd)

        logDebug("Cached ad for screen $screenKey with key: $screenSpecificKey")
    }
    
    /**
     * Tracks screen usage patterns for optimization.
     */
    private fun trackScreenUsage(screenKey: String, baseAdUnitId: String, screenType: ScreenType) {
        val requestCount = screenAdRequests.getOrPut(screenKey) { AtomicLong(0) }
        val count = requestCount.incrementAndGet()
        
        activeScreens[screenKey] = ScreenContext(screenType, baseAdUnitId, requestCount = count)
        
        logDebug("Screen usage: $screenKey has requested $count ads")
    }
    
    /**
     * Preloads ads for active screens based on usage patterns.
     * Requires enableSmartPreloading = true in AdManageKitConfig.
     *
     * @suppress This is an advanced API for smart preloading scenarios.
     */
    @Suppress("unused")
    fun preloadAdsForActiveScreens(onComplete: ((Int, Int) -> Unit)? = null) {
        if (!NativeAdManager.enableCachingNativeAds || !AdManageKitConfig.enableSmartPreloading) {
            onComplete?.invoke(0, 0)
            return
        }
        
        val activeScreensList = activeScreens.values.toList()
        val totalScreens = activeScreensList.size
        var preloadedScreens = 0
        
        logDebug("Starting preload for $totalScreens active screens")
        
        val adUnitsToWarm = mutableMapOf<String, Int>()
        
        activeScreensList.forEach { screenContext ->
            val screenSpecificKey = "${screenContext.adUnitId}${screenContext.screenType.suffix}"
            val currentCacheSize = NativeAdManager.getCacheSize(screenSpecificKey)
            
            // Determine preload count based on usage frequency and configuration
            val recommendedCacheSize = when {
                screenContext.requestCount > 10 -> minOf(3, AdManageKitConfig.maxCachedAdsPerUnit) // High usage
                screenContext.requestCount > 5 -> minOf(2, AdManageKitConfig.maxCachedAdsPerUnit)  // Medium usage
                else -> 1 // Low usage
            }
            
            val neededAds = maxOf(0, recommendedCacheSize - currentCacheSize)
            if (neededAds > 0) {
                adUnitsToWarm[screenSpecificKey] = neededAds
            }
            
            preloadedScreens++
        }
        
        if (adUnitsToWarm.isNotEmpty()) {
            logDebug("Warming cache for ${adUnitsToWarm.size} ad units")
            NativeAdManager.warmCache(adUnitsToWarm) { warmed, total ->
                logDebug("Cache preload completed: $warmed/$total units warmed")
                onComplete?.invoke(preloadedScreens, totalScreens)
            }
        } else {
            logDebug("No cache warming needed - all screens have sufficient ads")
            onComplete?.invoke(preloadedScreens, totalScreens)
        }
    }
    
    /**
     * Gets usage statistics for all active screens.
     */
    fun getScreenUsageStats(): Map<String, Map<String, Any>> {
        val stats = mutableMapOf<String, Map<String, Any>>()
        
        activeScreens.forEach { (screenKey, context) ->
            val screenSpecificKey = "${context.adUnitId}${context.screenType.suffix}"
            val cacheSize = NativeAdManager.getCacheSize(screenSpecificKey)
            val sharedCacheSize = NativeAdManager.getCacheSize(context.adUnitId)
            
            stats[screenKey] = mapOf(
                "screen_type" to context.screenType.name,
                "ad_unit_id" to context.adUnitId,
                "request_count" to context.requestCount,
                "dedicated_cache_size" to cacheSize,
                "shared_cache_size" to sharedCacheSize,
                "last_request_time" to context.lastRequestTime
            )
        }
        
        return stats
    }
    
    /**
     * Clears screen usage tracking and caches for a specific screen.
     *
     * @suppress This is an advanced API for cache management.
     */
    @Suppress("unused")
    fun clearScreenCache(screenKey: String) {
        activeScreens[screenKey]?.let { context ->
            val screenSpecificKey = "${context.adUnitId}${context.screenType.suffix}"
            NativeAdManager.clearCachedAd(screenSpecificKey)
            
            activeScreens.remove(screenKey)
            screenAdRequests.remove(screenKey)
            
            logDebug("Cleared cache and tracking for screen: $screenKey")
        }
    }
    
    /**
     * Optimizes cache distribution across screens based on usage patterns.
     * Redistributes cache capacity from low-usage to high-usage screens.
     *
     * @suppress This is an advanced API for cache optimization.
     */
    @Suppress("unused")
    fun optimizeCacheDistribution() {
        val stats = getScreenUsageStats()
        logDebug("Cache optimization: analyzing ${stats.size} active screens")
        
        stats.forEach { (screenKey, screenStats) ->
            val requestCount = screenStats["request_count"] as Long
            val cacheSize = screenStats["dedicated_cache_size"] as Int
            
            // Adjust cache size based on usage patterns
            when {
                requestCount > 20 && cacheSize < 3 -> {
                    logDebug("High usage screen $screenKey needs more cache (current: $cacheSize)")
                    // Could trigger preloading here
                }
                requestCount < 2 && cacheSize > 1 -> {
                    logDebug("Low usage screen $screenKey could use less cache (current: $cacheSize)")
                    // Could clear some cache here
                }
            }
        }
    }
    
    private fun logDebug(message: String) {
        AdDebugUtils.logDebug("NativeAdIntegration", message)
    }
}