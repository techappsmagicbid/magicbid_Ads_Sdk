import Foundation
import UIKit

// MARK: - Types

enum AdFormat: String {
    case interstitial, rewarded, banner, native
}

/// Public, network-agnostic codes — the only errors Dart ever sees.
enum MagicBidErrorCode: String {
    case NOT_INITIALIZED, INVALID_PLACEMENT, NO_FILL, NETWORK_ERROR,
         LOAD_IN_PROGRESS, AD_NOT_READY, SHOW_FAILED, INTERNAL_ERROR
}

struct MagicBidError {
    let code: MagicBidErrorCode
    let message: String
    var asMap: [String: Any] { ["code": code.rawValue, "message": message] }
}

/// Raw error from one network. Logged internally, never forwarded as-is.
struct NetworkError {
    let isNoFill: Bool
    let detail: String
}

struct ShowEvents {
    var onShown: () -> Void
    var onImpression: () -> Void
    var onClicked: () -> Void
    var onClosed: () -> Void
    var onReward: (_ type: String, _ amount: Int) -> Void
    var onShowFailed: (_ detail: String) -> Void
}

protocol LoadedFullscreenAd: AnyObject {
    func show(from vc: UIViewController, events: ShowEvents)
    func destroy()
}

protocol LoadedViewAd: AnyObject {
    var view: UIView { get }
    var onImpression: (() -> Void)? { get set }
    var onClicked: (() -> Void)? { get set }
    func destroy()
}

// MARK: - Placement map

struct PlacementConfig {
    let format: AdFormat
    /// (network name, unit id) in waterfall order.
    let waterfall: [(String, String)]
}

struct SdkConfig {
    let networks: [String: NetworkConfig]
    let placements: [String: PlacementConfig]
    var perNetworkTimeout: TimeInterval = 5
    var totalTimeout: TimeInterval = 10
}

enum PlacementMap {
    /// v1: bundled config, one entry per MagicBid app key.
    /// TODO: fetch from a MagicBid config endpoint keyed by appKey.
    static func load(appKey: String, testMode: Bool) -> SdkConfig? {
        switch appKey {
        case "magic_link":
            return SdkConfig(
                networks: [
                    // Same Game ID as Magic Link's existing UnityAdsManager.
                    "unity": NetworkConfig(appId: "5958205", testMode: testMode),
                    "magnite": NetworkConfig(appId: "YOUR_MAGNITE_ACCOUNT_ID", testMode: testMode),
                ],
                placements: [
                    "mb_interstitial": PlacementConfig(format: .interstitial,
                        waterfall: [("unity", "Interstitial_iOS"), ("magnite", "MAGNITE_INTER_UNIT")]),
                    "mb_rewarded": PlacementConfig(format: .rewarded,
                        waterfall: [("unity", "Rewarded_iOS"), ("magnite", "MAGNITE_RW_UNIT")]),
                    "mb_banner": PlacementConfig(format: .banner,
                        waterfall: [("unity", "Banner_iOS"), ("magnite", "MAGNITE_BANNER_UNIT")]),
                ]
            )
        // Add one case per app, e.g. case "magic_games": ...
        default:
            return nil
        }
    }
}

// MARK: - Waterfall

struct WaterfallStep {
    let adapter: AdNetworkAdapter
    let unitId: String
}

/// Tries each step in order, stops at the first fill. Late fills after a
/// timeout are destroyed. Calls `onDone` exactly once, on the main queue.
final class WaterfallLoader<T> {
    private let steps: [WaterfallStep]
    private let perStepTimeout: TimeInterval
    private let totalTimeout: TimeInterval
    private let load: (WaterfallStep, @escaping (Result<T, NetworkErrorBox>) -> Void) -> Void
    private let destroy: (T) -> Void
    private let onDone: (T?, MagicBidError?) -> Void

    private var index = -1
    private var attempt = 0
    private var finished = false
    private var sawNetworkError = false
    private var retainSelf: WaterfallLoader<T>?

    init(steps: [WaterfallStep],
         perStepTimeout: TimeInterval,
         totalTimeout: TimeInterval,
         load: @escaping (WaterfallStep, @escaping (Result<T, NetworkErrorBox>) -> Void) -> Void,
         destroy: @escaping (T) -> Void,
         onDone: @escaping (T?, MagicBidError?) -> Void) {
        self.steps = steps
        self.perStepTimeout = perStepTimeout
        self.totalTimeout = totalTimeout
        self.load = load
        self.destroy = destroy
        self.onDone = onDone
    }

