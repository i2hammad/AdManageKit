# Changelog

All notable changes to AdManageKit will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.0.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [4.5.0] - 2026-12-22

### Added (billing)
- `BillingEventListener` with `BillingError`: response and sub-response codes for failed purchases, acknowledgments and consumptions, and `onPurchasePending`.
- `getPendingPurchases()` and `hasPendingPurchase(id)`, kept up to date by every purchase query.
- `getSubscriptionActions`, `manageSubscription` and `openSubscriptionCenter`: cancel or restore a subscription inside the app, with Play's page as the fallback.
- `subscribeWithAddOns` and `purchaseTogether`: several products in one purchase.
- `getBillingCountry`, `isFeatureSupported` and `OfferInfo.isPrepaid`. Pending payments are now allowed for prepaid plans.

### Changed
- **Play Billing 9.1.0 → 9.2.1.**
- Subscriptions in account hold are now detected and no longer count as subscribed, so those users see ads.
- Native views with `HYBRID` show a preloaded ad before requesting a new one.

### Fixed
- **Billing:** only the first product of a multi-product purchase was granted. Cancelling or restoring a subscription was announced as a new purchase. Unpaid purchases were sent for consumption. A paid purchase did not count when acknowledging it failed. New subscriptions could read as expired, and a replaced plan stayed active after an upgrade. A listener set after a failed setup was never called. `formatPrice` ignored the currency's decimals. The debug purchase sheet's Continue button did nothing for products not in Play.
- **Interstitial, app open, rewarded:** `InterstitialAdBuilder.fallback()`, `timeout()` and `autoReload()` were ignored by `show()`. A cached interstitial was lost when a fresh one was shown. The loading dialog's animation ran on after it closed. `maxRetryAttempts = 0` stopped app open ads from loading. Callers waiting on a shared load could go unanswered. Ads could show after a purchase made while they loaded.
- **Banner shimmer:** the `adaptive` and `adaptive_large` placeholder is sized from the slot's own width, so it no longer starts too tall in padded slots.
- **Banner, native:** ads arriving after a view was destroyed are released. `showAd`, `hideAd` and `isAdLoaded` work for waterfall banners. Auto-refresh continues after an unfilled refresh. Clicks and impressions of waterfall native ads reach the app and Firebase.

## [4.4.18] - 2026-12-16

### Changed
- **Yandex Mobile Ads 8.6.0 → 8.8.0.** Picks up SDK fixes from 8.7.0–8.8.0. Repeated `BannerAdView.loadAd` with a different ad unit now loads that unit, and an empty unit ID fails through `onAdFailedToLoad`. App open, interstitial and rewarded mediation show failures are reported to the app, and the ad is released. The WebView of a native media asset is destroyed with the ad. R8 can now obfuscate and optimize more of the SDK's internals. No AdManageKit API or source change was needed.

### Breaking (build setup)
- **Yandex SDK 8.7.0+ is no longer on Maven Central.** It is published only to `https://ads.maven.yandex.net/`. Apps using `ad-manage-kit-yandex` must add that repository, with a `content { includeGroup 'com.yandex.android'; includeGroupAndSubgroups 'com.yandex.ads' }` filter, to `dependencyResolutionManagement`. See the README or the Yandex integration guide. The build otherwise fails with `Could not find com.yandex.android:mobileads:8.8.0`.

### Notes
- 8.8.0 still pulls AppMetrica `[8.5.1, 9.0.0)` and Kotlin stdlib 2.0.21, and the SDK requires minSdk 21 and compileSdk 35+. All are within the library's existing requirements (minSdk 24, compileSdk 37).
- The new optional `mobileads-offerwall` artifact (8.8.0) is not added.

## [4.4.16] - 2026-11-25

## [4.4.17] - 2026-12-09

### Fixed
- **Endless retries of ads that never fill.** With `autoRetryFailedAds` on, a retried interstitial or rewarded load reset its own attempt count, so `maxRetryAttempts` was never reached and a unit with no fill was requested about once a second for as long as the process lived. App open loads through the waterfall did the same. This inflates ad requests and lowers the AdMob match rate. Each load the app asks for now gets at most `maxRetryAttempts` retries.
- **No retries after one exhausted waterfall load.** Interstitial and rewarded waterfalls never reset the count, so once a load had used its retries, later loads got none until an ad filled. Every new load now starts a new count.
- A pending banner retry is cancelled when the banner is destroyed or loads again.

### Added
- `AdManageKitConfig.bannerMaxRetryAttempts`: retries for `BannerAdView`, when banners should retry less than full-screen ads. `0` turns banner retries off; the default `null` uses `maxRetryAttempts`.

### Notes
- `autoRetryFailedAds` is off by default; apps that never turned it on were not affected. Apps that did should update.
- New tests: `LoadRetryLimitTest` (seven of its eight tests fail on 4.4.16) and `BannerAdViewRetryTest`.
- Verified: `assembleDebug` for all modules and the sample app, and all 226 unit tests. Not tested on a device.

## [4.4.16] - 2026-11-25

### Added
- **Yandex inline adaptive banners.** `BannerAdSize.INLINE_ADAPTIVE` now reaches every provider in the banner chain, not only AdMob. `YandexBannerProvider` loads `BannerAdSize.inline(context, widthDp, maxHeightDp)` at the slot's laid-out width and the configured max height, whether Yandex is the only provider or AdMob's backfill. Before, Yandex always loaded a sticky banner at screen width.
- `BannerAdProvider.loadInlineBanner(context, adUnitId, InlineBannerSize, callback)`. The default does a plain `loadBanner`, so custom providers keep working. `BannerWaterfall` takes an optional `inlineSize`.

### Fixed
- **A second Yandex banner blanked the first.** Chain providers are shared by every banner on screen, and `YandexBannerProvider` destroyed its previous banner on each load. With two Yandex banners showing (an anchored one and an inline one, say), each new load destroyed the other's ad. It now destroys only views still loading, like `AdMobBannerProvider`.

### Notes
- Apps must map their inline banner units to Yandex (`AdUnitMapping.register(unit, mapOf("yandex" to ...))`); an unmapped unit still skips Yandex.
- New tests in `BannerWaterfallTest`: the inline size reaches a fallback provider; a plain load gets none.
- Verified: `assembleDebug` for all modules and the sample app, and all 213 unit tests. On a Galaxy A71 5G (SM-A716V, Android 13) in Signature Maker with Yandex forced on, inline slots filled from Yandex at 200dp (max 200) and 100dp (max 100, inset slot width).

## [4.4.15] - 2026-11-25

