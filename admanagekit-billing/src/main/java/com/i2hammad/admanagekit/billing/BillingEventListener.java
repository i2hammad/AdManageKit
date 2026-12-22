package com.i2hammad.admanagekit.billing;

import androidx.annotation.NonNull;

/**
 * Billing events that {@link PurchaseListener} can only express as text.
 *
 * <p>Set it with {@link AppPurchase#setBillingEventListener}. It works next to
 * {@link PurchaseListener}, which keeps receiving everything it did before. Every method is
 * optional and runs on the main thread.
 *
 * @since 4.4.19
 */
public interface BillingEventListener {

    /** A purchase, acknowledgment or consumption failed. */
    default void onBillingError(@NonNull BillingError error) {
    }

    /**
     * The user chose a payment method that completes later, such as cash at a store. Do not
     * grant anything yet: {@link PurchaseListener#onProductPurchased} follows once it is paid
     * while the app runs, and the next launch restores it otherwise.
     */
    default void onPurchasePending(@NonNull PurchaseResult purchase) {
    }
}
