import Foundation
import UIKit
import UnityAds

typealias FullscreenCompletion = (Result<LoadedFullscreenAd, NetworkErrorBox>) -> Void
typealias ViewCompletion = (Result<LoadedViewAd, NetworkErrorBox>) -> Void

/// Per-network settings delivered by MagicBid config, never by the publisher.
struct NetworkConfig {
    let appId: String
    let testMode: Bool
    var extras: [String: String] = [:]
}

/// Contract every demand source implements. Adding a network = one new class.
protocol AdNetworkAdapter: AnyObject {
    var name: String { get }                 // internal logs only
    var supportedFormats: Set<AdFormat> { get }
    var isInitialized: Bool { get }
    func initialize(config: NetworkConfig, completion: @escaping (Bool) -> Void)
    func loadFullscreen(format: AdFormat, unitId: String, completion: @escaping FullscreenCompletion)
    func loadBanner(unitId: String, size: CGSize, rootVC: UIViewController?, completion: @escaping ViewCompletion)
    func loadNative(unitId: String, rootVC: UIViewController?, completion: @escaping ViewCompletion)
    func setConsent(gdpr: Bool?, ccpaOptOut: Bool?)
}

// MARK: - Unity (step 1). No native format.

final class UnityAdapter: NSObject, AdNetworkAdapter, UnityAdsInitializationDelegate {
    let name = "unity"
    let supportedFormats: Set<AdFormat> = [.interstitial, .rewarded, .banner]
    private(set) var isInitialized = false
    private var initCompletion: ((Bool) -> Void)?
    /// Unity holds delegates weakly; keep them alive until they fire.
    private var liveDelegates = Set<NSObject>()

    func initialize(config: NetworkConfig, completion: @escaping (Bool) -> Void) {
        if UnityAds.isInitialized() { isInitialized = true; completion(true); return }
        initCompletion = completion
        UnityAds.initialize(config.appId, testMode: config.testMode, initializationDelegate: self)
    }

    func initializationComplete() {
        isInitialized = true
        initCompletion?(true); initCompletion = nil
    }

    func initializationFailed(_ error: UnityAdsInitializationError, withMessage message: String) {
        isInitialized = false
        initCompletion?(false); initCompletion = nil
    }

    func loadFullscreen(format: AdFormat, unitId: String, completion: @escaping FullscreenCompletion) {
        let delegate = LoadDelegate()
        liveDelegates.insert(delegate)
        delegate.handler = { [weak self, weak delegate] result in
            if let d = delegate { self?.liveDelegates.remove(d) }
            switch result {
            case .success: completion(.success(UnityFullscreenAd(placementId: unitId, rewarded: format == .rewarded)))
            case .failure(let e): completion(.failure(e))
            }
        }
        UnityAds.load(unitId, loadDelegate: delegate)
    }

    func loadBanner(unitId: String, size: CGSize, rootVC: UIViewController?, completion: @escaping ViewCompletion) {
        let banner = UADSBannerView(placementId: unitId, size: size)
        var handleRef: UnityBannerAd?
        let handle = UnityBannerAd(banner: banner) { [weak self] result in
            if let h = handleRef { self?.liveDelegates.remove(h) }
            completion(result)
        }
        handleRef = handle
        liveDelegates.insert(handle)   // banner.delegate is weak
        banner.delegate = handle
        banner.load()
    }

    func loadNative(unitId: String, rootVC: UIViewController?, completion: @escaping ViewCompletion) {
        completion(.failure(NetworkErrorBox(error: NetworkError(isNoFill: true, detail: "native not supported"))))
    }

    func setConsent(gdpr: Bool?, ccpaOptOut: Bool?) {
        if let g = gdpr {
            let m = UADSMetaData(); m.set("gdpr.consent", value: g); m.commit()
        }
        if let c = ccpaOptOut {
            let m = UADSMetaData(); m.set("privacy.consent", value: !c); m.commit()
        }
    }
}

private final class LoadDelegate: NSObject, UnityAdsLoadDelegate {
    var handler: ((Result<Void, NetworkErrorBox>) -> Void)?

    func unityAdsAdLoaded(_ placementId: String) { handler?(.success(())) }

