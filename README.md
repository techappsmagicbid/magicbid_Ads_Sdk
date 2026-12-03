# MagicBid Ads — Unity package (`com.magicbid.ads` v0.1.0)

Unity Ads first, Magnite fallback, networks hidden from game code.

## Install (Unity Package Manager, from git)

Add this line to your game's `Packages/manifest.json` under `"dependencies"`:

```json
"com.magicbid.ads": "https://github.com/techappsmagicbid/magicbid_Ads_Sdk.git#v0.1.0"
```

Or in Unity: **Window → Package Manager → + → Add package from git URL…** and paste
`https://github.com/techappsmagicbid/magicbid_Ads_Sdk.git#v0.1.0`.

Unity Ads (`com.unity.ads` 4.19.0) is installed automatically as a dependency.
After installing, run **Assets → External Dependency Manager → Android Resolver → Force Resolve**
if your project uses EDM, then build. The Magnite SDK is pulled by Gradle from Maven Central.

## Contents

```
Runtime/                     C# API the game calls (namespace MagicBid.Ads)
  MagicBidAds.cs               MagicBidAds, MagicBidInterstitialAd, MagicBidRewardedAd, MagicBidBannerAd
  MagicBidBridge.cs            Android / iOS / Editor bridges (Editor simulates fills)
Plugins/Android/
  MagicBidCore.androidlib/     Shared native core (Java): waterfall, adapters, placement map
                               - reuses the game's Unity Ads (compileOnly, no duplicate SDK)
                               - carries its own R8 keep rules (no ProGuard edits needed)
Plugins/iOS/                   Shared native core (Swift) + C bridge for DllImport
```

## Use it in game code

```csharp
using MagicBid.Ads;

MagicBidAds.Initialize("magic_link", testMode: true, ok => Debug.Log("MagicBid ready: " + ok));

var inter = new MagicBidInterstitialAd("mb_interstitial");
inter.OnLoaded += () => Debug.Log("loaded");
inter.OnFailedToLoad += e => Debug.Log("failed: " + e.Code);
inter.OnClosed += () => inter.Load();           // pre-load the next one
inter.Load();
// later: if (inter.IsReady) inter.Show();

var rewarded = new MagicBidRewardedAd("mb_rewarded");
rewarded.OnUserEarnedReward += r => GameManager.Instance.GiveHints(1);
rewarded.Load();

var banner = new MagicBidBannerAd("mb_banner", MagicBidBannerPosition.Bottom);
banner.Show();   // banner.Hide();
```

All events arrive on Unity's main thread. Placement ids (`mb_interstitial`, `mb_rewarded`,
`mb_banner`) map to Unity's `Interstitial_*` / `Rewarded_*` / `Banner_*` inside the core
(`PlacementMap.java` / `Core.swift`), using Magic Link's existing Game IDs 5958204 / 5958205.

## Switching Magic Link over (when you're ready)

Right now `UnityAdsManager` starts itself and initializes Unity Ads on its own. Running
both would mean two systems loading and showing ads, so switch in one go:

1. **Stop UnityAdsManager auto-starting** — in `UnityAdsManager.cs`, comment out the
   `[RuntimeInitializeOnLoadMethod(...)]` line above `Bootstrap()`.
2. **Point AdManager at MagicBid** — in `AdManager.cs`:

