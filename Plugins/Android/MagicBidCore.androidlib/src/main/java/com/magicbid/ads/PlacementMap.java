package com.magicbid.ads;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/** One MagicBid placement: its format and network unit ids in waterfall order. */
final class PlacementConfig {
    final AdFormat format;
    /** network name -> that network's unit id, in waterfall order. */
    final LinkedHashMap<String, String> waterfall;

    PlacementConfig(AdFormat format, LinkedHashMap<String, String> waterfall) {
        this.format = format;
        this.waterfall = waterfall;
    }
}

final class SdkConfig {
    final Map<String, NetworkConfig> networks;
    final Map<String, PlacementConfig> placements;
    long perNetworkTimeoutMs = 5_000;
    long totalTimeoutMs = 10_000;

    SdkConfig(Map<String, NetworkConfig> networks, Map<String, PlacementConfig> placements) {
        this.networks = networks;
        this.placements = placements;
    }
}

/**
 * Maps MagicBid placement ids (what games/apps use) to each network's unit ids.
 * Publishers never see the network ids.
 */
final class PlacementMap {
    private PlacementMap() {}

    // ---- TEST SWITCHES (only ever used when testMode is true = Development Build) ----
    /**
     * true  = skip Unity Ads completely; every ad request goes to Magnite (In-App SDK).
     * false = normal waterfall: Unity first, Magnite as fallback.
     * Release builds ignore this (testMode is false there).
     */
    static final boolean MAGNITE_ONLY_TEST = true;
    // ---- Magic Link: Magnite In-App SDK ----
    /** Magnite App ID from onboarding (DV+ site 656001, "Dotconnect"). */
    private static final String MAGNITE_APP_ID = "656001";
    /**
     * Diagnostic (Development Builds + MAGNITE_ONLY_TEST only): use Magnite's demo App ID
     * from their official sample app ("123") instead of 656001. If ads show with "123" but
     * not with 656001, the problem is our App ID / its setup at Magnite. Release builds and
     * the normal waterfall always use MAGNITE_APP_ID.
     */
    static final boolean USE_MAGNITE_DEMO_APP_ID = true;
    private static final String MAGNITE_DEMO_APP_ID = "123";
    /** Magnite ad tags: free-text labels (English letters only) shown in Magnite reports. */
    private static final String TAG_INTERSTITIAL = "MagicLinkInterstitial";
    private static final String TAG_REWARDED = "MagicLinkRewarded";
    private static final String TAG_BANNER = "MagicLinkBanner";

    /**
     * v1: bundled config, one entry per MagicBid app key.
     * TODO: fetch from a MagicBid config endpoint keyed by appKey (cache the last
     * good config on disk) so apps, ids and waterfall order change without a release.
     */
    static SdkConfig load(String appKey, boolean testMode) {
        if ("magic_link".equals(appKey) && testMode && MAGNITE_ONLY_TEST) {
            android.util.Log.w("MagicBidAds", "MAGNITE-ONLY TEST MODE: Unity Ads skipped (Magnite In-App SDK, app "
                    + (USE_MAGNITE_DEMO_APP_ID ? MAGNITE_DEMO_APP_ID + " = Magnite demo ID" : MAGNITE_APP_ID) + ")");
            return magniteOnlyTestConfig(testMode);
        }
        if ("magic_link".equals(appKey)) {
            Map<String, NetworkConfig> networks = new HashMap<>();
            // Same Game ID as Magic Link's existing UnityAdsManager.
            networks.put("unity", new NetworkConfig("5958204", testMode));
            // Magnite In-App SDK: only the Magnite App ID is needed (656001).
            networks.put("magnite", new NetworkConfig(MAGNITE_APP_ID, testMode));
            Map<String, PlacementConfig> placements = new HashMap<>();
            placements.put("mb_interstitial", new PlacementConfig(AdFormat.INTERSTITIAL,
                    steps("unity", "Interstitial_Android", "magnite", TAG_INTERSTITIAL)));
            placements.put("mb_rewarded", new PlacementConfig(AdFormat.REWARDED,
                    steps("unity", "Rewarded_Android", "magnite", TAG_REWARDED)));
            placements.put("mb_banner", new PlacementConfig(AdFormat.BANNER,
                    steps("unity", "Banner_Android", "magnite", TAG_BANNER)));
            return new SdkConfig(networks, placements);
        }
        // Add one block per app, e.g. "magic_games".
        return null;
    }

    /** Development-build test config: Magnite is the only network. */
    private static SdkConfig magniteOnlyTestConfig(boolean testMode) {
        Map<String, NetworkConfig> networks = new HashMap<>();
        networks.put("magnite", new NetworkConfig(
                USE_MAGNITE_DEMO_APP_ID ? MAGNITE_DEMO_APP_ID : MAGNITE_APP_ID, testMode));

        Map<String, PlacementConfig> placements = new HashMap<>();
        placements.put("mb_interstitial", new PlacementConfig(AdFormat.INTERSTITIAL, steps("magnite", TAG_INTERSTITIAL)));
        placements.put("mb_rewarded", new PlacementConfig(AdFormat.REWARDED, steps("magnite", TAG_REWARDED)));
        placements.put("mb_banner", new PlacementConfig(AdFormat.BANNER, steps("magnite", TAG_BANNER)));
        return new SdkConfig(networks, placements);
    }

    /** Pairs of (network, unitId), in waterfall order. */
    private static LinkedHashMap<String, String> steps(String... pairs) {
        LinkedHashMap<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) m.put(pairs[i], pairs[i + 1]);
        return m;
    }
}
