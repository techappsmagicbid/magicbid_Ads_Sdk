package com.magicbid.ads;

import android.app.Activity;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;

import com.magnite.sdk.ads.banner.BannerFormat;
import com.magnite.sdk.ads.banner.BannerListener;
import com.magnite.sdk.ads.banner.BannerRequest;
import com.magnite.sdk.adsbase.Ad;
import com.magnite.sdk.adsbase.MagniteInterstitialAd;
import com.magnite.sdk.adsbase.MagniteRewardedAd;
import com.magnite.sdk.adsbase.MagniteSDK;
import com.magnite.sdk.adsbase.adlisteners.AdDisplayListener;
import com.magnite.sdk.adsbase.adlisteners.AdEventListener;
import com.magnite.sdk.adsbase.model.AdPreferences;

import java.util.EnumSet;
import java.util.Set;

/**
 * Step 2 (fallback) of the waterfall: Magnite In-App SDK (com.magnite.sdk:ads-sdk).
 * Follows Magnite's Android integration guide and their official sample app
 * (github.com/MagniteEngineering/android-sdk-sample).
 *
 * NetworkConfig for "magnite":
 *   appId = Magnite App ID (from onboarding)
 * Unit ids in the placement map = Magnite ad tags: free-text labels (English letters)
 * that show up in Magnite reports. No zone or config IDs are needed by this SDK.
 */
final class MagniteAdapter implements AdNetworkAdapter {

    private static final long INIT_TIMEOUT_MS = 10_000;
    private volatile boolean initialized = false;
    /** true only in Development Builds: Magnite requests ask for test ads. */
    private volatile boolean testMode = false;
    private Context appContext;
    private Boolean pendingGdpr;
    private Boolean pendingCcpaOptOut;
    @Override public String name() { return "magnite"; }
    @Override public Set<AdFormat> supportedFormats() {
        return EnumSet.of(AdFormat.INTERSTITIAL, AdFormat.REWARDED, AdFormat.BANNER);
    }
    @Override public boolean isInitialized() { return initialized; }
    @Override
    public void initialize(Context context, NetworkConfig config, final InitCallback callback) {
        appContext = context.getApplicationContext();
        testMode = config.testMode;
        if (config.appId == null || config.appId.isEmpty() || config.appId.startsWith("YOUR_")) {
            callback.onDone(false);
            return;
        }
        final boolean[] done = {false};
        final Handler main = new Handler(Looper.getMainLooper());
        // Guard: never let a missing init callback hold up the other networks.
        main.postDelayed(() -> {
            if (done[0]) return;
            done[0] = true;
            initialized = false;
            callback.onDone(false);
        }, INIT_TIMEOUT_MS);

        MagniteSDK.initParams(appContext, config.appId)
                .setCallback(() -> main.post(() -> {
                    if (done[0]) return;
                    done[0] = true;
                    initialized = true;
                    applyConsent();
                    callback.onDone(true);
                }))
                .init();
    }

    @Override
    public void loadFullscreen(Activity activity, AdFormat format, String adTag,
                               final LoadCallback<LoadedFullscreenAd> callback) {
        AdPreferences prefs = prefsFor(adTag);
        final boolean[] delivered = {false};

        if (format == AdFormat.REWARDED) {
            final MagniteRewardedAd ad = new MagniteRewardedAd(activity);
            ad.loadAd(prefs, new AdEventListener() {
                @Override public void onReceiveAd(Ad a) {
                    if (delivered[0]) return;
                    delivered[0] = true;
                    callback.onLoaded(new MagniteFullscreenAd(ad, null));
                }

                @Override public void onFailedToReceiveAd(Ad a) {
                    // Magnite: never call loadAd() again from here; the SDK retries by itself.
                    if (delivered[0]) return;
                    delivered[0] = true;
                    callback.onFailed(toNetworkError(a));
                }
            });
        } else {
            final MagniteInterstitialAd ad = new MagniteInterstitialAd(activity);
            ad.loadAd(prefs, new AdEventListener() {
                @Override public void onReceiveAd(Ad a) {
                    if (delivered[0]) return;
                    delivered[0] = true;
                    callback.onLoaded(new MagniteFullscreenAd(null, ad));
                }

                @Override public void onFailedToReceiveAd(Ad a) {
                    if (delivered[0]) return;
                    delivered[0] = true;
                    callback.onFailed(toNetworkError(a));
                }
            });
        }
    }