    func start() {
        retainSelf = self
        DispatchQueue.main.async {
            DispatchQueue.main.asyncAfter(deadline: .now() + self.totalTimeout) { [weak self] in
                self?.log("waterfall total timeout")
                self?.finish(nil, MagicBidError(code: .NO_FILL, message: "No fill"))
            }
            self.next()
        }
    }

    private func next() {
        guard !finished else { return }
        index += 1
        guard index < steps.count else {
            let code: MagicBidErrorCode = sawNetworkError ? .NETWORK_ERROR : .NO_FILL
            finish(nil, MagicBidError(code: code, message: code == .NO_FILL ? "No fill" : "Request failed"))
            return
        }
        let step = steps[index]
        attempt += 1
        let myAttempt = attempt
        log("trying \(step.adapter.name)")

        DispatchQueue.main.asyncAfter(deadline: .now() + perStepTimeout) { [weak self] in
            guard let self = self, !self.finished, myAttempt == self.attempt else { return }
            self.log("\(step.adapter.name) timed out")
            self.attempt += 1
            self.next()
        }

        load(step) { [weak self] result in
            DispatchQueue.main.async {
                guard let self = self else { return }
                let stale = self.finished || myAttempt != self.attempt
                switch result {
                case .success(let ad):
                    if stale { self.log("\(step.adapter.name) filled late — discarding"); self.destroy(ad) }
                    else { self.log("\(step.adapter.name) filled"); self.finish(ad, nil) }
                case .failure(let box):
                    guard !stale else { return }
                    self.log("\(step.adapter.name) failed: \(box.error.detail)")
                    if !box.error.isNoFill { self.sawNetworkError = true }
                    self.next()
                }
            }
        }
    }

    private func finish(_ ad: T?, _ error: MagicBidError?) {
        guard !finished else { return }
        finished = true
        onDone(ad, error)
        retainSelf = nil
    }

    // Internal diagnostics only. Swap for MagicBid's event logger / reporting.
    private func log(_ msg: String) { if MediationManager.verbose { NSLog("[MagicBidAds] %@", msg) } }
}

/// Result<_, Error> needs an Error type.
struct NetworkErrorBox: Error { let error: NetworkError }

// MARK: - Mediation manager

final class MediationManager {
    /// Internal logs print only in test mode, so network names never reach release logs.
    static var verbose = false

    typealias EventSink = (_ adId: Int, _ event: String, _ extras: [String: Any]) -> Void

    private let sink: EventSink
    private let adapters: [String: AdNetworkAdapter]
    private var config: SdkConfig?

    private var loadingIds = Set<Int>()
    private var readyAds = [Int: LoadedFullscreenAd]()
    private var viewAds = [Int: LoadedViewAd]()

    init(sink: @escaping EventSink) {
        self.sink = sink
        let list: [AdNetworkAdapter] = [UnityAdapter(), MagniteAdapter()]
        self.adapters = Dictionary(uniqueKeysWithValues: list.map { ($0.name, $0) })
    }

    func initialize(appKey: String, testMode: Bool, done: @escaping (Bool) -> Void) {
        guard let cfg = PlacementMap.load(appKey: appKey, testMode: testMode) else { done(false); return }
        MediationManager.verbose = testMode
        let toInit = adapters.values.filter { cfg.networks[$0.name] != nil }
        guard !toInit.isEmpty else { done(false); return }

        var pending = toInit.count
        var anyOk = false
        for adapter in toInit {
            adapter.initialize(config: cfg.networks[adapter.name]!) { [weak self] ok in
                DispatchQueue.main.async {
                    anyOk = anyOk || ok
                    pending -= 1
                    if pending == 0 {
                        if anyOk { self?.config = cfg }
                        done(anyOk)
                    }
                }
            }
        }
    }

    func setConsent(gdpr: Bool?, ccpaOptOut: Bool?) {
        adapters.values.forEach { $0.setConsent(gdpr: gdpr, ccpaOptOut: ccpaOptOut) }
    }

    // Full-screen

