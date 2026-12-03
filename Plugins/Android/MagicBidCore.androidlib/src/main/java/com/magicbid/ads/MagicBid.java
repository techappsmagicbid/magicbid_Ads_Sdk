package com.magicbid.ads;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Map;

/**
 * Engine-agnostic entry point of the MagicBid native core — the only public class.
 *
 * Any host can drive it: the Unity C# connector (AndroidJavaClass), a Flutter
 * plugin, or a native app. Every call hops to the Android UI thread, and every
 * result comes back as one JSON event through {@link Listener}, so hosts only
 * pass strings and ints.
 *
 * Event JSON: {"adId":1,"event":"loaded","code":"","message":"","rewardType":"","rewardAmount":0,"success":false}
 * Events: initialized, loaded, failedToLoad, shown, failedToShow, impression, clicked, closed, reward
 */
public final class MagicBid {

    /** Implemented by the host (Unity: an AndroidJavaProxy). May be called on any thread. */
    public interface Listener {
        void onEvent(String json);
    }

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static volatile Listener listener;
    private static MediationManager manager;   // main thread only

    private MagicBid() {}

    private static MediationManager manager() {
        if (manager == null) manager = new MediationManager(MagicBid::send);
        return manager;
    }

    public static void initialize(final Activity activity, final String appKey, final boolean testMode,
                                  final Listener l) {
        listener = l;
        main.post(() -> manager().initialize(activity.getApplicationContext(), appKey, testMode, ok -> {
            java.util.HashMap<String, Object> x = new java.util.HashMap<>();
            x.put("success", ok);
            send(0, "initialized", x);
        }));
    }

    /** -1 = unknown, 0 = false, 1 = true (simple types for cross-language calls). */
    public static void setConsent(final int gdprConsent, final int ccpaOptOut) {
        main.post(() -> manager().setConsent(
                gdprConsent < 0 ? null : gdprConsent == 1,
                ccpaOptOut < 0 ? null : ccpaOptOut == 1));
    }

    /** format: "interstitial" | "rewarded" */
    public static void loadAd(final Activity activity, final int adId, final String format, final String placementId) {
        main.post(() -> {
            AdFormat f = AdFormat.fromWire(format);
            MagicBidError err = (f != AdFormat.INTERSTITIAL && f != AdFormat.REWARDED)
                    ? new MagicBidError(MagicBidErrorCode.INTERNAL_ERROR, "Unsupported format: " + format)
                    : manager().loadFullscreen(activity, adId, f, placementId);
            if (err != null) send(adId, "failedToLoad", MediationManager.errorExtras(err));
        });
    }

    public static void showAd(final Activity activity, final int adId) {
        main.post(() -> {
            MagicBidError err = manager().showFullscreen(activity, adId);
            if (err != null) send(adId, "failedToShow", MediationManager.errorExtras(err));
        });
    }

    /** position: "top" | "bottom". Runs the banner waterfall, then pins the winner to that screen edge. */
    public static void showBanner(final Activity activity, final int adId, final String placementId,
                                  final String position, final int width, final int height) {
        main.post(() -> {
            removeBanner(adId);
            manager().loadBanner(activity, adId, placementId, new BannerSize(width, height), ad -> {
                ViewGroup root = activity.findViewById(android.R.id.content);
                if (root == null) return;
                View v = ad.view();
                if (v.getParent() instanceof ViewGroup) ((ViewGroup) v.getParent()).removeView(v);
                int gravity = ("top".equals(position) ? Gravity.TOP : Gravity.BOTTOM) | Gravity.CENTER_HORIZONTAL;
                root.addView(v, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, gravity));
            });
        });
    }

    public static void hideBanner(final int adId) {
        main.post(() -> removeBanner(adId));
    }

    public static void destroyAd(final int adId) {
        main.post(() -> {
            removeBanner(adId);
            manager().dispose(adId);
        });
    }

    // ---- internals ---------------------------------------------------------------

    private static void removeBanner(int adId) {
        LoadedViewAd ad = manager().viewAd(adId);
        if (ad != null && ad.view().getParent() instanceof ViewGroup) {
            ((ViewGroup) ad.view().getParent()).removeView(ad.view());
        }
        manager().dispose(adId);
    }

    private static void send(int adId, String event, Map<String, Object> extras) {
        Listener l = listener;
        if (l == null) return;
        try {
            JSONObject json = new JSONObject();
            json.put("adId", adId);
            json.put("event", event);
            json.put("code", "");
            json.put("message", "");
            json.put("rewardType", "");
            json.put("rewardAmount", 0);
            json.put("success", false);
            for (Map.Entry<String, Object> e : extras.entrySet()) {
                if (e.getValue() != null) json.put(e.getKey(), e.getValue());
            }
            l.onEvent(json.toString());
        } catch (JSONException ignored) {
            // Keys and values are all simple types; cannot happen in practice.
        }
    }
}
