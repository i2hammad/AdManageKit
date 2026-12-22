# Billing Integration

AdManageKit provides a comprehensive billing integration module (`admanagekit-billing`) that simplifies Google Play Billing Library v9 implementation.

## Quick Start

### 1. Add Dependency

```groovy
implementation 'com.github.i2hammad.AdManageKit:ad-manage-kit-billing:v4.4.18'
implementation 'com.github.i2hammad.AdManageKit:ad-manage-kit-core:v4.4.18'
```

### 2. Define Products

```kotlin
val products = listOf(
    // Consumable (coins, gems)
    PurchaseItem("coins_100", TYPE_IAP.PURCHASE, PurchaseCategory.CONSUMABLE),

    // Lifetime premium (disables ads)
    PurchaseItem("lifetime", TYPE_IAP.PURCHASE, PurchaseCategory.LIFETIME_PREMIUM),

    // Remove ads only
    PurchaseItem("remove_ads", TYPE_IAP.PURCHASE, PurchaseCategory.REMOVE_ADS),

    // Subscription with trial
    PurchaseItem("premium_monthly", "free_trial", TYPE_IAP.SUBSCRIPTION)
)
```

### 3. Initialize

```kotlin
class MyApp : Application() {
    override fun onCreate() {
        super.onCreate()

        // Inject your build state (a library AAR always has BuildConfig.DEBUG = false).
        // In debug builds this registers a test product and routes purchase()/subscribe()
        // to the dev purchase bottom sheet instead of the real Play flow. Call BEFORE initBilling.
        AppPurchase.getInstance().setDebugMode(BuildConfig.DEBUG)

        AppPurchase.getInstance().initBilling(this, products)
    }
}
```

> **Acknowledgment is automatic.** `AppPurchase` acknowledges every `PURCHASED`
> purchase before firing its callbacks, on both the new-purchase and restore
> paths — preventing Google Play's 3-day auto-refund of unacknowledged purchases.
> Only `PurchaseState.PURCHASED` grants entitlement (pending purchases do not).
> Consumables still require a manual `consumePurchase(productId)` after granting.

> **Pending purchases need one thing from you (v4.4.3).** A pending order (cash,
> bank transfer, parental approval) can complete hours or days later, while your
> app is closed. `onPurchasesUpdated` only fires if the app happens to be
> running, so Play requires apps to re-query owned purchases on every foreground.
> `AppPurchase` queries on billing init; if your process stays alive across the
> transition, that never runs again — so call `refreshPurchases()` from your main
> activity's `onResume()`:
>
> ```kotlin
> override fun onResume() {
>     super.onResume()
>     AppPurchase.getInstance().refreshPurchases()
> }
> ```
>
> It acknowledges every unacknowledged `PURCHASED` purchase it finds, which is
> what stops a completed pending order from being auto-cancelled on day 3.

### 4. Make Purchases

```kotlin
// In-app purchase
AppPurchase.getInstance().purchase(activity, "remove_ads")

// Subscription
AppPurchase.getInstance().subscribe(activity, "premium_monthly")
```

### 5. Check Purchase Status

```kotlin
if (AppPurchase.getInstance().isPurchased()) {
    // User has premium (subscription, lifetime, or remove_ads)
}
```

### 6. Product Metadata (v3.4.1+)

```kotlin
val billing = AppPurchase.getInstance()
val name = billing.getProductName("premium_monthly")           // "Monthly Premium"
val description = billing.getProductDescription("premium_monthly")
val hasTrial = billing.hasFreeTrial("premium_monthly")         // true/false
val period = billing.getBillingPeriod("premium_monthly")       // "P1M"
```

### 7. Structured Offers (v3.5.7+)

For multi-offer subscriptions, use `OfferInfo` to read each offer's trial,
introductory, and base phases without parsing `ProductDetails` manually:

```kotlin
val trial = billing.getTrialOffer("premium_yearly")
trial?.let {
    badge.text = "Free for ${it.trialPeriod}"        // "P7D"
    price.text = "${it.basePrice} / ${it.billingPeriod}"
}

val base = billing.getBaseOffer("premium_yearly")    // non-promo offer
val all  = billing.getOffers("premium_yearly")       // every offer
```

### 8. Buy a Specific Offer (v4.4.0+)

