package com.i2hammad.admanagekit.admob;

import android.app.Activity
import android.app.Application
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.view.animation.AnimationUtils
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.google.android.libraries.ads.mobile.sdk.appopen.AppOpenAd
import com.google.android.libraries.ads.mobile.sdk.appopen.AppOpenAdEventCallback
import com.google.android.libraries.ads.mobile.sdk.common.AdRequest
import com.google.android.libraries.ads.mobile.sdk.common.AdValue
import com.google.android.libraries.ads.mobile.sdk.common.FullScreenContentError
import com.google.android.libraries.ads.mobile.sdk.common.LoadAdError
// Aliased to avoid colliding with this package's own project-local AdLoadCallback
// abstract class (see AdLoadCallback.kt), which is used throughout this file for the
// SDK-agnostic public/internal callback surface (pendingFetchCallback, fetchAd(...), etc).
import com.google.android.libraries.ads.mobile.sdk.common.AdLoadCallback as GmaAdLoadCallback
import com.google.firebase.analytics.FirebaseAnalytics
import com.i2hammad.admanagekit.R
import com.i2hammad.admanagekit.core.BillingConfig
import com.i2hammad.admanagekit.core.ad.AdKitAdError
import com.i2hammad.admanagekit.core.ad.AdKitAdValue
import com.i2hammad.admanagekit.core.ad.AdProvider
import com.i2hammad.admanagekit.core.ad.AdProviderConfig
import com.i2hammad.admanagekit.core.ad.AdUnitMapping
import com.i2hammad.admanagekit.core.ad.AppOpenAdProvider
import com.i2hammad.admanagekit.config.AdManageKitConfig
import com.i2hammad.admanagekit.config.AdLoadingStrategy
import com.i2hammad.admanagekit.utils.AdDebugUtils
import com.i2hammad.admanagekit.utils.AdRetryManager
import com.i2hammad.admanagekit.utils.LoadRetrier
import com.i2hammad.admanagekit.waterfall.AppOpenWaterfall
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

//import com.i2hammad.admanagekit.billing.AppPurchase

/**
 * Prefetches App Open Ads.
 */
