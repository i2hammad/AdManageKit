package com.i2hammad.admanagekit.billing

/**
 * Receives the answer of [AppPurchase.getBillingCountry].
 *
 * @since 4.4.19
 */
fun interface BillingCountryListener {
    /**
     * @param countryCode ISO-3166-1 alpha-2 code of the user's Play country (e.g. `"PK"`), or
     * null when Play did not answer. Called on the main thread.
     */
    fun onBillingCountry(countryCode: String?)
}
