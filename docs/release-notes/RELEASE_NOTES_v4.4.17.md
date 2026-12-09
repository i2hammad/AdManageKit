# Release Notes — v4.4.17

**Release Date:** 2026-12-09

## Overview

v4.4.17 stops ads that never fill from being retried forever, and lets banners have their own retry limit. Apps that set `autoRetryFailedAds = true` should update. No dependency changes.

---

## Fixed

### Endless retries of ads that never fill

With `autoRetryFailedAds` on, a failed load is retried up to `maxRetryAttempts` times (default 3). For interstitial and rewarded ads the retry went through the same public load function as a new load, which reset the attempt count. Every failure looked like the first one, so the limit was never reached and the delay never grew: a unit with no fill was requested about once a second for as long as the process lived. App open ads loaded through the waterfall always retried as attempt 0, with the same result.

This inflates ad requests and lowers the AdMob match rate, most of all in apps that keep running (a foreground service, for example) and in countries with little or no fill.

In a ten-minute test with a unit that never fills, 4.4.16 makes 601 requests and 4.4.17 makes 4.

### No retries after one exhausted waterfall load

Interstitial and rewarded waterfalls had the opposite problem: the count was cleared only when an ad filled, so after one load had used all its retries, later loads got none. Every load the app asks for now starts a new count.

### Retries of destroyed banners

A pending banner retry is cancelled when the `BannerAdView` is destroyed or loads again.

---

## Added

### `bannerMaxRetryAttempts`

```kotlin
AdManageKitConfig.apply {
    autoRetryFailedAds = true
    maxRetryAttempts = 3         // interstitial, rewarded, app open, native
    bannerMaxRetryAttempts = 0   // no banner retries
}
```

The default `null` uses `maxRetryAttempts`, as before. It has no effect while `autoRetryFailedAds` is off.

---

## Tests

- `LoadRetryLimitTest`: an ad unit that never fills is requested once plus `maxRetryAttempts` times, for interstitial (pool, callback and splash loads), rewarded and the three waterfalls, and a new load gets its retries again.
- `BannerAdViewRetryTest`: the banner limit, its fallback to the shared limit, and cancelling on destroy.

## Upgrade

```groovy
implementation 'com.github.i2hammad.AdManageKit:ad-manage-kit:v4.4.17'
```
