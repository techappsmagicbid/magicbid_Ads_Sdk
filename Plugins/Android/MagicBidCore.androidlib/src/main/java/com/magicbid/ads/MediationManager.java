package com.magicbid.ads;

import android.app.Activity;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Owns the adapters, the placement map and the state of every ad instance.
 * Everything network-specific stays behind AdNetworkAdapter.
 * All methods must be called on the main thread.
 */
final class MediationManager {

    interface ViewAttach { void attach(LoadedViewAd ad); }

    private final EventSink sink;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<String, AdNetworkAdapter> adapters = new LinkedHashMap<>();

    private SdkConfig config;
    private boolean verbose;

    private final Set<Integer> loadingIds = new HashSet<>();
    private final Map<Integer, LoadedFullscreenAd> readyAds = new HashMap<>();
    private final Map<Integer, LoadedViewAd> viewAds = new HashMap<>();

    MediationManager(EventSink sink) {
        this.sink = sink;
        for (AdNetworkAdapter a : new AdNetworkAdapter[]{new UnityAdapter(), new MagniteAdapter()}) {
            adapters.put(a.name(), a);
        }
    }

    boolean isInitialized() { return config != null; }

    // ---- init ----------------------------------------------------------------

    void initialize(Context context, String appKey, boolean testMode, final InitCallback done) {
        final SdkConfig cfg = PlacementMap.load(appKey, testMode);
        if (cfg == null) { done.onDone(false); return; }
        verbose = testMode;

        final List<AdNetworkAdapter> toInit = new ArrayList<>();
        for (AdNetworkAdapter a : adapters.values()) if (cfg.networks.containsKey(a.name())) toInit.add(a);
        if (toInit.isEmpty()) { done.onDone(false); return; }

        final int[] pending = {toInit.size()};
        final boolean[] anyOk = {false};
        for (AdNetworkAdapter a : toInit) {
            a.initialize(context, cfg.networks.get(a.name()), ok -> main.post(() -> {
                anyOk[0] |= ok;
                if (--pending[0] == 0) {
                    if (anyOk[0]) config = cfg;
                    done.onDone(anyOk[0]);
                }
            }));
        }
    }

    void setConsent(Boolean gdpr, Boolean ccpaOptOut) {
        for (AdNetworkAdapter a : adapters.values()) a.setConsent(gdpr, ccpaOptOut);
    }

    // ---- full-screen (interstitial / rewarded) -------------------------------

    /** Returns an error for request problems; load results arrive as events. */
    MagicBidError loadFullscreen(final Activity activity, final int adId, final AdFormat format, String placementId) {
        StepsResult r = stepsFor(placementId, format);
        if (r.error != null) return r.error;
        if (!loadingIds.add(adId)) return new MagicBidError(MagicBidErrorCode.LOAD_IN_PROGRESS, "Load in progress");
        LoadedFullscreenAd old = readyAds.remove(adId);
        if (old != null) old.destroy();

        new WaterfallLoader<LoadedFullscreenAd>(r.steps, config.perNetworkTimeoutMs, config.totalTimeoutMs, verbose,
                (step, cb) -> step.adapter.loadFullscreen(activity, format, step.unitId, cb),
                LoadedFullscreenAd::destroy,
                (ad, error) -> {
                    loadingIds.remove(adId);
                    if (ad != null) {
                        readyAds.put(adId, ad);
                        emit(adId, "loaded");
                    } else {
                        sink.emit(adId, "failedToLoad", errorExtras(error));
                    }
                }).start();
        return null;
    }

