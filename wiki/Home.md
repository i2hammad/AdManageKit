# AdManageKit

[![JitPack](https://jitpack.io/v/i2hammad/AdManageKit.svg)](https://jitpack.io/#i2hammad/AdManageKit)
![API](https://img.shields.io/badge/API-24%2B-brightgreen.svg?style=flat)
![License](https://img.shields.io/badge/License-MIT-blue.svg)

AdManageKit is a comprehensive Android library designed to simplify the integration and management of Google AdMob ads, Google Play Billing, and User Messaging Platform (UMP) consent.

**Latest Version: `4.5.0`** · [Changelog](https://github.com/i2hammad/AdManageKit/blob/main/CHANGELOG.md) · [Release Notes](https://github.com/i2hammad/AdManageKit/tree/main/docs/release-notes)

> **Requires Kotlin 2.3+** in your app as of 4.4.8 (AdManageKit and Firebase BOM 35 ship Kotlin 2.4 metadata). ⚠️ **Avoid 4.4.3**: its billing regression makes purchases unusable.

## Recent Releases

- **4.5.0**: Play Billing 9.2.1 with typed errors, pending purchases, in-app cancel/restore, subscription add-ons and bundles. Many ad and billing fixes. Users on account hold no longer count as subscribed
- **4.4.18**: Yandex Mobile Ads SDK 8.6.0 to 8.8.0. The SDK now comes from `https://ads.maven.yandex.net/`, so apps using `ad-manage-kit-yandex` must add that repository (see the Yandex guide). No AdManageKit API changes.
- **4.4.17**: Fixes endless ad retries: with `autoRetryFailedAds` on, an interstitial or rewarded unit with no fill was requested about once a second until the app closed. New `bannerMaxRetryAttempts` sets banner retries separately
- **4.4.16**: Yandex serves inline adaptive banners at their inline size (`BannerAdSize.inline`), alone or as AdMob's backfill. A shared Yandex banner provider no longer blanks another view's banner when a second one loads
- **4.4.15**: Fixes blank screens with inline banners in 4.4.14: a banner refresh left the screen unable to lay out, so tabs or fragments opened afterwards stayed empty. Update from 4.4.14
- **4.4.14**: Inline adaptive banners: `BannerAdSize.INLINE_ADAPTIVE` for `BannerAdView` (`setInlineMaxHeight()`, default 250dp) and the new `InlineBannerAdCompose`. Sized to the slot's own width; no space until the ad loads
- **4.4.13**: Billing retries a failed setup or product-details query (2, 5, 15 s), so prices no longer stay empty after one Play "internal error". New `AppPurchase.refreshProductDetails()`. Product-details failures now reach only `ProductDetailsListener`
- **4.4.12**: Google Mobile Ads Next-Gen SDK 1.6.0 (fixes a WorkManager crash under R8 full mode and rewarded callback order) and Firebase BoM 35.1.0. No API changes
- **4.4.11**: An ad view (native or banner) whose load gave up waiting for `MobileAds.initialize()` now loads its ad once init finishes, instead of leaving the slot empty. New `mobileAdsLateLoadWindow` (2 min; `Duration.ZERO` turns it off)
- **4.4.10**: Every AdMob load now waits for `MobileAds.initialize()` instead of crashing with "MobileAds.initialize must be called before using the Google Mobile Ads SDK" when a screen loads an ad first. New `mobileAdsInitTimeout` (10 s)
- **4.4.9**: `AdManager.forceShowInterstitialAlways()` is now public (it was documented but `internal`, so app calls failed to compile). Build moved to AGP built-in Kotlin; artifacts unchanged
- **4.4.8**: Google Mobile Ads Next-Gen SDK 1.5.0, Firebase BOM 35.0.2, Kotlin 2.4, AGP 9.4.1, Yandex Mobile Ads 8.6.0. Apps now need Kotlin 2.3+
- **4.4.7**: Consumer ProGuard rules no longer pin the Compose runtime; apps that run R8 build smaller with nothing to configure
- **4.4.6**: WorkManager pinned to 2.9.1 to avoid a startup crash on ROMs that spoof API 34. Pin it in your app too
- **4.4.5**: Fixed a banner that loaded but rendered blank inside Jetpack Compose
- **4.4.4**: Critical billing fix: the Play Billing connection never started on 4.4.3
- **4.4.0**: Subscription offers can be bought individually, plus price comparison, trial eligibility and client-side account hold. See [[Subscription Offers]]
- **4.2.0**: Migrated to the Google Mobile Ads **Next-Gen SDK** and Play Billing 9. `MobileAds.initialize()` must now be called explicitly before any ad request

> Upgrading from 3.x or earlier? Read the [Migrating to 4.2.0](https://github.com/i2hammad/AdManageKit#migrating-to-420) notes first. It's the one release in the 4.x line that isn't source-compatible.

## Features

### AdMob Ads Management
- **Banner Ads**: Auto-refresh, collapsible banners, smart retry
- **Native Ads**: Small, Medium, Large formats with caching
- **Interstitial Ads**: Time/count-based triggers, dialog support, loading strategies
- **App Open Ads**: Lifecycle-aware with activity exclusion

### NativeTemplateView (v2.6.0+)
- 38 Template Styles: card_modern, material3, minimal, list_item, magazine, app_store, social_feed, spotlight, plus the video_* and flat_* families
- XML & Programmatic: Set templates via `app:adTemplate` or `setTemplate()`
- Custom Templates (v4.3.0+): supply your own layout via `setCustomTemplate()` or `app:customAdLayout`
- Material 3 Theming: Automatic dark/light mode support

### Ad Loading Strategies (v2.6.0+)
- **ON_DEMAND**: Fetch fresh ads with loading dialog
- **ONLY_CACHE**: Instant display from cache
- **HYBRID**: Cache-first with fallback fetch (recommended)
- **FRESH_WITH_CACHE_FALLBACK**: Fetch fresh, fall back to cache on failure

### Centralized Configuration
- **AdManageKitConfig**: Single configuration point
- Environment-specific settings (debug vs production)
- Runtime configuration changes

### Reliability & Performance
- Smart retry with exponential backoff
- Circuit breaker for failing ad units
- Memory leak prevention with WeakReference

### Privacy & Compliance
- UMP consent management (GDPR/CCPA)
- Automatic ad hiding for purchased users

## Getting Started

### Installation

**Step 1:** Add JitPack to your root `build.gradle`:

```groovy
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        mavenCentral()
        maven { url 'https://jitpack.io' }
    }
}
```

**Step 2:** Add dependencies to your app's `build.gradle`:

```groovy
implementation 'com.github.i2hammad.AdManageKit:ad-manage-kit:v4.5.0'
implementation 'com.github.i2hammad.AdManageKit:ad-manage-kit-billing:v4.5.0'
implementation 'com.github.i2hammad.AdManageKit:ad-manage-kit-core:v4.5.0'

// For Jetpack Compose support
implementation 'com.github.i2hammad.AdManageKit:ad-manage-kit-compose:v4.5.0'

// For Yandex Ads multi-provider support
implementation 'com.github.i2hammad.AdManageKit:ad-manage-kit-yandex:v4.5.0'
```

**Step 3:** Ensure your app uses `compileSdk` **37+** (since 4.2.0) and **Kotlin 2.3+** (since 4.4.8).

**Step 4:** Sync your project with Gradle.

### Quick Configuration

Configure AdManageKit in your Application class:

> **Since 4.2.0 you must call `MobileAds.initialize()` yourself.** The Next-Gen SDK removed the legacy SDK's silent lazy-init, so an app that skips it never loads ads. AdManageKit does not call it for you, because it does not own your consent flow.

```kotlin
class MyApp : Application() {
    var appOpenManager: AppOpenManager? = null

    override fun onCreate() {
        super.onCreate()

        initAds()

        // Set up billing
        BillingConfig.setPurchaseProvider(BillingPurchaseProvider())

        // Configure AdManageKit
        AdManageKitConfig.apply {
            debugMode = BuildConfig.DEBUG
            enableSmartPreloading = true
            autoRetryFailedAds = true

            // Ad Loading Strategies
            interstitialLoadingStrategy = AdLoadingStrategy.HYBRID
            appOpenLoadingStrategy = AdLoadingStrategy.HYBRID
            nativeLoadingStrategy = AdLoadingStrategy.HYBRID

            // Auto-reload interstitial after showing
            interstitialAutoReload = true  // default: true
        }
    }

    private fun initAds() {
        val config = InitializationConfig.Builder(readApplicationIdFromManifest()).build()

        // initialize() blocks, so keep it off the main thread or it can ANR.
        Thread {
            MobileAds.initialize(this, config)

            // Construct AppOpenManager only after initialize() returns. Constructing it
            // arms its ProcessLifecycleOwner observer, and onStart() fires as soon as any
            // activity starts — created earlier, that observer can race ahead of
            // initialization and issue a load the Next-Gen SDK rejects as "not initialized".
            Handler(Looper.getMainLooper()).post {
                appOpenManager = AppOpenManager(this, "your-app-open-ad-unit-id")
            }
        }.start()
    }
}
```

The Next-Gen SDK no longer reads the application id from the manifest automatically, so `readApplicationIdFromManifest()` pulls `com.google.android.gms.ads.APPLICATION_ID` from your `ApplicationInfo` metadata. See the sample app's [`MyApplication.kt`](https://github.com/i2hammad/AdManageKit/blob/main/app/src/main/java/com/i2hammad/admanagekit/sample/MyApplication.kt) for the full version.

## Wiki Pages

### Ad Types
- [[Interstitial Ads]] - Complete guide to interstitial ad integration
- [[Rewarded Ads]] - Rewarded video ads with callbacks and analytics
- [[App Open Ads]] - App open ad implementation
- [[Native Ads|NativeAdManager]] - Native ad caching and NativeTemplateView
- [[Banner Ads]] - Banner ad integration

### Features
- [[Ad Loading Strategies]] - ON_DEMAND, ONLY_CACHE, HYBRID strategies
- [[Configuration]] - Complete AdManageKitConfig reference
- [[Jetpack Compose]] - Compose integration and helpers

### Multi-Provider Ads
- [[Multi-Provider Waterfall]] - Load ads from multiple networks with automatic fallback
- [[Yandex Integration]] - Yandex Ads SDK provider setup and configuration

### Billing
- [[Billing Integration]] - Play Billing setup, products, and purchase flows
- [[Purchase Categories]] - Product type classification
- [[Consumable Products]] - Consumable in-app purchases
- [[Subscriptions]] - Subscription state, renewal, and account hold
- [[Subscription Offers]] - Multi-offer paywalls, price comparison, trial eligibility
- [[Subscription Upgrades]] - Plan changes and proration modes

## Sample Project

The `app` module demonstrates all features. To run:

1. Clone: `git clone https://github.com/i2hammad/AdManageKit.git`
2. Open in Android Studio
3. Replace placeholder AdMob IDs
4. Run on device or emulator

## Support

[Buy me a coffee](https://buymeacoffee.com/i2hammad)

For issues: [GitHub Issues](https://github.com/i2hammad/AdManageKit/issues) or [hammadmughal0001@gmail.com](mailto:hammadmughal0001@gmail.com)

## License

Licensed under the MIT License. See [LICENSE](https://github.com/i2hammad/AdManageKit/blob/main/LICENSE).