```csharp
using MagicBid.Ads;

// fields
private MagicBidInterstitialAd _inter;
private MagicBidRewardedAd _rewarded;
private MagicBidBannerAd _banner;

void Awake()
{
    DontDestroyOnLoad(gameObject);
    MagicBidAds.Initialize("magic_link", testMode: false, ok =>
    {
        if (!ok) return;
        _inter = new MagicBidInterstitialAd("mb_interstitial");
        _inter.OnClosed += () => _inter.Load();
        _inter.OnFailedToLoad += e => Invoke(nameof(ReloadInterstitial), 15f);
        _inter.Load();

        _rewarded = new MagicBidRewardedAd("mb_rewarded");
        _rewarded.OnUserEarnedReward += r => GrantReward();
        _rewarded.OnClosed += () => _rewarded.Load();
        _rewarded.OnFailedToLoad += e => Invoke(nameof(ReloadRewarded), 15f);
        _rewarded.Load();

        _banner = new MagicBidBannerAd("mb_banner", MagicBidBannerPosition.Bottom);
        if (StaticChecks.canShowAds == 1) _banner.Show();
    });
}

void ReloadInterstitial() => _inter?.Load();
void ReloadRewarded() => _rewarded?.Load();

public void ShowBannerAdsFunc()      { if (StaticChecks.canShowAds == 1) _banner?.Show(); }
public void HideBannerAdsFunc()      { _banner?.Hide(); }
public void ShowInterstitialAdsFunc()
{
    if (StaticChecks.canShowAds != 1) return;
    if (_inter != null && _inter.IsReady) _inter.Show();
}
public void ShowRewardedVideoAdsFunc(string rewardAdPurpose = "null")
{
    StaticChecks.rewardedVideAdsWatchPurpose = rewardAdPurpose;
    if (_rewarded != null && _rewarded.IsReady) _rewarded.Show();
    else StaticChecks.rewardedVideAdsWatchPurpose = "null";
}
// GrantReward() stays exactly as it is today.
```

Public method names stay the same, so every button's OnClick keeps working.

## Testing

- **Editor Play Mode:** no real ads; the Editor bridge simulates fill → shown → reward →
  closed so you can test game flow. To test the failure path, set
  `EditorBridge.SimulateNoFill = true` (internal; flip it in `MagicBidBridge.cs`).
- **Device (test mode):** `adb logcat -s MagicBidAds` (Android) / Xcode console
  `[MagicBidAds]` (iOS). You should see `trying unity` → `unity filled`.
  Internal logs only print when `testMode: true`.
- **Fallback:** change a Unity unit id in `PlacementMap.java` to a wrong one → logs show
  `unity failed` → `trying magnite` → `magnite failed`, game gets `NoFill`.
  Magnite skips formats whose config ID is still a placeholder (see the Magnite section).

## Not compiled yet — check on first build

Written without a Unity / Android / Xcode toolchain, so it has not been compiled.

- **Android:** `BannerView.Listener` and `BannerErrorInfo` fields in Unity Ads 4.19.
  The `.androidlib` must be picked up from `Assets/MagicBidAds/Plugins/Android/`
  (Unity supports `.androidlib` anywhere in Assets; if not, move the folder to
  `Assets/Plugins/Android/` next to `ClarityBridge.androidlib`).
- **iOS:** Swift files need Swift enabled in the UnityFramework target (Xcode: set
  `SWIFT_VERSION`; Unity usually sets this when it finds .swift files). Check the Unity Ads
  Swift enum names (`.noFill`, `.showCompletionStateCompleted`, `UADSBannerErrorCode.noFillError`).

## Magnite (Android) — Magnite In-App SDK, switched 2026-12-03

`MagniteAdapter.java` uses **Magnite's own In-App SDK** (`com.magnite.sdk:ads-sdk:1.0.3`,
Maven Central), following Magnite's guide
(help.magnite.com/docs/in-app-sdk-integration-guide-android) and their sample app
(github.com/MagniteEngineering/android-sdk-sample). Prebid Mobile was removed.

| Setting (in `PlacementMap.java`) | Value |
| --- | --- |
| Magnite App ID | `656001` (confirm with Magnite that this is the In-App SDK App ID) |
| Ad tags (optional labels in Magnite reports) | `MagicLinkInterstitial`, `MagicLinkRewarded`, `MagicLinkBanner` |

No zone ID or config ID is needed by this SDK. Consent: GDPR via
`MagniteSDK.setUserConsent(..., "pas", ...)`, CCPA via the `IABUSPrivacy_String` extra.

### Test switch: Magnite only (Development Builds)

`MAGNITE_ONLY_TEST` at the top of `PlacementMap.java` (**false** in releases of this package). When set to `true`, in a Development Build
Unity is skipped and every request goes to Magnite. Release builds ignore it.
Logcat (`MagicBidAds`) prints `MAGNITE-ONLY TEST MODE` at startup. The Magnite SDK serves
live ads (it has no test-mode flag in its guide), so don't click ads while testing.

## Shared core note

`MagicBidCore.androidlib` (Java) and `Plugins/iOS/*.swift` are the cross-platform core.
The Flutter package built earlier still has its own Kotlin copy; the next step is to point
it at this same Java/Swift core so Flutter, Unity and native apps all run one codebase.