### Fixed
- **Blank screens after an inline banner refresh (4.4.14).** After a banner loaded or refreshed, `BannerAdView` marked every parent view for a new layout and then asked for one from the banner itself. Android stops passing a layout request up at the first parent already marked, so the request never reached the window. When no layout was already on its way, the marks stayed. From then on every layout request in that window was dropped, and views added later (a new fragment, a tab, a dialog's content) stayed 0x0. Inline banners hit this on every refresh, about once a minute; in one app every tab opened after the first refresh came up blank. The request is now sent from the top of the view tree, and the parent chain is walked again on the next frame in case the banner moved to another parent.
- Anchored banners ran the same code after a load since 4.4.5. A layout was usually already on its way then, which is why it rarely showed.

### Notes
- No API or dependency changes. Apps on 4.4.14 that use `INLINE_ADAPTIVE` should update.
- New test: `BannerAdViewRelayoutTest` (a view added after the relayout is laid out; a detached banner leaves the window alone).
- Verified: `assembleDebug` for all modules and the sample app, and all 211 unit tests. On a Galaxy A71 5G (SM-A716V, Android 13) in Signature Maker, tabs opened after two inline banner refreshes lay out normally; with 4.4.14 they came up blank.

## [4.4.14] - 2026-11-25

### Added
- **Inline adaptive banners.** `BannerAdSize.INLINE_ADAPTIVE` for `BannerAdView` and a new `InlineBannerAdCompose` composable, for banners inside scrolling content. The ad takes the view's own laid-out width (the load waits for layout) and a variable height that AdMob picks at load time, at most the max height (default 250dp; `setInlineMaxHeight()`, XML `bannerInlineMaxHeight`). The slot takes no space until the ad loads (optional 50dp shimmer via `setInlineShimmerEnabled()` / `showShimmer`), then wraps the ad's height and follows it on refresh (`onInlineAdHeightChanged`). The composable loads once per slot width and animates open.
- Sample app: `InlineBannerTestActivity`, inline banners in a list of cards (Compose and View APIs).

### Changed
- `BannerAdCompose(adSize = BannerAdSize.INLINE_ADAPTIVE)` uses the inline slot instead of reserving an anchored banner's height.

### Notes
- Inline banners are never collapsible: a collapsible request logs a debug warning and loads a plain inline banner. In a waterfall the inline size goes to AdMob providers only.
- `ADAPTIVE`, `ADAPTIVE_LARGE` and fixed sizes are unchanged.
- Verified: `assembleDebug` for all modules and the sample app, and all 209 unit tests. On a Galaxy A71 5G (SM-A716V, Android 13), Compose and View inline banners load in the sample's card list at the card width

## [4.4.13] - 2026-11-20

### Fixed
- **Billing: prices no longer stay empty after one failed query.** `AppPurchase` asked Play for product details once, at setup, and never again. Play answers that query with `ERROR` ("An internal error occurred.") often enough that, in one production app, failed queries and the "Billing not initialized" taps that followed them were most of all purchase errors: 6 for every purchase that reached Play's sheet. A failed query is now retried after 2, 5 and 15 s for transient codes (`ERROR`, `SERVICE_UNAVAILABLE`, `SERVICE_DISCONNECTED`, `NETWORK_ERROR`).
- **Billing: a failed first setup is retried** on the same schedule. `enableAutoServiceReconnection()` only covers a client that connected once and then dropped.
- **Billing: `purchase()`, `subscribe()` and `updateSubscription()` re-query missing details** when they have to answer "Billing not initialized", so the user's next tap can succeed. `queryProductDetails()` on a disconnected client now connects instead of returning silently.

### Added
- `AppPurchase.refreshProductDetails()`: re-queries every product type with missing details, or reconnects a client whose setup never finished. Call it when a paywall opens and `areAllProductDetailsLoaded()` is false.

### Changed
- A failed product-details query is reported only to `ProductDetailsListener.onProductDetailsFailed`. It no longer reaches `PurchaseListener.displayErrorMessage` ("Error getting subs details: …"), which made paywalls show and log a purchase error when nobody had tapped Buy. Apps that relied on that message should register a `ProductDetailsListener`.

## [4.4.12] - 2026-11-11

Dependency release. Moves to Google Mobile Ads Next-Gen SDK 1.6.0. No AdManageKit API or behaviour changed. Apps still need **Kotlin 2.3 or newer**.

### Changed

| Dependency | Before | After |
|---|---|---|
| Google Mobile Ads Next-Gen SDK (`ads-mobile-sdk`) | 1.5.0 | **1.6.0** |
| Firebase BOM | 35.0.2 | **35.1.0** |
| Dokka (docs only) | 2.2.0 | **2.3.0** |
| MockK (tests only) | 1.14.11 | **1.14.12** |

Next-Gen SDK 1.6.0 has no breaking changes, deprecations or new minimum requirements. Its fixes that reach AdManageKit apps:
- A `RuntimeException` crash in `androidx.work.WorkManagerInitializer` with R8 full mode (updated consumer ProGuard rules)
- Rewarded and rewarded interstitial ads: `onUserEarnedReward()` could fire after `onAdDismissedFullScreenContent()`
- An `IllegalStateException` crash, fixed by `com.google.android.play:hsdp` 2.2.0
- Mediated full-screen ads now pass an available `Activity` context to third-party SDKs

Play Billing stays at 9.1.0, UMP at 4.0.0, Yandex Mobile Ads at 8.6.0 and WorkManager pinned at 2.9.1 (see 4.4.6). The Android Gradle Plugin stays at 9.4.1: 9.5.1's new Compose Preview task makes `./gradlew tasks --all` fail, and JitPack relies on that command to find the publishing tasks.

### Notes

- Verified: `assembleDebug` for all modules and the sample app, and all 194 unit tests. On a Galaxy A71 5G (SM-A716V, Android 13), the sample app's native, banner and interstitial ads load and show on 1.6.0

## [4.4.11] - 2026-11-11

Bug-fix release. An ad view no longer stays empty for good when `MobileAds.initialize()` finishes after the v4.4.10 init wait has given up.

### Fixed

- **Native and banner slots stayed empty after a late init.** Since v4.4.10 a load waits up to `mobileAdsInitTimeout` (10 s) for init, then fails with TIMEOUT so the screen isn't stuck on a shimmer. If init finished a moment later, the slot stayed empty until the screen was reopened. `NativeBannerSmall`, `NativeBannerMedium`, `NativeLarge`, `NativeTemplateView` and `BannerAdView` now keep watching for init after a TIMEOUT failure and load their ad once it completes. Your callback gets `onFailedToLoad(TIMEOUT)` first and `onAdLoaded()` when the late load succeeds
- No second load when init was already done at the failure (a real no-fill), the view was destroyed, its activity is finishing, the user is premium, a new load was started on the view, or the watch window ran out. A waterfall that already filled the slot from another provider (e.g. Yandex) doesn't trigger one either

### Added

- `AdManageKitConfig.mobileAdsLateLoadWindow` (default 2 minutes; `Duration.ZERO` restores v4.4.10 behaviour), covered by `resetToDefaults()`
- Sample app: `InitRaceTestActivity` reproduces the "MobileAds.initialize must be called" crash and tests late init on a device (`adb shell setprop debug.amk.init_delay_ms <ms>`; see the class doc)

### Notes

- Interstitial, rewarded and app-open loads are unchanged: a timed-out pool preload is dropped, and the next `forceShowInterstitial` loads a fresh ad behind its dialog
- Verified on a Galaxy A71 5G (SM-A716V, Android 13), cold starts: v4.4.9 crashes with init delayed 6 s; v4.4.11 shows native, banner and interstitial ads with init delayed 6 s and 15 s, and moves on without crashing when init never runs
- `assembleDebug` and all 194 unit tests pass, including the new `LateInitReloadTest` and two new cases in `NativeBannerSmallInitGateTest`

## [4.4.10] - 2026-11-10

Bug-fix release. Ad loads no longer crash when they run before the app's `MobileAds.initialize()` has finished.

### Fixed

- **`IllegalStateException: MobileAds.initialize must be called before using the Google Mobile Ads SDK`.** The Next-Gen SDK rejects any request made before initialization, and only `AppOpenManager` waited for it. A screen that loaded a banner or native ad in `onCreate` crashed whenever it ran before the host app's init completed: a cold start straight into that screen from a shortcut, a Quick Settings tile or a deep link, and Play pre-launch robots. Every AdMob load now waits: `NativeBannerSmall`, `NativeBannerMedium`, `NativeLarge`, `NativeTemplateView`, `BannerAdView`, `AdManager` (splash, pool, callback and force-show loads), `RewardedAdManager`, `ProgrammaticNativeAdLoader` and the five `AdMob*Provider`s (so every waterfall too)
- When the SDK is already initialized, which is the usual case, nothing changes: the load starts immediately. Otherwise it is held until init completes. If init doesn't complete within `mobileAdsInitTimeout`, the load fails through its normal failure path with `LoadAdError.ErrorCode.TIMEOUT`: native and banner views hide, callbacks get `onFailedToLoad`, splash and force-show move on via `onNextAction()`, and a waterfall falls through to its next provider
- A view destroyed while its load is waiting never loads

### Added

- `AdManageKitConfig.mobileAdsInitTimeout` (default 10 seconds), covered by `resetToDefaults()`

### Changed

- `AppOpenManager.isMobileAdsReady()` uses the shared readiness check; its behavior is unchanged

### Notes

- Verified: `assembleDebug` and all 185 unit tests, including new `MobileAdsGateTest` and `NativeBannerSmallInitGateTest`

## [4.4.9] - 2026-10-21

Bug-fix release. One API that the docs have described since v2.8.0 is now actually callable from apps, and the build moved to AGP built-in Kotlin. No behavior changed.

### Fixed

- `AdManager.forceShowInterstitialAlways(activity, callback)` and its `adUnitId` overload are now **public**. They were documented since v2.8.0 but declared `internal`, so calls from an app failed to compile

### Changed

- Build: migrated to AGP built-in Kotlin and the new AGP DSL (the `org.jetbrains.kotlin.android` plugin is removed). Published artifacts, coordinates, dependencies and the sources jar are unchanged
- README: the MCP server section moved to the top

## [4.4.8] - 2026-10-20

Dependency release. No API changed and no library code changed. The change that affects host apps is the **Kotlin requirement**: Firebase BOM 35 ships Kotlin 2.4 metadata, so the library now compiles with Kotlin 2.4 and **consuming apps need Kotlin 2.3 or newer**.

### Changed

- Dependency updates: Google Mobile Ads Next-Gen SDK **1.4.0 → 1.5.0**, Firebase BOM **34.19.0 → 35.0.2**, Kotlin **2.2.10 → 2.4.21** (Compose compiler plugin follows), Android Gradle Plugin **9.4.0 → 9.4.1**, Yandex Mobile Ads **8.4.0 → 8.6.0**. Play Billing stays at 9.1.0, UMP at 4.0.0, WorkManager pinned at 2.9.1
- **Kotlin 2.4 is forced by Firebase BOM 35.** It resolves `play-services-measurement` 24.0.0, whose Kotlin 2.4 metadata a Kotlin 2.2 compiler rejects with "Module was compiled with an incompatible version of Kotlin". Kotlin compilers read metadata one minor version ahead, so hosts need Kotlin 2.3+
- **Build scripts moved from `kotlinOptions` to `kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }`** in all six modules. Kotlin 2.4 removed the `kotlinOptions` DSL. The bytecode target is unchanged

### Notes

- Next-Gen SDK 1.5.0 adds `SwipeableInterstitialAd` signal/rendering APIs (private beta) and `excludedAppIds` on icon ad requests. AdManageKit does not wrap either yet
- Verified: `assembleDebug`, all 176 unit tests, and the sample app's R8-minified release build. The R8 configuration analyzer still shows no keep rule originating from a project file

## [4.4.7] - 2026-09-22

Build and packaging release. No API changed and no library code changed. The library's **consumer ProGuard rules** are the entire subject: they were pinning several thousand classes as un-shrinkable in every app that depends on AdManageKit, and they are now empty. Apps that run R8 get the win by upgrading; nothing needs to be configured.

### Changed

- **`ad-manage-kit-compose` no longer pins the whole Compose runtime in consuming apps.** A consumer rule is not advice — it is appended to the R8 configuration of every app that depends on the module, and the app cannot opt out of it. This module shipped `-keep class androidx.compose.** { *; }`, which R8 reads as `DONT_SHRINK, DONT_OPTIMIZE, DONT_OBFUSCATE` applied to **7221 classes, 57262 methods and 23964 fields** — the Compose runtime, foundation, UI and Material3 in their entirety, retained whether the app touches them or not, and retained *even for apps that never call a single AdManageKit composable*. It also defeated the `allowshrinking` / `allowoptimization` latitude that Compose's own consumer rules deliberately grant R8. Two further rules in the same file, `-keep class com.google.android.gms.ads.** { *; }` (97 classes / 506 methods) and `-keep class com.i2hammad.admanagekit.compose.** { *; }` (47 classes / 446 methods), were removed for the same reason. None of the three was load-bearing: the module's composables are ordinary Kotlin functions that reach the view layer through `AndroidView` factory lambdas, and the module contains no reflection, no `Class.forName`, no resource-name lookup and no serialization, so R8 already sees every edge it needs from the consuming app's own call sites
- **`consumer-rules.pro` is now present, wired and deliberately empty in all five modules.** `ad-manage-kit-core`, `ad-manage-kit-billing` and `ad-manage-kit-yandex` previously declared no `consumerProguardFiles` at all, and `ad-manage-kit`'s file existed but was blank — so the contract was accidental rather than stated. Each file now carries the reasoning for why it holds no rules, so the next person to hit an R8 problem has something to read instead of a blank file to guess at. No module in the library uses reflection, `Class.forName`, JNI, `Parcelable`, `Serializable` or reflective serialization. The ad views (`BannerAdView`, `NativeBannerSmall`/`Medium`, `NativeLarge`, `NativeTemplateView`) need no keep rule either: AAPT2 already emits `-keep class <view> { <init>(android.content.Context, android.util.AttributeSet); }` into the generated `aapt_rules.txt` for exactly the views each app's own layouts reference, which is strictly better than keeping all of them in all apps. The 38 native templates are referenced statically as `R.layout.*` constants from `NativeAdTemplate`, so both R8 and the resource shrinker keep them along with the `ad_headline` / `ad_media` / `ad_body` / `ad_call_to_action` / `ad_app_icon` ids that `YandexNativeProvider` resolves by name through `Resources.getIdentifier`
- **The sample app now builds release with `isMinifyEnabled` and `isShrinkResources` on.** Both were off, which is why none of the above was ever noticed: R8 had never run anywhere in this repository, so the rules shipped to consumers were never once exercised by the project that ships them. They now are, on every release build. On the sample app — which depends on all five modules, Yandex included — the effect of this release is 11.99 MB → **7.89 MB** of APK (−34%), 21.3 MB of uncompressed dex across 3 files → **12.5 MB across 2** (−41%), 37713 → **29297** live classes, 186338 → **131255** live methods, and 19307 → **11856** classes pinned by keep rules
- **`android.r8.strictFullModeForKeepRules` and `android.r8.optimizedResourceShrinking` are back at their AGP 9 defaults.** Both were set to `false` in v3.5.6, the release that moved the project from AGP 8.13.1 to 9.0.1, described in that commit as being "for improved build stability during the transition". Nothing ever exercised them, because minification was off, so the transition they were guarding was already over before R8 ran for the first time. Strict full mode stops a member-less `-keep class X` from silently pinning X's members; optimized resource shrinking lets unreachable resources actually go

### Notes

- **Nothing to migrate, and no action required in host apps.** An app that already enables R8 simply builds smaller after the upgrade. An app that carries its own defensive `-keep class com.i2hammad.admanagekit.** { *; }` can now delete it — the library never needed it — but leaving it in place is harmless beyond the size it costs
- **Verification boundary.** The removals are backed by a full R8 configuration-analyzer pass (no keep rule in the minified sample app now traces back to a project file — only AGP's own `proguard-android-optimize.txt` defaults), by confirming the shrunk `resources.arsc` still carries every native template layout and every dynamically-resolved `ad_*` id, and by the AAPT2-generated view constructor keeps being present as described. The existing 176 tests pass unchanged, but they run on the unminified debug variant and therefore do not cover R8 output; on-device verification of a minified release build is recommended, particularly for Yandex native templates, which are the only place in the library that resolves resources by name
- **The `ad-manage-kit-yandex` dependency remains the dominant cost in a minified build**, and that cost is not the library's to remove: the Yandex Mobile Ads SDK's own consumer rules pin 5788 distinct classes (5631 of them under `-keepnames class yads.**` alone), and the AppMetrica tree it pulls in pins a further 2297. Apps that use only the AdMob providers avoid all of it by not depending on the module
- The five library modules continue to publish **unminified** AARs (`isMinifyEnabled = false`), deliberately — a published AAR must keep its public API under its real names or consumers cannot compile against it, and shrinking there would only remove code the consuming app's R8 removes anyway, with far better whole-program information. Each module's `proguard-rules.pro` now says so. The one in `ad-manage-kit` previously ended with `-keep class * { *; }`, inert while minification was off but a rule that would have disabled R8 for the entire program had anyone switched it on

## [4.4.6] - 2026-09-14

Maintenance release. No API changed and no library code changed — this release is entirely a dependency pass. The one change that matters to hosts is a **deliberate downgrade of WorkManager to 2.9.1**, pinning away from a defect in 2.10/2.11 that kills the process at startup on ROMs that spoof API 34.

### Changed

- **WorkManager pinned back: `androidx.work:work-runtime` 2.11.2 → 2.9.1 (downgrade).** WorkManager **2.10 and 2.11** call `android.app.job.JobScheduler.forNamespace` whenever `Build.VERSION.SDK_INT >= 34`. Modified or spoofed ROMs that report API 34 while running an older framework have no such method, so constructing the WorkManager singleton throws `NoSuchMethodError` — and since `androidx.startup` brings WorkManager up from `InitializationProvider`, a `ContentProvider` that `ActivityThread` installs after `attachBaseContext` but before `Application.onCreate`, that throw takes the **whole process down during bind**, with no user code on the stack to catch it. The report reads `Unable to get provider androidx.startup.InitializationProvider: ... NoSuchMethodError: No virtual method forNamespace(...)`. 2.9.1 is the last release without that call, which is why the pin lands there and not on a newer 2.10.x/2.11.x patch. AdManageKit contains no WorkManager code at all — the dependency is declared only to control the version the ads SDK drags in (the SDK itself asks for 2.7.0), so this pin changes nothing about the library's behavior or surface. It is an `implementation` dependency, which means it lands in the published POM at `runtime` scope and Gradle still resolves the **highest** version across the whole graph: a host app that declares 2.10/2.11 itself, or depends on something that does, keeps that version and keeps the crash. Pin it in the app too:

  ```kotlin
  implementation("androidx.work:work-runtime:2.9.1")
  ```

  Hosts that need 2.10+ APIs should stay there and instead remove `WorkManagerInitializer` from `androidx.startup`, initializing WorkManager themselves inside a guard so the failure degrades one feature instead of killing the process. Nothing in AdManageKit depends on which version resolves, or on WorkManager being initialized at all

- Dependency updates: Android Gradle Plugin **9.3.2 → 9.4.0**, Firebase BOM **34.18.0 → 34.19.0**, Compose BOM **2026.08.00 → 2026.09.00**, Yandex Mobile Ads **8.3.0 → 8.4.0**, Robolectric (test only) **4.16.1 → 4.17**. Google Mobile Ads Next-Gen SDK stays at 1.4.0, Play Billing at 9.1.0, Kotlin at 2.2.10, UMP at 4.0.0

### Fixed

- **A stray leading space in the `workRuntime` version catalog entry.** The downgraded value was written as `" 2.9.1"`, which Gradle treats as a distinct, unresolvable version string rather than 2.9.1. Caught before release; the published 4.4.6 resolves `androidx.work:work-runtime:2.9.1` cleanly

### Notes

- No source file changed in any of the five modules — the diff is `gradle/libs.versions.toml`, the five publication blocks, and docs. The existing 176 tests pass unchanged
- Upgrade is a one-line version bump from 4.4.5; there is nothing to migrate

## [4.4.5] - 2026-08-27

Patch release. No API changed. Fixes a `BannerAdView` bug that renders a blank banner slot inside Jetpack Compose — the ad loads, reports success and logs a billed impression, but nothing is drawn. Also picks up the Next-Gen GMA SDK 1.4.0.

### Fixed

- **A banner loaded successfully but rendered blank under Compose interop.** `BannerAdView` swaps the shimmer placeholder for the real `AdView` on load, which raises an ordinary `requestLayout()` — enough in a plain View hierarchy, but not inside Compose's `AndroidView`. `View.requestLayout()` only propagates while each ancestor reports `isLayoutRequested == false`, and for an interop subtree the request must reach `AndroidViewsHandler`, the only place that converts a View layout request into a `LayoutNode.requestRemeasure()`. If any ancestor on the way up (the `ViewFactoryHolder` included) already carried a pending layout flag, the request stopped there and Compose never re-measured the subtree: the banner kept the measurement it had while the shimmer was mounted and the freshly attached `AdView` stayed at 0×0. `onAdLoaded` and `onAdImpression` both fired, the impression was logged and billed, and the slot stayed blank until something unrelated (a rotation, a resize) forced a full traversal. Recomposition did not help either — a semantics/`testTag` change does not invalidate measurement. Both success paths (AdMob `handleAdLoadSuccess` and the `BannerWaterfall` `onBannerLoaded`) now call a new private `forceRelayoutAfterAdSwap()`, which flags the ancestor chain with `forceLayout()`, requests the layout from above Compose's interop holder where `AndroidViewsHandler` will see the pending flag, and repeats once on the next frame in case the request was raised during an in-flight layout pass (`ViewRootImpl.requestLayoutDuringLayout`). No behavior change for XML-hosted banners — the extra pass is a no-op when the layout is already correct

### Changed

- Dependency updates: Google Mobile Ads Next-Gen SDK **1.3.1 → 1.4.0**, Android Gradle Plugin **9.3.0 → 9.3.2**, Firebase BOM **34.17.0 → 34.18.0**, org.json (test only) **20260719 → 20260814**. Play Billing stays at 9.1.0, Kotlin at 2.2.10, Yandex Mobile Ads at 8.3.0, Compose BOM at 2026.08.00

### Notes

- The fix is not test-covered — it depends on a real Compose interop measure/layout traversal that the Robolectric harness cannot drive faithfully; verified on-device against a Compose-hosted banner slot. The existing 176 tests are unaffected
- No billing changes in this release

## [4.4.4] - 2026-08-15

Critical billing hotfix. No API changed. Repairs a v4.4.3 regression that stopped the Play Billing connection from ever being started — billing was dead for the life of the process, with no failure callback and no error log to explain it.

### Fixed

- **Billing never connected on 4.4.3 (regression).** v4.4.3 switched every billing path from the latched `isServiceConnected` flag to the client's live `billingClient.isReady()`. That was correct for the re-query paths, but it was also applied to `connectToGooglePlayBilling()` — and since `enableAutoServiceReconnection()` was added, a `BillingClient` reports `isReady() == true` the instant it is built, before any setup has run. The `if (!isClientReady())` guard was therefore false on every fresh client, so `startConnection(...)` was skipped: setup never began, neither branch of `onBillingSetupFinished` ever fired, `isBillingAvailable`/`isBillingInitialized` stayed `false`, `queryProductDetails` and `verifyPurchased` never ran, and `setBillingListener(...)` could only ever report `SERVICE_TIMEOUT`. Paywalls rendered no prices and no purchase could be launched. `connectToGooglePlayBilling()` now guards on `isServiceConnected` — the right question for "has setup run?", as distinct from "can the client serve a call right now?", which is what `isClientReady()` answers for the re-query paths. Those paths are unchanged and keep the 4.4.3 acknowledgment fix intact
- **A timed-out billing setup reported itself as initialized.** The `setBillingListener(listener, timeout)` timeout runnable set `isBillingInitialized = TRUE` before delivering `SERVICE_TIMEOUT` — but that path means Play did not answer, so setup did not finish; it is the same outcome the `onBillingSetupFinished` failure branch reports, and that branch sets `FALSE`. Host-app guards of the form `if (!initBillingFinish) initBilling()` went permanently quiet, so a connection that timed out once could never be retried for the life of the process. Now sets `FALSE`; the listener still receives `SERVICE_TIMEOUT` either way, so callers that only wait on the callback are unaffected. Predates 4.4.3, but was largely masked until the regression above made timeouts the normal outcome

### Changed

- **Billing connection lifecycle logging.** `initBilling`, `connectToGooglePlayBilling`, `onBillingSetupFinished` and `onBillingServiceDisconnected` now log their state at `DEBUG` under the existing `AppPurchase` tag — client built/null, `isReady()`, `isServiceConnected`, and the setup response code and debug message. The failure above produced complete silence; this class of problem is now visible in `logcat` without attaching a debugger

### Notes

- Neither fix is test-covered — both depend on `BillingClient` connection-state transitions the current harness cannot drive, the same limitation noted in 4.4.3; on-device verification against a Play test track is recommended. The existing 176 tests are unaffected
- No dependency updates and no ad-side changes in this release

## [4.4.3] - 2026-08-15

Bug-fix and dependency release. No API changed. Two silent-failure bugs that cost money: a rewarded load the manager had given up on could sabotage the load that replaced it, and billing could stop acknowledging purchases for the rest of the process — which lets Play auto-refund a completed purchase on day 3.

### Fixed

- **A timed-out rewarded load could sabotage the one that replaced it.** `loadRewardedAdWithTimeout(...)` stops waiting once its timeout elapses, but a request handed to the SDK cannot be cancelled — it keeps running and reports back later, and its callbacks ran the full success/failure path as if they still spoke for the manager. A late callback could discard an ad a *newer* load had just delivered (the failure path ran `rewardedAd = null` unconditionally), clear `isLoading` out from under a request still in flight (letting a duplicate load start), fail callers queued behind a load that had not finished, and schedule a retry nobody was waiting on. Every load path now claims a generation token and checks it before touching shared state — the mechanism `RewardedWaterfall` already used internally. A stale callback answers its own caller and leaves everything else alone; a late ad is **adopted for the next show** rather than dropped, on both the AdMob and waterfall paths. The waterfall failure path also clears `rewardedWaterfall` only when the chain reported on is still the one it installed
- **Billing could stop acknowledging purchases for the rest of the process.** Every re-query was gated on `isServiceConnected`, written only by `onBillingSetupFinished` and cleared by `onBillingServiceDisconnected`. The library enables `enableAutoServiceReconnection()` and the SDK restores the connection without necessarily re-firing that callback, so after one disconnect the flag could stay `false` permanently while the client was ready — silently disabling `verifyPurchased`, `updatePurchaseStatus`, `refreshPurchases` (**including the acknowledgment retry**), `consumePurchase`, `queryProductDetails`, and `connectToGooglePlayBilling`, which skipped reconnecting because it believed it was still connected. Since Play auto-refunds any purchase left unacknowledged for 3 days, a user could be charged, granted the entitlement, then silently refunded with the app still treating them as paying. All paths now consult `billingClient.isReady()`. `onBillingServiceDisconnected` no longer clears `isBillingAvailable` — `isAvailable()` ANDs it with the live readiness check, so it reports `false` only while actually down
- **Acknowledgment required the purchase to match a configured product id.** In `verifyPurchased(...)` and `updatePurchaseStatus()`, `acknowledgePurchaseIfNeeded(purchase)` sat *inside* the loop matching against `inAppProductIdList` / `subProductIdList`, so a `PURCHASED` order whose id the current build does not list was never acknowledged — and auto-refunded on day 3. That covers promo-code grants, products dropped from a newer release, a Console id typo, and users on a build configuring fewer ids than the one they purchased on. Acknowledgment now happens before the id match, unconditionally for every `PURCHASED` purchase; entitlement still requires a configured id

### Changed

- Dependency updates: Google Mobile Ads Next-Gen SDK **1.3.0 → 1.3.1**, Yandex Mobile Ads **8.2.0 → 8.3.0**, Compose BOM **2026.06.01 → 2026.08.00**, Firebase BOM **34.15.0 → 34.17.0**, AppCompat **1.7.1 → 1.8.0**, ConstraintLayout **2.2.1 → 2.2.2**, org.json (test only) **20250517 → 20260719**. Play Billing stays at 9.1.0, Kotlin at 2.2.10
- The `app` sample module now compiles at **JVM 17**, matching the five published modules — it was the only one still pinned to `jvmTarget = "1.8"`, and Compose BOM 2026.08.00 ships artifacts compiled at JVM 11+ that cannot be inlined into 1.8 bytecode, which broke `assembleDebug` on the sample. **No effect on the published artifacts**, whose compile options were already 17

### Documentation

- **`docs/APP_PURCHASE_GUIDE.md` now covers pending purchases.** A pending order (cash, bank transfer, parental approval) can complete while the app is closed, and `onPurchasesUpdated` only fires if the app is running — so Play requires re-querying owned purchases on every foreground. `AppPurchase` queries on billing init, which never runs again if the process survives. The guide now shows calling `refreshPurchases()` from the main activity's `onResume()`, and why that is what stops a completed pending order from being auto-cancelled on day 3

### Notes

- 3 new `RewardedAdManagerStaleLoadTest` cases cover the stale-load contract; 176 tests pass
- The billing changes are not test-covered — both depend on `BillingClient` connection-state transitions the existing harness cannot drive; on-device verification against a Play test track is recommended

## [4.4.2] - 2026-07-29

Bug-fix release. No API changed, but several fixes are user-visible and two affect revenue: rewarded ads could crash the app, a completed purchase could fail to disable ads, blank gaps were left where banner/native slots should have collapsed, and app open ads could appear over excluded screens.

### Fixed

- **Rewarded ad callbacks were delivered on a background thread.** `RewardedAdManager`'s direct show path attached the Next-Gen SDK's callbacks with no marshalling — including the abstract `onRewardEarned` and `onAdDismissed`, which is exactly where apps grant the reward and update the UI. Produced a `CalledFromWrongThreadException` or a corrupted UI update on any rewarded flow touching a view. All load, show and reward callbacks now post to main; the waterfall path is marshalled explicitly too, so the guarantee no longer depends on provider behavior. The v4.3.1 threading fix covered interstitial and banner/native but missed rewarded
- **A completed purchase could fail to disable ads.** `handlePurchase(Purchase)` gated every entitlement mutation on `productDetailsMap`, populated only by a successful `queryProductDetailsAsync` — and Play declines ids routinely (hence `getUnfetchedProducts()`). The purchase was acknowledged and `onProductPurchased` fired, but `isPurchased()` stayed `false` and ads kept serving until the next launch, since `verifyPurchased()` only runs on billing-service connect. Product type now resolves from the configured id lists first (as `verifyPurchased` already did), then product details, then the purchase's own `isAutoRenewing()`
- **Blank gaps where an ad should have collapsed.** In XML, `NativeBannerSmall`/`Medium`/`Large` hid only the shimmer for premium users and left the root visible; `NativeBannerMedium` never collapsed on load failure at all and `NativeBannerSmall` only did so on the strategy path. In Compose, every wrapper claimed its height with a Compose modifier while the hide logic lived in the View's `visibility` — so the ad vanished and the gap stayed — and each `update` block then forced the view back to `VISIBLE`, which for banners ran through `showAd()` and **restarted the shimmer** on an empty slot. Height is now driven by slot state, and all five Compose ad composables gate on `rememberPurchaseStatus()`
- **Compose silently loaded nothing on a wrapped context.** 12 sites gated on `context is ComponentActivity` with no `ContextWrapper` unwrapping and, at ten of them, no `else` branch. `LocalContext.current` is a `ContextThemeWrapper` inside `Dialog`/`ModalBottomSheet` composables and under theme wrappers, where the ad never loaded and no failure callback fired. New `Context.findComponentActivity()` unwraps the chain, mirroring `NativeBannerSmall.findHostActivity()`
- **App open ads could appear over excluded screens.** The pending-ad path taken when an ad loads while backgrounded bypassed both `isActivityExcluded(...)` and `skipNextAd`, so an ad could show over a splash/PIN screen or during a flow protected by `disableAppOpenAdsTemporarily()`
- **A replaced or cancelled retry stranded its owner.** `AdRetryManager` keys retries by ad unit id, and `NativeAdIntegrationManager` withholds the failure when it schedules one — so two native views sharing an ad unit (the screen key resolves to the base id) collided and the evicted view shimmered forever. `scheduleRetry` now takes an `onDropped` callback, delivered via `Handler.post` so a handler that reschedules cannot re-enter `scheduleRetry` mid-mutation. A non-atomic get-then-remove in `cancelRetry` was fixed alongside
- **Duplicate `onNextAction()` and duplicate shows.** `AdManager`'s force-show and splash flows guarded their outcomes with plain `var`s written from both the SDK thread and the main-thread timeout; a race could deliver the terminal callback twice or attempt two shows. Each flow now uses one `AtomicBoolean` latch across load-success / load-failure / timeout. `onAdShowedFullScreenContent` also invoked `callback.onAdShowed()` on the SDK thread while the dismiss/fail paths beside it marshalled correctly
- **`BannerAdView` leaked its Activity and kept loading ads after detach.** Auto-refresh was never stopped on detach, so a banner in a `RecyclerView`/`ViewPager`/fragment kept requesting ads indefinitely (each refresh schedules the next) with the pending `Runnable` retaining the Activity. Host `ON_DESTROY` only covers whole-Activity teardown. Refresh now stops on detach and resumes on re-attach, and the lifecycle observer is unregistered on cleanup
- **`RewardedAdManager` retry closures retained the Activity** passed to `showAd()`, parked on the main `Handler` off a process-lifetime singleton. Now use the application context, as `AdManager` already did at three sites
- `AdManager` no longer opens its loading dialog over a finishing/destroyed activity — a `BadTokenException` there left `isFetchingWithDialog` stuck `true`, permanently short-circuiting every later force-show
- `showWaterfallWithWelcomeDialog` attaches to an in-flight load instead of starting a duplicate, matching its non-waterfall twin
- Restored / already-acknowledged purchases now reach the purchase history listener

### Changed

- **An account-hold subscription no longer disables ads.** `getSubscriptionState()` already reported `ON_HOLD` and `isSubscriptionActive()` already returned `false`, but `isPurchased()` still counted them — leaving those users with no premium features *and* no ads. Apps that deliberately keep serving on-hold users ad-free must check `isSuspended()` explicitly; pair `hasSubscriptionOnHold()` with `showInAppMessages(...)` to prompt a payment fix
- **Premium users no longer reserve ad space in Compose** — composables return before creating the view, so the slot occupies zero height instead of an empty block

### Documentation

Also shipped in this release (documentation and CI only — no effect on the artifacts):

**Added**

- **`.github/workflows/sync-wiki.yml`** — mirrors `wiki/` into the GitHub wiki repository on every push to `main` that touches it. The wiki is a separate git repo (`<repo>.wiki.git`), so the `wiki/` directory here was only ever a source copy; editing it published nothing. That gap is why the live wiki had drifted to 2.8.0. Removals propagate, and the job is a no-op when the two already match

**Fixed**

- **The entire wiki was refreshed against source.** Install snippets across all pages moved to `v4.4.1` (they ranged from `v2.8.0` to a literal `VERSION` placeholder), as did version-stamped page titles and `**Library Version**` lines
- **`FRESH_WITH_CACHE_FALLBACK` was missing from every strategy list in the wiki**, including the dedicated Ad Loading Strategies page, which described "three loading strategies" and documented only three. That page's availability matrix also marked Native/`ONLY_CACHE` as unsupported while its own footnote described the combination working — `NativeAdIntegrationManager` handles all four strategies, so the matrix is now all-supported
- **Native ad configuration added to the wiki Configuration page.** The v4.3.3 settings (`defaultNativeMediaAspect`, `nativeVideoStartMuted`, `nativeVideoClickToExpand`, `nativeVideoCustomControls`) had never been documented there, and there was no native section at all
- **Custom templates (v4.3.0) and media aspect (v4.3.3) added to the Native Ads page** — `setCustomTemplate(...)` and `setMediaAspect(...)` appeared nowhere in the native documentation
- **Setup snippets that omit `MobileAds.initialize()`** on the Interstitial Ads and Configuration pages now carry a note that the call is mandatory as of 4.2.0. Both show configuration only, and configuration alone yields an app that never loads ads

- **Native ad template count was wrong everywhere it appeared.** The figure was stated as 17, 27, 28 or 37 depending on the file; the actual number is **38**, one per entry in the `adTemplate` enum in `attrs.xml`, each with a backing `layout_native_*.xml`. The most common wrong value has a specific cause: the enum's values run `0`–`37`, so 37 is the highest *index*, not the count. The `[3.6.0]` entry below shows the same off-by-one — it reads "total templates: 27 → 37" while listing the new `flat_*` values as 28–37, which only reconciles at 38. Corrected in `README.md`, `CLAUDE.md`, `wiki/NativeAdManager.md`, `docs/NATIVE_TEMPLATE_VIEW.md` and `docs/COMPOSE_INTEGRATION.md`. Historical entries in this file are deliberately left as written
- **`wiki/Home.md` described 2.8.0** — five majors behind. It stated the version three times (header, "What's New", install snippets), all now 4.4.1, with the yandex module and the compileSdk 37 step added to the snippet, and a Recent Highlights block for 4.4.0 / 4.3.x / 4.2.0 so the Next-Gen SDK migration is reachable from the wiki landing page
- **The wiki Quick Configuration snippet produced an app that never loads ads.** It constructed `AppOpenManager` with no `MobileAds.initialize()` call — a legacy-SDK pattern that has been broken since 4.2.0 removed the SDK's silent lazy-init, and which also races the `ProcessLifecycleOwner` observer ahead of initialization. Replaced with the sample app's pattern: initialize off the main thread, construct `AppOpenManager` only after it returns
- **`wiki/Home.md` factual drift** — API badge said 21+ (minSdk is 24); the loading-strategy list showed 3 of 4, omitting `FRESH_WITH_CACHE_FALLBACK`; the page index omitted all six billing pages, including the 4.4.0 Subscription Offers page
- **`wiki/NativeAdManager.md` template table read as exhaustive** but listed roughly 15 of 38, contradicting its own stated total. Now labelled a selection, with rows for the themed and `flat_*` families and a link to `attrs.xml` as the authoritative list

### Notes

- 5 new `AdRetryManager` tests cover the `onDropped` contract; 173 tests pass
- The layout fixes are not test-covered (the Compose module has no test source set); on-device verification is recommended

## [4.4.1] - 2026-07-29

Patch release: updates the Google Mobile Ads Next-Gen SDK to 1.3.0 and repairs three documentation-delivery channels that had silently gone stale — the API docs site had not regenerated since the Dokka 2.x upgrade, the MCP documentation server was stuck on npm at 1.0.0 (January 2026), and that server's tool schemas hardcoded which versions and classes existed, so they rejected 4.4.0 as unknown. **No AdManageKit API changed.**

### Changed

- **Google Mobile Ads Next-Gen SDK 1.2.1 → 1.3.0** (`adsMobileSdk` in `gradle/libs.versions.toml`). The SDK is an `api` dependency, so apps on 4.4.1 resolve 1.3.0 transitively unless they pin it themselves. No AdManageKit code needed to change — the library was already on Next-Gen patterns throughout. `assembleDebug` and the full unit test suite (168 tests) pass against 1.3.0

### Fixed

- **API documentation generation (Dokka)** — the Deploy API Documentation workflow failed on every release since the Dokka 2.x upgrade, so the published KDoc never gained any 4.x types. On an Android module Dokka registers a source set per variant plus a generic `main`, and `main`/`debug`/`release` all cover `src/main`, tripping the duplicate-source-root check. Dokka now documents the **release variant only** — matching what each module publishes via `components["release"]` — and suppresses the rest, which also keeps test and androidTest sources out of the public API docs. Configured once in the root build, so new modules are covered automatically. Now emits 1244 pages across all five modules, including the 4.4.0 billing types
- **MCP server npm publishing** — the `publish-npm` job never installed dependencies, so `prepublishOnly`'s `npm run build` re-ran `tsc` with no `node_modules` and died with `TS2307` on every import; the build job's artifact could not help, since `prepublishOnly` rebuilds from source regardless. Adds `npm ci` and drops the redundant `download-artifact` step. Also declares **`zod` as a direct dependency** — it is imported by two tool modules but appeared in neither `dependencies` nor `devDependencies`, resolving only via npm hoisting it out of `@modelcontextprotocol/sdk`
- **MCP tool schemas drifting from bundled docs** — `get_release_notes` accepted 17 versions against 38 bundled release-notes files (rejecting everything from 3.4.0 onward, with `"latest"` hardcoded to 3.3.8), `get_migration_guide` omitted the 4.2.0 Next-Gen SDK migration, `get_api_reference` listed 16 classes against 34 documented sections, and `TOPIC_MAP` had no `Subscription-Offers` entry. These lists are now derived at startup from the bundled content — scanning `docs/release-notes/`, the README's `### Migrating to X` headings, and the `API_REFERENCE.md` section parser — so shipping a doc is sufficient to make it reachable. The hardcoded `RELEASE_VERSIONS` / `MIGRATION_VERSIONS` / `API_CLASS_NAMES` constants are removed
- **MCP code-generation templates emitting obsolete APIs** — `generate_config` emitted no `MobileAds.initialize()` call, so since v4.2.0 (Next-Gen SDK, no silent lazy-init) the generated `Application` class produced an app that never loads ads. Both languages now initialize explicitly off the main thread, read the application id from the manifest, and construct `AppOpenManager` only after initialization returns. Billing `setup` gained `setDebugMode(BuildConfig.DEBUG)`, obfuscated account ids and `ProductDetailsListener`; `subscribe` now shows the offer-explicit form instead of the overload that can charge for a plan the user did not pick; new `offers` and `account_hold` scenarios were added; `SubscriptionState.ON_HOLD` is handled; and the Java template — previously a stub covering only `setup` and `purchase` — now mirrors the Kotlin coverage
- **`FRESH_WITH_CACHE_FALLBACK` missing from MCP loading-strategy enums** — it was absent from every strategy field, and native ads were restricted to two of the four values. All four fields now share an `AD_LOADING_STRATEGIES` constant mirroring `AdLoadingStrategy.kt`

### Notes

- The MCP server is versioned separately and published as **1.2.0**
- The MCP server bundles docs from the repository at publish time, so release notes and wiki pages ship automatically once committed

## [4.4.0] - 2026-07-28

Minor release focused on the billing module: subscription offers can now be purchased individually, offer pricing can be compared and normalized without hand-parsing ISO-8601, Play Billing 9's one-time product offers (discounts, rentals, pre-orders, limited quantity) are surfaced, and account hold is detected client-side. Purely additive — no existing method signature changed.

### Added

- **Purchase a specific offer** — `subscribe(activity, subsId, offerToken)`, `subscribe(activity, OfferInfo)`, `purchase(activity, productId, offerToken)`, `purchase(activity, OneTimeOfferInfo)`, and `updateSubscription(activity, newSubsId, offerToken, oldPurchaseToken, mode)`. Previously a multi-offer paywall could not buy the offer the user tapped: the library always resolved the token itself (the configured `trialId`, else Play's *last* offer), so a user selecting "yearly" could be charged for whichever plan happened to be last in the list
- **Offer lookup** — `getIntroOffer`, `getOfferById`, `getOfferByBasePlanId`, `getOffersByTag` / `getOfferByTag`, `getBestValueOffer` (lowest cost per month), `getCheapestFirstCycleOffer` (cheapest way in). Offer tags let a paywall be re-targeted from the Play Console without an app update
- **`BillingPeriod`** — parses the ISO-8601 periods Play returns (`P7D`, `P1M`, `P1Y`) into a dominant `unit` + `count` pair for localized plurals, plus normalized `totalMonths` / `totalDays`. Includes `savingsPercent(...)` and `pricePerMonthMicros(...)` for cross-cadence comparison
- **Normalized pricing on `OfferInfo`** — `pricePerMonthMicros`, `pricePerWeekMicros`, `firstCyclePriceMicros` / `firstCyclePrice` (what the user actually pays today), `introDiscountPercent`, `trialDays`, `introTotalDays`, parsed period accessors, `isBaseOffer` / `hasPromotion`, and `hasTag(...)`
- **`AppPurchase.getSavingsPercent(monthlyId, yearlyId)`** and `getFormattedPricePerMonth(productId)` — the "Save 40%" and "$5.00/month, billed yearly" strings paywalls need; both compare *base* offers so trial and intro phases do not distort the result
- **Installment plans** — `OfferInfo.isInstallmentPlan`, `installmentCommitmentPayments`, `installmentRenewalCommitmentPayments`
- **One-time product offers (Play Billing 9)** — new `OneTimeOfferInfo` plus `getOneTimeOffers`, `getOneTimeOffer`, `getBestOneTimeOffer`. Surfaces discounts (`effectiveDiscountPercent`, `fullPriceMicros`), rentals, pre-orders, limited quantity (`isSoldOut`) and validity windows. A single one-time product can carry several offers; the legacy `getOneTimePurchaseOfferDetails()` exposes only one
- **Trial eligibility** — `isEligibleForFreeTrial(productId)` and `isEligibleForIntroPrice(productId)`. Play filters offers per account, so the presence of a trial offer *is* the eligibility signal; these name that explicitly so paywalls stop promising trials the user cannot claim
- **Fraud-prevention and disclosure flow params** — `setObfuscatedAccountId`, `setObfuscatedProfileId` (Google-recommended hashed identifiers, never raw account data) and `setOfferPersonalized` (required EU disclosure when prices are personalized). Applied to every billing flow the library launches
- **Product-details diagnostics** — `setProductDetailsListener(...)` reports what loaded and what did not per product type, `getUnfetchedProducts()` returns Play's reason codes for ids it declined, and `isProductDetailsLoaded` / `areAllProductDetailsLoaded` distinguish "no products" from "not loaded yet". An empty paywall is no longer silent
- **Play in-app messaging** — `showInAppMessages(activity, listener)` shows Play's payment-recovery flow for subscriptions whose payment was declined; the library refreshes purchase state before invoking `onSubscriptionRecovered`, so `isPurchased()` is already correct in the callback
- **Pending plan changes** — `PurchaseResult.hasPendingPurchaseUpdate()`, `getPendingProductIds()`, `getPendingPurchaseToken()`, and `AppPurchase.hasPendingSubscriptionChange()`. The current plan stays the entitlement in force until the change is paid for
- **`AppPurchase.formatPrice(micros, currencyCode)`** — locale-aware formatting for locally-derived prices such as per-month figures

### Changed

- **Account hold is detected client-side** — `PurchaseResult.isSuspended()` is populated from Play Billing 9's signal, and `getSubscriptionState()` now returns `ON_HOLD` for those purchases instead of `ACTIVE`/`CANCELLED`. **This is a behavior change:** `isSubscriptionActive()` returns `false` during account hold, which is what Google requires — an on-hold user has not paid and must not keep premium access. Detecting this previously required server-side verification. Apps that want to keep serving on-hold users must check `isSuspended()` explicitly. `AppPurchase.hasSubscriptionOnHold()` reports it globally; pair it with `showInAppMessages(...)` to let users recover
- **Subscription `PurchaseResult`s carry full purchase data** — `toSubsPurchaseResult` now builds via `PurchaseResult.fromPurchase(...)` instead of the legacy 9-argument constructor, so signature, account identifiers, account-hold state and pending plan changes are populated on subscription results
- All purchase paths funnel through one internal `launchFlow(...)`, so obfuscated identifiers and the personalized-offer flag can never be applied inconsistently across `purchase` / `subscribe` / `updateSubscription`

### Notes

- `OfferInfo` gained a trailing `installmentPlanDetails` constructor parameter (defaulted to `null`). Source-compatible; obtain instances from `AppPurchase` rather than constructing them
- The billing module's unit tests now build real `ProductDetails` fixtures from Play-shaped JSON (`org.json` added as a test-only dependency), so offer classification is verified against the billing library's own parser rather than a stand-in

## [4.3.5] - 2026-07-27

Patch release: `appOpenAdFreshnessThreshold` (default 4 hours) is now enforced on every app open show path. Only `ON_DEMAND` consulted it before — `HYBRID`, `FRESH_WITH_CACHE_FALLBACK`, `ONLY_CACHE`, and the multi-provider waterfall gated on "an ad object exists" and could show a day-old cached ad. Stale ads are now discarded and replaced instead of shown. No API changes.

### Fixed

- **`appOpenAdFreshnessThreshold` honored by all loading strategies** — `HYBRID`/`FRESH_WITH_CACHE_FALLBACK` and `ONLY_CACHE` gated on `isAdAvailable()` and would show an arbitrarily old cached ad; both now gate on freshness and drop the stale ad before fetching a replacement (welcome dialog on `HYBRID`, silent background prefetch on `ONLY_CACHE`)
- **Waterfall app open ads record their load time** — `adLoadTime` was stamped only on the direct AdMob load path, so `isCachedAdFresh()` could never return `true` for a waterfall-loaded ad; all three waterfall load paths (`fetchViaWaterfall`, splash fetch, dialog fetch) now stamp it, and `isCachedAdFresh()` recognizes a ready waterfall ad via `isAdAvailable()`
- **Waterfall show path checks freshness** — `showAdIfAvailable()` used `appOpenWaterfall?.isAdReady()` alone; it now requires a fresh ad and destroys a stale chain before re-fetching
- **`appOpenAdTimeout` default made consistent at 10 seconds** — the property initialized to `4.seconds` while `resetToDefaults()` set `10.seconds`, so the effective timeout depended on whether `resetToDefaults()` had ever run (and two config unit tests asserting `4.seconds` failed). 4s is too short for the fetch-with-dialog paths (`ON_DEMAND`, `HYBRID` without a fresh cached ad) — the dialog gave up before a fresh ad arrived; both paths and the docs/wiki tables now say 10 seconds
- **Background prefetch refreshes stale ads** — the `onStop` prefetch (active when `appOpenFetchFreshAd = false`) skipped loading whenever any ad was cached, so a stale ad was never replaced while the app sat in the background; it now prefetches on staleness, discarding the old ad first so the fetch isn't short-circuited

### Changed

- **KDoc corrected for `appOpenFetchFreshAd` and `appOpenAdFreshnessThreshold`** — `appOpenFetchFreshAd` controls fetch *timing* only (background prefetch vs. foreground fetch), never whether a cached ad is shown; `appOpenAdFreshnessThreshold` is documented as applying to every strategy rather than only `ON_DEMAND`

## [4.3.4] - 2026-07-25

Patch release: restores the pre-4.2.0 default adaptive banner height. The Next-Gen SDK migration (4.2.0) had silently switched every adaptive banner path to the taller *large anchored adaptive* format; `ADAPTIVE` now requests the standard anchored adaptive size (~50-90dp) again, and the taller format is opt-in via the new `BannerAdSize.ADAPTIVE_LARGE`.

### Fixed

- **Default adaptive banner height restored to standard** — `BannerAdView`, `AdMobBannerProvider` (waterfall), and `BannerAdCompose` all requested `AdSize.getLargeAnchoredAdaptiveBannerAdSize` since 4.2.0, making the default banner noticeably taller than 3.x/4.1. `ADAPTIVE` now maps back to `AdSize.getCurrentOrientationAnchoredAdaptiveBannerAdSize` (~50-90dp, matching v3.6.0 behavior); the Compose height reservation and shimmer placeholder follow the requested variant
- **`NativeMediaAspect.kt` missing from the published 4.3.3 sources** — the file was referenced by the 4.3.3 release commit but never committed, breaking CI and the JitPack `4.3.3` build; the file is now in the tree (the `v4.3.3` tag was also re-pointed to a buildable commit)

### Added

- **`BannerAdSize.ADAPTIVE_LARGE`** — opt-in large anchored adaptive banner (taller full-width slot for higher viewability). Select programmatically (`loadBanner(activity, adUnitId, BannerAdSize.ADAPTIVE_LARGE)` / `setBannerAdSize(...)`), in XML (`app:bannerAdSize="adaptive_large"`), or in Compose (`adSize = BannerAdSize.ADAPTIVE_LARGE`). Works with retries, auto-refresh, and the multi-provider waterfall; collapsible banners accept it (any anchored adaptive size qualifies)

### Changed

- The `bannerAdSize` XML attr gained `adaptive_large`; the attr's internal enum values were renumbered to match the new `BannerAdSize` ordinal order. XML uses named values only, so existing layouts are unaffected after a recompile — but code persisting raw `BannerAdSize.ordinal` values should migrate to names

## [4.3.3] - 2026-07-23

Patch release: native ad requests now send a media-aspect-ratio hint matched to each template's `MediaView` slot shape and carry global `VideoOptions` (start-muted by default), so served image/video media fits the slot with less cropping and video creatives play back consistently. New `AdManageKitConfig` fields and a per-view `NativeTemplateView.setMediaAspect(...)` override expose the behavior; all defaults preserve prior request behavior.

### Added

- **`NativeMediaAspect` enum** (`config` package) — `UNSPECIFIED`, `ANY`, `LANDSCAPE`, `PORTRAIT`, `SQUARE`; a *hint* (not a filter) mapped to the Next-Gen SDK's `NativeAd.NativeMediaAspectRatio`
- **`AdManageKitConfig.defaultNativeMediaAspect`** (default `ANY`) — media-aspect hint for requests that don't specify their own (programmatic loader, multi-provider waterfall, custom templates)
- **`AdManageKitConfig.nativeVideoStartMuted`** (default `true`), **`nativeVideoClickToExpand`** (default `false`), **`nativeVideoCustomControls`** (default `false`) — global `VideoOptions` applied to every native request that can render media; all covered by `resetToDefaults()`
- **`NativeTemplateView.setMediaAspect(NativeMediaAspect?)` / `getMediaAspect()`** — per-view override of the media-aspect hint; `null` reverts to the per-template default, `UNSPECIFIED` sends no hint

### Changed

- **Native requests carry media/video preferences.** `NativeTemplateView` derives the aspect hint from the current template's slot shape (portrait for vertical/story templates, square for grid/square-video, landscape for wide media templates, none for media-less banner templates); `NativeLarge` requests `LANDSCAPE`; the programmatic loader, `AdMobNativeProvider`, and waterfall requests use `defaultNativeMediaAspect`. Hints and `VideoOptions` are preferences — the network still decides image vs. video, and media-less templates degrade gracefully

## [4.3.2] - 2026-07-21

Patch release: banner shimmer placeholder now reserves the real adaptive-banner height from the first frame (and in the layout preview), and the Compose native ad no longer clips its call-to-action button. Also bumps the Android Gradle Plugin to 9.3.0.

### Fixed

- **Banner shimmer reserves the real ad height immediately** — the placeholder is now sized in `init` and again on `setBannerAdSize()`, so it no longer collapses to the template's natural ~50dp (a small shimmer surrounded by empty space) on the first runtime frame and in the design/layout preview before a load resizes it
- **Adaptive banner shimmer uses the SDK's resolved pixel height** — `adjustShimmerLayout` now measures via `AdSize.getHeightInPixels()` / `getWidthInPixels()` rather than `density * nominal-dp`. An anchored-adaptive banner's nominal dp height under-reports the real slot, which previously left the shimmer at ~50dp with empty space below while the taller ad loaded in; adaptive placeholders also fill the full width to line up edge-to-edge with the loaded ad
- **Adaptive banner size resolves without an Activity** — `getAdSize()` now accepts a plain `Context` and falls back to the window/display width before layout, so the adaptive size computes correctly in the preview and during `init` instead of dropping to the 50dp `AdSize.BANNER` fallback
- **Placeholder sizing can never break rendering** — `adjustShimmerLayout` is wrapped so an SDK call made before `MobileAds` is initialized (e.g. in the layout preview) is caught and logged; the shimmer keeps its XML height instead of crashing
- **Compose `NativeAdCompose` no longer clips the CTA button** — the per-size height is now applied as a minimum (`heightIn(min = …)`) rather than a fixed `height()`. A tall ad (e.g. a 3-line body in the `MEDIUM` layout) could be clipped at the bottom, hiding the call-to-action — a native-ad policy violation. Short ads keep the intended size; tall ones expand so the CTA stays fully visible and tappable

### Changed

- Android Gradle Plugin bumped to **9.3.0** (from 9.2.1)

## [4.3.1] - 2026-07-16

Patch release: fixes crashes caused by Next-Gen SDK callbacks being delivered on background threads, plus a load-site guard for app open ads.

### Fixed

- **Interstitial callbacks now delivered on the main thread** — GMA fires the full-screen dismiss and failed-to-show callbacks on a background thread. `onNextAction()` is now marshalled to the main thread on both paths, preventing `CalledFromWrongThreadException` at every `InterstitialAdBuilder.show { }` call site whose handler touches views
- **Interstitial `onAdLoaded` no longer risks an NPE** — the load callback now passes the non-null local ad instead of re-reading the shared `mInterstitialAd` field, which a concurrent show/dismiss/load on another thread could null between assignment and use
- **Banner waterfall runs its chain on the main thread** — a provider's background-thread failure callback previously advanced the chain there, constructing the next provider's banner `View` off the main thread (`Can't create handler inside thread that has not called Looper.prepare()`). The chain and the `onBannerLoaded` delivery are now marshalled to the main thread
- **Native waterfall runs its chain on the main thread** — same fix for `NativeWaterfall`: the chain advance and `onNativeAdLoaded` delivery are marshalled to the main thread so the next provider's native `View` is never built off-thread
- **`NativeTemplateView` failure callback delivered on the main thread** — `onFailedToLoad` (and the placeholder/shimmer hide) now run together on the main thread; `NativeAdLoader` delivers this callback on a background thread and handlers commonly touch views
- **App open ads: defense-in-depth load guard** — `fetchAdWithRetry` now skips the load if `MobileAds` is not yet initialized, protecting the load site regardless of which path reaches it (complements the existing `fetchAd` / `showAdIfAvailable` guards)

## [4.3.0] - 2026-07-14

Feature release: all standard AdMob banner sizes, custom native ad templates, and a redesigned size-adaptive banner shimmer with night-mode support.

### Added

#### Banner ad sizes
- New `BannerAdSize` enum (`com.i2hammad.admanagekit.config`) covering every standard AdMob banner size: `ADAPTIVE` (default, previous behavior), `BANNER` (320x50), `LARGE_BANNER` (320x100), `MEDIUM_RECTANGLE` (300x250), `FULL_BANNER` (468x60, tablets), `LEADERBOARD` (728x90, tablets)
- `BannerAdView.loadBanner(activity, adUnitId, adSize, callback)` overload, `setBannerAdSize()` for a per-view default, and an optional `adSize` parameter on the full `loadCollapsibleBanner` overload
- `app:bannerAdSize` XML attribute on `BannerAdView`
- `BannerAdCompose` gains an `adSize` parameter; fixed sizes reserve their exact height (no layout jump) and center horizontally
- The selected size survives retries, auto-refresh, and manual `refreshAd()`; in multi-provider waterfalls it is applied to the AdMob providers in the chain (`AdMobBannerProvider.adSize` is now a settable `var`)
- Collapsible banners require `ADAPTIVE` per AdMob policy; a fixed size logs a debug warning

#### App open ads: late MobileAds initialization support
- `AppOpenManager` no longer requires `MobileAds.initialize()` to have completed before it is constructed. Every load path is guarded: the automatic on-foreground show skips and defers a background prefetch until the SDK is ready; `fetchAd(callback)` / `forceShowAdIfAvailable(callback)` wait for initialization within their existing timeout budget and still deliver a terminal callback (`onFailedToLoad` / `onNextAction`) if it never completes, so splash flows are never stranded
- New `AppOpenManager.isMobileAdsReady()` — confirmation that the SDK is initialized and ads can be requested (distinct from `isAdAvailable()`, which reports a loaded ad). Waterfall chains without an AdMob provider report ready regardless of MobileAds state
- Sample app and `docs/app-open-ads.md` document the recommended construction order (create `AppOpenManager` after `MobileAds.initialize()` returns)

#### Custom native ad templates
- `NativeTemplateView.setCustomTemplate(layoutResId, shimmerResId, sizeHint)` / `clearCustomTemplate()` / `isUsingCustomTemplate()` — render a fully custom layout instead of one of the 37 built-in presets. The layout's root must be (or inflate as) a Next-Gen SDK `NativeAdView` reusing the standard asset ids
- `app:customAdLayout` / `app:customAdShimmerLayout` XML attributes on `NativeTemplateView`
- `NativeTemplateCompose` gains `customLayoutResId`, `customShimmerResId`, and `customSizeHint` parameters

### Changed

- **Banner shimmer redesigned**: one size-adaptive layout serves every `BannerAdSize` (a weighted media block absorbs extra height on tall formats); modern rounded card + placeholder bars consistent with the newer native shimmer templates
- **Banner shimmer supports night mode**: previously a hardcoded white card in dark theme; now uses day/night colors (`dn_card_background`, new `dn_shimmer_placeholder`)

### Fixed

- Banner shimmer is now sized to the requested ad on the **waterfall path** too (previously always the ~56dp default row, causing a layout jump when the ad arrived — up to 250dp for `MEDIUM_RECTANGLE`)
- Banner shimmer is horizontally **centered** to match the loaded ad's position (previously start-aligned while the ad rendered centered)

## [4.2.0] - 2026-07-08

Major SDK migration: the Google Mobile Ads **Next-Gen SDK** replaces the legacy `play-services-ads` dependency on `main` (previously only available on a separate, now-retired `nextgen` branch), Google Play Billing Library is upgraded to 9.1.0, and `compileSdk` moves to 37. Includes two native-ad rendering fixes found while validating the migration.

### Changed — Breaking

- **Google Mobile Ads SDK**: `com.google.android.gms:play-services-ads` replaced with `com.google.android.libraries.ads.mobile.sdk:ads-mobile-sdk:1.2.1` (stable). The legacy SDK is no longer pulled in transitively at all — consumer apps that referenced `com.google.android.gms.ads.*` types directly through AdManageKit's callback parameters (`AdKitError`/`AdKitLoadError`/`AdKitValue` type aliases, `AdManager.loadInterstitialAd(context, adUnitId, callback)`'s callback type, all Compose composable callback parameters, `NativeTemplateView`/`ProgrammaticNativeAdCompose`'s exposed `NativeAd`/`NativeAdView` types) now receive Next-Gen SDK types instead. Code that only calls the callback methods (`onFailedToLoad`, `onAdLoaded`, etc.) without touching legacy-only members (e.g. the old `AdError.domain`) is source-compatible; code that does will need updating
- **Custom native ad layouts**: XML layouts supplying custom templates must retarget `com.google.android.gms.ads.nativead.NativeAdView`/`MediaView` → `com.google.android.libraries.ads.mobile.sdk.nativead.NativeAdView`/`MediaView`, and `com.google.android.gms.ads.nativead.AdChoicesView` → `com.google.android.libraries.ads.mobile.sdk.common.AdChoicesView`
- **`MobileAds.initialize()` is now mandatory** before any ad request — the Next-Gen SDK throws instead of the legacy SDK's silent lazy-init. Call it once at app startup (it's policy-compliant to do so before UMP consent; only the ad *request* needs to wait for consent)
- **`compileSdk` requirement raised to 37** (transitively required by `androidx-core-ktx` 1.19.0+); consumer apps' `compileSdk` must be 37 or higher
- Banner `pause()`/`resume()` are now no-ops — the Next-Gen SDK's `AdView` has no equivalent methods

### Changed

- Google Play Billing Library upgraded 8.3.0 → **9.1.0**. No API changes were required in `AppPurchase` — the codebase was already on v8+ patterns (`enablePendingPurchases(PendingPurchasesParams)`, `enableAutoServiceReconnection()`, the `(BillingResult, QueryProductDetailsResult)` callback signature). Source-compatible for consumers of `AppPurchase`/`PurchaseItem`

### Fixed

- **Native ad `MediaView` rendering blank** in `NativeTemplateView` and the programmatic native provider: a manual `mediaView.mediaContent = ...` assignment before `registerNativeAd()` — a leftover pattern from the legacy SDK — left the Next-Gen SDK's automatic media rendering uninitialized. Removed; `registerNativeAd(nativeAd, mediaView)` alone now handles it, per Google's documented pattern
- **`NativeAdView.mediaView` getter returning `null`** for dynamically-inflated templates (`NativeTemplateView`, and the `LARGE` size in the programmatic provider): the getter's internal auto-discovery only resolves once the view is genuinely window-attached, which isn't yet true for a freshly `LayoutInflater.inflate(..., null)`-created view. Both call sites now look the `MediaView` up directly via `findViewById()` instead
- **Native Validator "asset outside native ad view" false-positive risk** on deeply-nested templates (e.g. `CARD_MODERN`'s `MaterialCardView`-wrapped advertiser text): `registerNativeAd()` was called immediately after adding the view to its placeholder, before the next layout pass had measured/positioned the freshly-inflated subtree. Deferred via `doOnNextLayout {}` so registration happens against real, laid-out bounds

## [3.6.0] - 2026-06-13

Native-ad waterfall improvements: Yandex now renders the same templates as AdMob, and the programmatic native loader honours the provider chain.

### Added

#### Yandex native ads match AdMob templates
- `YandexNativeProvider` now renders the **exact AdMob native template** selected on `NativeTemplateView` (all 37 templates) instead of a generic size-based view. The chosen template's layout is inflated and Yandex assets are bound to the standard asset ids (`ad_headline`, `ad_body`, `ad_call_to_action`, `ad_app_icon`, `ad_advertiser`, `ad_media`), with the Google `MediaView` swapped for a Yandex `MediaView` and a small mandatory Yandex compliance row (feedback + sponsored + warning) appended. Falls back to the built-in size-based view if a template can't be bound
- `NativeAdProvider.loadNativeAd` gains an optional `templateLayoutResId: Int = 0` parameter carrying the template layout down the waterfall (kept an `Int` so the core module stays dependency-free)

#### Programmatic native loader respects the waterfall
- `ProgrammaticNativeAdLoader` (and `NativeAdManager.loadNativeAdProgrammatically` / `loadSmall|Medium|LargeNativeAd` / `loadNativeAdIntoContainer`) now route through the provider chain when one is configured via `AdProviderConfig.setNativeChain`, so AdMob no-fill falls back to other providers (e.g. Yandex). With no chain configured the pure-AdMob path is unchanged
- `ProgrammaticAdCallback.onProviderAdLoaded(adView, nativeAdRef)` — new default-no-op hook delivering non-AdMob (e.g. Yandex) views; AdMob fills still arrive via the typed `onAdLoaded`. `ProgrammaticNativeAdCompose` and `loadNativeAdIntoContainer` display these automatically
- `NativeAdProvider.NativeAdCallback` gains `onNativeAdOpened()` / `onNativeAdClosed()` default hooks, forwarded by `AdMobNativeProvider` and the waterfall so open/close events fire consistently whether or not a chain is configured

#### Cancellable loads
- The programmatic native load methods now return a `ProgrammaticNativeAdLoader.NativeAdLoadHandle` whose `cancel()` stops delivery of further callbacks; a fill arriving after cancellation is destroyed instead of pushed into a dead view hierarchy. `ProgrammaticNativeAdCompose` cancels automatically on dispose/reload

### Fixed
- `loadNativeAdIntoContainer` no longer leaks the previously displayed `NativeAd` — it destroys the prior ad (tracked via a container view tag) before replacing the container's content
- An AdMob cached ad no longer short-circuits a configured waterfall when AdMob is **not** first in the chain (e.g. a Yandex-first chain), which previously violated the configured provider order
- Non-AdMob waterfall fills delivered through the raw `loadNativeAd` callback no longer fail silently: the loader logs a warning when the callback doesn't override `onProviderAdLoaded`

### Changed
- The programmatic native load methods changed their return type from `Unit` to `NativeAdLoadHandle`. **Source-compatible** (callers ignoring the return value need no change) but **binary-incompatible** — recompile against 3.6.0 (JitPack builds from source, so consumers are unaffected)

## [3.5.9] - 2026-06-11

### Fixed

#### Compose adaptive banner sizing and alignment (#39)
- `BannerAdCompose` no longer clips anchored-adaptive banners to a fixed 50dp box — it reserves the **real adaptive height** for the available width (adaptive banners are 50–90dp tall depending on the device)
- The banner load is deferred until the Compose slot is measured, so the ad is sized to the **actual slot width** (parent padding included) instead of the full window width
- `CollapsibleBannerAdCompose` reserves the same anchored-adaptive height (its collapsed state is an anchored adaptive banner), eliminating the layout jump on load
- `BannerAdView` centers the `AdView` horizontally in its container — the adaptive width is floored to whole dp, which left the ad visibly start-aligned
- The explicit-`height` `BannerAdCompose` overload is unchanged (caller-controlled)

#### Other
- Fixed the long-standing `MissingTranslation` lint error (the `install` layout-preview placeholder, missing from all 41 locales, is now `translatable="false"` — it is always overwritten at runtime with `nativeAd.callToAction`); plain `./gradlew build` passes again
- `BannerAdView.refreshAd()` (manual refresh) now preserves the collapsible/placement configuration, matching auto-refresh
- `AdsConsentManager` queues concurrent `requestUMP` callers and notifies them all when the in-flight consent flow completes, instead of answering early with possibly-stale state

### Added
- **Continuous integration**: GitHub Actions workflow running `assembleDebug` + `testDebugUnitTest` on every push/PR to main
- `AdKitAdError.ERROR_CODE_PURCHASE_BLOCKED` — named constant for the purchase-blocked error code 1001 (`AdManager.PURCHASED_APP_ERROR_CODE` now references it; value unchanged)
- 15 new unit tests for the Yandex module's internal error/value mappers (SDK-8 error-code translation, revenue/currency pairing)
- `docs/V4_API_PLAN.md` — design document for the planned v4 breaking improvements

### Changed
- Unit tests moved from the sample app into their owning library modules (AdManageKit, core, billing, yandex); 98 tests total
- Repository hygiene: `.DS_Store` ignored and untracked; `CLAUDE.md` refreshed

## [3.5.8] - 2026-06-10

Stability release: fixes the findings of a full-library code audit (issues #2–#35) across all six modules, and adds the project's first unit test suite.

### Fixed

#### Billing (`admanagekit-billing`)
- **Restored purchases are now acknowledged** in `verifyPurchased()` / `updatePurchaseStatus()` / `refreshPurchases()` — previously a purchase whose acknowledgment was interrupted was never acknowledged again and Google Play auto-refunded it after 3 days
- **PENDING purchases no longer grant entitlement** — all restore paths now require `PurchaseState.PURCHASED`
- Ownership state is rebuilt from each billing query, so refunds, cancellations, and expiry now clear `isPurchased()` within the session; consumables no longer flip the global purchased flag
- `onInitBillingFinished` fires exactly once per init (was up to 3×) and all billing listener callbacks are delivered on the main thread; shared purchase state is thread-safe
- `PurchaseResult.productType` is set on every stored result, fixing `getSubscriptionState()` / `isSubscriptionActive()` / `isSubscriptionCancelled()` (always returned `NOT_SUBSCRIPTION` before)
- Removed wrong `com.google.android.datatransport.BuildConfig` import that left every debug branch permanently dead; debug behavior is now injected via `AppPurchase.setDebugMode(boolean)`
- Removed obfuscated `Product.zza()` usage; subscription price/currency analytics resolve via the base offer instead of the trial phase; `endConnection()` is called on re-init; the caller's purchase list is no longer mutated

#### Native ads (`AdManageKit`)
- `NativeTemplateView` cache key now matches `NativeAdIntegrationManager` storage — cached ads were previously consumed but never displayed (or shown in the wrong view)
- Native ad load failures are no longer silently swallowed with default config: `onFailedToLoad` fires whenever no retry is actually scheduled
- HYBRID strategy cache hits now fire `onAdLoaded` (previously only ONLY_CACHE did)
- The ad being displayed is no longer also placed in the cache (destroy-while-displayed / double-bind risk)
- `NativeAdManager`: fixed lock-ordering deadlock in fallback lookups, non-atomic `clearAllCachedAds()` / `performCleanup()`, and an init crash when `cacheCleanupInterval` was under 1 minute
- Displayed `NativeAd` objects are now destroyed when replaced; preloading no longer binds throwaway `NativeAdView`s; LARGE programmatic native ads no longer crash with "child already has a parent"

#### Ad managers (`AdManageKit`)
- `loadInterstitialAdForSplash`: the caller is always notified exactly once — previously a duplicate in-flight load could leave the splash screen hanging forever, and auto-retry could fire `onNextAction()` twice (double navigation)
- `showAd` guards against double-show, clears the legacy ad mirror when consumed, and force/fresh flows show the exact requested ad instead of an arbitrary pooled unit
- `InterstitialAdBuilder.onAdShown` now actually fires (was wired to the load callback)
- `AppOpenManager`: destroyed activities are no longer retained; pending fetch/show callbacks are never stranded; concurrent loads no longer clobber each other; closed the 500 ms double-show window
- `AdsConsentManager`: the UMP listener now fires on every consent request (previously never after the first success — hung consent-gated startups); concurrent requesters are answered instead of dropped
- `BannerAdView`: the replaced `AdView` is destroyed on reload/auto-refresh (one WebView leaked per refresh cycle before); `enableAutoRefresh(intervalSeconds)` honors its parameter; purchase-blocked loads skip the retry loop; collapsible config survives auto-refresh
- `RewardedAdManager`: load callbacks are queued against in-flight loads instead of silently dropped; no duplicate concurrent loads; double-show guard
- `AdRetryManager`: rescheduling a retry cancels the superseded runnable (previously both ran)
- `AdManageKitConfig.resetToDefaults()` now restores `maxCacheMemoryMB` (200) and `appOpenAdFreshnessThreshold` (4h) to their documented defaults

#### Waterfall (`AdManageKit`, `admanagekit-core`)
- AdMob full-screen providers store ads **per ad unit**; waterfalls show exactly the ad they loaded — cross-placement clobbering and wrong-revenue attribution fixed
- A failed load no longer discards a previously loaded, still-valid ad
- `waterfall.destroy()` no longer destroys globally shared providers (see `ownsProviders` below)
- Generation tokens + per-attempt watchdog timeout (`AdManageKitConfig.defaultAdTimeout`): a hung provider can no longer stall the chain, and exactly one terminal callback is delivered per `load()` and per `show()`
- `AdMobNativeProvider` returns a real populated template instead of an empty `NativeAdView` with tracking activated, and no longer destroys ads handed to consumers; `AdMobBannerProvider` destroys failed/undelivered AdViews; `AdMobAppOpenProvider` enforces the 4-hour freshness rule; `AdUnitMapping` / `AdProviderConfig` are thread-safe

#### Yandex (`admanagekit-yandex`)
- Yandex error codes are translated to `AdKitAdError` constants (previously passed through raw — `NETWORK_ERROR` was reported as `NO_FILL`, etc.)
- Impression revenue is paired with its correct currency (previously USD values were tagged with the account currency — off by the full exchange rate for non-USD accounts)
- `destroy()` cancels in-flight loads; a preloaded next ad survives dismissal of the current one; banner views are tracked from creation; native bind failures are reported as load failures on all sizes

#### Compose (`admanagekit-compose`)
- `InterstitialAdEffect` shows the ad from the load result instead of checking `isReady()` immediately after an async load (previously it effectively never showed the requested ad)
- `onAdShown` fires from the real show callback, not before paths that may skip the show
- Ad views are recreated and attached when composable parameters change (`key()`-wrapped `AndroidView`); banner disposal destroys the underlying `AdView` (stops invisible background refreshes); caller lambdas are no longer captured stale
- `rememberPurchaseStatus()` re-reads purchase state on resume and recomposition instead of freezing at first composition
- Native/template composables destroy their views and `NativeAd`s on dispose

### Added
- **Unit test suite** (83 tests) in `app/src/test` covering the waterfall contracts, `AdRetryManager`, `NativeAdManager` cache semantics, `AdManageKitConfig`, `AdUnitMapping`, and `PurchaseResult` subscription state
- `AppPurchase.setDebugMode(boolean)` — inject the host app's debug state (replaces the broken `BuildConfig.DEBUG` check)
- `destroy()` on `NativeBannerSmall` / `NativeBannerMedium` / `NativeLarge` / `NativeTemplateView` — destroys the displayed ad; called automatically when the view is detached while its Activity is finishing
- `ownsProviders` constructor parameter (default `false`) on all five waterfalls — providers are only destroyed by waterfalls that own them
- Default per-ad-unit `isAdReady(adUnitId)` / `showAd(activity, adUnitId, callback)` methods on the full-screen provider interfaces (source-compatible; existing implementations are unaffected)
- Per-attempt waterfall timeout, configurable via the `attemptTimeoutMillis` constructor parameter (defaults to `AdManageKitConfig.defaultAdTimeout`)

### Changed
- Waterfall show failures now deliver a **single terminal event**: `onAdFailedToShow` on failure XOR `onAdDismissed` after a successful show (previously both could fire, running navigation twice)
- `PurchaseDevBottomSheet` accepts a nullable `ProductDetails`, so the dev purchase sheet works for products not yet configured in Play

## [3.5.7] - 2026-05-15

### Added
- **Structured subscription offer API** in `admanagekit-billing`
  - New `OfferInfo` data class exposing trial / intro / base pricing phases of a Play subscription offer as flat fields (`isFreeTrial`, `trialPeriod`, `hasIntroPrice`, `introPrice`, `introPeriod`, `introCycleCount`, `basePrice`, `billingPeriod`, `currencyCode`, plus raw `pricingPhases`, `offerToken`, `offerTags`, `basePlanId`, `offerId`)
  - `AppPurchase.getOffers(productId)` — every offer attached to a subscription product
  - `AppPurchase.getTrialOffer(productId)` — first offer that contains a free-trial phase
  - `AppPurchase.getBaseOffer(productId)` — non-promo offer (falls back to the last offer)

### Fixed
- `AppPurchase.getIntroductorySubPrice()` now correctly walks all offers and returns the discounted finite-recurring phase instead of comparing the first phase against itself
- `AppPurchase.getPriceSub()` / `getBillingPeriod()` / `getPricePricingPhaseList()` now return the **base** (INFINITE_RECURRING) phase rather than relying on list position, so products with multiple offers report the correct base price/period
- `AppPurchase.hasFreeTrial()` / `getFreeTrialPeriod()` route through the new offer classifier — same external behavior, single source of truth

## [3.4.6] - 2026-05-07

### Added
- **10 Flat-Design Native Ad Templates** for `NativeTemplateView` (total templates: 27 → 37)
  - `FLAT_INLINE_ROW`, `FLAT_CARD_RATING`, `FLAT_MEDIA_TOP`, `FLAT_TEXT_MINIMAL`, `FLAT_COMPACT_PILL`, `FLAT_CAROUSEL`, `FLAT_BANNER`, `FLAT_FEATURE_LIST`, `FLAT_SPONSORED_STORY`, `FLAT_FOOTER_SLIM`
  - Flat-design rules: no gradients, no heavy shadows, subtle separators, consistent `Ad` / `Sponsored` disclosure, pill-shaped CTAs
  - Theme-driven via `?attr/colorSurface`, `?attr/colorPrimary`, `?attr/colorOnSurface`, `?attr/colorOnSurfaceVariant`, `?attr/colorOutlineVariant` — full Material 3 / dark-mode support
- New `app:adTemplate` enum values (28–37) for XML usage: `flat_inline_row`, `flat_card_rating`, `flat_media_top`, `flat_text_minimal`, `flat_compact_pill`, `flat_carousel`, `flat_banner`, `flat_feature_list`, `flat_sponsored_story`, `flat_footer_slim`
- 10 new Compose helpers in `admanagekit-compose`: `NativeFlatInlineRowCompose`, `NativeFlatCardRatingCompose`, `NativeFlatMediaTopCompose`, `NativeFlatTextMinimalCompose`, `NativeFlatCompactPillCompose`, `NativeFlatCarouselCompose`, `NativeFlatBannerCompose`, `NativeFlatFeatureListCompose`, `NativeFlatSponsoredStoryCompose`, `NativeFlatFooterSlimCompose`
- New companion helper `NativeAdTemplate.flatTemplates(): List<NativeAdTemplate>`
- 8 new supporting drawables (`ads_flat_pill`, `ads_flat_pill_outline`, `ads_flat_card`, `ads_flat_card_soft`, `ads_flat_label_outline`, `ads_flat_label_filled`, `ads_flat_app_icon_bg`, `ads_flat_media_bg`)

### Changed
- `NativeTemplateView.getScreenTypeForTemplate()` extended to bucket the new flat templates (SMALL / MEDIUM / LARGE) for size-aware ad requests and integration-manager bookkeeping

## [3.4.5] - 2026-05-05

### Changed
- **Yandex Mobile Ads SDK 8.0.0**: Upgraded `admanagekit-yandex` from SDK 7.18.1 to 8.0.0
  - `MobileAds.initialize` → `YandexAds.initialize`
  - `AdRequestConfiguration` / `NativeAdRequestConfiguration` → `AdRequest` (ad unit ID now passed to `AdRequest.Builder` constructor)
  - Loader pattern: `setAdLoadListener` + `loadAd(config)` → `loadAd(request, listener)` for interstitial, rewarded, app open, and native
  - `BannerAdSize.stickySize` → `BannerAdSize.sticky`; `BannerAdView.setAdUnitId()` removed — ID passed via `AdRequest.Builder`
  - `onLeftApplication()` / `onReturnedToApplication()` removed from all ad event listeners
  - `bindNativeAd(binder)` now returns `AdBindingResult` instead of throwing — throws `IllegalStateException` on failure to propagate through existing error paths

### Fixed
- **Yandex Large Native Ad Layout**: Ad was showing only the media image with title/body/CTA pushed off-screen
  - Added required `price` view (required for app-type native ads) and `favicon` view
  - Layout order changed to: header → body → CTA → MediaView → footer (CTA is always visible regardless of media height)
  - `MediaView` starts as `GONE`; SDK manages visibility when content is available
  - `MediaView` capped at 200dp height to prevent overflow
  - Binding failure now propagates as `onNativeAdFailedToLoad` instead of silently showing a blank view

## [3.4.4] - 2026-03-13

### Fixed
- **Native Ad Show Rate**: Parent container visibility not restored after previous load failure — ads loaded but stayed invisible (NativeBannerSmall, NativeBannerMedium, NativeLarge, NativeTemplateView)
- **NativeBannerMedium setNativeAd()**: `populateNativeAdView()` deferred `setNativeAd()` via `post {}` — changed to synchronous call for reliable impression registration
- **NativeBannerMedium Shimmer Overlap**: Shimmer animation not hidden when displaying cached/waterfall ads via `displayCachedAdSafely()`
- **RewardedAdManager Crash**: `lateinit var adUnitId` crashed with `UninitializedPropertyAccessException` when methods called before `initialize()` — changed to empty string default with guards
- **Native Views lateinit Crash**: `NativeBannerSmall`, `NativeLarge`, `NativeTemplateView` `adUnitId` changed from `lateinit` to empty string default

### Added
- **Empty adUnitId Validation**: All native views and `RewardedAdManager` now validate against empty ad unit IDs with warning logs and appropriate callback responses

## [3.4.3] - 2026-03-06

### Fixed
- **Duplicate Ad Loads**: `fetchViaWaterfall(callback, timeout)` and `fetchAd(callback, timeout)` now check `isLoading` before starting, attaching to the in-progress fetch instead of creating a duplicate (both waterfall and non-waterfall paths)
- **Splash Auto-Navigation**: Orphaned `pendingFetchTimeoutRunnable` no longer fires stale `onFailedToLoad` callbacks after the ad has already loaded and shown
- **Resume Ad Show Blocked**: `showAdIfAvailable()` no longer skips when a background auto-reload preload is in progress (only skips for dialog-based fetches)
- **ON_DEMAND Cold Start**: `onStart` no longer triggers automatic ad load for ON_DEMAND strategy on cold start; explicit `fetchAd`/`forceShow` handles it
- **Hot-Start Duplicate Loads**: Fixed concurrent loads when returning to SplashActivity via hot start

### Added
- **Background Fetch Callback Attachment**: `pendingFetchCallback` mechanism allows splash `fetchAd` to receive results from an already-running background preload
- **Cold Start Detection**: `hasBeenBackgrounded` flag distinguishes cold start from resume for ON_DEMAND strategy
- **Load Start Logging**: `AdDebugUtils.logEvent` `loading` event added to all ad load start paths
- **Cached Ad Logging**: `AdDebugUtils.logEvent` `showCachedAd` event when cached ads are shown
- **Comprehensive Logging**: `AdDebugUtils.logEvent` added to all previously missing load/failure paths in `AppOpenManager`

## [3.4.2] - 2026-03-06

### Fixed
- **App Open Auto-Retry**: `AppOpenManager` now respects `AdManageKitConfig.autoRetryFailedAds` (was always retrying with hardcoded values, ignoring the config flag)
- **App Open Retry Config**: `AppOpenManager` now uses `AdManageKitConfig.maxRetryAttempts` instead of a hardcoded retry limit, and delegates to `AdRetryManager` for consistent exponential backoff across all ad types
- **Late-Loading Ad Preservation**: App open ads that load after the timeout has fired are now cached for later use instead of being silently discarded

### Added
- **Waterfall App Open Retry**: Background waterfall preload (`fetchViaWaterfall()`) now auto-retries on failure when `autoRetryFailedAds` is enabled

### Deprecated
- `AppOpenManager.updateRetryConfiguration()` — use `AdManageKitConfig` properties directly

## [3.4.1] - 2026-02-25

### Added
- **Product Metadata APIs**: New `AppPurchase` methods to retrieve Play Console product information:
  - `getProductTitle(productId)` — Localized title with app name (e.g. "Monthly Premium (My App)")
  - `getProductName(productId)` — Clean product name without app name (e.g. "Monthly Premium")
  - `getProductDescription(productId)` — Product description from Play Console
  - `getProductDetails(productId)` — Raw `ProductDetails` object for full access
- **Free Trial Detection**: New methods to check trial offers on subscriptions:
  - `hasFreeTrial(productId)` — Whether the subscription has a free trial offer
  - `getFreeTrialPeriod(productId)` — Trial period in ISO 8601 format (e.g. "P3D", "P7D")
- **Billing Period**: `getBillingPeriod(productId)` — Subscription billing period (e.g. "P1M", "P1Y")

## [3.4.0] - 2026-02-17

### Fixed
- **App Open Splash Show Rate (~50% miss)**: `forceShowAdIfAvailable()` now correctly takes over a dialog-based fetch already started by `onStart()`'s automatic `showAdIfAvailable()`, instead of firing `onNextAction()` prematurely via the dialog guard
- **`showAdIfAvailable()` no longer races against `forceShowAdIfAvailable()`**: Added `isFetchingWithDialog` guard so the lifecycle-driven auto-show path skips when a splash fetch is already in progress
- **Native Large Ad Tablet Layout**: `layout_native_large.xml` (sw600dp) container changed from `LinearLayout` to `FrameLayout`, fixing layout rendering issues on tablet screens

### Changed
- `dialogFetchCallback` field added to `AppOpenManager` — the active dialog fetch callback is now replaceable, allowing `forceShowAdIfAvailable()` to attach to an already-running fetch
- Stable release consolidating multi-provider waterfall (3.3.8) and app open ad callback improvements (3.3.9)

## [3.3.9] - 2026-02-10

### Fixed
- **App Open Ad Callbacks**: `AdManagerCallback.onFailedToLoad()` now fires correctly for app open ad failures (previously never called when a dialog was showing)
- **Dialog-first guarantee**: Welcome dialog is always dismissed before `onFailedToLoad`, `onAdTimedOut`, or `onNextAction` callbacks fire
- **Waterfall Banner Sizing**: Banner ads via waterfall now use adaptive full-width sizing (was fixed 320×50dp)
- **Collapsible Banner Passthrough**: Collapsible banner settings now pass through waterfall to `AdMobBannerProvider`

### Added
- **`onAdTimedOut()` callback**: New dedicated `AdManagerCallback` event when app open ad load exceeds timeout duration (distinct from `onFailedToLoad`)

### Changed
- `AdMobBannerProvider` default ad size changed from `AdSize.BANNER` (fixed 320×50dp) to adaptive full-width
- `AdMobProviderRegistration.create()` default `bannerAdSize` parameter changed from `AdSize.BANNER` to `null` (adaptive)

## [3.3.8] - 2026-01-20

### Added
- **Multi-Ad-Provider Architecture**: New core interfaces (`InterstitialAdProvider`, `AppOpenAdProvider`, `BannerAdProvider`, `NativeAdProvider`, `RewardedAdProvider`) in `admanagekit-core` with zero external dependencies
- **Waterfall Mediation**: Automatic fallback across ad networks for all ad types (interstitial, app open, banner, native, rewarded)
- **Yandex Ads Module**: New `admanagekit-yandex` module with full Yandex Mobile Ads SDK integration
- **`AdProviderConfig`**: Centralized provider registry and chain configuration
- **`AdMobProviderRegistration` / `YandexProviderRegistration`**: Registration helpers for easy provider setup

### Changed
- All existing `AdManager`, `AppOpenManager`, `BannerAdView` calls automatically use the waterfall when providers are registered
- No changes required to existing AdMob-only code (fully backward compatible)

## [3.3.7] - 2026-01-10

### Added
- **Welcome Dialog for Cached App Open Ads**: Cached app open ads now display the welcome back dialog before showing
- **`appOpenFetchFreshAd` config**: Controls whether app open ads are prefetched on background (`false`, default) or fetched fresh on foreground (`true`)

### Changed
- `NativeAdManager.enableCachingNativeAds` now defaults to `false`
- `AdManageKitConfig.autoRetryFailedAds` now defaults to `false`

## [3.3.6] - 2025-01-29

### Added
- **Multi-Language Support**: Added translations for ad loading dialogs in 42 languages including Chinese, Spanish, Hindi, Arabic, Portuguese, Russian, Japanese, German, French, Korean, Turkish, and many more
- **Dark Mode Support**: Ad loading dialog now properly adapts to night mode with theme-aware colors for text, background, and progress indicators

### Fixed
- **Splash Ad Loading Optimization**: `loadInterstitialAdForSplash()` now skips redundant network requests if an ad is already loaded or currently loading

### Changed
- Dialog text strings (`ad_loading_title`, `ad_loading_message`, `welcome_back_title`, etc.) are now translatable string resources
- Loading dialog uses `@color/ad_dialog_*` resources that adapt to light/dark theme

## [3.3.2] - 2024-12-22

### Fixed
- **InterstitialAdBuilder**: Fixed ad unit not being assigned to AdManager on first "force fetch" path with HYBRID strategy
- **everyNthTime Feature**: Fixed call counter resetting on each builder instance; counter now persists in AdManager

### Added
- **New Native Templates**: Added `flexible`, `icon_left`, and `top_icon_media` templates for GridView display with MediaView support
- **AdManager Counter API**: New methods for managing call counters:
  - `incrementCallCount(adUnitId)` - Increment and return counter for ad unit
  - `getCallCount(adUnitId)` - Get current counter value
  - `resetCallCount(adUnitId)` - Reset specific ad unit counter
  - `resetAllCallCounts()` - Reset all counters
- **AdManager.setAdUnitId()**: Allows setting ad unit ID directly from builder
- **Interstitial Test Suite**: Comprehensive test activity for all interstitial ad scenarios

### Changed
- `InterstitialAdBuilder.adUnit()` now directly sets the ad unit on AdManager for immediate availability
- Call counters are now stored in AdManager singleton instead of builder instance

## [3.3.1] - 2024-12-21

### Fixed
- **NativeBannerMedium**: Fixed lateinit property crash when accessing views before inflation

## [3.3.0] - 2024-12-20

### Added
- **Single-Activity App Support**: Screen and fragment tag-based exclusions for app open ads
- **Background-Aware Ad Display**: Ads no longer show when app is in background; pending ads queue for foreground return
- **New `onAdShowed()` Callback**: Know when interstitial ad covers the screen

### Fixed
- Dialog duplication when app is paused/resumed during ad loading
- Threading crashes ("Animators may only be run on Looper threads")
- App open ads showing on top of interstitial loading dialogs
- Race condition allowing multiple concurrent ad shows

## [3.2.0] - 2024-12-19

### Added
- Screen tag exclusions (`setCurrentScreenTag`, `excludeScreenTags`)
- Fragment tag exclusions (`setFragmentTagProvider`, `excludeFragmentTags`)
- Temporary disable/enable (`disableAppOpenAdsTemporarily`, `enableAppOpenAds`)
- `isLoadingDialogShowing()` and `isAdOrDialogShowing()` to AdManager

## [3.1.0] - 2024-12-18

### Fixed
- **FRESH_WITH_CACHE_FALLBACK Strategy**: Successfully loaded ads now properly cached for fallback

### Added
- **MEDIUM_HORIZONTAL Template**: 55% media / 45% content horizontal split layout
- Total of 27 native ad templates (21 standard + 6 video)

## [3.0.0] - 2024-12-17

### Added
- **Ad Pool System**: Load multiple interstitial ad units with auto-selection
- **Smart Splash Ads**: `showOrWaitForAd()` single method for all splash scenarios
- **App Open Ad Prefetching**: `prefetchNextAd()` before external intents
- **Enhanced Analytics**: Session tracking with fill rate, show rate, impression metrics

### Changed
- Modern `WindowInsetsController` API (replaces deprecated systemUiVisibility)
- Thread-safe ad pool with `ConcurrentHashMap`

## [2.9.0] - 2024-12-15

### Added
- 6 new native ad templates: `app_store`, `social_feed`, `gradient_card`, `pill_banner`, `spotlight`, `media_content_split`
- Purchase categories for billing (`CONSUMABLE`, `REMOVE_ADS`, `LIFETIME_PREMIUM`)
- Subscription management (`getSubscriptionState`, `upgradeSubscription`, `downgradeSubscription`)
- AdChoices position control

### Breaking Changes
- Consumable products no longer auto-consumed; manual `consumePurchase()` required

## [2.8.0] - 2024-12-12

### Changed
- `forceShowInterstitial()` now respects loading strategy configuration
- Added `forceShowInterstitialAlways()` for original always-fetch behavior

### Added
- `InterstitialAdBuilder` fluent API with frequency controls
- `everyNthTime()`, `maxShowsPerSession()`, `minIntervalSeconds()` builder methods

## [2.7.0] - 2024-12-10

### Added
- Auto-reload configuration for interstitial ads (`interstitialAutoReload`)
- Per-call reload override via `InterstitialAdBuilder.autoReload()`

## [2.6.0] - 2024-12-08

### Added
- **NativeTemplateView**: Unified native ad view with 17 template styles
- **Ad Loading Strategies**: ON_DEMAND, ONLY_CACHE, HYBRID, FRESH_WITH_CACHE_FALLBACK
- Material 3 theming with automatic dark/light mode support

## [2.5.0] - 2024-12-05

### Added
- Intelligent native ad caching with screen-aware prefetching
- Smart retry with exponential backoff
- Circuit breaker for failing ad units

## [2.3.0] - 2024-12-01

### Added
- Centralized configuration via `AdManageKitConfig`
- Debug/production environment settings
- Runtime configuration changes

## [2.1.0] - 2024-11-28

### Added
- Collapsible banner ads support
- UMP consent management improvements
- Firebase Analytics integration for tROAS tracking

## [2.0.0] - 2024-11-25

### Breaking Changes
- Updated to Google Play Billing Library v8
- Multi-module architecture (core, billing, compose)

### Added
- Jetpack Compose support module
- Google Play Billing v8 integration
