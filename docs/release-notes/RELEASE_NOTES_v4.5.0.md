# Release Notes — v4.5.0

**Release Date:** 2026-12-22

## Overview

v4.5.0 adds the Play Billing features that were missing from `AppPurchase`, moves to Play Billing 9.2.1, and fixes a large set of ad and billing bugs. Existing code compiles and runs without changes, but read [Behavior changes](#behavior-changes) before you update.

---

## Behavior changes

- **Account hold.** Subscriptions whose payment failed are now detected. `isPurchased()` and `isSubscribed()` return `false` for them, so those users see ads until they fix the payment. Use `hasSubscriptionOnHold()` with `showInAppMessages()` to help them.
- **Native ads with `HYBRID`** show a preloaded ad first instead of always requesting a new one.
- **`InterstitialAdBuilder`** now honours `.fallback()`, `.timeout()` and `.autoReload()` in `show()`. Check the values you pass if they never had an effect before.
- **Prepaid plans** can now be bought with payment methods that complete later. The purchase stays pending and grants nothing until it is paid.

---

## New in billing

| Feature | API |
|---|---|
| Reason for a failure | `setBillingEventListener`, `BillingError` |
| Payments still pending | `onPurchasePending`, `hasPendingPurchase`, `getPendingPurchases` |
| Cancel or restore in the app | `getSubscriptionActions`, `manageSubscription` |
| Play's subscription page | `openSubscriptionCenter` |
| Subscription with add-ons | `subscribeWithAddOns` |
| Bundle of one-time products | `purchaseTogether` |
| User's Play country | `getBillingCountry` |
| Device support, prepaid plans | `isFeatureSupported`, `OfferInfo.isPrepaid` |

```kotlin
billing.setBillingEventListener(object : BillingEventListener {
    override fun onBillingError(error: BillingError) {
        if (error.isInsufficientFunds) showCheaperPlan()
        else if (error.isRetryable) showTryAgain()
    }
    override fun onPurchasePending(purchase: PurchaseResult) = showWaitingForPayment()
})
```

See the [In-App Purchase Guide](../APP_PURCHASE_GUIDE.md#errors-bundles--subscription-management) for every feature.

---

## Fixed

### Billing

- Only the first product of a purchase holding several was granted.
- A paid purchase did not count when acknowledging it failed.
- A new subscription could read as expired, and a replaced plan stayed active after an upgrade.
- A listener set after a failed setup was never called.
- `consumePurchase` tried to consume purchases that were not paid yet.
- `formatPrice` ignored the number of decimals of the currency, such as yen.
- The debug purchase sheet's Continue button did nothing for products not in Play.

### Interstitial, app open and rewarded

- Showing a fresh interstitial dropped the cached one.
- `maxRetryAttempts = 0` stopped app open ads from loading at all.
- Callers waiting on a shared load could go unanswered, and a second tap could start a second rewarded load.
- An ad could show after a purchase made while it was loading.
- The loading dialog's animation ran on after the dialog closed.

### Banner and native

- Ads arriving after their view was destroyed are released instead of shown or leaked.
- `showAd()`, `hideAd()` and `isAdLoaded()` work for waterfall banners.
- Banner auto-refresh continues after a refresh without an ad.
- Clicks and impressions of waterfall native ads reach the app and Firebase.
- The `adaptive` and `adaptive_large` shimmer is sized from the slot, so it no longer starts too tall in padded slots.

---

## Notes

- Play Billing **9.1.0 → 9.2.1**. Other dependencies and requirements are unchanged: minSdk 24, compileSdk 37, Kotlin 2.3+.
- `BannerAdProvider` has a new optional `releaseBanner(view)`. Custom providers can implement it to free a banner that is no longer shown.
- Verified: `assembleDebug` and all 264 unit tests pass.
- Not verified: the new billing features ran only against a simulated Play client. Test a purchase, a cancel and a restore with a Play Console test account before you ship.

---

## Upgrade

```groovy
implementation 'com.github.i2hammad.AdManageKit:ad-manage-kit:v4.5.0'
implementation 'com.github.i2hammad.AdManageKit:ad-manage-kit-billing:v4.5.0'
implementation 'com.github.i2hammad.AdManageKit:ad-manage-kit-core:v4.5.0'

// Optional
implementation 'com.github.i2hammad.AdManageKit:ad-manage-kit-compose:v4.5.0'
implementation 'com.github.i2hammad.AdManageKit:ad-manage-kit-yandex:v4.5.0'
```
