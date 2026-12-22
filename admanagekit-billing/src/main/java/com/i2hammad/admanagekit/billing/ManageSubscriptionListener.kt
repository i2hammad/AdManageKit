package com.i2hammad.admanagekit.billing

/**
 * Receives the outcome of [AppPurchase.manageSubscription].
 *
 * @since 4.4.19
 */
fun interface ManageSubscriptionListener {
    /**
     * Called on the main thread once Play's screen is closed. On success [AppPurchase] has
     * already re-read the subscription, and Play has shown its own confirmation.
     *
     * @param responseCode a [com.android.billingclient.api.BillingClient.BillingResponseCode]:
     * `OK` when the change was made, `USER_CANCELED` when the user backed out.
     */
    fun onManageSubscriptionFinished(responseCode: Int)
}