    MagicBidError showFullscreen(Activity activity, final int adId) {
        final LoadedFullscreenAd ad = readyAds.remove(adId);
        if (ad == null) return new MagicBidError(MagicBidErrorCode.AD_NOT_READY, "Ad is not loaded");
        ad.show(activity, new ShowCallback() {
            @Override public void onShown() { emit(adId, "shown"); }
            @Override public void onImpression() { emit(adId, "impression"); }
            @Override public void onClicked() { emit(adId, "clicked"); }
            @Override public void onClosed() { emit(adId, "closed"); ad.destroy(); }
            @Override public void onReward(String type, int amount) {
                Map<String, Object> x = new HashMap<>();
                x.put("rewardType", type);
                x.put("rewardAmount", amount);
                sink.emit(adId, "reward", x);
            }
            @Override public void onShowFailed(String detail) {
                sink.emit(adId, "failedToShow",
                        errorExtras(new MagicBidError(MagicBidErrorCode.SHOW_FAILED, "Ad failed to show")));
                ad.destroy();
            }
        });
        return null;
    }

    // ---- banner ---------------------------------------------------------------

    void loadBanner(final Activity activity, final int adId, String placementId, final BannerSize size,
                    final ViewAttach attach) {
        StepsResult r = stepsFor(placementId, AdFormat.BANNER);
        if (r.error != null) { sink.emit(adId, "failedToLoad", errorExtras(r.error)); return; }

        new WaterfallLoader<LoadedViewAd>(r.steps, config.perNetworkTimeoutMs, config.totalTimeoutMs, verbose,
                (step, cb) -> step.adapter.loadBanner(activity, step.unitId, size, cb),
                LoadedViewAd::destroy,
                (ad, error) -> {
                    if (ad != null) {
                        ad.setEvents(new ViewAdEvents() {
                            @Override public void onImpression() { emit(adId, "impression"); }
                            @Override public void onClicked() { emit(adId, "clicked"); }
                        });
                        LoadedViewAd old = viewAds.put(adId, ad);
                        if (old != null && old != ad) old.destroy();
                        attach.attach(ad);
                        emit(adId, "loaded");
                    } else {
                        sink.emit(adId, "failedToLoad", errorExtras(error));
                    }
                }).start();
    }

    LoadedViewAd viewAd(int adId) { return viewAds.get(adId); }

    void dispose(int adId) {
        loadingIds.remove(adId);
        LoadedFullscreenAd f = readyAds.remove(adId);
        if (f != null) f.destroy();
        LoadedViewAd v = viewAds.remove(adId);
        if (v != null) v.destroy();
    }

    // ---- helpers ----------------------------------------------------------------

    private static final class StepsResult {
        final List<WaterfallStep> steps;
        final MagicBidError error;
        StepsResult(List<WaterfallStep> steps, MagicBidError error) { this.steps = steps; this.error = error; }
    }

    private StepsResult stepsFor(String placementId, AdFormat format) {
        if (config == null) {
            return new StepsResult(null,
                    new MagicBidError(MagicBidErrorCode.NOT_INITIALIZED, "Call MagicBidAds.Initialize first"));
        }
        PlacementConfig p = config.placements.get(placementId);
        if (p == null || p.format != format) {
            return new StepsResult(null,
                    new MagicBidError(MagicBidErrorCode.INVALID_PLACEMENT, "Unknown placement: " + placementId));
        }
        List<WaterfallStep> steps = new ArrayList<>();
        for (Map.Entry<String, String> e : p.waterfall.entrySet()) {
            AdNetworkAdapter a = adapters.get(e.getKey());
            if (a != null && a.isInitialized() && a.supportedFormats().contains(format)) {
                steps.add(new WaterfallStep(a, e.getValue()));
            }
        }
        if (steps.isEmpty()) return new StepsResult(null, new MagicBidError(MagicBidErrorCode.NO_FILL, "No fill"));
        return new StepsResult(steps, null);
    }

    static Map<String, Object> errorExtras(MagicBidError e) {
        Map<String, Object> x = new HashMap<>();
        x.put("code", e.code.name());
        x.put("message", e.message);
        return x;
    }

    private void emit(int adId, String event) {
        sink.emit(adId, event, Collections.<String, Object>emptyMap());
    }
}
