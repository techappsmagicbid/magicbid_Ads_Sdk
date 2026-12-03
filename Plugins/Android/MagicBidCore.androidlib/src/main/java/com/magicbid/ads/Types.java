package com.magicbid.ads;

import android.app.Activity;
import android.content.Context;
import android.view.View;

import java.util.Collections;
import java.util.Map;
import java.util.Set;

// Internal types of the MagicBid core. All package-private: nothing here is
// visible to host apps, and R8 may rename it.

enum AdFormat {
    INTERSTITIAL("interstitial"), REWARDED("rewarded"), BANNER("banner"), NATIVE("native");

    final String wire;

    AdFormat(String wire) { this.wire = wire; }

    static AdFormat fromWire(String s) {
        for (AdFormat f : values()) if (f.wire.equals(s)) return f;
        return null;
    }
}

/** Public, network-agnostic codes — the only errors hosts ever see. */
enum MagicBidErrorCode {
    NOT_INITIALIZED, INVALID_PLACEMENT, NO_FILL, NETWORK_ERROR,
    LOAD_IN_PROGRESS, AD_NOT_READY, SHOW_FAILED, INTERNAL_ERROR
}

final class MagicBidError {
    final MagicBidErrorCode code;
    final String message;

    MagicBidError(MagicBidErrorCode code, String message) {
        this.code = code;
        this.message = message;
    }
}

/** Raw error from one network. Logged internally, never forwarded as-is. */
final class NetworkError {
    final boolean isNoFill;
    final String detail;

    NetworkError(boolean isNoFill, String detail) {
        this.isNoFill = isNoFill;
        this.detail = detail;
    }
}

final class BannerSize {
    final int width, height;

    BannerSize(int width, int height) {
        this.width = width;
        this.height = height;
    }
}

interface LoadCallback<T> {
    void onLoaded(T ad);
    void onFailed(NetworkError error);
}

interface ShowCallback {
    void onShown();
    void onImpression();
    void onClicked();
    void onClosed();
    void onReward(String type, int amount);
    void onShowFailed(String detail);
}

/** A loaded interstitial / rewarded ad from one network. */
interface LoadedFullscreenAd {
    void show(Activity activity, ShowCallback callback);
    void destroy();
}

interface ViewAdEvents {
    void onImpression();
    void onClicked();
}

/** A loaded banner from one network, ready to attach. */
interface LoadedViewAd {
    View view();
    void setEvents(ViewAdEvents events);
    void destroy();
}

/** Sends one event to the host. extras may hold "code", "message", "rewardType", "rewardAmount", "success". */
interface EventSink {
    void emit(int adId, String event, Map<String, Object> extras);
}

/** Per-network settings delivered by MagicBid config, never by the publisher. */
final class NetworkConfig {
    final String appId;
    final boolean testMode;
    final Map<String, String> extras;

    NetworkConfig(String appId, boolean testMode) {
        this(appId, testMode, Collections.<String, String>emptyMap());
    }

    NetworkConfig(String appId, boolean testMode, Map<String, String> extras) {
        this.appId = appId;
        this.testMode = testMode;
        this.extras = extras;
    }
}

interface InitCallback {
    void onDone(boolean success);
}

/**
 * Contract every demand source implements. Adding a network = one new class.
 */
interface AdNetworkAdapter {
    /** Internal logs and reporting only. */
    String name();
    Set<AdFormat> supportedFormats();
    boolean isInitialized();

    void initialize(Context context, NetworkConfig config, InitCallback callback);
    void loadFullscreen(Activity activity, AdFormat format, String unitId, LoadCallback<LoadedFullscreenAd> callback);
    void loadBanner(Activity activity, String unitId, BannerSize size, LoadCallback<LoadedViewAd> callback);
    void setConsent(Boolean gdprConsent, Boolean ccpaOptOut);
}
