package com.magicbid.ads;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.util.List;

/** One step of a waterfall: which network, with which of its unit ids. */
final class WaterfallStep {
    final AdNetworkAdapter adapter;
    final String unitId;

    WaterfallStep(AdNetworkAdapter adapter, String unitId) {
        this.adapter = adapter;
        this.unitId = unitId;
    }
}

/**
 * Tries each step in order and stops at the first fill.
 * <ul>
 *   <li>Per-step timeout: a late fill from a timed-out step is destroyed, never shown.</li>
 *   <li>Overall cap: the whole waterfall ends after totalTimeoutMs.</li>
 *   <li>Exactly one call to {@link Done#onDone}, always on the main thread.</li>
 * </ul>
 */
final class WaterfallLoader<T> {

    interface Loader<T> { void load(WaterfallStep step, LoadCallback<T> callback); }
    interface Destroyer<T> { void destroy(T ad); }
    interface Done<T> { void onDone(T winner, MagicBidError error); }

    private final List<WaterfallStep> steps;
    private final long perStepTimeoutMs, totalTimeoutMs;
    private final Loader<T> loader;
    private final Destroyer<T> destroyer;
    private final Done<T> done;
    private final boolean verbose;

    private final Handler main = new Handler(Looper.getMainLooper());
    private int index = -1;
    private int attempt = 0;          // stale callbacks carry an older value
    private boolean finished = false;
    private boolean sawNetworkError = false;

    private final Runnable totalTimeout = () -> {
        log("waterfall total timeout");
        finish(null, new MagicBidError(MagicBidErrorCode.NO_FILL, "No fill"));
    };

    WaterfallLoader(List<WaterfallStep> steps, long perStepTimeoutMs, long totalTimeoutMs, boolean verbose,
                    Loader<T> loader, Destroyer<T> destroyer, Done<T> done) {
        this.steps = steps;
        this.perStepTimeoutMs = perStepTimeoutMs;
        this.totalTimeoutMs = totalTimeoutMs;
        this.verbose = verbose;
        this.loader = loader;
        this.destroyer = destroyer;
        this.done = done;
    }

    void start() {
        main.post(() -> {
            main.postDelayed(totalTimeout, totalTimeoutMs);
            next();
        });
    }

    private void next() {
        if (finished) return;
        index++;
        if (index >= steps.size()) {
            MagicBidErrorCode code = sawNetworkError ? MagicBidErrorCode.NETWORK_ERROR : MagicBidErrorCode.NO_FILL;
            finish(null, new MagicBidError(code, code == MagicBidErrorCode.NO_FILL ? "No fill" : "Request failed"));
            return;
        }
        final WaterfallStep step = steps.get(index);
        final int myAttempt = ++attempt;
        final String net = step.adapter.name();
        log("trying " + net);

        final Runnable stepTimeout = () -> {
            if (finished || myAttempt != attempt) return;
            log(net + " timed out");
            attempt++;                 // invalidate this step's callbacks
            next();
        };
        main.postDelayed(stepTimeout, perStepTimeoutMs);

        try {
            loader.load(step, new LoadCallback<T>() {
                @Override public void onLoaded(final T ad) {
                    main.post(() -> {
                        main.removeCallbacks(stepTimeout);
                        if (finished || myAttempt != attempt) {
                            log(net + " filled late - discarding");
                            destroyer.destroy(ad);
                        } else {
                            log(net + " filled");
                            finish(ad, null);
                        }
                    });
                }

                @Override public void onFailed(final NetworkError error) {
                    main.post(() -> {
                        main.removeCallbacks(stepTimeout);
                        if (finished || myAttempt != attempt) return;
                        log(net + " failed: " + error.detail);
                        if (!error.isNoFill) sawNetworkError = true;
                        next();
                    });
                }
            });
        } catch (Throwable t) {
            main.removeCallbacks(stepTimeout);
            log(net + " threw: " + t.getMessage());
            sawNetworkError = true;
            next();
        }
    }

    private void finish(T ad, MagicBidError error) {
        if (finished) return;
        finished = true;
        main.removeCallbacks(totalTimeout);
        done.onDone(ad, error);
    }

    // Internal diagnostics. Only printed in test mode so network names never
    // appear in a publisher's release logcat.
    private void log(String msg) {
        if (verbose) Log.d("MagicBidAds", msg);
    }
}
