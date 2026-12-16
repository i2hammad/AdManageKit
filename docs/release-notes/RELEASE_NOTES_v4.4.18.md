# Release Notes — v4.4.18

**Release Date:** 2026-12-16

## Overview

v4.4.18 updates the Yandex Mobile Ads SDK from 8.6.0 to 8.8.0. The SDK is now published only to Yandex's own Maven repository, so apps that use `ad-manage-kit-yandex` must add it. No AdManageKit API changes.

---

## Changed

### Yandex Mobile Ads 8.6.0 → 8.8.0

The SDK fixes from 8.7.0 and 8.8.0 apply to the Yandex providers without any change in AdManageKit code:

- Calling `BannerAdView.loadAd` again with a different ad unit ID now loads that unit. An empty ad unit ID reports `onAdFailedToLoad`.
- App open, interstitial and rewarded mediation show failures are reported to the app, and the ad is released.
- The WebView of a native media asset is destroyed with its ad.
- A banner's ad info, ad unit ID and creatives describe the displayed ad while a refresh is loading or after it fails.
- R8 can obfuscate and optimize more of the SDK's internals in minified apps.

8.8.0 also adds an Offerwall ad format in the optional `mobileads-offerwall` artifact. AdManageKit does not use it, so it is not added.

### Yandex repository required

Yandex SDK 8.7.0 and later are not on Maven Central. Add the Yandex repository, filtered to the Yandex groups:

```groovy
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven { url 'https://jitpack.io' }
        maven {
            url 'https://ads.maven.yandex.net/'
            content {
                includeGroup 'com.yandex.android'
                includeGroupAndSubgroups 'com.yandex.ads'
            }
        }
    }
}
```

Without it, Gradle fails with `Could not find com.yandex.android:mobileads:8.8.0`. Apps that declare repositories in the project-level `build.gradle` should add the same block to `allprojects` instead, as described in the [Yandex integration guide](../YANDEX_INTEGRATION.md). Do not use both.

---

## Notes

- Requirements are unchanged for the library: minSdk 24, compileSdk 37. The Yandex SDK requires minSdk 21 and compileSdk 35 or higher.
- Other dependencies are unchanged. The SDK still pulls AppMetrica `[8.5.1, 9.0.0)`.
- Verified: `:admanagekit-yandex:assembleRelease`, `:app:assembleDebug`, and the 15 Yandex unit tests (`YandexErrorMapperTest`, `YandexValueMapperTest`) pass with 8.8.0 resolved from `ads.maven.yandex.net`.
- Not tested on a device. Run the sample app with the Yandex demo ad units before publishing.

---

## Upgrade

```groovy
implementation 'com.github.i2hammad.AdManageKit:ad-manage-kit:v4.4.18'
implementation 'com.github.i2hammad.AdManageKit:ad-manage-kit-yandex:v4.4.18'
```

Add the Yandex repository above if you use the Yandex module.
