# AppPurchase - Complete Billing Integration Guide

`AppPurchase` is a comprehensive wrapper for Google Play Billing Library v9, providing simplified APIs for in-app purchases, subscriptions, and purchase management.

## Table of Contents

- [Setup](#setup)
- [Product Configuration](#product-configuration)
- [Making Purchases](#making-purchases)
- [Consumable Products](#consumable-products)
- [Subscriptions](#subscriptions)
- [Subscription Upgrade/Downgrade](#subscription-upgradedowngrade)
- [Purchase State Checking](#purchase-state-checking)
- [Purchase History Tracking](#purchase-history-tracking)
- [Server-Side Verification](#server-side-verification)
- [Account Hold & Payment Recovery](#account-hold--payment-recovery)
- [Diagnostics & Flow Configuration](#diagnostics--flow-configuration)
- [Errors, Bundles & Subscription Management](#errors-bundles--subscription-management)
- [Best Practices](#best-practices)

---

## Setup

### 1. Add Dependencies

```groovy
implementation 'com.github.i2hammad.AdManageKit:ad-manage-kit-billing:v4.5.0'
implementation 'com.github.i2hammad.AdManageKit:ad-manage-kit-core:v4.5.0'
```

### 2. Initialize in Application Class

```kotlin
class MyApp : Application() {
    override fun onCreate() {
        super.onCreate()

        // Define your products
        val purchaseItems = listOf(
            // Consumables
            PurchaseItem("coins_100", TYPE_IAP.PURCHASE, PurchaseCategory.CONSUMABLE),
            PurchaseItem("coins_500", TYPE_IAP.PURCHASE, PurchaseCategory.CONSUMABLE),

            // One-time purchases
            PurchaseItem("remove_ads", TYPE_IAP.PURCHASE, PurchaseCategory.REMOVE_ADS),
            PurchaseItem("lifetime_premium", TYPE_IAP.PURCHASE, PurchaseCategory.LIFETIME_PREMIUM),
            PurchaseItem("unlock_levels", TYPE_IAP.PURCHASE, PurchaseCategory.FEATURE_UNLOCK),

            // Subscriptions (with optional trial offer ID)
            PurchaseItem("premium_monthly", "free_trial_7d", TYPE_IAP.SUBSCRIPTION),
            PurchaseItem("premium_yearly", "free_trial_14d", TYPE_IAP.SUBSCRIPTION)
        )

        // Enable debug behaviour in debug builds (see Debug Mode below).
        // A library AAR always compiles with BuildConfig.DEBUG = false, so the
        // host app must inject its own build state BEFORE initBilling.
        AppPurchase.getInstance().setDebugMode(BuildConfig.DEBUG)

        // Initialize billing
        AppPurchase.getInstance().initBilling(this, purchaseItems)
    }
}
```

### 3. Debug Mode

`AppPurchase` cannot read the host app's `BuildConfig.DEBUG` (a library AAR is
always built with it `false`), so inject your build state explicitly:

```kotlin
// Call BEFORE initBilling()
AppPurchase.getInstance().setDebugMode(BuildConfig.DEBUG)
```

When debug mode is on:
- A legacy test product is registered in `initBilling()`
- `purchase()` / `subscribe()` show the **dev purchase bottom sheet** instead of
  the real Google Play billing flow, so you can simulate purchases without a
  signed release on a Play test track

Leave it off (the default) in release builds.

---

## Product Configuration

### Purchase Categories

| Category | Description | Disables Ads | Can Re-purchase |
|----------|-------------|--------------|-----------------|
| `CONSUMABLE` | Coins, gems, credits | No | Yes (after consume) |
| `FEATURE_UNLOCK` | Level packs, themes | No | No |
| `LIFETIME_PREMIUM` | Permanent premium | Yes | No |
| `REMOVE_ADS` | Ad removal only | Yes | No |

### Creating PurchaseItems

```kotlin
// Consumable product
PurchaseItem("coins_100", TYPE_IAP.PURCHASE, PurchaseCategory.CONSUMABLE)

// Remove ads
PurchaseItem("remove_ads", TYPE_IAP.PURCHASE, PurchaseCategory.REMOVE_ADS)

// Lifetime premium
PurchaseItem("lifetime_premium", TYPE_IAP.PURCHASE, PurchaseCategory.LIFETIME_PREMIUM)

// Feature unlock (doesn't disable ads)
PurchaseItem("unlock_themes", TYPE_IAP.PURCHASE, PurchaseCategory.FEATURE_UNLOCK)

// Subscription with free trial offer
PurchaseItem("premium_monthly", "free_trial_offer", TYPE_IAP.SUBSCRIPTION)

// Subscription without trial
PurchaseItem("premium_yearly", null, TYPE_IAP.SUBSCRIPTION)
```

---

## Making Purchases

> **Acknowledgment is automatic.** You never call `acknowledgePurchase()`
> yourself. `AppPurchase` acknowledges every `PURCHASED` purchase before it
> fires `onProductPurchased` / `onNewPurchase`, on both the new-purchase path
> and on every restore/query path (`verifyPurchased()`,
> `updatePurchaseStatus()`, `refreshPurchases()`). This prevents Google Play's
> 3-day auto-refund of unacknowledged purchases. For **consumables** you still
> call `consumePurchase(productId)` after granting items — consuming both lets
> the item be bought again and satisfies Play's acknowledgment requirement.

> **Pending purchases need one thing from you.** A pending order (cash, bank
> transfer, parental approval) can complete hours or days later, while your app
> is closed. `onPurchasesUpdated` only fires if the app happens to be running,
> so Play requires apps to re-query owned purchases on every foreground.
> `AppPurchase` queries on billing init; if your process stays alive across the
> transition, that never runs again — so call `refreshPurchases()` from your
> main activity's `onResume()`:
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

### In-App Products

```kotlin
// Set purchase listener
AppPurchase.getInstance().setPurchaseListener(object : PurchaseListener {
    override fun onProductPurchased(orderId: String?, originalJson: String?) {
        // Purchase successful
        Log.d("Billing", "Purchased! Order: $orderId")
    }

    override fun displayErrorMessage(errorMessage: String?) {
        Toast.makeText(context, errorMessage, Toast.LENGTH_SHORT).show()
    }

    override fun onUserCancelBilling() {
        Log.d("Billing", "User cancelled")
    }
})

// Make purchase
val result = AppPurchase.getInstance().purchase(activity, "remove_ads")
```

### Subscriptions

```kotlin
// Subscribe
val result = AppPurchase.getInstance().subscribe(activity, "premium_monthly")
```

### Get Product Prices

```kotlin
// Get formatted price
val price = AppPurchase.getInstance().getPrice("remove_ads")  // "$2.99"
val subPrice = AppPurchase.getInstance().getPriceSub("premium_monthly")  // "$9.99/month"
```

### Product Metadata (v3.4.1+)

Retrieve Play Console localized product information — no local translations needed:

```kotlin
val billing = AppPurchase.getInstance()

// Product names (localized by Google based on device language)
val title = billing.getProductTitle("premium_monthly")        // "Monthly Premium (My App)"
val name = billing.getProductName("premium_monthly")           // "Monthly Premium"
val description = billing.getProductDescription("premium_monthly")

// Raw ProductDetails for anything not covered above
val details = billing.getProductDetails("premium_monthly")
```

### Free Trial & Billing Period (v3.4.1+)

```kotlin
val billing = AppPurchase.getInstance()

// Check for free trial
if (billing.hasFreeTrial("premium_monthly")) {
    val trialPeriod = billing.getFreeTrialPeriod("premium_monthly")  // "P7D"
    showTrialBadge(trialPeriod)
}

// Get billing cycle
val period = billing.getBillingPeriod("premium_monthly")  // "P1M", "P1Y", etc.
```

| Method | Returns | Example |
|--------|---------|---------|
| `getProductTitle(id)` | `String?` | `"Monthly Premium (My App)"` |
| `getProductName(id)` | `String?` | `"Monthly Premium"` |
| `getProductDescription(id)` | `String?` | `"Unlock all premium features"` |
| `getProductDetails(id)` | `ProductDetails?` | Raw object |
| `hasFreeTrial(id)` | `boolean` | `true` / `false` |
| `getFreeTrialPeriod(id)` | `String?` | `"P7D"` |
| `getBillingPeriod(id)` | `String?` | `"P1M"` |
| `getIntroductorySubPrice(id)` | `String` | `"$1.99"` |

### Structured Offer API (v3.5.7+)

For products with multiple offers (e.g. a base plan plus a trial offer plus an
introductory offer), the flat helpers above only return one value per product.
Use `OfferInfo` to enumerate every offer and read trial / intro / base phases
without walking `ProductDetails` yourself.

```kotlin
val billing = AppPurchase.getInstance()

// All offers attached to a subscription
for (offer in billing.getOffers("premium_yearly")) {
    Log.d("IAP", "${offer.basePlanId}/${offer.offerId} " +
            "trial=${offer.isFreeTrial} (${offer.trialPeriod}) " +
            "intro=${offer.introPrice} base=${offer.basePrice}/${offer.billingPeriod}")
}

// Render a single offer (e.g. the trial one) in the paywall
billing.getTrialOffer("premium_yearly")?.let { trial ->
    trialBadge.text = "Free for ${trial.trialPeriod}"
    priceAfterTrial.text = "${trial.basePrice} / ${trial.billingPeriod}"
}

// Fall back to the plain base offer when no trial is available
val base = billing.getBaseOffer("premium_yearly")
priceLabel.text = base?.basePrice.orEmpty()
```

`OfferInfo` classifies pricing phases by recurrence and price (free trial =
`priceAmountMicros == 0` + `FINITE_RECURRING`; intro = paid `FINITE_RECURRING`;
base = `INFINITE_RECURRING`), so it works correctly even when an offer has all
three phases in a non-standard order.

### Buying a Specific Offer (v4.4.0+)

Enumerating offers is only half the job — the paywall must then buy the one the
user tapped. `subscribe(activity, subsId)` resolves the offer token itself (the
configured `trialId`, else Play's *last* offer), so on a multi-offer product it
can charge for the wrong plan. Pass the offer explicitly instead:

```kotlin
val offers = billing.getOffers("premium_sub")
// …render offers, user picks one…
billing.subscribe(activity, offers[selectedIndex])

// Or by raw token
billing.subscribe(activity, "premium_sub", offer.offerToken)

// One-time products work the same way
billing.purchase(activity, oneTimeOffer)

// Upgrades onto a specific base plan
billing.updateSubscription(
    activity, "premium_yearly", offer.offerToken, oldToken,
    AppPurchase.SubscriptionReplacementMode.CHARGE_PRORATED_PRICE
)
```

### Finding an Offer (v4.4.0+)

```kotlin
billing.getIntroOffer("premium_sub")                   // first offer with an intro price
billing.getOfferById("premium_sub", "winback_50")      // by Play Console offer id
billing.getOfferByBasePlanId("premium_sub", "yearly")  // by base plan id
billing.getOfferByTag("premium_sub", "popular")        // by Play Console offer tag
billing.getOffersByTag("premium_sub", "seasonal")      // all offers with a tag
billing.getBestValueOffer("premium_sub")               // lowest cost per month
billing.getCheapestFirstCycleOffer("premium_sub")      // cheapest way in
```

Offer **tags** are the most useful of these: tag offers in the Play Console and
select them by tag, and the paywall can be re-targeted without an app update.

### Comparing Prices Across Cadences (v4.4.0+)

Play returns billing periods as raw ISO-8601 (`"P1M"`, `"P1Y"`). `BillingPeriod`
parses them and normalizes prices so plans of different cadences compare fairly:

```kotlin
val period = BillingPeriod.parse("P1Y")!!
period.unit          // Unit.YEAR
period.count         // 1 → resources.getQuantityString(R.plurals.years, count, count)
period.totalMonths   // 12.0
period.format()      // "1 year" (English convenience; localize via unit + count)
```

`OfferInfo` exposes the derived values a paywall renders directly:

```kotlin
offer.firstCyclePrice       // what the user pays today: "Free", "$1.99" or "$9.99"
offer.pricePerMonthMicros   // yearly plan normalized for comparison
offer.introDiscountPercent  // 80
offer.trialDays             // 7
offer.introTotalDays        // full promo window (cycle length × cycle count)
offer.isBaseOffer           // no trial, no intro
offer.hasTag("popular")
```

Plus the two strings almost every paywall needs:

```kotlin
billing.getSavingsPercent("premium_monthly", "premium_yearly")  // 50 → "Save 50%"
billing.getFormattedPricePerMonth("premium_yearly")             // "$5.00"
```

Both compare **base** offers, so trial and intro phases don't distort the badge.

### Trial Eligibility (v4.4.0+)

Google Play filters offers per account — a user who already used a trial simply
doesn't receive that offer. So the presence of a trial offer *is* the eligibility
signal:

```kotlin
subscribeButton.text = if (billing.isEligibleForFreeTrial("premium_sub")) {
    "Start ${billing.getFreeTrialPeriod("premium_sub")?.let { BillingPeriod.formatOf(it) }} free trial"
} else {
    "Subscribe"
}
```

This stops the paywall promising a trial the user cannot claim and then having
Play charge them immediately. `isEligibleForIntroPrice(productId)` is the
equivalent check for introductory pricing.

### One-Time Product Offers (v4.4.0+)

Play Billing 9 lets a one-time product carry several offers — a full price plus a
launch discount, a rental, a pre-order, or a limited-quantity drop. The legacy
`getOneTimePurchaseOfferDetails()` exposes only one of them:

```kotlin
for (offer in billing.getOneTimeOffers("remove_ads")) {
    offer.effectiveDiscountPercent  // 30
    offer.fullPriceMicros           // strike-through price
    offer.isRental                  // rentalPeriod / rentalExpirationPeriod
    offer.isPreorder
    offer.isSoldOut                 // limited-quantity drops
    offer.isValidAt()               // validity window
}

billing.getBestOneTimeOffer("remove_ads")  // cheapest currently purchasable
```

---

## Consumable Products

Consumable products require manual consumption after granting items to the user.

### Flow

```
Purchase → Acknowledge → onNewPurchase() → Grant Items → consumePurchase() → onPurchaseConsumed()
```

### Implementation

```kotlin
AppPurchase.getInstance().setPurchaseHistoryListener(object : PurchaseHistoryListener {
    override fun onNewPurchase(productId: String, purchase: PurchaseResult) {
        when (productId) {
            "coins_100" -> {
                // Grant coins to user
                userBalance += 100 * purchase.quantity
                saveUserBalance()

                // Now consume so they can buy again
                AppPurchase.getInstance().consumePurchase(productId)
            }
            "coins_500" -> {
                userBalance += 500 * purchase.quantity
                saveUserBalance()
                AppPurchase.getInstance().consumePurchase(productId)
            }
        }
    }

    override fun onPurchaseConsumed(productId: String, purchase: PurchaseResult) {
        // Optional: Track in analytics
        analytics.logEvent("purchase_consumed", mapOf(
            "product_id" to productId,
            "order_id" to purchase.orderId,
            "quantity" to purchase.quantity
        ))
    }
})
```

### Why Manual Consumption?

1. **Server verification**: Verify purchase on your server before granting items
2. **Error handling**: If granting fails, you can retry without losing the purchase
3. **Analytics**: Track exactly when items are granted vs purchased
4. **Multi-quantity**: Handle purchases with quantity > 1 correctly

---

## Subscriptions

### Checking Subscription Status

```kotlin
// Check if any subscription is active
if (AppPurchase.getInstance().isSubscribed()) {
    showPremiumContent()
}

// Check specific subscription
if (AppPurchase.getInstance().isSubscribed("premium_yearly")) {
    showYearlyBenefits()
}

// Get subscription state
val state = AppPurchase.getInstance().getSubscriptionState("premium_monthly")
when (state) {
    SubscriptionState.ACTIVE -> {
        // Active and will renew
        showPremiumUI()
    }
    SubscriptionState.CANCELLED -> {
        // Cancelled but still has access until expiration
        showRenewalPrompt()
    }
    SubscriptionState.EXPIRED -> {
        // No longer subscribed
        showSubscribeButton()
    }
}
```

### Subscription State Details

| State | Has Access | Will Renew | Detection |
|-------|------------|------------|-----------|
| ACTIVE | Yes | Yes | Client-side |
| CANCELLED | Yes | No | Client-side |
| GRACE_PERIOD | Yes | Pending | Server-side only |
| ON_HOLD | No | Pending | Server-side only |
| PAUSED | No | When resumed | Server-side only |
| EXPIRED | No | No | Client-side |

### Getting Subscription Details

```kotlin
val subscription = AppPurchase.getInstance().getSubscription("premium_monthly")
if (subscription != null) {
    println("Order ID: ${subscription.orderId}")
    println("Purchase Time: ${subscription.getPurchaseTimeFormatted()}")
    println("Will Renew: ${subscription.willSubscriptionRenew()}")
    println("State: ${subscription.getSubscriptionStateString()}")
}

// Get all active subscriptions
val allSubs = AppPurchase.getInstance().getActiveSubscriptions()
for (sub in allSubs) {
    println("${sub.getFirstProductId()}: ${sub.getSubscriptionStateString()}")
}
```

---

## Subscription Upgrade/Downgrade

### Simple Methods

```kotlin
// Upgrade to higher tier (charges price difference immediately)
AppPurchase.getInstance().upgradeSubscription(activity, "premium_yearly")

// Downgrade to lower tier (takes effect at next renewal)
AppPurchase.getInstance().downgradeSubscription(activity, "premium_basic")
```

### Full Control

```kotlin
// Specify source and target subscriptions with proration mode
AppPurchase.getInstance().changeSubscription(
    activity,
    "premium_monthly",    // Current subscription ID
    "premium_yearly",     // New subscription ID
    SubscriptionReplacementMode.CHARGE_PRORATED_PRICE
)
```

### Replacement Modes

| Mode | Best For | Effect |
|------|----------|--------|
| `CHARGE_PRORATED_PRICE` | Upgrades | User pays difference immediately |
| `DEFERRED` | Downgrades | Change at next renewal date |
| `WITH_TIME_PRORATION` | Either | Immediate, remaining value credited |
| `CHARGE_FULL_PRICE` | Either | Immediate, full price charged |
| `WITHOUT_PRORATION` | Either | Immediate, no price change |

### Example: Subscription Tier UI

```kotlin
class SubscriptionActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val currentSub = AppPurchase.getInstance().getActiveSubscriptions().firstOrNull()

        if (currentSub == null) {
            // No subscription - show all options
            showAllSubscriptionOptions()
        } else {
            // Has subscription - show upgrade/downgrade options
            val currentId = currentSub.getFirstProductId()
            when (currentId) {
                "premium_basic" -> showUpgradeOptions()
                "premium_yearly" -> showDowngradeOptions()
                else -> showAllOptions()
            }
        }
    }

    fun onUpgradeClick() {
        AppPurchase.getInstance().changeSubscription(
            this,
            "premium_basic",
            "premium_yearly",
            SubscriptionReplacementMode.CHARGE_PRORATED_PRICE
        )
    }

    fun onDowngradeClick() {
        AppPurchase.getInstance().changeSubscription(
            this,
            "premium_yearly",
            "premium_basic",
            SubscriptionReplacementMode.DEFERRED
        )
    }
}
```

---

## Purchase State Checking

### Check If Ads Should Be Disabled

```kotlin
// Returns true for subscriptions, lifetime premium, or remove ads
if (AppPurchase.getInstance().isPurchased()) {
    hideAds()
}

// Same as isPurchased()
if (AppPurchase.getInstance().shouldDisableAds()) {
    hideAds()
}
```

### Get Active Purchase Type

```kotlin
when (AppPurchase.getInstance().getActivePurchaseType()) {
    PurchaseType.SUBSCRIPTION -> {
        showBadge("Subscriber")
    }
    PurchaseType.LIFETIME_PREMIUM -> {
        showBadge("Lifetime Member")
    }
    PurchaseType.REMOVE_ADS -> {
        // Just ad removal, no premium features
    }
    PurchaseType.NONE -> {
        showPurchasePrompt()
    }
}
```

### Check Specific Products

```kotlin
// Check if product is owned
if (AppPurchase.getInstance().isProductOwned("unlock_themes")) {
    enableThemes()
}

// Check lifetime purchases
if (AppPurchase.getInstance().hasLifetimePremium()) {
    enableAllFeatures()
}

if (AppPurchase.getInstance().hasRemoveAdsPurchase()) {
    hideAds()
}
```

---

## Purchase History Tracking

### Setting Up the Listener

```kotlin
AppPurchase.getInstance().setPurchaseHistoryListener(object : PurchaseHistoryListener {
    override fun onNewPurchase(productId: String, purchase: PurchaseResult) {
        // Called when any purchase is acknowledged
        trackPurchase(productId, purchase)
    }

    override fun onPurchaseConsumed(productId: String, purchase: PurchaseResult) {
        // Called when consumePurchase() completes
        trackConsumption(productId, purchase)
    }
})
```

### PurchaseResult Data Available

```kotlin
override fun onNewPurchase(productId: String, purchase: PurchaseResult) {
    // Basic info
    val orderId = purchase.orderId
    val quantity = purchase.quantity
    val purchaseTime = purchase.purchaseTime

    // Formatted helpers
    val dateStr = purchase.getPurchaseTimeFormatted("yyyy-MM-dd")
    val stateStr = purchase.getPurchaseStateString()

    // Verification data (for server)
    val json = purchase.originalJson
    val signature = purchase.signature

    // Account identifiers
    val accountId = purchase.obfuscatedAccountId
    val profileId = purchase.obfuscatedProfileId

    // Product type
    val isSubscription = purchase.isSubscription()
    val isInApp = purchase.isInApp()
}
```

### Persisting Purchase History

```kotlin
class MyPurchaseTracker : PurchaseHistoryListener {

    private val prefs: SharedPreferences

    override fun onNewPurchase(productId: String, purchase: PurchaseResult) {
        val history = getPurchaseHistory(productId).toMutableList()
        history.add(PurchaseRecord(
            orderId = purchase.orderId ?: "",
            quantity = purchase.quantity,
            purchaseTime = purchase.purchaseTime,
            consumed = false
        ))
        savePurchaseHistory(productId, history)

        // Track total purchases
        val totalPurchases = prefs.getInt("total_$productId", 0)
        prefs.edit().putInt("total_$productId", totalPurchases + purchase.quantity).apply()
    }

    override fun onPurchaseConsumed(productId: String, purchase: PurchaseResult) {
        val history = getPurchaseHistory(productId).toMutableList()
        history.find { it.orderId == purchase.orderId }?.consumed = true
        savePurchaseHistory(productId, history)
    }

    fun getTotalPurchaseCount(productId: String): Int {
        return prefs.getInt("total_$productId", 0)
    }
}
```

---

## Server-Side Verification

### Get Verification Data

```kotlin
AppPurchase.getInstance().setPurchaseHistoryListener(object : PurchaseHistoryListener {
    override fun onNewPurchase(productId: String, purchase: PurchaseResult) {
        if (purchase.hasVerificationData()) {
            // Send to your server
            verifyOnServer(
                productId = productId,
                purchaseToken = purchase.purchaseToken,
                originalJson = purchase.originalJson!!,
                signature = purchase.signature!!
            )
        }
    }
})
```

### Server Verification Flow

```kotlin
suspend fun verifyOnServer(
    productId: String,
    purchaseToken: String,
    originalJson: String,
    signature: String
) {
    val result = api.verifyPurchase(
        productId = productId,
        token = purchaseToken,
        receipt = originalJson,
        signature = signature
    )

    if (result.isValid) {
        // Grant entitlement
        grantProduct(productId)

        // Consume if needed
        if (isConsumable(productId)) {
            AppPurchase.getInstance().consumePurchase(productId)
        }
    } else {
        // Handle invalid purchase
        showError("Purchase verification failed")
    }
}
```

---

## Subscription Expiry Verification

Google Play Billing Library does NOT provide subscription expiry dates client-side. Use server-side verification to get accurate expiry information.

### 1. Set Up Verification Callback

```kotlin
// In Application.onCreate()
AppPurchase.getInstance().setSubscriptionVerificationCallback { packageName, subscriptionId, purchaseToken, listener ->
    // Call your backend API
    yourApi.verifySubscription(packageName, subscriptionId, purchaseToken,
        onSuccess = { expiryTimeMillis ->
            val details = SubscriptionVerificationCallback.SubscriptionDetails.Builder()
                .setExpiryTimeMillis(expiryTimeMillis)
                .setAutoRenewing(true)
                .build()
            listener.onVerified(details)
        },
        onError = { error ->
            listener.onVerificationFailed(error)
        }
    )
}
```

### 2. Verify Subscription

```kotlin
AppPurchase.getInstance().verifySubscription("premium_monthly",
    object : AppPurchase.SubscriptionVerificationListener {
        override fun onVerified(subscription: PurchaseResult) {
            // Expiry data now available
            val expiryDate = subscription.getExpiryTimeFormatted("dd MMM yyyy")
            val daysLeft = subscription.getRemainingDays()
            val isExpired = subscription.isExpired()

            Log.d("Subscription", "Expires: $expiryDate, Days left: $daysLeft")
        }

        override fun onVerificationFailed(errorMessage: String?) {
            Log.e("Subscription", "Failed: $errorMessage")
        }
    }
)
```

### 3. Access Expiry Data

```kotlin
// After verification, data is cached
val expiryMillis = AppPurchase.getInstance().getSubscriptionExpiryTime("premium_monthly")
val expiryFormatted = AppPurchase.getInstance().getSubscriptionExpiryTimeFormatted("premium_monthly")
val daysLeft = AppPurchase.getInstance().getSubscriptionRemainingDays("premium_monthly")
val isExpired = AppPurchase.getInstance().isSubscriptionExpired("premium_monthly")

// Or use PurchaseResult directly
val subscription = AppPurchase.getInstance().getSubscription("premium_monthly")
if (subscription?.isExpiryVerified() == true) {
    val expiryDate = subscription.getExpiryDate()
    val remaining = subscription.getRemainingTime()
}
```

### Backend API

Your server should call Google Play Developer API:

```
GET https://androidpublisher.googleapis.com/androidpublisher/v3/applications/{packageName}/purchases/subscriptionsv2/tokens/{purchaseToken}
```

Response includes `expiryTime`, `subscriptionState`, and more.

---

## Account Hold & Payment Recovery

### Detecting Account Hold (v4.4.0+)

When Google Play cannot charge a subscriber's payment method, the subscription
enters **account hold**. The purchase record still exists, but the user has not
paid and must not keep premium access.

From v4.4.0 this is detected client-side (Play Billing 9); earlier versions
required a server round-trip through the Play Developer API.

```kotlin
billing.hasSubscriptionOnHold()          // any subscription on hold
purchaseResult.isSuspended               // this specific subscription
purchaseResult.subscriptionState         // SubscriptionState.ON_HOLD
```

> **Behavior change in 4.4.0:** `isSubscriptionActive()` returns `false` for an
> on-hold subscription, and `getSubscriptionState()` returns `ON_HOLD` rather
> than `ACTIVE`/`CANCELLED`. This matches Google's requirement. If your app
> deliberately keeps serving on-hold users, check `isSuspended()` explicitly.

> **Behavior change in 4.5.0:** Play now includes on-hold subscriptions in its answers, so
> `isPurchased()` and `isSubscribed()` are `false` for them and ads show again.

### Recovering Declined Payments (v4.4.0+)

Play can show the user an in-app flow to fix their payment method. Google
recommends calling this on foreground entry for apps that sell subscriptions:

```kotlin
billing.showInAppMessages(activity, object : InAppMessageListener {
    override fun onSubscriptionRecovered(purchaseToken: String) {
        // AppPurchase has already refreshed its state — isPurchased() is correct here.
        refreshPremiumUi()
    }
    override fun onNoActionNeeded() { }
})
```

### Pending Plan Changes (v4.4.0+)

A subscription upgrade or downgrade the user started but has not paid for yet:

```kotlin
billing.hasPendingSubscriptionChange()
purchaseResult.hasPendingPurchaseUpdate()
purchaseResult.pendingProductIds
```

The **current** plan remains the entitlement in force until the change completes,
so show "plan change pending" rather than switching the UI to the new tier.

---

## Diagnostics & Flow Configuration

### Why Is My Paywall Empty? (v4.4.0+)

A paywall rendering blank prices used to give no signal as to why. Play Billing 9
reports the product ids it could not resolve, and the library surfaces them:

```kotlin
billing.setProductDetailsListener(object : ProductDetailsListener {
    override fun onProductDetailsLoaded(
        productType: String,
        loaded: List<ProductDetails>,
        unfetched: List<UnfetchedProduct>,
    ) {
        unfetched.forEach {
            Log.e("Billing", "${it.productId} unfetched: status ${it.statusCode}")
        }
    }

    override fun onProductDetailsFailed(
        productType: String,
        responseCode: Int,
        debugMessage: String?,
    ) {
        Log.e("Billing", "$productType query failed: $responseCode $debugMessage")
    }
})
```

Register it **before** `initBilling`. A product typically lands in `unfetched`
when its id is misspelled, it is inactive in Play Console, or the signed-in
account cannot see the release track.

To distinguish "not loaded yet" from "genuinely missing":

```kotlin
billing.isProductDetailsLoaded("premium_sub")
billing.areAllProductDetailsLoaded()
billing.unfetchedProducts
```

### Fraud Prevention & EU Disclosure (v4.4.0+)

```kotlin
// Google-recommended: hashed identifiers, never raw account data. Max 64 chars.
billing.setObfuscatedAccountId(sha256(userId))
billing.setObfuscatedProfileId(sha256(profileId))

// Required EU disclosure when prices are personalized per user.
billing.setOfferPersonalized(true)
```

These apply to every billing flow the library launches — `purchase`, `subscribe`
and `updateSubscription` all funnel through one internal builder, so they cannot
be applied inconsistently. Set the account id after sign-in and clear it (pass
`null`) on sign-out.

---

## Errors, Bundles & Subscription Management

### Errors With a Reason (v4.5.0+)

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

### Cancel or Restore a Subscription in the App (v4.5.0+)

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

### Several Products in One Purchase (v4.5.0+)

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

### Country and Device Support (v4.5.0+)

```kotlin
billing.getBillingCountry { code -> if (code == "PK") showLocalOffer() }   // null if unavailable
billing.isFeatureSupported(BillingClient.FeatureType.IN_APP_MESSAGING)
offer.isPrepaid   // paid once, does not renew; buy it again to extend
```

---

## Best Practices

### 1. Always Handle Edge Cases

```kotlin
AppPurchase.getInstance().setPurchaseListener(object : PurchaseListener {
    override fun onProductPurchased(orderId: String?, originalJson: String?) {
        // Success
    }

    override fun displayErrorMessage(errorMessage: String?) {
        when {
            errorMessage?.contains("ITEM_ALREADY_OWNED") == true -> {
                // Restore purchase
                AppPurchase.getInstance().verifyPurchased(true)
            }
            errorMessage?.contains("SERVICE_UNAVAILABLE") == true -> {
                // Retry later
                showRetryDialog()
            }
            else -> {
                showError(errorMessage)
            }
        }
    }

    override fun onUserCancelBilling() {
        // User cancelled - don't show error
    }
})
```

### 2. Restore Purchases on App Start

```kotlin
class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Verify purchases to restore state
        AppPurchase.getInstance().verifyPurchased(true)
    }
}
```

> **Since v3.5.8:** entitlement is live and correct. Restore paths
> (`verifyPurchased()` / `updatePurchaseStatus()` / `refreshPurchases()`)
> acknowledge any purchase that was restored after an interrupted
> acknowledgment — preventing Google Play's 3-day auto-refund. Ownership is
> rebuilt from each query, so refunds, cancellations, and expiry clear
> `isPurchased()` within the session. Only purchases in `PurchaseState.PURCHASED`
> grant entitlement — **pending (unpaid) purchases no longer disable ads or
> unlock premium**, so always gate granting on `purchase.isPurchased()` (see
> [Handle Pending Purchases](#4-handle-pending-purchases)).

### 3. Use Correct Categories

```kotlin
// DON'T: Use wrong category
PurchaseItem("coins", TYPE_IAP.PURCHASE)  // Defaults to LIFETIME_PREMIUM!

// DO: Explicitly set category
PurchaseItem("coins", TYPE_IAP.PURCHASE, PurchaseCategory.CONSUMABLE)
```

### 4. Handle Pending Purchases

```kotlin
override fun onNewPurchase(productId: String, purchase: PurchaseResult) {
    if (purchase.isPending()) {
        // Don't grant yet - payment is pending
        showPendingMessage("Your purchase is being processed")
        return
    }

    if (purchase.isPurchased()) {
        // Safe to grant
        grantProduct(productId)
    }
}
```

### 5. Test with Google Play Console

Use test accounts and test products:
- License testers can make test purchases
- Use static response product IDs for specific scenarios
- Test all proration modes for subscriptions

---

## Troubleshooting

### "You already own this item"

The product wasn't consumed. Call `consumePurchase(productId)` after granting items.

### Subscription not showing as active

Call `verifyPurchased(true)` to refresh purchase state from Google.

### Purchase callback not firing

Ensure `setPurchaseListener()` is called before `purchase()`.

### Price not available

Products may not be loaded yet. Check `getPrice()` returns non-empty string before showing UI.

```kotlin
val price = AppPurchase.getInstance().getPrice("product_id")
if (price.isNotEmpty()) {
    button.text = "Buy for $price"
} else {
    button.text = "Buy"
}
```