    func unityAdsAdFailed(toLoad placementId: String, withError error: UnityAdsLoadError, withMessage message: String) {
        handler?(.failure(NetworkErrorBox(error: NetworkError(isNoFill: error == .noFill, detail: message))))
    }
}

private final class UnityFullscreenAd: NSObject, LoadedFullscreenAd, UnityAdsShowDelegate {
    private let placementId: String
    private let rewarded: Bool
    private var events: ShowEvents?
    private var keepAlive: UnityFullscreenAd?

    init(placementId: String, rewarded: Bool) {
        self.placementId = placementId
        self.rewarded = rewarded
    }

    func show(from vc: UIViewController, events: ShowEvents) {
        self.events = events
        keepAlive = self
        UnityAds.show(vc, placementId: placementId, showDelegate: self)
    }

    func unityAdsShowStart(_ placementId: String) { events?.onShown(); events?.onImpression() }
    func unityAdsShowClick(_ placementId: String) { events?.onClicked() }

    func unityAdsShowComplete(_ placementId: String, withFinish state: UnityAdsShowCompletionState) {
        if rewarded && state == .showCompletionStateCompleted { events?.onReward("reward", 1) }
        events?.onClosed()
        keepAlive = nil
    }

    func unityAdsShowFailed(_ placementId: String, withError error: UnityAdsShowError, withMessage message: String) {
        events?.onShowFailed(message)
        keepAlive = nil
    }

    func destroy() { events = nil }
}

private final class UnityBannerAd: NSObject, LoadedViewAd, UADSBannerViewDelegate {
    private let banner: UADSBannerView
    private var completion: ViewCompletion?
    var view: UIView { banner }
    var onImpression: (() -> Void)?
    var onClicked: (() -> Void)?

    init(banner: UADSBannerView, completion: @escaping ViewCompletion) {
        self.banner = banner
        self.completion = completion
    }

    func bannerViewDidLoad(_ bannerView: UADSBannerView!) {
        completion?(.success(self)); completion = nil
        onImpression?() // TODO: use Unity's shown callback if available for exact impressions.
    }

    func bannerViewDidClick(_ bannerView: UADSBannerView!) { onClicked?() }

    func bannerViewDidError(_ bannerView: UADSBannerView!, error: UADSBannerError!) {
        let noFill = error?.code == UADSBannerErrorCode.noFillError.rawValue
        completion?(.failure(NetworkErrorBox(error: NetworkError(isNoFill: noFill, detail: error?.localizedDescription ?? ""))))
        completion = nil
    }

    func destroy() { banner.removeFromSuperview() }
}

// MARK: - Magnite (step 2, fallback; only source for native)

/// STUB: Magnite SDK not confirmed yet. Every load returns no-fill so the
/// waterfall works end to end. Replace the TODOs once Magnite confirms the SDK.
final class MagniteAdapter: AdNetworkAdapter {
    let name = "magnite"
    let supportedFormats: Set<AdFormat> = [.interstitial, .rewarded, .banner, .native]
    private(set) var isInitialized = false

    func initialize(config: NetworkConfig, completion: @escaping (Bool) -> Void) {
        // TODO(magnite): initialize the SDK with config.appId / config.extras.
        isInitialized = true
        completion(true)
    }

    func loadFullscreen(format: AdFormat, unitId: String, completion: @escaping FullscreenCompletion) {
        // TODO(magnite): load interstitial / rewarded and wrap in LoadedFullscreenAd.
        completion(.failure(notImplemented))
    }

    func loadBanner(unitId: String, size: CGSize, rootVC: UIViewController?, completion: @escaping ViewCompletion) {
        // TODO(magnite): load banner and wrap in LoadedViewAd.
        completion(.failure(notImplemented))
    }

    func loadNative(unitId: String, rootVC: UIViewController?, completion: @escaping ViewCompletion) {
        // TODO(magnite): load native assets, render into the MagicBid native template.
        completion(.failure(notImplemented))
    }

    func setConsent(gdpr: Bool?, ccpaOptOut: Bool?) {
        // TODO(magnite): forward consent.
    }

    private var notImplemented: NetworkErrorBox {
        NetworkErrorBox(error: NetworkError(isNoFill: true, detail: "magnite adapter not implemented"))
    }
}
