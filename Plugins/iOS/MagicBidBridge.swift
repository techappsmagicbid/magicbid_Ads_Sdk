import Foundation
import UIKit

/// Engine-agnostic entry point of the MagicBid iOS core.
///
/// Hosts call these @objc methods (Unity via MagicBidBridge.mm, Flutter or a
/// native app directly). Every result comes back as one JSON event string
/// through `eventHandler`, the same JSON shape as the Android core.
@objc public final class MagicBidBridge: NSObject {

    /// Set by the host. Unity's .mm sets it to forward into UnitySendMessage.
    @objc public static var eventHandler: ((String) -> Void)?

    private static var banners = [Int: LoadedViewAd]()

    private static let manager = MediationManager { adId, event, extras in
        send(adId, event, extras)
    }

    @objc public static func start(appKey: String, testMode: Bool) {
        DispatchQueue.main.async {
            manager.initialize(appKey: appKey, testMode: testMode) { ok in
                send(0, "initialized", ["success": ok])
            }
        }
    }

    /// -1 = unknown, 0 = false, 1 = true
    @objc public static func setConsent(gdprConsent: Int, ccpaOptOut: Int) {
        DispatchQueue.main.async {
            manager.setConsent(gdpr: gdprConsent < 0 ? nil : gdprConsent == 1,
                               ccpaOptOut: ccpaOptOut < 0 ? nil : ccpaOptOut == 1)
        }
    }

    /// format: "interstitial" | "rewarded"
    @objc public static func loadAd(adId: Int, format: String, placementId: String) {
        DispatchQueue.main.async {
            guard let f = AdFormat(rawValue: format), f == .interstitial || f == .rewarded else {
                send(adId, "failedToLoad", ["error": MagicBidError(code: .INTERNAL_ERROR, message: "Unsupported format: \(format)").asMap])
                return
            }
            if let err = manager.loadFullscreen(adId: adId, format: f, placementId: placementId) {
                send(adId, "failedToLoad", ["error": err.asMap])
            }
        }
    }

    @objc public static func showAd(adId: Int) {
        DispatchQueue.main.async {
            guard let vc = topViewController() else {
                send(adId, "failedToShow", ["error": MagicBidError(code: .SHOW_FAILED, message: "No view controller").asMap])
                return
            }
            if let err = manager.showFullscreen(adId: adId, from: vc) {
                send(adId, "failedToShow", ["error": err.asMap])
            }
        }
    }

    /// position: "top" | "bottom"
    @objc public static func showBanner(adId: Int, placementId: String, position: String, width: Int, height: Int) {
        DispatchQueue.main.async {
            removeBanner(adId)
            let root = topViewController()
            manager.loadViewAd(adId: adId, format: .banner, placementId: placementId,
                               size: CGSize(width: width, height: height), rootVC: root) { ad in
                guard let host = topViewController()?.view else { return }
                let v = ad.view
                v.removeFromSuperview()
                v.translatesAutoresizingMaskIntoConstraints = false
                host.addSubview(v)
                let guide = host.safeAreaLayoutGuide
                var constraints = [
                    v.centerXAnchor.constraint(equalTo: host.centerXAnchor),
                    v.widthAnchor.constraint(equalToConstant: CGFloat(width)),
                    v.heightAnchor.constraint(equalToConstant: CGFloat(height)),
                ]
                constraints.append(position == "top"
                    ? v.topAnchor.constraint(equalTo: guide.topAnchor)
                    : v.bottomAnchor.constraint(equalTo: guide.bottomAnchor))
                NSLayoutConstraint.activate(constraints)
                banners[adId] = ad
            }
        }
    }

    @objc public static func hideBanner(adId: Int) {
        DispatchQueue.main.async { removeBanner(adId) }
    }

    @objc public static func destroyAd(adId: Int) {
        DispatchQueue.main.async { removeBanner(adId) }
    }

    // MARK: - internals

    private static func removeBanner(_ adId: Int) {
        banners.removeValue(forKey: adId)?.view.removeFromSuperview()
        manager.dispose(adId: adId)
    }

    private static func send(_ adId: Int, _ event: String, _ extras: [String: Any]) {
        var payload: [String: Any] = [
            "adId": adId, "event": event, "code": "", "message": "",
            "rewardType": "", "rewardAmount": 0, "success": false,
        ]
        if let err = extras["error"] as? [String: Any] {
            payload["code"] = err["code"] ?? ""
            payload["message"] = err["message"] ?? ""
        }
        for (k, v) in extras where k != "error" { payload[k] = v }
        guard let data = try? JSONSerialization.data(withJSONObject: payload),
              let json = String(data: data, encoding: .utf8) else { return }
        eventHandler?(json)
    }

    static func topViewController() -> UIViewController? {
        let root = UIApplication.shared.connectedScenes
            .compactMap { ($0 as? UIWindowScene)?.windows.first(where: { $0.isKeyWindow }) }
            .first?.rootViewController
            ?? UIApplication.shared.windows.first(where: { $0.isKeyWindow })?.rootViewController
        var vc = root
        while let presented = vc?.presentedViewController { vc = presented }
        return vc
    }
}