    @Override
    public void loadBanner(final Activity activity, String adTag, final BannerSize size,
                           final LoadCallback<LoadedViewAd> callback) {
        final Context ctx = activity.getApplicationContext();
        final boolean[] delivered = {false};
        final MagniteBannerAd handle = new MagniteBannerAd();

        new BannerRequest(ctx)
                .setAdFormat(BannerFormat.BANNER)
                .setAdPreferences(prefsFor(adTag))
                .load((creator, error) -> {
                    if (delivered[0]) return;
                    delivered[0] = true;
                    if (creator == null) {
                        callback.onFailed(new NetworkError(isNoFillText(String.valueOf(error)),
                                "magnite banner: " + error));
                        return;
                    }
                    View adView = creator.create(ctx, new BannerListener() {
                        @Override public void onReceiveAd(View banner) { /* refreshed */ }
                        @Override public void onFailedToReceiveAd(View banner) { /* SDK retries itself */ }
                        @Override public void onImpression(View banner) { handle.impression(); }
                        @Override public void onClick(View banner) { handle.click(); }
                    });
                    handle.attach(activity, adView, size);
                    callback.onLoaded(handle);
                });
    }

    @Override
    public void setConsent(Boolean gdprConsent, Boolean ccpaOptOut) {
        if (gdprConsent != null) pendingGdpr = gdprConsent;
        if (ccpaOptOut != null) pendingCcpaOptOut = ccpaOptOut;
        if (initialized) applyConsent();
    }

    // ---- helpers ----------------------------------------------------------------

    private void applyConsent() {
        if (appContext == null) return;
        if (pendingGdpr != null) {
            MagniteSDK.setUserConsent(appContext, "pas", System.currentTimeMillis(), pendingGdpr);
        }
        if (pendingCcpaOptOut != null) {
            MagniteSDK.getExtras(appContext).edit()
                    .putString("IABUSPrivacy_String", pendingCcpaOptOut ? "1YYN" : "1YNN")
                    .apply();
        }
    }

    private AdPreferences prefsFor(String adTag) {
        AdPreferences prefs = new AdPreferences();
        if (adTag != null && !adTag.isEmpty()) prefs.setAdTag(adTag);
        // Development Builds only: ask Magnite for test ads (AdPreferences.setTestMode,
        // present in ads-sdk 1.0.3 but not described in Magnite's public guide).
        if (testMode) prefs.setTestMode(true);
        return prefs;
    }

    private static NetworkError toNetworkError(Ad ad) {
        String msg = ad == null ? "unknown" : String.valueOf(ad.getErrorMessage());
        return new NetworkError(isNoFillText(msg), "magnite: " + msg);
    }

    private static boolean isNoFillText(String msg) {
        String m = msg == null ? "" : msg.toLowerCase();
        return !(m.contains("network") || m.contains("timeout") || m.contains("init")
                || m.contains("exception") || m.contains("invalid"));
    }

    // ---- handles --------------------------------------------------------------

    /** One loaded interstitial or rewarded ad. Exactly one of the two fields is set. */
    private static final class MagniteFullscreenAd implements LoadedFullscreenAd {
        private final MagniteRewardedAd rewarded;
        private final MagniteInterstitialAd interstitial;

        MagniteFullscreenAd(MagniteRewardedAd rewarded, MagniteInterstitialAd interstitial) {
            this.rewarded = rewarded;
            this.interstitial = interstitial;
        }

        @Override
        public void show(Activity activity, final ShowCallback cb) {
            AdDisplayListener listener = new AdDisplayListener() {
                @Override public void adHidden(Ad ad) { cb.onClosed(); }
                @Override public void adDisplayed(Ad ad) { cb.onShown(); cb.onImpression(); }
                @Override public void adClicked(Ad ad) { cb.onClicked(); }
                @Override public void adNotDisplayed(Ad ad) {
                    cb.onShowFailed(ad == null ? "not displayed" : String.valueOf(ad.getErrorMessage()));
                }
            };
            // Failures arrive through adNotDisplayed, as in Magnite's sample app.
            if (rewarded != null) {
                rewarded.setOnUserRewardedListener(() -> cb.onReward("reward", 1));
                rewarded.showAd(listener);
            } else {
                interstitial.showAd(listener);
            }
        }

        @Override public void destroy() { /* Magnite full-screen ads need no explicit cleanup. */ }
    }

    /** Wraps Magnite's banner view in a fixed-size frame so it lays out the same everywhere. */
    private static final class MagniteBannerAd implements LoadedViewAd {
        private FrameLayout frame;
        private ViewAdEvents events;

        void attach(Activity activity, View adView, BannerSize size) {
            int w = dp(activity, size.width), h = dp(activity, size.height);
            frame = new FrameLayout(activity);
            frame.setMinimumWidth(w);
            frame.setMinimumHeight(h);
            frame.addView(adView, new FrameLayout.LayoutParams(w, h, Gravity.CENTER));
        }

        void impression() { if (events != null) events.onImpression(); }
        void click() { if (events != null) events.onClicked(); }

        @Override public View view() { return frame; }
        @Override public void setEvents(ViewAdEvents events) { this.events = events; }
        @Override public void destroy() { if (frame != null) frame.removeAllViews(); }

        private static int dp(Context c, int v) {
            return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                    c.getResources().getDisplayMetrics()));
        }
    }
}