    func loadFullscreen(adId: Int, format: AdFormat, placementId: String) -> MagicBidError? {
        let (steps, err) = stepsFor(placementId, format)
        guard let steps = steps, let cfg = config else { return err }
        guard !loadingIds.contains(adId) else {
            return MagicBidError(code: .LOAD_IN_PROGRESS, message: "Load in progress")
        }
        loadingIds.insert(adId)
        readyAds.removeValue(forKey: adId)?.destroy()

        WaterfallLoader<LoadedFullscreenAd>(
            steps: steps, perStepTimeout: cfg.perNetworkTimeout, totalTimeout: cfg.totalTimeout,
            load: { step, cb in step.adapter.loadFullscreen(format: format, unitId: step.unitId, completion: cb) },
            destroy: { $0.destroy() }
        ) { [weak self] ad, error in
            guard let self = self else { return }
            self.loadingIds.remove(adId)
            if let ad = ad {
                self.readyAds[adId] = ad
                self.sink(adId, "loaded", [:])
            } else {
                self.sink(adId, "failedToLoad", ["error": error!.asMap])
            }
        }.start()
        return nil
    }

    func showFullscreen(adId: Int, from vc: UIViewController) -> MagicBidError? {
        guard let ad = readyAds.removeValue(forKey: adId) else {
            return MagicBidError(code: .AD_NOT_READY, message: "Ad is not loaded")
        }
        let s = sink
        ad.show(from: vc, events: ShowEvents(
            onShown: { s(adId, "shown", [:]) },
            onImpression: { s(adId, "impression", [:]) },
            onClicked: { s(adId, "clicked", [:]) },
            onClosed: { s(adId, "closed", [:]); ad.destroy() },
            onReward: { type, amount in s(adId, "reward", ["rewardType": type, "rewardAmount": amount]) },
            onShowFailed: { _ in
                s(adId, "failedToShow", ["error": MagicBidError(code: .SHOW_FAILED, message: "Ad failed to show").asMap])
                ad.destroy()
            }
        ))
        return nil
    }

    // Banner / native

    func loadViewAd(adId: Int, format: AdFormat, placementId: String, size: CGSize?,
                    rootVC: UIViewController?, attach: @escaping (LoadedViewAd) -> Void) {
        let (steps, err) = stepsFor(placementId, format)
        guard let steps = steps, let cfg = config else {
            sink(adId, "failedToLoad", ["error": err!.asMap]); return
        }
        WaterfallLoader<LoadedViewAd>(
            steps: steps, perStepTimeout: cfg.perNetworkTimeout, totalTimeout: cfg.totalTimeout,
            load: { step, cb in
                if format == .banner {
                    step.adapter.loadBanner(unitId: step.unitId, size: size!, rootVC: rootVC, completion: cb)
                } else {
                    step.adapter.loadNative(unitId: step.unitId, rootVC: rootVC, completion: cb)
                }
            },
            destroy: { $0.destroy() }
        ) { [weak self] ad, error in
            guard let self = self else { return }
            if let ad = ad {
                let s = self.sink
                ad.onImpression = { s(adId, "impression", [:]) }
                ad.onClicked = { s(adId, "clicked", [:]) }
                self.viewAds[adId]?.destroy()
                self.viewAds[adId] = ad
                attach(ad)
                self.sink(adId, "loaded", [:])
            } else {
                self.sink(adId, "failedToLoad", ["error": error!.asMap])
            }
        }.start()
    }

    func dispose(adId: Int) {
        loadingIds.remove(adId)
        readyAds.removeValue(forKey: adId)?.destroy()
        viewAds.removeValue(forKey: adId)?.destroy()
    }

    private func stepsFor(_ placementId: String, _ format: AdFormat) -> ([WaterfallStep]?, MagicBidError?) {
        guard let cfg = config else {
            return (nil, MagicBidError(code: .NOT_INITIALIZED, message: "Call MagicBidAds.initialize first"))
        }
        guard let placement = cfg.placements[placementId], placement.format == format else {
            return (nil, MagicBidError(code: .INVALID_PLACEMENT, message: "Unknown placement: \(placementId)"))
        }
        let steps = placement.waterfall.compactMap { (network, unitId) -> WaterfallStep? in
            guard let a = adapters[network], a.isInitialized, a.supportedFormats.contains(format) else { return nil }
            return WaterfallStep(adapter: a, unitId: unitId)
        }
        return steps.isEmpty ? (nil, MagicBidError(code: .NO_FILL, message: "No fill")) : (steps, nil)
    }
}
