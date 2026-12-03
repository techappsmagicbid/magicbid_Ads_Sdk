package com.magicbid.ads;

import android.app.Activity;
import android.content.Context;
import android.view.View;

import com.unity3d.ads.IUnityAdsInitializationListener;
import com.unity3d.ads.IUnityAdsLoadListener;
import com.unity3d.ads.IUnityAdsShowListener;
import com.unity3d.ads.UnityAds;
import com.unity3d.ads.UnityAdsShowOptions;
import com.unity3d.ads.metadata.MetaData;
import com.unity3d.services.banners.BannerErrorCode;
import com.unity3d.services.banners.BannerErrorInfo;
import com.unity3d.services.banners.BannerView;
import com.unity3d.services.banners.UnityBannerSize;

import java.util.EnumSet;
import java.util.Set;

/**
 * Step 1 of the waterfall. Uses the Unity Ads SDK the host already ships
 * (compileOnly dependency). Unity Ads has no native format.
 */
final class UnityAdapter implements AdNetworkAdapter {

    private volatile boolean initialized = false;
    private Context appContext;

    @Override public String name() { return "unity"; }

    @Override public Set<AdFormat> supportedFormats() {
        return EnumSet.of(AdFormat.INTERSTITIAL, AdFormat.REWARDED, AdFormat.BANNER);
    }

    @Override public boolean isInitialized() { return initialized; }

    @Override
    public void initialize(Context context, NetworkConfig config, final InitCallback callback) {
        appContext = context.getApplicationContext();
        if (UnityAds.isInitialized()) {
            initialized = true;
            callback.onDone(true);
            return;
        }
        UnityAds.initialize(appContext, config.appId, config.testMode, new IUnityAdsInitializationListener() {
            @Override public void onInitializationComplete() {
                initialized = true;
                callback.onDone(true);
            }

            @Override public void onInitializationFailed(UnityAds.UnityAdsInitializationError error, String message) {
                initialized = false;
                callback.onDone(false);
            }
        });
    }

    @Override
    public void loadFullscreen(Activity activity, final AdFormat format, final String unitId,
                               final LoadCallback<LoadedFullscreenAd> callback) {
        UnityAds.load(unitId, new IUnityAdsLoadListener() {
            @Override public void onUnityAdsAdLoaded(String placementId) {
                callback.onLoaded(new UnityFullscreenAd(unitId, format == AdFormat.REWARDED));
            }

            @Override public void onUnityAdsFailedToLoad(String placementId, UnityAds.UnityAdsLoadError error,
                                                         String message) {
                callback.onFailed(new NetworkError(error == UnityAds.UnityAdsLoadError.NO_FILL, error + ": " + message));
            }
        });
    }

    @Override
    public void loadBanner(Activity activity, String unitId, BannerSize size,
                           final LoadCallback<LoadedViewAd> callback) {
        final BannerView banner = new BannerView(activity, unitId, new UnityBannerSize(size.width, size.height));
        final UnityBannerAd handle = new UnityBannerAd(banner);
        banner.setListener(new BannerView.Listener() {
            @Override public void onBannerLoaded(BannerView bannerAdView) {
                callback.onLoaded(handle);
                // TODO: use Unity's onBannerShown (newer 4.x) for exact impression timing.
                handle.impression();
            }

            @Override public void onBannerFailedToLoad(BannerView bannerAdView, BannerErrorInfo errorInfo) {
                boolean noFill = errorInfo != null && errorInfo.errorCode == BannerErrorCode.NO_FILL;
                String detail = errorInfo == null ? "unknown" : errorInfo.errorCode + ": " + errorInfo.errorMessage;
                callback.onFailed(new NetworkError(noFill, detail));
            }

            @Override public void onBannerClick(BannerView bannerAdView) {
                handle.click();
            }
        });
        banner.load();
    }

    @Override
    public void setConsent(Boolean gdprConsent, Boolean ccpaOptOut) {
        if (appContext == null) return;
        if (gdprConsent != null) {
            MetaData m = new MetaData(appContext);
            m.set("gdpr.consent", gdprConsent);
            m.commit();
        }
        if (ccpaOptOut != null) {
            MetaData m = new MetaData(appContext);
            m.set("privacy.consent", !ccpaOptOut);
            m.commit();
        }
    }

    // ---- handles --------------------------------------------------------------

    private static final class UnityFullscreenAd implements LoadedFullscreenAd {
        private final String placementId;
        private final boolean rewarded;

        UnityFullscreenAd(String placementId, boolean rewarded) {
            this.placementId = placementId;
            this.rewarded = rewarded;
        }

        @Override
        public void show(Activity activity, final ShowCallback cb) {
            UnityAds.show(activity, placementId, new UnityAdsShowOptions(), new IUnityAdsShowListener() {
                @Override public void onUnityAdsShowStart(String id) {
                    cb.onShown();
                    cb.onImpression();
                }

                @Override public void onUnityAdsShowClick(String id) { cb.onClicked(); }

                @Override public void onUnityAdsShowComplete(String id, UnityAds.UnityAdsShowCompletionState state) {
                    if (rewarded && state == UnityAds.UnityAdsShowCompletionState.COMPLETED) cb.onReward("reward", 1);
                    cb.onClosed();
                }

                @Override public void onUnityAdsShowFailure(String id, UnityAds.UnityAdsShowError error, String message) {
                    cb.onShowFailed(error + ": " + message);
                }
            });
        }

        @Override public void destroy() { /* Unity full-screen ads need no cleanup. */ }
    }

    private static final class UnityBannerAd implements LoadedViewAd {
        private final BannerView banner;
        private ViewAdEvents events;

        UnityBannerAd(BannerView banner) { this.banner = banner; }

        void impression() { if (events != null) events.onImpression(); }
        void click() { if (events != null) events.onClicked(); }

        @Override public View view() { return banner; }
        @Override public void setEvents(ViewAdEvents events) { this.events = events; }
        @Override public void destroy() { banner.destroy(); }
    }
}
