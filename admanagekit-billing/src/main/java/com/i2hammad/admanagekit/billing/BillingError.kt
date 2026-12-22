package com.i2hammad.admanagekit.billing

import com.android.billingclient.api.BillingClient.BillingResponseCode
import com.android.billingclient.api.BillingClient.OnPurchasesUpdatedSubResponseCode
import com.android.billingclient.api.BillingResult

/**
 * Why a billing operation failed, with Play's own codes instead of a display string.
 *
 * Delivered through [BillingEventListener.onBillingError]. A user closing the purchase
 * sheet is not an error; that stays in [PurchaseListener.onUserCancelBilling].
 *
 * @property operation what was being attempted.
 * @property responseCode a [BillingResponseCode].
 * @property subResponseCode an [OnPurchasesUpdatedSubResponseCode]; 0 when Play gave no
 * further reason.
 * @property debugMessage Play's message, for logs only. Never show it to users.
 * @property productId the product concerned, or null when it is not known.
 * @since 4.4.19
 */
data class BillingError(
    val operation: Operation,
    val responseCode: Int,
    val subResponseCode: Int,
    val debugMessage: String,
    val productId: String?,
) {
    enum class Operation { PURCHASE, ACKNOWLEDGE, CONSUME }

    /** The payment was declined because the user's balance is too low. */
    val isInsufficientFunds: Boolean
        get() = subResponseCode == OnPurchasesUpdatedSubResponseCode.PAYMENT_DECLINED_DUE_TO_INSUFFICIENT_FUNDS

    /** The user does not qualify for the offer. Sell them the base offer instead. */
    val isUserIneligible: Boolean
        get() = subResponseCode == OnPurchasesUpdatedSubResponseCode.USER_INELIGIBLE

    /** The user already owns it. [AppPurchase] re-checks ownership by itself. */
    val isAlreadyOwned: Boolean
        get() = responseCode == BillingResponseCode.ITEM_ALREADY_OWNED

    /** A temporary problem (network, Play service): offering "Try again" makes sense. */
    val isRetryable: Boolean
        get() = when (responseCode) {
            BillingResponseCode.NETWORK_ERROR,
            BillingResponseCode.SERVICE_DISCONNECTED,
            BillingResponseCode.SERVICE_UNAVAILABLE,
            -> true
            BillingResponseCode.ERROR ->
                subResponseCode == OnPurchasesUpdatedSubResponseCode.NO_APPLICABLE_SUB_RESPONSE_CODE
            else -> false
        }

    internal companion object {
        @JvmStatic
        fun from(operation: Operation, result: BillingResult, productId: String?) = BillingError(
            operation = operation,
            responseCode = result.responseCode,
            subResponseCode = result.onPurchasesUpdatedSubResponseCode,
            debugMessage = result.debugMessage,
            productId = productId?.takeIf { it.isNotEmpty() },
        )
    }
}