`subscribe(activity, subsId)` picks the offer for you (the configured `trialId`,
else Play's *last* offer), so on a multi-offer product it can charge for the
wrong plan. Pass the offer the user actually tapped:

```kotlin
val offers = billing.getOffers("premium_sub")
billing.subscribe(activity, offers[selectedIndex])   // exactly this plan
```

See [[Subscription Offers]] for offer lookup, price normalization, savings
badges, trial eligibility, and one-time product offers.

### 9. Diagnose an Empty Paywall (v4.4.0+)

```kotlin
billing.setProductDetailsListener(object : ProductDetailsListener {
    override fun onProductDetailsLoaded(
        productType: String,
        loaded: List<ProductDetails>,
        unfetched: List<UnfetchedProduct>,
    ) {
        unfetched.forEach { Log.e("Billing", "${it.productId}: status ${it.statusCode}") }
    }
    override fun onProductDetailsFailed(productType: String, responseCode: Int, debugMessage: String?) { }
})
```

Register it **before** `initBilling`. Products land in `unfetched` when the id is
misspelled, the product is inactive in Play Console, or the signed-in account
cannot see the release track. `isProductDetailsLoaded(id)` and
`areAllProductDetailsLoaded()` distinguish "missing" from "not loaded yet".

### 10. Fraud Prevention & EU Disclosure (v4.4.0+)

```kotlin
// Google-recommended hashed identifiers — never raw account data. Max 64 chars.
billing.setObfuscatedAccountId(sha256(userId))
billing.setObfuscatedProfileId(sha256(profileId))

// Required EU disclosure when prices are personalized per user.
billing.setOfferPersonalized(true)
```

Applied to every flow the library launches (`purchase`, `subscribe`,
`updateSubscription`). Set after sign-in; pass `null` on sign-out.

### 11. Errors With a Reason (v4.4.19+)

`PurchaseListener.displayErrorMessage` only carries text. `BillingEventListener` adds
Play's codes, so the app can react to the cause. Both listeners work side by side.

```kotlin
billing.setBillingEventListener(object : BillingEventListener {
    override fun onBillingError(error: BillingError) {
        when {
            error.isInsufficientFunds -> showCheaperPlan()
            error.isUserIneligible -> showBaseOffer()
            error.isRetryable -> showTryAgain()
        }
    }

    override fun onPurchasePending(purchase: PurchaseResult) {
        showMessage("Waiting for your payment")   // grant nothing yet
    }
})

billing.hasPendingPurchase("premium_lifetime")    // also true after an app restart
billing.pendingPurchases
```

A user closing the purchase sheet is not an error; it stays in `onUserCancelBilling`.

### 12. Cancel or Restore a Subscription in the App (v4.4.19+)

```kotlin
// Show a button only for what Play allows on this device and subscription
val actions = billing.getSubscriptionActions("premium_monthly")
cancelButton.isVisible = SubscriptionManagementAction.CANCEL in actions
restoreButton.isVisible = SubscriptionManagementAction.RESTORE in actions

billing.manageSubscription(activity, "premium_monthly", SubscriptionManagementAction.CANCEL) { code ->
    refreshUi()   // the subscription is already re-read here
}

// Play's own page: works everywhere, and is the fallback when the set is empty
billing.openSubscriptionCenter(activity, "premium_monthly")
```

Play shows its own confirmation. A cancelled subscription stays active until it expires.
`onProductPurchased` is not called for these changes.

### 13. Several Products in One Purchase (v4.4.19+)

```kotlin
// A subscription with add-ons
val base = billing.getBaseOffer("premium_monthly")
val extra = billing.getBaseOffer("cloud_monthly")
if (base != null && extra != null) {
    billing.subscribeWithAddOns(activity, base, listOf(extra))
}

// A bundle of one-time products
val bundle = listOf("theme_pack", "font_pack").mapNotNull { billing.getBestOneTimeOffer(it) }
billing.purchaseTogether(activity, bundle)
```

`onProductPurchased` fires once for the purchase, `onNewPurchase` once per product. Add-ons
must renew with the same billing period as the base, prepaid plans cannot be combined, and
Play does not offer add-ons in South Korea. Do not mix consumables with permanent products.

### 14. Country and Device Support (v4.4.19+)

```kotlin
billing.getBillingCountry { code -> if (code == "PK") showLocalOffer() }   // null if unavailable
billing.isFeatureSupported(BillingClient.FeatureType.IN_APP_MESSAGING)
offer.isPrepaid   // paid once, does not renew; buy it again to extend
```

## Pages

- [[Purchase Categories]] - Product classification system
- [[Subscription Offers]] - Offers, trials, intro pricing, price comparison
- [[Consumable Products]] - Handling consumables with manual consumption
- [[Subscriptions]] - Subscription lifecycle management
- [[Subscription Upgrades]] - Upgrade/downgrade handling
- [[Purchase History]] - Tracking purchases with PurchaseHistoryListener
- [[PurchaseResult API]] - Full API reference for PurchaseResult
- [[Server Verification]] - Server-side purchase verification