class AppOpenManager(private val myApplication: Application, private var adUnitId: String) :
    Application.ActivityLifecycleCallbacks, DefaultLifecycleObserver {

    private var currentActivity: Activity? = null
    @Volatile
    private var appOpenAd: AppOpenAd? = null
    @Volatile
    private var adLoadTime: Long = 0L  // Track when ad was loaded for freshness check

    private val excludedActivities: MutableSet<Class<*>> = HashSet()
    private val excludedActivityNames: MutableSet<String> = HashSet() // Cache for performance

    // Fragment-based and tag-based exclusions for single-activity apps
    private val excludedFragmentTags: MutableSet<String> = HashSet()
    private val excludedScreenTags: MutableSet<String> = HashSet()
    @Volatile
    private var currentScreenTag: String? = null
    private var fragmentTagProvider: (() -> String?)? = null

    private val skipNextAd = AtomicBoolean(false)
    private val isLoading = AtomicBoolean(false)  // Prevents concurrent ad requests
    private val firebaseAnalytics: FirebaseAnalytics = FirebaseAnalytics.getInstance(myApplication)

    // Track foreground/background state
    private val isAppInForeground = AtomicBoolean(false)
    // Track if app has been backgrounded at least once (to distinguish cold start from resume)
    private val hasBeenBackgrounded = AtomicBoolean(false)

    // Track if ad was loaded while app was in background - needs to show when coming back
    private val pendingAdToShow = AtomicBoolean(false)
    private var pendingAdCallback: AdManagerCallback? = null

    // Reusable handler for timeouts
    private val timeoutHandler = Handler(Looper.getMainLooper())
    private val pendingTimeouts = mutableSetOf<Runnable>()

    // Performance metrics
    @Volatile
    private var lastLoadStartTime = 0L
    private val loadTimes = mutableListOf<Long>()

    // Waterfall support
    private var appOpenWaterfall: AppOpenWaterfall? = null
    private val waterfallRetrier = LoadRetrier()
    private val useWaterfall: Boolean
        get() = AdProviderConfig.getAppOpenChain().isNotEmpty()


    init {
        myApplication.registerActivityLifecycleCallbacks(this)
        ProcessLifecycleOwner.get().lifecycle.addObserver(this)

        // Clear cache on startup
        excludedActivityNames.clear()
    }

    companion object {
        private const val LOG_TAG = "AppOpenManager"

        /** Re-check cadence while waiting for MobileAds.initialize() to complete. */
        private const val INIT_CHECK_INTERVAL_MS = 250L

        // Thread-safe static state
        private val isShowingAd = AtomicBoolean(false)
        private val isShownAd = AtomicBoolean(false)

        @JvmStatic
        fun isShowingAd(): Boolean = isShowingAd.get()

        @JvmStatic
        fun isShownAd(): Boolean = isShownAd.get()

        // Maintain backward compatibility with old static API
        @JvmStatic
        @Deprecated("Use instance methods instead", ReplaceWith("instance.isShowingAd.get()"))
        var isShowingAdLegacy: Boolean
            get() = isShowingAd.get()
            set(value) { isShowingAd.set(value) }

        @JvmStatic
        @Deprecated("Use instance methods instead", ReplaceWith("instance.isShownAd.get()"))
        var isShownAdLegacy: Boolean
            get() = isShownAd.get()
            set(value) { isShownAd.set(value) }
    }

    /**
     * Data class to hold dialog view references
     */
    private data class WelcomeBackDialogViews(
        val dialog: Dialog,
        val overlay: View,
        val contentCard: View
    )

    /**
     * Currently showing dialog (kept to dismiss after ad)
     */
    private var currentWelcomeDialog: WelcomeBackDialogViews? = null

    /**
     * Flag to track if we're currently fetching an ad with dialog displayed
     * Prevents duplicate dialog/fetch requests
     */
    private var isFetchingWithDialog = false

    /**
     * The callback attached to the current dialog-based fetch.
     * Updated via forceShowAdIfAvailable() so a later caller can take over
     * an already-in-progress load (e.g. onStart's showAdIfAvailable vs. splash onResume).
     */
    private var dialogFetchCallback: AdManagerCallback? = null

    /**
     * Callback attached when a background (no-callback) fetch is already in progress
     * and a caller wants to receive the result (e.g. splash fetchAd while excluded-activity
     * preload is running).
     */
    private var pendingFetchCallback: AdLoadCallback? = null
    private var pendingFetchTimeoutRunnable: Runnable? = null

    /**
     * Parks [callback] on the load that is already running. It hears back exactly once: the
     * load's result, or a timeout after [timeoutMillis]. Callers already parked stay parked.
     */
    private fun attachToInFlightFetch(callback: AdLoadCallback, timeoutMillis: Long) {
        var answered = false
        val timeout = scheduleTimeout(timeoutMillis) {
            if (!answered) {
                answered = true
                callback.onFailedToLoad(LoadAdError(LoadAdError.ErrorCode.TIMEOUT, "Ad load timed out", null))
            }
        }
        val previous = pendingFetchCallback
        pendingFetchCallback = object : AdLoadCallback() {
            override fun onAdLoaded() {
                previous?.onAdLoaded()
                if (answered) return
                answered = true
                cancelTimeout(timeout)
                callback.onAdLoaded()
            }

            override fun onFailedToLoad(error: AdKitError?) {
                previous?.onFailedToLoad(error)
                if (answered) return
                answered = true
                cancelTimeout(timeout)
                callback.onFailedToLoad(error)
            }
        }
    }

    /** Adds [callback] to the running dialog fetch, keeping any caller already waiting on it. */
    private fun attachToDialogFetch(callback: AdManagerCallback) {
        val previous = dialogFetchCallback
        dialogFetchCallback = if (previous == null) callback else object : AdManagerCallback() {
            override fun onNextAction() { previous.onNextAction(); callback.onNextAction() }
            override fun onFailedToLoad(error: AdKitError?) { previous.onFailedToLoad(error); callback.onFailedToLoad(error) }
            override fun onAdLoaded() { previous.onAdLoaded(); callback.onAdLoaded() }
            override fun onAdShowed() { previous.onAdShowed(); callback.onAdShowed() }
            override fun onAdTimedOut() { previous.onAdTimedOut(); callback.onAdTimedOut() }
        }
    }

    /** Closes a welcome dialog whose ad will not be shown. It is not cancelable by the user. */
    private fun dismissWelcomeDialogNow() {
        if (isShowingAd.get()) return // the showing ad dismisses it
        currentWelcomeDialog?.let { dismissDialogSafely(it.dialog) }
        currentWelcomeDialog = null
    }

    /**
     * Get themed context for dialog inflation.
     * Uses activity's theme if it has Material attributes (preserves app colors),
     * otherwise wraps with Material3 as fallback for non-Material themes.
     */
    private fun getThemedContextForDialog(activity: Activity): android.content.Context {
        return try {
            // Check if activity's theme has colorPrimary (Material/AppCompat attribute)
            val typedValue = android.util.TypedValue()
            val hasMaterialTheme = activity.theme.resolveAttribute(
                androidx.appcompat.R.attr.colorPrimary,
                typedValue,
                true
            )

            if (hasMaterialTheme) {
                // Activity has Material/AppCompat theme - use it directly to preserve app colors
                activity
            } else {
                // Non-Material theme - wrap with Material3 fallback
                Log.d(LOG_TAG, "Activity doesn't have Material theme, using fallback")
                ContextThemeWrapper(activity, com.google.android.material.R.style.Theme_Material3_DayNight_NoActionBar)
            }
        } catch (e: Exception) {
            // On any error, use Material3 fallback
            Log.w(LOG_TAG, "Error checking theme, using Material3 fallback: ${e.message}")
            ContextThemeWrapper(activity, com.google.android.material.R.style.Theme_Material3_DayNight_NoActionBar)
        }
    }

    /**
     * Show beautiful welcome back dialog
     */
    private fun showWelcomeBackDialog(activity: Activity): WelcomeBackDialogViews {
        // Dismiss any existing dialog first to prevent duplicates
        currentWelcomeDialog?.let { existing ->
            try {
                if (existing.dialog.isShowing) {
                    existing.dialog.dismiss()
                }
            } catch (e: Exception) {
                Log.w(LOG_TAG, "Error dismissing existing welcome dialog: ${e.message}")
            }
            currentWelcomeDialog = null
        }

        // Get themed context - use activity's theme if it has Material attributes,
        // otherwise wrap with Material3 as fallback
        val themedContext = getThemedContextForDialog(activity)

        val dialog = Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val dialogView = LayoutInflater.from(themedContext).inflate(R.layout.dialog_welcome_back_fullscreen, null)
        dialog.setContentView(dialogView)
        dialog.setCancelable(false)

        dialog.window?.apply {
            setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
            addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
            // Use modern WindowInsetsController API (replaces deprecated systemUiVisibility)
            WindowCompat.setDecorFitsSystemWindows(this, false)
            WindowCompat.getInsetsController(this, decorView).apply {
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        }

        val overlay = dialogView.findViewById<View>(R.id.overlay)
        val contentCard = dialogView.findViewById<View>(R.id.contentCard)

        // Apply dialog customizations
        applyDialogCustomizations(dialogView, overlay, contentCard)

        // Set app icon if configured
        if (AdManageKitConfig.welcomeDialogAppIcon != 0) {
            val appIconImage = dialogView.findViewById<android.widget.ImageView>(R.id.appIconImage)
            appIconImage?.apply {
                setImageResource(AdManageKitConfig.welcomeDialogAppIcon)
                // Remove tint when using custom app icon
                imageTintList = null
            }
        }

        // Apply custom text if configured
        AdManageKitConfig.welcomeDialogTitle?.let { title ->
            dialogView.findViewById<android.widget.TextView>(R.id.welcomeTitle)?.text = title
        }
        AdManageKitConfig.welcomeDialogSubtitle?.let { subtitle ->
            dialogView.findViewById<android.widget.TextView>(R.id.welcomeSubtitle)?.text = subtitle
        }
        AdManageKitConfig.welcomeDialogFooter?.let { footer ->
            dialogView.findViewById<android.widget.TextView>(R.id.welcomeFooter)?.text = footer
        }

        // Animate entry with subtle fade
        contentCard.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(300)
            .setInterpolator(android.view.animation.DecelerateInterpolator())
            .start()

        dialog.show()
        val dialogViews = WelcomeBackDialogViews(dialog, overlay, contentCard)
        currentWelcomeDialog = dialogViews
        return dialogViews
    }

    /**
     * Dismiss dialog with subtle animation
     */
    private fun animateDialogDismissal(dialogViews: WelcomeBackDialogViews, onComplete: () -> Unit) {
        dialogViews.contentCard.animate()
            .alpha(0f)
            .scaleX(0.9f)
            .scaleY(0.9f)
            .setDuration(200)
            .setInterpolator(android.view.animation.AccelerateInterpolator())
            .withEndAction {
                dismissDialogSafely(dialogViews.dialog)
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
            Log.w(LOG_TAG, "Dialog dismiss failed - window not attached: ${e.message}")
        } catch (e: Exception) {
            Log.e(LOG_TAG, "Error dismissing dialog: ${e.message}")
        }
    }

    /**
     * Dismiss welcome dialog with configured delay
     * Used when app open ad is shown - dismisses dialog while ad is displayed
     */
    private fun dismissWelcomeDialogWithDelay(dialogViews: WelcomeBackDialogViews?) {
        dialogViews ?: return

        val delayMillis = AdManageKitConfig.welcomeDialogDismissDelay.inWholeMilliseconds
        Log.d(LOG_TAG, "Scheduling welcome dialog dismissal with ${delayMillis}ms delay (while ad is showing)")

        if (delayMillis <= 0) {
            // No delay - dismiss immediately
            dismissDialogSafely(dialogViews.dialog)
            currentWelcomeDialog = null
        } else {
            // Dismiss with delay - dialog visible briefly, then fades while ad shows
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                try {
                    if (dialogViews.dialog.isShowing) {
                        animateDialogDismissal(dialogViews) {
                            Log.d(LOG_TAG, "Welcome dialog dismissed (ad still showing)")
                            currentWelcomeDialog = null
                        }
                    } else {
                        currentWelcomeDialog = null
                    }
                } catch (e: Exception) {
                    Log.e(LOG_TAG, "Error dismissing welcome dialog with delay: ${e.message}")
                    currentWelcomeDialog = null
                }
            }, delayMillis)
        }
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
     * Shows the ad if one isn't already showing.
     */
    fun showAdIfAvailable() {
        // Skip if a dialog-based fetch is already in progress (e.g. forceShowAdIfAvailable
        // or showAdWithWelcomeDialog started from a splash screen).
        // Note: we do NOT skip for background preloads (isLoading without dialog) because
        // showAdIfAvailable should still be able to show a cached ad or start its own fetch.
        if (isFetchingWithDialog) {
            Log.d(LOG_TAG, "showAdIfAvailable: skipping - dialog fetch already in progress")
            return
        }
        // Check if user has purchased to remove ads
        val purchaseProvider = BillingConfig.getPurchaseProvider()
        if (purchaseProvider.isPurchased()) {
            Log.d(LOG_TAG, "User has purchased, skipping app open ad.")
            return
        }

        // Late-initialization guard: don't defer the show itself (a full-screen ad
        // popping up seconds after the foreground event is bad UX) — skip it and
        // warm the cache for the next opportunity instead. fetchAd() parks the
        // prefetch until MobileAds is ready.
        if (!isMobileAdsReady()) {
            Log.d(LOG_TAG, "showAdIfAvailable: MobileAds not initialized, skipping show and prefetching once ready")
            fetchAd()
            return
        }

        if (useWaterfall) {
            if (AdManager.getInstance().isAdOrDialogShowing()) return
            val currentActivity = getCurrentActivity()
            if (currentActivity != null && isActivityExcluded(currentActivity::class.java)) {
                fetchViaWaterfall()
                return
            }
            if (currentActivity != null && !isShowingAd.get() && !skipNextAd.get()) {
                val strategy = AdManageKitConfig.appOpenLoadingStrategy
                // A cached waterfall ad is usable only while fresh (appOpenAdFreshnessThreshold)
                val useCachedAd = appOpenWaterfall?.isAdReady() == true && isCachedAdFresh()
                if (useCachedAd) {
                    showWaterfallCachedAd(currentActivity)
                } else {
                    // Discard a stale cached ad so the fetch below replaces it
                    if (appOpenWaterfall?.isAdReady() == true) {
                        appOpenWaterfall?.destroy()
                        appOpenWaterfall = null
                        adLoadTime = 0L
                    }
                    when (strategy) {
                        AdLoadingStrategy.ONLY_CACHE -> fetchViaWaterfall()
                        else -> showWaterfallWithWelcomeDialog(currentActivity, null)
                    }
                }
            }
            skipNextAd.set(false)
            return
        }

        // Skip if interstitial ad or its loading dialog is showing
        if (AdManager.getInstance().isAdOrDialogShowing()) {
            Log.d(LOG_TAG, "Skipping app open ad: interstitial ad or loading dialog is showing")
            return
        }

        val currentActivity = getCurrentActivity()
        if (currentActivity != null && isActivityExcluded(currentActivity::class.java)) {
            Log.d(LOG_TAG, "Ad display is skipped for this activity.")
            // Prefetch in background for HYBRID/ONLY_CACHE strategies
            if (AdManageKitConfig.appOpenLoadingStrategy != AdLoadingStrategy.ON_DEMAND) {
                fetchAd()
            }
            return
        }

        // Handle based on loading strategy
        val strategy = AdManageKitConfig.appOpenLoadingStrategy
        Log.d(LOG_TAG, "showAdIfAvailable with strategy: $strategy")

        when (strategy) {
            AdLoadingStrategy.ON_DEMAND -> {
                // Always fetch fresh ad, but use cached if still fresh (avoid waste)
                if (currentActivity != null && !isShowingAd.get() && !skipNextAd.get()) {
                    if (isCachedAdFresh()) {
                        // Use fresh cached ad
                        val adAgeSeconds = getCachedAdAgeMs() / 1000
                        Log.d(LOG_TAG, "ON_DEMAND: Using fresh cached ad (age: ${adAgeSeconds}s)")
                        showCachedAd(currentActivity)
                    } else {
                        // Fetch fresh ad with dialog
                        val adAgeSeconds = if (adLoadTime > 0) getCachedAdAgeMs() / 1000 else -1
                        Log.d(LOG_TAG, "ON_DEMAND: Cached ad stale (age: ${adAgeSeconds}s), fetching fresh.")
                        appOpenAd = null
                        adLoadTime = 0L
                        showAdWithWelcomeDialog(currentActivity, null)
                    }
                } else {
                    Log.d(LOG_TAG, "ON_DEMAND: Cannot show ad.")
                }
            }

            AdLoadingStrategy.ONLY_CACHE -> {
                // Only show if a fresh cached ad is available, never fetch with dialog
                if (!isShowingAd.get() && isCachedAdFresh() && !skipNextAd.get() && currentActivity != null) {
                    Log.d(LOG_TAG, "ONLY_CACHE: Showing cached ad.")
                    showCachedAd(currentActivity)
                } else {
                    // Discard a stale cached ad (past appOpenAdFreshnessThreshold)
                    // so the prefetch below replaces it
                    if (isAdAvailable() && !isCachedAdFresh()) {
                        appOpenAd = null
                        adLoadTime = 0L
                    }
                    Log.d(LOG_TAG, "ONLY_CACHE: No fresh cached ad, skipping.")
                    // Prefetch for next time
                    fetchAd()
                }
            }

            AdLoadingStrategy.HYBRID, AdLoadingStrategy.FRESH_WITH_CACHE_FALLBACK -> {
                // Use cached only while fresh (appOpenAdFreshnessThreshold);
                // otherwise fetch with dialog
                val useCachedAd = isCachedAdFresh()
                if (!isShowingAd.get() && useCachedAd && !skipNextAd.get()) {
                    if (currentActivity == null) {
                        Log.e(LOG_TAG, "HYBRID: Cannot show ad - activity is null")
                        return
                    }
                    Log.d(LOG_TAG, "HYBRID: Showing cached ad.")
                    showCachedAd(currentActivity)
                } else if (!useCachedAd && currentActivity != null && !skipNextAd.get() && !isShowingAd.get()) {
                    // Drop a stale cached ad so the dialog fetch loads a
                    // fresh one instead of re-showing the old ad
                    if (isAdAvailable()) {
                        appOpenAd = null
                        adLoadTime = 0L
                    }
                    Log.d(LOG_TAG, "HYBRID: No fresh cached ad, showing welcome dialog.")
                    showAdWithWelcomeDialog(currentActivity, null)
                } else {
                    Log.d(LOG_TAG, "HYBRID: Cannot show ad.")
                    fetchAd()
                }
            }
        }

        skipNextAd.set(false)
    }

    /**
     * Show the cached ad with welcome dialog.
     */
    private fun showCachedAd(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed) {
            Log.d(LOG_TAG, "Cannot show cached ad: activity not valid")
            return
        }

        AdDebugUtils.logEvent(adUnitId, "showCachedAd", "Showing cached app open ad", true)
        // Claim the showing slot immediately to close the double-show window during the dialog delay
        isShowingAd.set(true)
        // Show welcome dialog first, then show ad on top
        val dialogViews = showWelcomeBackDialog(activity)
        currentWelcomeDialog = dialogViews

        // Brief delay to let dialog appear before showing ad
        Handler(Looper.getMainLooper()).postDelayed({
            if (activity.isFinishing || activity.isDestroyed) {
                isShowingAd.set(false)
                animateDialogDismissal(dialogViews) {
                    currentWelcomeDialog = null
                }
                return@postDelayed
            }

            val eventCallback = createAdEventCallback("regular", null)

            appOpenAd?.apply {
                adEventCallback = eventCallback
                show(activity)
            } ?: run {
                isShowingAd.set(false)
                Log.e(LOG_TAG, "showCachedAd: appOpenAd became null")
                animateDialogDismissal(dialogViews) {
                    currentWelcomeDialog = null
                }
            }
        }, 500)
    }

    /**
     * Show ad with welcome back dialog
     */
    private fun showAdWithWelcomeDialog(activity: Activity, callback: AdManagerCallback?) {
        // Check if ad is already being displayed - most important check
        if (isShowingAd.get()) {
            Log.d(LOG_TAG, "Skipping showAdWithWelcomeDialog: ad already showing")
            callback?.onNextAction()
            return
        }

        // Skip if interstitial ad or its loading dialog is showing
        if (AdManager.getInstance().isAdOrDialogShowing()) {
            Log.d(LOG_TAG, "Skipping showAdWithWelcomeDialog: interstitial ad or loading dialog is showing")
            callback?.onNextAction()
            return
        }

        // Check if a dialog is already displayed (use actual dialog state, not flag)
        // This is more reliable as it checks the actual UI state
        val dialogShowing = try {
            currentWelcomeDialog?.dialog?.isShowing == true
        } catch (e: Exception) {
            false
        }

        if (dialogShowing) {
            Log.d(LOG_TAG, "Skipping showAdWithWelcomeDialog: dialog already showing")
            callback?.onNextAction()
            return
        }

        if (activity.isFinishing) {
            callback?.onNextAction()
            return
        }

        isFetchingWithDialog = true
        dialogFetchCallback = callback
        val dialogViews = showWelcomeBackDialog(activity)
        val timeoutMillis = AdManageKitConfig.appOpenAdTimeout.inWholeMilliseconds

        // Only start a new load if none is in flight; otherwise attach to the in-flight load
        val ownsLoad = isLoading.compareAndSet(false, true)

        // If attaching to an in-flight load, absorb any previously parked waiter so it
        // still gets notified alongside the dialog flow
        val previousPendingCallback = if (!ownsLoad) pendingFetchCallback else null

        var hasTimedOut = false
        val timeoutRunnable = scheduleTimeout(timeoutMillis) {
            hasTimedOut = true
            if (ownsLoad) {
                isLoading.set(false)
            } else {
                // Detach from the in-flight load we were waiting on, restoring any
                // previously parked waiter we absorbed
                pendingFetchCallback = previousPendingCallback
            }
            isFetchingWithDialog = false
            val timedOutCallback = dialogFetchCallback
            dialogFetchCallback = null
            animateDialogDismissal(dialogViews) {
                Log.e(LOG_TAG, "App open ad load timed out")
                timedOutCallback?.onAdTimedOut()
                timedOutCallback?.onNextAction()
            }
        }

        if (!ownsLoad) {
            // A background load (e.g. fetchAdWithRetry) is already in flight - wait for its
            // result instead of issuing a duplicate request for the same ad unit
            Log.d(LOG_TAG, "showAdWithWelcomeDialog: load already in flight, attaching to it")
            // Only cancel the previous waiter's timeout if we absorbed it
            if (previousPendingCallback != null) {
                pendingFetchTimeoutRunnable?.let { cancelTimeout(it) }
                pendingFetchTimeoutRunnable = null
            }
            val dialogPendingCallback = object : AdLoadCallback() {
                override fun onAdLoaded() {
                    if (hasTimedOut) return
                    cancelTimeout(timeoutRunnable)
                    isFetchingWithDialog = false
                    val loadedCallback = dialogFetchCallback
                    dialogFetchCallback = null
                    AdDebugUtils.logEvent(adUnitId, "onAdLoaded", "App open ad loaded by in-flight fetch (dialog)", true)

                    if (!isAppInForeground.get()) {
                        Log.d(LOG_TAG, "App in background, saving ad for when user returns")
                        pendingAdToShow.set(true)
                        pendingAdCallback = loadedCallback
                        animateDialogDismissal(dialogViews) {
                            currentWelcomeDialog = null
                        }
                        return
                    }

                    currentWelcomeDialog = dialogViews
                    if (!activity.isFinishing && !activity.isDestroyed) {
                        showLoadedAd(activity, loadedCallback)
                    } else {
                        Log.d(LOG_TAG, "Activity not in valid state after ad load")
                        dismissWelcomeDialogWithDelay(dialogViews)
                        currentWelcomeDialog = null
                        loadedCallback?.onNextAction()
                    }
                }

                override fun onFailedToLoad(error: AdKitError?) {
                    if (hasTimedOut) return
                    cancelTimeout(timeoutRunnable)
                    isFetchingWithDialog = false
                    val failedCallback = dialogFetchCallback
                    dialogFetchCallback = null
                    AdDebugUtils.logEvent(adUnitId, "onFailedToLoad", "In-flight app open ad fetch failed (dialog): ${error?.message}", false)
                    animateDialogDismissal(dialogViews) {
                        failedCallback?.onFailedToLoad(error)
                        failedCallback?.onNextAction()
                    }
                }
            }
            pendingFetchCallback = if (previousPendingCallback != null) {
                object : AdLoadCallback() {
                    override fun onAdLoaded() {
                        previousPendingCallback.onAdLoaded()
                        dialogPendingCallback.onAdLoaded()
                    }

                    override fun onFailedToLoad(error: AdKitError?) {
                        previousPendingCallback.onFailedToLoad(error)
                        dialogPendingCallback.onFailedToLoad(error)
                    }
                }
            } else {
                dialogPendingCallback
            }
            return
        }

        AdDebugUtils.logEvent(adUnitId, "loading", "App open ad loading with dialog", true)
        val request = getAdRequest()
        AppOpenAd.load(
            request,
            object : GmaAdLoadCallback<AppOpenAd> {
                override fun onAdLoaded(ad: AppOpenAd) {
                    Handler(Looper.getMainLooper()).post {
                        if (!hasTimedOut) {
                            cancelTimeout(timeoutRunnable)
                            isLoading.set(false)
                            isFetchingWithDialog = false
                            val loadedCallback = dialogFetchCallback
                            dialogFetchCallback = null
                            appOpenAd = ad
                            adLoadTime = System.currentTimeMillis()
                            AdDebugUtils.logEvent(adUnitId, "onAdLoaded", "App open ad loaded with dialog", true)

                            // Notify any pending fetch callback attached to this in-flight load
                            val pending = pendingFetchCallback
                            pendingFetchCallback = null
                            pendingFetchTimeoutRunnable?.let { cancelTimeout(it) }
                            pendingFetchTimeoutRunnable = null
                            pending?.onAdLoaded()

                            Log.d(LOG_TAG, "Ad loaded, isAppInForeground=${isAppInForeground.get()}")

                            // Check if app is in foreground before showing ad
                            if (!isAppInForeground.get()) {
                                // App is in background - save ad for later, dismiss dialog
                                Log.d(LOG_TAG, "App in background, saving ad for when user returns")
                                pendingAdToShow.set(true)
                                pendingAdCallback = loadedCallback
                                animateDialogDismissal(dialogViews) {
                                    currentWelcomeDialog = null
                                }
                                return@post
                            }

                            // Keep dialog showing - ad will be displayed on top
                            // Dialog will be dismissed after ad is closed with delay
                            currentWelcomeDialog = dialogViews
                            Log.d(LOG_TAG, "Ad loaded, showing on top of welcome dialog")

                            if (!activity.isFinishing && !activity.isDestroyed) {
                                showLoadedAd(activity, loadedCallback)
                            } else {
                                Log.d(LOG_TAG, "Activity not in valid state after ad load")
                                dismissWelcomeDialogWithDelay(dialogViews)
                                currentWelcomeDialog = null
                                loadedCallback?.onNextAction()
                            }
                        }
                    }
                }

                override fun onAdFailedToLoad(error: LoadAdError) {
                    Handler(Looper.getMainLooper()).post {
                        if (!hasTimedOut) {
                            cancelTimeout(timeoutRunnable)
                            isLoading.set(false)
                            isFetchingWithDialog = false
                            val failedCallback = dialogFetchCallback
                            dialogFetchCallback = null
                            AdDebugUtils.logEvent(adUnitId, "onFailedToLoad", "App open ad failed with dialog: ${error.message}", false)
                            logFailedToLoadEvent(error)

                            // Notify any pending fetch callback attached to this in-flight load
                            val pending = pendingFetchCallback
                            pendingFetchCallback = null
                            pendingFetchTimeoutRunnable?.let { cancelTimeout(it) }
                            pendingFetchTimeoutRunnable = null
                            pending?.onFailedToLoad(error)

                            animateDialogDismissal(dialogViews) {
                                failedCallback?.onFailedToLoad(error)
                                failedCallback?.onNextAction()
                            }
                        }
                    }
                }
            }
        )
    }

    /**
     * Fetch and show fresh ad without dialog
     */
    private fun fetchAndShowFresh(activity: Activity, callback: AdManagerCallback?) {
        if (activity.isFinishing) {
            callback?.onNextAction()
            return
        }

        AdDebugUtils.logEvent(adUnitId, "loading", "App open ad loading fresh (no dialog)", true)
        val request = getAdRequest()
        AppOpenAd.load(
            request,
            object : GmaAdLoadCallback<AppOpenAd> {
                override fun onAdLoaded(ad: AppOpenAd) {
                    Handler(Looper.getMainLooper()).post {
                        appOpenAd = ad
                            adLoadTime = System.currentTimeMillis()
                        AdDebugUtils.logEvent(adUnitId, "onAdLoaded", "App open ad loaded (fresh, no dialog)", true)
                        if (!activity.isFinishing) {
                            showLoadedAd(activity, callback)
                        } else {
                            callback?.onNextAction()
                        }
                    }
                }

                override fun onAdFailedToLoad(error: LoadAdError) {
                    Handler(Looper.getMainLooper()).post {
                        AdDebugUtils.logEvent(adUnitId, "onFailedToLoad", "App open ad failed (fresh, no dialog): ${error.message}", false)
                        logFailedToLoadEvent(error)
                        callback?.onNextAction()
                    }
                }
            }
        )
    }

    /**
     * Show already loaded ad
     */
    private fun showLoadedAd(activity: Activity, callback: AdManagerCallback?) {
        // Check if we can show the ad
        if (isShowingAd.get() || activity.isFinishing || BillingConfig.getPurchaseProvider().isPurchased()) {
            Log.d(LOG_TAG, "Cannot show ad: isShowingAd=${isShowingAd.get()}, isFinishing=${activity.isFinishing}")
            dismissWelcomeDialogNow()
            callback?.onNextAction()
            return
        }

        // Additional check: ensure activity is still valid and resumed
        if (activity.isDestroyed) {
            Log.d(LOG_TAG, "Cannot show ad: activity is destroyed")
            dismissWelcomeDialogNow()
            callback?.onNextAction()
            return
        }

        // Check if we have an ad to show
        if (appOpenAd == null) {
            Log.d(LOG_TAG, "Cannot show ad: appOpenAd is null")
            dismissWelcomeDialogNow()
            callback?.onNextAction()
            return
        }

        // Set isShowingAd BEFORE calling show() to prevent race conditions
        // This prevents another showLoadedAd call from starting while we're about to show
        isShowingAd.set(true)

        val eventCallback = createAdEventCallback(
            if (callback != null) "forced" else "regular",
            callback
        )

        appOpenAd?.apply {
            adEventCallback = eventCallback
            show(activity)
        } ?: run {
            // Ad became null (shouldn't happen but handle it)
            Log.d(LOG_TAG, "Cannot show ad: appOpenAd became null")
            isShowingAd.set(false)
            callback?.onNextAction()
        }
    }

    /**
     * Force Show the ad on provided activity if one isn't already showing or already user purchased.
     */
    fun forceShowAdIfAvailable(activity: Activity, adManagerCallback: AdManagerCallback) {
        // Check if user has purchased to remove ads
        val purchaseProvider = BillingConfig.getPurchaseProvider()
        if (purchaseProvider.isPurchased()) {
            Log.d(LOG_TAG, "User has purchased, skipping app open ad.")
            adManagerCallback.onNextAction()
            return
        }

        // Late-initialization guard: the caller (typically a splash screen) is
        // explicitly waiting on this callback, so wait for MobileAds within the
        // configured ad timeout instead of failing instantly — and fire
        // onNextAction() if initialization never completes, so navigation is
        // never stranded.
        if (!isMobileAdsReady()) {
            Log.d(LOG_TAG, "forceShowAdIfAvailable: MobileAds not initialized, waiting up to ${AdManageKitConfig.appOpenAdTimeout}")
            val activityRef = WeakReference(activity)
            val deadline = System.currentTimeMillis() +
                AdManageKitConfig.appOpenAdTimeout.inWholeMilliseconds
            awaitMobileAdsReady(
                deadline,
                onTimedOut = {
                    adManagerCallback.onAdTimedOut()
                    adManagerCallback.onNextAction()
                },
                onReady = {
                    val act = activityRef.get()
                    if (act != null && !act.isFinishing && !act.isDestroyed) {
                        forceShowAdIfAvailable(act, adManagerCallback)
                    } else {
                        adManagerCallback.onNextAction()
                    }
                }
            )
            return
        }

        if (useWaterfall) {
            if (activity.isFinishing) { adManagerCallback.onNextAction(); return }
            if (!isShowingAd.get() && appOpenWaterfall?.isAdReady() == true) {
                showWaterfallLoadedAd(activity, adManagerCallback)
            } else if (appOpenWaterfall?.isAdReady() != true) {
                if (isFetchingWithDialog) {
                    // A dialog fetch is already in progress (e.g. started by onStart's
                    // showAdIfAvailable). Attach our callback so the result reaches the caller.
                    Log.d(LOG_TAG, "forceShowAdIfAvailable: attaching callback to in-progress waterfall fetch")
                    attachToDialogFetch(adManagerCallback)
                } else {
                    showWaterfallWithWelcomeDialog(activity, adManagerCallback)
                }
            } else {
                adManagerCallback.onNextAction()
            }
            skipNextAd.set(false)
            return
        }

        if (activity.isFinishing) {
            adManagerCallback.onNextAction()
            return
        }

        // If cached ad is available, use it
        if (!isShowingAd.get() && isAdAvailable()) {
            AdDebugUtils.logEvent(adUnitId, "showCachedAd", "Showing cached app open ad (forced)", true)
            showLoadedAd(activity, adManagerCallback)
        } else if (!isAdAvailable()) {
            if (isFetchingWithDialog) {
                // A dialog fetch is already in progress (e.g. started by onStart's
                // showAdIfAvailable). Attach our callback so the result reaches the caller.
                Log.d(LOG_TAG, "forceShowAdIfAvailable: attaching callback to in-progress fetch")
                attachToDialogFetch(adManagerCallback)
            } else {
                // No cached ad - always show welcome dialog while fetching
                Log.d(LOG_TAG, "No cached ad, fetching with welcome dialog.")
                showAdWithWelcomeDialog(activity, adManagerCallback)
            }
        } else {
            // Already showing or other condition
            adManagerCallback.onNextAction()
            Log.d(LOG_TAG, "Cannot show ad.")
            // Only fetch in background if appOpenFetchFreshAd is false
//            if (AdManageKitConfig.appOpenAutoReload) {
//                fetchAd()
//            }
        }

        skipNextAd.set(false)
    }


    fun skipNextAd() {
        skipNextAd.set(true)
    }

    /**
     * Get current activity safely
     */
    private fun getCurrentActivity(): Activity? = currentActivity

    /**
     * Check if activity is excluded with performance optimization.
     * Also checks screen/fragment tags for single-activity apps.
     */
    private fun isActivityExcluded(activityClass: Class<*>): Boolean {
        val className = activityClass.name

        // Fast path: check activity cache first
        synchronized(excludedActivities) {
            if (excludedActivityNames.contains(className)) {
                return true
            }

            // Slow path: check actual set and update cache
            val isExcluded = excludedActivities.contains(activityClass)
            if (isExcluded) {
                excludedActivityNames.add(className) // Cache for future lookups
                return true
            }
        }

        // Check screen/fragment tag exclusions for single-activity apps
        if (isCurrentScreenExcluded()) {
            return true
        }

        return false
    }

    /**
     * Check if the current screen (fragment/destination) is excluded.
     * Used for single-activity apps with multiple fragments.
     */
    private fun isCurrentScreenExcluded(): Boolean {
        // Check manually set current screen tag
        val screenTag = currentScreenTag
        if (screenTag != null) {
            synchronized(excludedScreenTags) {
                if (excludedScreenTags.contains(screenTag)) {
                    Log.d(LOG_TAG, "Screen tag '$screenTag' is excluded from app open ads")
                    return true
                }
            }
        }

        // Check fragment tag provider if set
        val fragmentTag = fragmentTagProvider?.invoke()
        if (fragmentTag != null) {
            synchronized(excludedFragmentTags) {
                if (excludedFragmentTags.contains(fragmentTag)) {
                    Log.d(LOG_TAG, "Fragment tag '$fragmentTag' is excluded from app open ads")
                    return true
                }
            }
        }

        return false
    }

    /**
     * Create reusable ad event callback (full screen content events + paid events).
     * All callbacks are posted to main thread to ensure UI operations are safe.
     */
    private fun createAdEventCallback(type: String, callback: AdManagerCallback?): AppOpenAdEventCallback {
        return object : AppOpenAdEventCallback {
            override fun onAdDismissedFullScreenContent() {
                Handler(Looper.getMainLooper()).post {
                    appOpenAd = null
                    isShowingAd.set(false)
                    val logMessage = when (type) {
                        "forced" -> "App open ad dismissed (forced)"
                        else -> "App open ad dismissed"
                    }
                    AdDebugUtils.logEvent(adUnitId, "onAdDismissed", logMessage, true)

                    // Clear dialog reference if still set
                    currentWelcomeDialog = null

                    // Auto-reload next ad if enabled
                    // Even with fetchFreshAd=true, auto-reload is useful because:
                    // - If user returns quickly, the "fresh" cached ad will be used
                    // - If user returns after threshold, a new fresh ad will be fetched
                    if (AdManageKitConfig.appOpenAutoReload) {
                        fetchAd()
                    }
                    callback?.onNextAction()
                }
            }

            override fun onAdFailedToShowFullScreenContent(adError: FullScreenContentError) {
                Handler(Looper.getMainLooper()).post {
                    // Reset isShowingAd since we set it to true before show()
                    isShowingAd.set(false)
                    appOpenAd = null

                    val logMessage = when (type) {
                        "forced" -> "App open ad failed to show (forced): ${adError.message}"
                        else -> "App open ad failed to show: ${adError.message}"
                    }
                    AdDebugUtils.logEvent(adUnitId, "onFailedToShow", logMessage, false)
                    logFailedToLoadEvent(adError)

                    // Dismiss dialog immediately if ad fails to show
                    currentWelcomeDialog?.let { dialogViews ->
                        dismissDialogSafely(dialogViews.dialog)
                        currentWelcomeDialog = null
                    }

                    callback?.onNextAction()
                }
            }

            override fun onAdShowedFullScreenContent() {
                Handler(Looper.getMainLooper()).post {
                    isShowingAd.set(true)
                    isShownAd.set(true)

                    // Dismiss welcome dialog with delay NOW (while ad is showing)
                    dismissWelcomeDialogWithDelay(currentWelcomeDialog)
                    val logMessage = when (type) {
                        "forced" -> "App open ad shown (forced)"
                        else -> "App open ad shown"
                    }
                    AdDebugUtils.logEvent(adUnitId, "onAdImpression", logMessage, true)

                    if (type == "forced") {
                        callback?.onAdLoaded()
                    }

                    logAdImpressionEvent()
                }
            }

            override fun onAdPaid(value: AdValue) {
                val adValueInStandardUnits = value.valueMicros / 1_000_000.0
                val revenueParams = Bundle().apply {
                    putString(FirebaseAnalytics.Param.AD_UNIT_NAME, adUnitId)
                    putDouble(FirebaseAnalytics.Param.VALUE, adValueInStandardUnits)
                    putString(FirebaseAnalytics.Param.CURRENCY, value.currencyCode)
                }
                firebaseAnalytics.logEvent("ad_paid_event", revenueParams)
            }
        }
    }

    /**
     * Log Firebase analytics for failed ad loads
     */
    private fun logFailedToLoadEvent(adError: LoadAdError) {
        val params = Bundle().apply {
            putString(FirebaseAnalytics.Param.AD_UNIT_NAME, adUnitId)
            putString("ad_error_code", adError.code.toString())
            if (AdManageKitConfig.enablePerformanceMetrics) {
                putString("error_message", adError.message)
            }
        }
        firebaseAnalytics.logEvent("ad_failed_to_load", params)
    }

    /**
     * Log Firebase analytics for failed ad shows.
     * Overload of [logFailedToLoadEvent] for FullScreenContentError: the Next-Gen SDK's
     * show-failure type is unrelated to LoadAdError (unlike the legacy SDK, where
     * LoadAdError extended AdError and a single overload sufficed). Firebase event name
     * intentionally kept identical to the load-failure overload to preserve existing
     * analytics behavior exactly.
     */
    private fun logFailedToLoadEvent(adError: FullScreenContentError) {
        val params = Bundle().apply {
            putString(FirebaseAnalytics.Param.AD_UNIT_NAME, adUnitId)
            putString("ad_error_code", adError.code.toString())
            if (AdManageKitConfig.enablePerformanceMetrics) {
                putString("error_message", adError.message)
            }
        }
        firebaseAnalytics.logEvent("ad_failed_to_load", params)
    }

    /**
     * Log Firebase analytics for ad impressions
     */
    private fun logAdImpressionEvent() {
        val params = Bundle().apply {
            putString(FirebaseAnalytics.Param.AD_UNIT_NAME, adUnitId)
        }
        firebaseAnalytics.logEvent(FirebaseAnalytics.Event.AD_IMPRESSION, params)
    }

    // =================== WATERFALL HELPERS ===================

    private fun resolveAdUnit(logicalName: String): (com.i2hammad.admanagekit.core.ad.AdProvider) -> String? = { provider ->
        AdUnitMapping.getAdUnitId(logicalName, provider)
            ?: logicalName.takeIf { provider == AdProvider.ADMOB }
    }

    private fun createAppOpenWaterfall(): AppOpenWaterfall {
        return AppOpenWaterfall(
            providers = AdProviderConfig.getAppOpenChain(),
            adUnitResolver = resolveAdUnit(adUnitId)
        )
    }

    private fun fetchViaWaterfall(isRetry: Boolean = false) {
        val purchaseProvider = BillingConfig.getPurchaseProvider()
        if (purchaseProvider.isPurchased()) return
        if (appOpenWaterfall?.isAdReady() == true) return
        if (!isLoading.compareAndSet(false, true)) return
        waterfallRetrier.onLoadStarted(adUnitId, isRetry)

        val waterfall = createAppOpenWaterfall()
        appOpenWaterfall = waterfall

        waterfall.load(myApplication, object : AppOpenAdProvider.AppOpenAdCallback {
            override fun onAdLoaded() {
                isLoading.set(false)
                adLoadTime = System.currentTimeMillis()
                waterfallRetrier.onLoaded(adUnitId)
                AdDebugUtils.logEvent(adUnitId, "onAdLoaded", "App open waterfall ad loaded", true)

                // Notify any pending callback (e.g. splash fetchAd that arrived while this load was running)
                val pending = pendingFetchCallback
                pendingFetchCallback = null
                pendingFetchTimeoutRunnable?.let { cancelTimeout(it) }
                pendingFetchTimeoutRunnable = null
                pending?.onAdLoaded()
            }

            override fun onAdFailedToLoad(error: AdKitAdError) {
                isLoading.set(false)
                if (appOpenWaterfall === waterfall) appOpenWaterfall = null
                AdDebugUtils.logEvent(adUnitId, "onFailedToLoad", "App open waterfall failed: ${error.message}", false)
                logFailedToLoadEvent(LoadAdError(LoadAdError.ErrorCode.INTERNAL_ERROR, error.message, null))

                // Notify any pending callback
                val pending = pendingFetchCallback
                pendingFetchCallback = null
                pendingFetchTimeoutRunnable?.let { cancelTimeout(it) }
                pendingFetchTimeoutRunnable = null
                pending?.onFailedToLoad(LoadAdError(LoadAdError.ErrorCode.INTERNAL_ERROR, error.message, null))

                // Attempt automatic retry if enabled
                waterfallRetrier.onLoadFailed(adUnitId) { fetchViaWaterfall(isRetry = true) }
            }
        })
    }

    private fun fetchViaWaterfall(
        adLoadCallback: AdLoadCallback,
        timeoutMillis: Long
    ) {
        val purchaseProvider = BillingConfig.getPurchaseProvider()
        if (purchaseProvider.isPurchased()) { adLoadCallback.onAdLoaded(); return }
        if (appOpenWaterfall?.isAdReady() == true) { adLoadCallback.onAdLoaded(); return }

        // If already loading (e.g. showWaterfallWithWelcomeDialog or background preload from onStart),
        // attach callback to the in-progress fetch instead of starting a duplicate load
        if (isLoading.get()) {
            if (isFetchingWithDialog) {
                Log.d(LOG_TAG, "fetchViaWaterfall: attaching callback to in-progress dialog fetch")
                attachToDialogFetch(object : AdManagerCallback() {
                    private var answered = false
                    private fun answer(action: () -> Unit) {
                        if (answered) return
                        answered = true
                        action()
                    }
                    override fun onAdLoaded() = answer { adLoadCallback.onAdLoaded() }
                    override fun onFailedToLoad(error: AdKitError?) = answer { adLoadCallback.onFailedToLoad(error) }
                    override fun onAdTimedOut() = answer {
                        adLoadCallback.onFailedToLoad(LoadAdError(LoadAdError.ErrorCode.TIMEOUT, "Ad load timed out", null))
                    }
                    // The flow ended without the ad being shown
                    override fun onNextAction() = answer {
                        adLoadCallback.onFailedToLoad(LoadAdError(LoadAdError.ErrorCode.INTERNAL_ERROR, "Ad was not shown", null))
                    }
                })
            } else {
                // Background no-callback fetch is running (e.g. excluded-activity preload).
                // Attach callback so it fires when the background load completes.
                attachToInFlightFetch(adLoadCallback, timeoutMillis)
            }
            return
        }

        isLoading.set(true)

        var hasTimedOut = false
        val timeoutRunnable = scheduleTimeout(timeoutMillis) {
            hasTimedOut = true
            isLoading.set(false)
            // Parked callers stay parked: the request still answers them, or their own timeout does
            adLoadCallback.onFailedToLoad(LoadAdError(LoadAdError.ErrorCode.TIMEOUT, "Ad load timed out", null))
        }

        val waterfall = createAppOpenWaterfall()
        appOpenWaterfall = waterfall

        waterfall.load(myApplication, object : AppOpenAdProvider.AppOpenAdCallback {
            override fun onAdLoaded() {
                isLoading.set(false)
                adLoadTime = System.currentTimeMillis()

                // Notify any pending callback attached by a later fetchViaWaterfall call
                val pending = pendingFetchCallback
                pendingFetchCallback = null
                pendingFetchTimeoutRunnable?.let { cancelTimeout(it) }
                pendingFetchTimeoutRunnable = null
                pending?.onAdLoaded()

                if (!hasTimedOut) {
                    cancelTimeout(timeoutRunnable)
                    AdDebugUtils.logEvent(adUnitId, "onAdLoaded", "App open waterfall ad loaded with timeout", true)
                    adLoadCallback.onAdLoaded()
                }
            }

            override fun onAdFailedToLoad(error: AdKitAdError) {
                isLoading.set(false)
                if (appOpenWaterfall === waterfall) appOpenWaterfall = null

                // Notify any pending callback
                val pending = pendingFetchCallback
                pendingFetchCallback = null
                pendingFetchTimeoutRunnable?.let { cancelTimeout(it) }
                pendingFetchTimeoutRunnable = null
                pending?.onFailedToLoad(LoadAdError(LoadAdError.ErrorCode.INTERNAL_ERROR, error.message, null))

                if (!hasTimedOut) {
                    cancelTimeout(timeoutRunnable)
                    AdDebugUtils.logEvent(adUnitId, "onFailedToLoad", "App open waterfall failed with timeout: ${error.message}", false)
                    adLoadCallback.onFailedToLoad(
                        LoadAdError(LoadAdError.ErrorCode.INTERNAL_ERROR, error.message, null)
                    )
                }
            }
        })
    }

    private fun showWaterfallCachedAd(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed) return

        val dialogViews = showWelcomeBackDialog(activity)
        currentWelcomeDialog = dialogViews

        Handler(Looper.getMainLooper()).postDelayed({
            if (activity.isFinishing || activity.isDestroyed) {
                animateDialogDismissal(dialogViews) { currentWelcomeDialog = null }
                return@postDelayed
            }
            showWaterfallLoadedAd(activity, null)
        }, 500)
    }

    private fun showWaterfallLoadedAd(activity: Activity, callback: AdManagerCallback?) {
        if (isShowingAd.get() || activity.isFinishing || activity.isDestroyed ||
            BillingConfig.getPurchaseProvider().isPurchased()
        ) {
            dismissWelcomeDialogNow()
            callback?.onNextAction()
            return
        }

        val waterfall = appOpenWaterfall
        if (waterfall == null || !waterfall.isAdReady()) {
            dismissWelcomeDialogNow()
            callback?.onNextAction()
            return
        }

        isShowingAd.set(true)

        waterfall.show(activity, object : AppOpenAdProvider.AppOpenShowCallback {
            override fun onAdShowed() {
                Handler(Looper.getMainLooper()).post {
                    isShowingAd.set(true)
                    isShownAd.set(true)
                    dismissWelcomeDialogWithDelay(currentWelcomeDialog)
                    AdDebugUtils.logEvent(adUnitId, "onAdImpression", "App open waterfall ad shown", true)
                    logAdImpressionEvent()
                    callback?.onAdLoaded()
                }
            }

            override fun onAdDismissed() {
                Handler(Looper.getMainLooper()).post {
                    // An ad prefetched while this one was up belongs to the next show
                    if (appOpenWaterfall === waterfall) appOpenWaterfall = null
                    isShowingAd.set(false)
                    currentWelcomeDialog = null
                    AdDebugUtils.logEvent(adUnitId, "onAdDismissed", "App open waterfall ad dismissed", true)
                    if (AdManageKitConfig.appOpenAutoReload) {
                        fetchViaWaterfall()
                    }
                    callback?.onNextAction()
                }
            }

            override fun onAdFailedToShow(error: AdKitAdError) {
                Handler(Looper.getMainLooper()).post {
                    isShowingAd.set(false)
                    if (appOpenWaterfall === waterfall) appOpenWaterfall = null
                    AdDebugUtils.logEvent(adUnitId, "onFailedToShow", "App open waterfall failed to show: ${error.message}", false)
                    currentWelcomeDialog?.let { dv ->
                        dismissDialogSafely(dv.dialog)
                        currentWelcomeDialog = null
                    }
                    callback?.onNextAction()
                }
            }

            override fun onPaidEvent(adValue: AdKitAdValue) {
                val adValueInStandardUnits = adValue.valueMicros / 1_000_000.0
                val revenueParams = Bundle().apply {
                    putString(FirebaseAnalytics.Param.AD_UNIT_NAME, adUnitId)
                    putDouble(FirebaseAnalytics.Param.VALUE, adValueInStandardUnits)
                    putString(FirebaseAnalytics.Param.CURRENCY, adValue.currencyCode)
                }
                firebaseAnalytics.logEvent("ad_paid_event", revenueParams)
            }
        })
    }

    private fun showWaterfallWithWelcomeDialog(activity: Activity, callback: AdManagerCallback?) {
        if (isShowingAd.get()) { callback?.onNextAction(); return }
        if (AdManager.getInstance().isAdOrDialogShowing()) { callback?.onNextAction(); return }
        if (currentWelcomeDialog?.dialog?.isShowing == true) { callback?.onNextAction(); return }
        if (activity.isFinishing) { callback?.onNextAction(); return }

        isFetchingWithDialog = true
        dialogFetchCallback = callback
        val dialogViews = showWelcomeBackDialog(activity)
        val timeoutMillis = AdManageKitConfig.appOpenAdTimeout.inWholeMilliseconds

        // Only start a new load if none is in flight; otherwise attach to the in-flight
        // one (mirrors showAdWithWelcomeDialog). Previously this method unconditionally
        // set isLoading and replaced appOpenWaterfall, so a background prefetch already
        // running (fetchViaWaterfall) was orphaned and two loads ran concurrently.
        val ownsLoad = isLoading.compareAndSet(false, true)

        // If attaching to an in-flight load, absorb any previously parked waiter so it
        // still gets notified alongside the dialog flow
        val previousPendingCallback = if (!ownsLoad) pendingFetchCallback else null

        var hasTimedOut = false
        val timeoutRunnable = scheduleTimeout(timeoutMillis) {
            hasTimedOut = true
            if (ownsLoad) {
                isLoading.set(false)
            } else {
                // Detach from the in-flight load we were waiting on, restoring any
                // previously parked waiter we absorbed
                pendingFetchCallback = previousPendingCallback
            }
            isFetchingWithDialog = false
            val timedOutCallback = dialogFetchCallback
            dialogFetchCallback = null
            animateDialogDismissal(dialogViews) {
                timedOutCallback?.onAdTimedOut()
                timedOutCallback?.onNextAction()
            }
        }

        if (!ownsLoad) {
            Log.d(LOG_TAG, "showWaterfallWithWelcomeDialog: load already in flight, attaching to it")
            // Only cancel the previous waiter's timeout if we absorbed it
            if (previousPendingCallback != null) {
                pendingFetchTimeoutRunnable?.let { cancelTimeout(it) }
                pendingFetchTimeoutRunnable = null
            }
            val dialogPendingCallback = object : AdLoadCallback() {
                override fun onAdLoaded() {
                    if (hasTimedOut) return
                    cancelTimeout(timeoutRunnable)
                    isFetchingWithDialog = false
                    val loadedCallback = dialogFetchCallback
                    dialogFetchCallback = null
                    AdDebugUtils.logEvent(adUnitId, "onAdLoaded", "App open waterfall ad loaded by in-flight fetch (dialog)", true)

                    if (!isAppInForeground.get()) {
                        Log.d(LOG_TAG, "App in background, saving waterfall ad for when user returns")
                        pendingAdToShow.set(true)
                        pendingAdCallback = loadedCallback
                        animateDialogDismissal(dialogViews) { currentWelcomeDialog = null }
                        return
                    }

                    currentWelcomeDialog = dialogViews
                    if (!activity.isFinishing && !activity.isDestroyed) {
                        showWaterfallLoadedAd(activity, loadedCallback)
                    } else {
                        dismissWelcomeDialogWithDelay(dialogViews)
                        currentWelcomeDialog = null
                        loadedCallback?.onNextAction()
                    }
                }

                override fun onFailedToLoad(error: AdKitError?) {
                    if (hasTimedOut) return
                    cancelTimeout(timeoutRunnable)
                    isFetchingWithDialog = false
                    val failedCallback = dialogFetchCallback
                    dialogFetchCallback = null
                    AdDebugUtils.logEvent(adUnitId, "onFailedToLoad", "In-flight app open waterfall fetch failed (dialog): ${error?.message}", false)
                    animateDialogDismissal(dialogViews) {
                        failedCallback?.onFailedToLoad(error)
                        failedCallback?.onNextAction()
                    }
                }
            }
            pendingFetchCallback = if (previousPendingCallback != null) {
                object : AdLoadCallback() {
                    override fun onAdLoaded() {
                        previousPendingCallback.onAdLoaded()
                        dialogPendingCallback.onAdLoaded()
                    }

                    override fun onFailedToLoad(error: AdKitError?) {
                        previousPendingCallback.onFailedToLoad(error)
                        dialogPendingCallback.onFailedToLoad(error)
                    }
                }
            } else {
                dialogPendingCallback
            }
            return
        }

        val waterfall = createAppOpenWaterfall()
        appOpenWaterfall = waterfall

        waterfall.load(myApplication, object : AppOpenAdProvider.AppOpenAdCallback {
            override fun onAdLoaded() {
                Handler(Looper.getMainLooper()).post {
                    // Set even after a timeout: the late ad stays cached and needs its age
                    if (appOpenWaterfall === waterfall) adLoadTime = System.currentTimeMillis()
                    if (!hasTimedOut) {
                        cancelTimeout(timeoutRunnable)
                        isLoading.set(false)
                        isFetchingWithDialog = false
                        val loadedCallback = dialogFetchCallback
                        dialogFetchCallback = null
                        AdDebugUtils.logEvent(adUnitId, "onAdLoaded", "App open waterfall ad loaded with dialog", true)

                        if (!isAppInForeground.get()) {
                            pendingAdToShow.set(true)
                            pendingAdCallback = loadedCallback
                            animateDialogDismissal(dialogViews) { currentWelcomeDialog = null }
                            return@post
                        }

                        currentWelcomeDialog = dialogViews
                        if (!activity.isFinishing && !activity.isDestroyed) {
                            showWaterfallLoadedAd(activity, loadedCallback)
                        } else {
                            dismissWelcomeDialogWithDelay(dialogViews)
                            currentWelcomeDialog = null
                            loadedCallback?.onNextAction()
                        }
                    }
                }
            }

            override fun onAdFailedToLoad(error: AdKitAdError) {
                Handler(Looper.getMainLooper()).post {
                    if (appOpenWaterfall === waterfall) appOpenWaterfall = null
                    if (!hasTimedOut) {
                        cancelTimeout(timeoutRunnable)
                        isLoading.set(false)
                        isFetchingWithDialog = false
                        val failedCallback = dialogFetchCallback
                        dialogFetchCallback = null
                        val adError = LoadAdError(LoadAdError.ErrorCode.INTERNAL_ERROR, error.message, null)
                        AdDebugUtils.logEvent(adUnitId, "onFailedToLoad", "App open waterfall failed with dialog: ${error.message}", false)
                        logFailedToLoadEvent(adError)
                        animateDialogDismissal(dialogViews) {
                            failedCallback?.onFailedToLoad(adError)
                            failedCallback?.onNextAction()
                        }
                    }
                }
            }
        })
    }

    /**
     * Clean up resources and prevent memory leaks
     */
    fun cleanup() {
        // Cancel all pending timeouts
        synchronized(pendingTimeouts) {
            pendingTimeouts.forEach { timeoutHandler.removeCallbacks(it) }
            pendingTimeouts.clear()
        }

        // Clear ad reference
        appOpenAd = null
        appOpenWaterfall?.destroy()
        appOpenWaterfall = null

        // Clear activity reference
        currentActivity = null

        // Clear caches
        excludedActivityNames.clear()
        excludedScreenTags.clear()
        excludedFragmentTags.clear()
        currentScreenTag = null
        fragmentTagProvider = null
        loadTimes.clear()

        // Reset state
        isShowingAd.set(false)
        skipNextAd.set(false)
        isLoading.set(false)
        pendingFetchCallback = null
        pendingFetchTimeoutRunnable = null

        // Unregister lifecycle callbacks
        try {
            myApplication.unregisterActivityLifecycleCallbacks(this)
            ProcessLifecycleOwner.get().lifecycle.removeObserver(this)
        } catch (e: Exception) {
            Log.w(LOG_TAG, "Error during cleanup: ${e.message}")
        }
    }

    /**
     * Enhanced timeout handling with proper cleanup.
     * The runnable removes itself from the bookkeeping set when it fires, so
     * one-shot timeouts (and the short init re-check steps) don't accumulate.
     */
    private fun scheduleTimeout(timeoutMillis: Long, onTimeout: () -> Unit): Runnable {
        lateinit var timeoutRunnable: Runnable
        timeoutRunnable = Runnable {
            synchronized(pendingTimeouts) {
                pendingTimeouts.remove(timeoutRunnable)
            }
            onTimeout()
        }

        synchronized(pendingTimeouts) {
            pendingTimeouts.add(timeoutRunnable)
        }

        timeoutHandler.postDelayed(timeoutRunnable, timeoutMillis)
        return timeoutRunnable
    }

    /**
     * Cancel a scheduled timeout
     */
    private fun cancelTimeout(timeoutRunnable: Runnable) {
        synchronized(pendingTimeouts) {
            if (pendingTimeouts.remove(timeoutRunnable)) {
                timeoutHandler.removeCallbacks(timeoutRunnable)
            }
        }
    }

    // =================== LATE MOBILEADS INITIALIZATION SUPPORT ===================

    /**
     * Confirmation that ads can be requested/served right now: true once
     * MobileAds.initialize() has completed. The Next-Gen SDK rejects ad requests
     * made before initialization (the legacy SDK silently self-initialized), so
     * every load entry point of this manager checks this guard first.
     *
     * A waterfall chain with no AdMob provider (e.g. Yandex-only) doesn't touch
     * the Google SDK and reports ready regardless of MobileAds state.
     *
     * Note this is "SDK ready to accept requests" — for "an ad is loaded and
     * ready to show", use [isAdAvailable].
     *
     * @since 4.3.0
     */
    fun isMobileAdsReady(): Boolean {
        if (useWaterfall && AdProviderConfig.getAppOpenChain().none { it.provider == AdProvider.ADMOB }) {
            return true
        }
        // Shared with every other AdMob load; a check that throws counts as ready.
        return MobileAdsGate.isReady()
    }

    /**
     * Re-checks [isMobileAdsReady] every [INIT_CHECK_INTERVAL_MS] until it flips
     * true (→ [onReady]) or [deadlineAtMillis] passes (→ [onTimedOut]), so
     * callback-driven flows started before MobileAds.initialize() completed are
     * replayed instead of crashing, and are never stranded if it never completes.
     * Steps run through [scheduleTimeout], so [cleanup] cancels any pending wait.
     */
    private fun awaitMobileAdsReady(
        deadlineAtMillis: Long,
        onTimedOut: () -> Unit,
        onReady: () -> Unit
    ) {
        if (isMobileAdsReady()) {
            onReady()
            return
        }
        if (System.currentTimeMillis() >= deadlineAtMillis) {
            Log.w(LOG_TAG, "MobileAds not initialized within wait window; giving up this attempt")
            onTimedOut()
            return
        }
        scheduleTimeout(INIT_CHECK_INTERVAL_MS) {
            awaitMobileAdsReady(deadlineAtMillis, onTimedOut, onReady)
        }
    }

    /** Dedupes the background wait-then-prefetch spawned by [fetchAd]/[showAdIfAvailable]. */
    private val isAwaitingInitForPrefetch = AtomicBoolean(false)

    /**
     * Request an ad
     */
    fun fetchAd() {
        // Don't fetch ads if user has purchased
        val purchaseProvider = BillingConfig.getPurchaseProvider()
        if (purchaseProvider.isPurchased()) {
            Log.d(LOG_TAG, "User has purchased, skipping ad fetch.")
            return
        }
        if (!isMobileAdsReady()) {
            // Park a single prefetch until initialization completes so the ad is
            // still warmed up for the next show opportunity instead of dropped.
            if (isAwaitingInitForPrefetch.compareAndSet(false, true)) {
                Log.d(LOG_TAG, "fetchAd: MobileAds not initialized, deferring prefetch until ready")
                val deadline = System.currentTimeMillis() +
                    AdManageKitConfig.appOpenAdTimeout.inWholeMilliseconds
                awaitMobileAdsReady(
                    deadline,
                    onTimedOut = { isAwaitingInitForPrefetch.set(false) },
                    onReady = {
                        isAwaitingInitForPrefetch.set(false)
                        fetchAd()
                    }
                )
            }
            return
        }
        if (useWaterfall) { fetchViaWaterfall(); return }
        fetchAdWithRetry(0)
    }

    /**
     * Prefetch the next app open ad in background.
     * Call this when you know the user will leave and return to the app.
     *
     * Use cases:
     * - Before launching external intent (camera, browser, etc.)
     * - Before starting an activity that will return
     * - When user is about to leave for a known reason
     *
     * When user returns:
     * - If ad is ready: shows instantly (no dialog)
     * - If still loading: welcome dialog waits for it
     *
     * @param onPrefetchStarted Optional callback when prefetch starts (true) or skipped (false)
     *
     * Example:
     * ```kotlin
     * // Before launching camera
     * appOpenManager.prefetchNextAd()
     * startActivityForResult(cameraIntent, REQUEST_CODE)
     * ```
     */
    @JvmOverloads
    fun prefetchNextAd(onPrefetchStarted: ((Boolean) -> Unit)? = null) {
        // Don't prefetch if user has purchased
        val purchaseProvider = BillingConfig.getPurchaseProvider()
        if (purchaseProvider.isPurchased()) {
            Log.d(LOG_TAG, "User has purchased, skipping prefetch.")
            onPrefetchStarted?.invoke(false)
            return
        }

        // Don't prefetch if ad already available or currently loading
        if (isAdAvailable()) {
            Log.d(LOG_TAG, "Ad already available, skipping prefetch.")
            onPrefetchStarted?.invoke(false)
            return
        }

        if (isLoading.get()) {
            Log.d(LOG_TAG, "Ad already loading, skipping prefetch.")
            onPrefetchStarted?.invoke(false)
            return
        }

        Log.d(LOG_TAG, "Prefetching next app open ad...")
        AdDebugUtils.logEvent(adUnitId, "prefetch", "Prefetching next app open ad", true)
        onPrefetchStarted?.invoke(true)
        fetchAd()
    }

    /**
     * Check if an ad is currently being loaded.
     * Useful to know if prefetch is in progress.
     *
     * @return true if ad is currently loading
     */
    fun isAdLoading(): Boolean = isLoading.get()

    /** Ends a background fetch that will not be retried, and answers whoever is parked on it. */
    private fun settleFailedFetch(error: LoadAdError) {
        isLoading.set(false)
        val pending = pendingFetchCallback
        pendingFetchCallback = null
        pendingFetchTimeoutRunnable?.let { cancelTimeout(it) }
        pendingFetchTimeoutRunnable = null
        pending?.onFailedToLoad(error)
    }

    /**
     * Fetch ad with exponential backoff retry logic.
     * Uses isLoading flag to prevent concurrent ad requests.
     */
    private fun fetchAdWithRetry(retryCount: Int) {
        if (isAdAvailable()) {
            if (retryCount > 0) {
                // Another path loaded an ad while this retry waited; the retry still owns isLoading
                isLoading.set(false)
                val pending = pendingFetchCallback
                pendingFetchCallback = null
                pending?.onAdLoaded()
            }
            return
        }

        // Defense-in-depth at the actual load site: never call AppOpenAd.load before
        // MobileAds.initialize() has completed, regardless of caller. The outer entry points
        // (fetchAd / showAdIfAvailable) already guard, but this protects fetchAdWithRetry if it
        // is ever reached through another path, so it can't throw IllegalStateException.
        if (!isMobileAdsReady()) {
            Log.d(LOG_TAG, "fetchAdWithRetry: MobileAds not initialized yet, skipping load")
            return
        }

        // Prevent concurrent ad requests - only check on first attempt
        if (retryCount == 0 && !isLoading.compareAndSet(false, true)) {
            Log.d(LOG_TAG, "fetchAdWithRetry: Already loading, skipping duplicate request")
            return
        }

        // retryCount 0 is the load itself, so a limit of 0 means "no retries", not "no ads"
        if (retryCount > AdManageKitConfig.maxRetryAttempts) {
            isLoading.set(false)  // Reset loading state
            AdDebugUtils.logEvent(adUnitId, "maxRetriesExceeded", "App open ad max retry attempts exceeded", false)
            return
        }

        AdDebugUtils.logEvent(adUnitId, "loading", "App open ad loading (retry: $retryCount)", true)

        if (AdManageKitConfig.testMode) {
            AdDebugUtils.logEvent(adUnitId, "testMode", "Using test mode for app open ads (retry: $retryCount)", true)
        }

        lastLoadStartTime = System.currentTimeMillis()
        val request = getAdRequest()

        AppOpenAd.load(
            request,
            object : GmaAdLoadCallback<AppOpenAd> {
                override fun onAdLoaded(ad: AppOpenAd) {
                    // Next-Gen SDK callbacks are not guaranteed main-thread; this can cascade
                    // into dialog UI work via pendingFetchCallback (e.g. a dialogPendingCallback
                    // attached by showAdWithWelcomeDialog's in-flight-load path), so post to main.
                    Handler(Looper.getMainLooper()).post {
                        isLoading.set(false)  // Reset loading state
                        appOpenAd = ad
                                adLoadTime = System.currentTimeMillis()

                        // Track loading performance
                        val loadTime = System.currentTimeMillis() - lastLoadStartTime
                        synchronized(loadTimes) {
                            loadTimes.add(loadTime)
                            if (loadTimes.size > 100) {
                                loadTimes.removeAt(0)
                            }
                        }

                        AdDebugUtils.logEvent(adUnitId, "onAdLoaded", "App open ad loaded successfully (${loadTime}ms, retry: $retryCount)", true)

                        // Notify any pending callback (e.g. splash fetchAd that arrived while this load was running)
                        val pending = pendingFetchCallback
                        pendingFetchCallback = null
                        pendingFetchTimeoutRunnable?.let { cancelTimeout(it) }
                        pendingFetchTimeoutRunnable = null
                        pending?.onAdLoaded()
                    }
                }

                override fun onAdFailedToLoad(loadAdError: LoadAdError) {
                    Handler(Looper.getMainLooper()).post {
                        Log.e(LOG_TAG, "onAdFailedToLoad: failed to load (retry: $retryCount)")
                        AdDebugUtils.logEvent(adUnitId, "onFailedToLoad", "App open ad failed to load: ${loadAdError.message} (retry: $retryCount)", false)

                        logFailedToLoadEvent(loadAdError)

                        // Determine if we should retry based on error type and config
                        if (AdManageKitConfig.autoRetryFailedAds && shouldRetryForError(loadAdError) && retryCount < AdManageKitConfig.maxRetryAttempts) {
                            AdRetryManager.getInstance().scheduleRetry(
                                adUnitId = adUnitId,
                                attempt = retryCount,
                                maxAttempts = AdManageKitConfig.maxRetryAttempts,
                                // A cancelled retry never runs; isLoading would stay set and block every later load
                                onDropped = { settleFailedFetch(loadAdError) }
                            ) {
                                fetchAdWithRetry(retryCount + 1)
                            }
                        } else {
                            settleFailedFetch(loadAdError)
                        }
                    }
                }
            })
    }

    /**
     * Determine if we should retry based on error type
     */
    private fun shouldRetryForError(error: LoadAdError): Boolean {
        return when (error.code) {
            LoadAdError.ErrorCode.NETWORK_ERROR,
            LoadAdError.ErrorCode.NO_FILL -> true
            LoadAdError.ErrorCode.INTERNAL_ERROR -> true
            else -> false
        }
    }

    /**
     * Request an ad with a timeout.
     *
     * @param adLoadCallback The callback to be invoked when the ad is loaded or fails to load.
     * @param timeoutMillis The timeout duration in milliseconds. If the ad does not load within this time, it will trigger the onFailedToLoad callback.
     * @param customAdUnitId Optional custom ad unit ID. If null, uses the default ad unit ID passed in constructor.
     */
    @JvmOverloads
    fun fetchAd(
        adLoadCallback: AdLoadCallback,
        timeoutMillis: Long = AdManageKitConfig.appOpenAdTimeout.inWholeMilliseconds,
        customAdUnitId: String? = null
    ) {
        // Late-initialization guard: wait for MobileAds within the caller's own
        // timeout budget, then run the real fetch with the time that remains.
        // If initialization never completes, the callback still gets a terminal
        // failure so splash flows gating on it aren't stranded.
        if (!isMobileAdsReady()) {
            Log.d(LOG_TAG, "fetchAd(callback): MobileAds not initialized, waiting up to ${timeoutMillis}ms")
            val deadline = System.currentTimeMillis() + timeoutMillis
            awaitMobileAdsReady(
                deadline,
                onTimedOut = {
                    adLoadCallback.onFailedToLoad(
                        LoadAdError(LoadAdError.ErrorCode.TIMEOUT, "MobileAds not initialized within timeout", null)
                    )
                },
                onReady = {
                    val remaining = (deadline - System.currentTimeMillis()).coerceAtLeast(1000L)
                    fetchAd(adLoadCallback, remaining, customAdUnitId)
                }
            )
            return
        }

        if (useWaterfall) { fetchViaWaterfall(adLoadCallback, timeoutMillis); return }

        // Don't fetch ads if user has purchased
        val purchaseProvider = BillingConfig.getPurchaseProvider()
        if (purchaseProvider.isPurchased()) {
            Log.d(LOG_TAG, "User has purchased, skipping ad fetch.")
            adLoadCallback.onAdLoaded() // Call success to continue app flow
            return
        }

        // Use custom ad unit if provided, otherwise use default
        val effectiveAdUnitId = customAdUnitId ?: adUnitId

        if (isAdAvailable()) {
            adLoadCallback.onAdLoaded()
            return
        }

        // If already loading (e.g. background preload from excluded-activity onStart),
        // attach callback so it fires when the in-progress load completes
        if (!isLoading.compareAndSet(false, true)) {
            Log.d(LOG_TAG, "fetchAd: attaching callback to in-progress load")
            attachToInFlightFetch(adLoadCallback, timeoutMillis)
            return
        }

        AdDebugUtils.logEvent(effectiveAdUnitId, "loading", "App open ad loading with timeout", true)

        if (AdManageKitConfig.testMode) {
            AdDebugUtils.logEvent(effectiveAdUnitId, "testMode", "Using test mode for app open ads with timeout", true)
        }

        lastLoadStartTime = System.currentTimeMillis()
        val request = getAdRequest(effectiveAdUnitId)
        var hasTimedOut = false

        // Use enhanced timeout handling
        val timeoutRunnable = scheduleTimeout(timeoutMillis) {
            hasTimedOut = true
            isLoading.set(false)
            // Parked callers stay parked: the request still answers them, or their own timeout does
            val loadAdError = LoadAdError(LoadAdError.ErrorCode.TIMEOUT, "Ad load timed out", null)
            Log.e(LOG_TAG, "onAdFailedToLoad: timeout after $timeoutMillis ms")
            adLoadCallback.onFailedToLoad(loadAdError)
        }

        AppOpenAd.load(
            request,
            object : GmaAdLoadCallback<AppOpenAd> {
                override fun onAdLoaded(ad: AppOpenAd) {
                    // Next-Gen SDK callbacks are not guaranteed main-thread; this can cascade
                    // into dialog UI work via pendingFetchCallback / the caller-supplied
                    // adLoadCallback, so post to main (mirrors showAdWithWelcomeDialog's own load).
                    Handler(Looper.getMainLooper()).post {
                        // Always keep the ad for later use, even if timed out
                        appOpenAd = ad
                        adLoadTime = System.currentTimeMillis()
                        isLoading.set(false)

                        // Notify any pending callback attached to this in-flight load
                        val pending = pendingFetchCallback
                        pendingFetchCallback = null
                        pendingFetchTimeoutRunnable?.let { cancelTimeout(it) }
                        pendingFetchTimeoutRunnable = null
                        pending?.onAdLoaded()

                        // Track loading performance
                        val loadTime = System.currentTimeMillis() - lastLoadStartTime
                        synchronized(loadTimes) {
                            loadTimes.add(loadTime)
                            if (loadTimes.size > 100) { // Keep last 100 load times
                                loadTimes.removeAt(0)
                            }
                        }

                        if (!hasTimedOut) {
                            cancelTimeout(timeoutRunnable)
                            AdDebugUtils.logEvent(effectiveAdUnitId, "onAdLoaded", "App open ad loaded with timeout (${loadTime}ms)", true)
                            adLoadCallback.onAdLoaded()
                        } else {
                            AdDebugUtils.logEvent(effectiveAdUnitId, "onAdLoaded", "App open ad loaded after timeout (${loadTime}ms), cached for later use", true)
                        }
                    }
                }

                override fun onAdFailedToLoad(loadAdError: LoadAdError) {
                    Handler(Looper.getMainLooper()).post {
                        isLoading.set(false)

                        // Notify any pending callback attached to this in-flight load
                        val pending = pendingFetchCallback
                        pendingFetchCallback = null
                        pendingFetchTimeoutRunnable?.let { cancelTimeout(it) }
                        pendingFetchTimeoutRunnable = null
                        pending?.onFailedToLoad(loadAdError)

                        if (!hasTimedOut) {
                            cancelTimeout(timeoutRunnable)
                            Log.e(LOG_TAG, "onAdFailedToLoad: failed to load")
                            AdDebugUtils.logEvent(effectiveAdUnitId, "onFailedToLoad", "App open ad failed with timeout: ${loadAdError.message}", false)
                            logFailedToLoadEvent(loadAdError)
                            adLoadCallback.onFailedToLoad(loadAdError)
                        }
                    }
                }
            }
        )
    }



    /**
     * Creates and returns ad request.
     * Ad unit ID is required by the Next-Gen SDK's AdRequest.Builder; defaults to this
     * manager's configured ad unit but accepts an override (e.g. fetchAd's customAdUnitId).
     */
    private fun getAdRequest(unitId: String = adUnitId): AdRequest {
        return AdRequest.Builder(unitId).build()
    }

    /**
     * Utility method that checks if ad exists and can be shown.
     * Thread-safe implementation.
     */
    fun isAdAvailable(): Boolean {
        if (useWaterfall) return appOpenWaterfall?.isAdReady() == true
        return appOpenAd != null
    }

    /**
     * Check if the cached ad is still "fresh" (not too old).
     * Uses appOpenAdFreshnessThreshold from config.
     *
     * @return true if ad exists and is younger than the freshness threshold
     */
    private fun isCachedAdFresh(): Boolean {
        // isAdAvailable() covers both the direct AdMob ad and a ready waterfall ad
        if (!isAdAvailable() || adLoadTime == 0L) return false
        val threshold = AdManageKitConfig.appOpenAdFreshnessThreshold.inWholeMilliseconds
        if (threshold == 0L) return false  // Duration.ZERO means always fetch fresh
        val adAge = System.currentTimeMillis() - adLoadTime
        return adAge < threshold
    }

    /**
     * Get the age of the cached ad in milliseconds.
     * @return age in ms, or -1 if no ad cached
     */
    fun getCachedAdAgeMs(): Long {
        if (adLoadTime == 0L) return -1
        return System.currentTimeMillis() - adLoadTime
    }

    /**
     * Thread-safe method to get performance metrics
     */
    fun getPerformanceMetrics(): Map<String, Any> {
        return synchronized(loadTimes) {
            mapOf(
                "averageLoadTime" to if (loadTimes.isNotEmpty()) loadTimes.average() else 0.0,
                "totalLoads" to loadTimes.size
            )
        }
    }

    /**
     * Thread-safe configuration updates.
     * @deprecated Use AdManageKitConfig directly to configure retry settings.
     */
    @Deprecated(
        message = "Use AdManageKitConfig.maxRetryAttempts and related properties instead",
        level = DeprecationLevel.WARNING
    )
    fun updateRetryConfiguration(
        maxAttempts: Int = AdManageKitConfig.maxRetryAttempts,
        baseDelay: Long = AdManageKitConfig.baseRetryDelay.inWholeMilliseconds,
        maxDelay: Long = AdManageKitConfig.maxRetryDelay.inWholeMilliseconds,
        multiplier: Double = 2.0
    ) {
        AdManageKitConfig.maxRetryAttempts = maxAttempts.coerceIn(1, 10)
    }

    /**
     * Enhanced API for checking if showing ad with detailed reasons
     */
    fun canShowAd(): AdShowResult {
        val currentActivity = getCurrentActivity()

        return when {
            currentActivity == null -> AdShowResult.CANNOT_SHOW("No current activity")
            isActivityExcluded(currentActivity::class.java) -> AdShowResult.CANNOT_SHOW("Activity excluded")
            isShowingAd.get() -> AdShowResult.CANNOT_SHOW("Ad already showing")
            !isAdAvailable() -> AdShowResult.CANNOT_SHOW("No ad available")
            skipNextAd.get() -> AdShowResult.CANNOT_SHOW("Next ad skipped")
            AdManager.getInstance().isDisplayingAd() -> AdShowResult.CANNOT_SHOW("Other ad displaying")
            else -> AdShowResult.CAN_SHOW
        }
    }

    /**
     * Result class for ad show capability check
     */
    sealed class AdShowResult {
        object CAN_SHOW : AdShowResult()
        data class CANNOT_SHOW(val reason: String) : AdShowResult()
    }

    /**
     * Enhanced frequency capping
     */
    fun setFrequencyCapping(maxShowsPerHour: Int, maxShowsPerDay: Int) {
        // Implementation would require additional state tracking
        // For now, just validate parameters
        require(maxShowsPerHour > 0) { "Max shows per hour must be positive" }
        require(maxShowsPerDay > 0) { "Max shows per day must be positive" }
        require(maxShowsPerDay >= maxShowsPerHour) { "Daily limit must be >= hourly limit" }
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}

    override fun onActivityStarted(activity: Activity) {
        // Only update when not showing ad to avoid capturing AdActivity
        if (!isShowingAd.get()) {
            currentActivity = activity
        }
    }

    override fun onActivityResumed(activity: Activity) {}

    override fun onActivityStopped(activity: Activity) {}

    override fun onActivityPaused(activity: Activity) {}

    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}

    override fun onActivityDestroyed(activity: Activity) {
        // Clear the strong reference when the current activity is destroyed to avoid leaking it
        if (currentActivity === activity) {
            currentActivity = null
        }
    }

    /**
     * Adds an activity class to the set of excluded activities.
     * Optimized with cache invalidation.
     */
    fun disableAppOpenWithActivity(activityClass: Class<*>) {
        synchronized(excludedActivities) {
            excludedActivities.add(activityClass)
            excludedActivityNames.add(activityClass.name) // Pre-populate cache
        }
    }

    /**
     * Removes an activity class from the set of excluded activities.
     * Optimized with cache invalidation.
     */
    fun includeAppOpenActivityForAds(activityClass: Class<*>) {
        synchronized(excludedActivities) {
            excludedActivities.remove(activityClass)
            excludedActivityNames.remove(activityClass.name) // Update cache
        }
    }

    override fun onStart(owner: LifecycleOwner) {
        isAppInForeground.set(true)

        val purchaseProvider = BillingConfig.getPurchaseProvider()
        // Use isAdOrDialogShowing() to also check for interstitial loading dialog
        if (!purchaseProvider.isPurchased() && !AdManager.getInstance().isAdOrDialogShowing()) {
            currentActivity?.let { activity ->
                Log.d(LOG_TAG, "onStart - showing ad on: ${activity.javaClass.simpleName}")

                // Check if we have a pending ad that was loaded while in background
                val hasPendingAd = appOpenAd != null || (useWaterfall && appOpenWaterfall?.isAdReady() == true)
                if (pendingAdToShow.getAndSet(false)) {
                    val callback = pendingAdCallback
                    pendingAdCallback = null
                    if (hasPendingAd) {
                        Log.d(LOG_TAG, "Showing pending ad that was loaded while in background")
                        // Show welcome dialog again briefly before showing the ad
                        showPendingAdWithDialog(activity, callback)
                    } else {
                        // Ad became unavailable while in background (shown elsewhere, cleaned up
                        // or failed) - notify the waiting caller so its flow isn't stranded
                        Log.d(LOG_TAG, "Pending ad no longer available, notifying pending callback")
                        callback?.onNextAction()
                    }
                } else if (AdManageKitConfig.appOpenLoadingStrategy == AdLoadingStrategy.ON_DEMAND && !hasBeenBackgrounded.get()) {
                    // ON_DEMAND on cold start: skip automatic load, let explicit fetchAd/forceShow handle it
                    Log.d(LOG_TAG, "onStart - ON_DEMAND cold start: skipping automatic ad load")
                } else {
                    showAdIfAvailable()
                }
            }
        } else if (AdManager.getInstance().isAdOrDialogShowing()) {
            Log.d(LOG_TAG, "onStart - skipping app open ad: interstitial ad or dialog is showing")
            // Clear pending ad state since interstitial takes priority
            if (pendingAdToShow.get()) {
                Log.d(LOG_TAG, "Clearing pending app open ad - interstitial has priority")
                pendingAdToShow.set(false)
                pendingAdCallback?.onNextAction()
                pendingAdCallback = null
            }
        } else if (pendingAdToShow.getAndSet(false)) {
            // Purchased while the ad was loading: no ad, but the caller still has to move on
            val callback = pendingAdCallback
            pendingAdCallback = null
            callback?.onNextAction()
        }
    }

    /**
     * Show pending ad with a brief welcome dialog.
     * Used when ad was loaded while app was in background.
     */
    private fun showPendingAdWithDialog(activity: Activity, callback: AdManagerCallback?) {
        if (activity.isFinishing || activity.isDestroyed) {
            callback?.onNextAction()
            return
        }

        // Double-check interstitial isn't showing (could have started between onStart check and now)
        if (AdManager.getInstance().isAdOrDialogShowing()) {
            Log.d(LOG_TAG, "Skipping pending ad dialog - interstitial is showing")
            callback?.onNextAction()
            return
        }

        // Honor the same gates as showAdIfAvailable - this path previously bypassed
        // both, so a pending ad could appear over an excluded activity (splash, PIN)
        // or during a flow protected by disableAppOpenAdsTemporarily() (e.g. payment).
        // The loaded ad stays cached for the next legitimate show opportunity.
        if (isActivityExcluded(activity::class.java)) {
            Log.d(LOG_TAG, "Skipping pending ad - activity is excluded from app open ads")
            callback?.onNextAction()
            return
        }
        if (skipNextAd.getAndSet(false)) {
            Log.d(LOG_TAG, "Skipping pending ad - skipNextAd was set")
            callback?.onNextAction()
            return
        }

        // Show welcome dialog again
        val dialogViews = showWelcomeBackDialog(activity)
        currentWelcomeDialog = dialogViews

        // Show the ad after a brief delay (let dialog appear first)
        Handler(Looper.getMainLooper()).postDelayed({
            // Check again before showing - interstitial might have appeared
            if (AdManager.getInstance().isAdOrDialogShowing()) {
                Log.d(LOG_TAG, "Cancelling pending ad - interstitial appeared")
                animateDialogDismissal(dialogViews) {
                    currentWelcomeDialog = null
                    callback?.onNextAction()
                }
                return@postDelayed
            }

            val hasAdToShow = appOpenAd != null || (useWaterfall && appOpenWaterfall?.isAdReady() == true)
            if (!activity.isFinishing && !activity.isDestroyed && hasAdToShow) {
                Log.d(LOG_TAG, "Showing pending ad after dialog")
                if (useWaterfall) {
                    showWaterfallLoadedAd(activity, callback)
                } else {
                    showLoadedAd(activity, callback)
                }
            } else {
                // Dismiss dialog if can't show ad
                animateDialogDismissal(dialogViews) {
                    currentWelcomeDialog = null
                    callback?.onNextAction()
                }
            }
        }, 500) // 500ms delay to let dialog appear
    }

    override fun onStop(owner: LifecycleOwner) {
        isAppInForeground.set(false)
        hasBeenBackgrounded.set(true)
        Log.d(LOG_TAG, "onStop - app went to background")

        // Prefetch ad in background so it's ready when user returns
        // Only when appOpenFetchFreshAd is false (not fetching fresh on start).
        // Also refreshes a cached ad that has gone stale (appOpenAdFreshnessThreshold).
        if (!AdManageKitConfig.appOpenFetchFreshAd &&
            !BillingConfig.getPurchaseProvider().isPurchased() &&
            !isCachedAdFresh() && !isLoading.get()
        ) {
            // Discard a stale cached ad so the prefetch actually replaces it
            // (the fetch paths skip loading while an ad is present)
            if (isAdAvailable()) {
                if (useWaterfall) {
                    appOpenWaterfall?.destroy()
                    appOpenWaterfall = null
                } else {
                    appOpenAd = null
                }
                adLoadTime = 0L
            }
            Log.d(LOG_TAG, "onStop - prefetching ad for next foreground")
            fetchAd()
        }
    }

    // =================== SCREEN/FRAGMENT TAG EXCLUSIONS (v3.2.0+) ===================

    /**
     * Set the current screen tag for single-activity apps.
     * Call this when navigating between screens/fragments.
     *
     * Example with Navigation Component:
     * ```kotlin
     * navController.addOnDestinationChangedListener { _, destination, _ ->
     *     appOpenManager.setCurrentScreenTag(destination.label?.toString())
     * }
     * ```
     *
     * @param tag The current screen tag (e.g., destination label, fragment name)
     */
    fun setCurrentScreenTag(tag: String?) {
        currentScreenTag = tag
        Log.d(LOG_TAG, "Current screen tag set to: $tag")
    }

    /**
     * Get the current screen tag.
     */
    fun getCurrentScreenTag(): String? = currentScreenTag

    /**
     * Exclude a screen tag from showing app open ads.
     *
     * @param tag The screen tag to exclude
     */
    fun excludeScreenTag(tag: String) {
        synchronized(excludedScreenTags) {
            excludedScreenTags.add(tag)
        }
        Log.d(LOG_TAG, "Excluded screen tag: $tag")
    }

    /**
     * Exclude multiple screen tags from showing app open ads.
     *
     * @param tags The screen tags to exclude
     */
    fun excludeScreenTags(vararg tags: String) {
        synchronized(excludedScreenTags) {
            excludedScreenTags.addAll(tags)
        }
        Log.d(LOG_TAG, "Excluded screen tags: ${tags.joinToString()}")
    }

    /**
     * Re-include a previously excluded screen tag.
     *
     * @param tag The screen tag to include
     */
    fun includeScreenTag(tag: String) {
        synchronized(excludedScreenTags) {
            excludedScreenTags.remove(tag)
        }
        Log.d(LOG_TAG, "Included screen tag: $tag")
    }

    /**
     * Clear all screen tag exclusions.
     */
    fun clearScreenTagExclusions() {
        synchronized(excludedScreenTags) {
            excludedScreenTags.clear()
        }
        Log.d(LOG_TAG, "Cleared all screen tag exclusions")
    }

    /**
     * Set a provider function that returns the current fragment tag.
     * This is called automatically when checking if ads should be shown.
     *
     * Example:
     * ```kotlin
     * appOpenManager.setFragmentTagProvider {
     *     supportFragmentManager.fragments.lastOrNull()?.tag
     * }
     * ```
     *
     * @param provider A function that returns the current fragment tag, or null
     */
    fun setFragmentTagProvider(provider: (() -> String?)?) {
        fragmentTagProvider = provider
        Log.d(LOG_TAG, "Fragment tag provider ${if (provider != null) "set" else "cleared"}")
    }

    /**
     * Exclude a fragment tag from showing app open ads.
     *
     * @param tag The fragment tag to exclude
     */
    fun excludeFragmentTag(tag: String) {
        synchronized(excludedFragmentTags) {
            excludedFragmentTags.add(tag)
        }
        Log.d(LOG_TAG, "Excluded fragment tag: $tag")
    }

    /**
     * Exclude multiple fragment tags from showing app open ads.
     *
     * @param tags The fragment tags to exclude
     */
    fun excludeFragmentTags(vararg tags: String) {
        synchronized(excludedFragmentTags) {
            excludedFragmentTags.addAll(tags)
        }
        Log.d(LOG_TAG, "Excluded fragment tags: ${tags.joinToString()}")
    }

    /**
     * Re-include a previously excluded fragment tag.
     *
     * @param tag The fragment tag to include
     */
    fun includeFragmentTag(tag: String) {
        synchronized(excludedFragmentTags) {
            excludedFragmentTags.remove(tag)
        }
        Log.d(LOG_TAG, "Included fragment tag: $tag")
    }

    // =================== TEMPORARY DISABLE/ENABLE ===================

    /**
     * Temporarily disable app open ads.
     * Useful during critical user flows (e.g., payment, onboarding).
     *
     * Call [enableAppOpenAds] to re-enable.
     */
    fun disableAppOpenAdsTemporarily() {
        skipNextAd.set(true)
        Log.d(LOG_TAG, "App open ads temporarily disabled")
    }

    /**
     * Re-enable app open ads after temporary disable.
     */
    fun enableAppOpenAds() {
        skipNextAd.set(false)
        Log.d(LOG_TAG, "App open ads re-enabled")
    }

    /**
     * Check if app open ads are currently enabled.
     */
    fun areAppOpenAdsEnabled(): Boolean = !skipNextAd.get()

}
