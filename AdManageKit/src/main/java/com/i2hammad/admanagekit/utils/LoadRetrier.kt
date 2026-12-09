package com.i2hammad.admanagekit.utils

import com.i2hammad.admanagekit.config.AdManageKitConfig
import java.util.concurrent.ConcurrentHashMap

/**
 * Counts and schedules the automatic retries of failed loads, per ad unit.
 *
 * A retry goes through the same load function as a load the app asked for, so that function has
 * to say which one it is: only the app's own load starts a new count. Resetting the count on a
 * retry makes every failure look like the first one, and an ad unit with no fill is then
 * requested about once a second for as long as the process lives.
 *
 * Each ad manager owns one instance, so formats never share a count.
 *
 * @since 4.4.17
 */
internal class LoadRetrier {

    private val attempts = ConcurrentHashMap<String, Int>()

    /** Retries used since the app last asked for [adUnitId] or it last filled. */
    fun attemptsFor(adUnitId: String): Int = attempts[adUnitId] ?: 0

    /** Call right before requesting the ad. Drops a pending retry, which this load replaces. */
    fun onLoadStarted(adUnitId: String, isRetry: Boolean) {
        AdRetryManager.getInstance().cancelRetry(adUnitId)
        if (!isRetry) attempts.remove(adUnitId)
    }

    fun onLoaded(adUnitId: String) {
        attempts.remove(adUnitId)
    }

    /**
     * Schedules [retry] if retries are on and [AdManageKitConfig.maxRetryAttempts] is not used up.
     * [retry] must load with `isRetry = true`. Returns whether a retry was scheduled.
     */
    fun onLoadFailed(adUnitId: String, retry: () -> Unit): Boolean {
        if (!AdManageKitConfig.autoRetryFailedAds) return false
        val attempt = attemptsFor(adUnitId)
        if (attempt >= AdManageKitConfig.maxRetryAttempts) return false
        if (AdRetryManager.getInstance().hasActiveRetry(adUnitId)) return false

        attempts[adUnitId] = attempt + 1
        AdRetryManager.getInstance().scheduleRetry(adUnitId = adUnitId, attempt = attempt, retryAction = retry)
        return true
    }

    fun reset() {
        attempts.clear()
    }
}
