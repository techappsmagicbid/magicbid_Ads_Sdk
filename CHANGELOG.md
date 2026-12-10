# Changelog

## [0.3.1] - 2026-12-10

- Diagnostic: in Development Builds with `MAGNITE_ONLY_TEST`, Magnite uses its demo App ID `123`
  (from Magnite's sample app) instead of `656001` (`USE_MAGNITE_DEMO_APP_ID = true`).
- Release builds and the normal Unity → Magnite order still use App ID `656001`.

## [0.3.0] - 2026-12-09

- Development Builds: Magnite requests ask for test ads (`AdPreferences.setTestMode(true)`).
- Development Builds: Unity Ads paused again (`MAGNITE_ONLY_TEST = true`) so every request goes to Magnite.
- Release builds unchanged: no test ads, normal order Unity Ads → Magnite.

## [0.1.0] - 2026-12-03

First standalone release of the MagicBid Ads Unity package (moved out of the Magic Link / Dot Connect project).

- C# API: `MagicBidAds.Initialize`, `MagicBidInterstitialAd`, `MagicBidRewardedAd`, `MagicBidBannerAd`, consent.
- Android native core (Java): waterfall per request, Unity Ads first, Magnite second.
- Magnite via Magnite In-App SDK `com.magnite.sdk:ads-sdk:1.0.3` (App ID per app, optional ad tags).
- App settings: `magic_link` (Unity Game ID 5958204, Magnite App ID 656001).
- Test switch `MAGNITE_ONLY_TEST` (Development Builds only) is **off** in this release.
- iOS: Unity Ads path present; Magnite on iOS is still a placeholder.
