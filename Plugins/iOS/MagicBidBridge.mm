// C entry points for Unity's [DllImport("__Internal")], forwarding to the Swift core.
#import <Foundation/Foundation.h>
#import <UnityFramework/UnityFramework-Swift.h>

extern "C" void UnitySendMessage(const char *obj, const char *method, const char *msg);

static NSString *MBString(const char *s) { return s ? [NSString stringWithUTF8String:s] : @""; }

extern "C" {

void _MagicBid_Initialize(const char *appKey, bool testMode) {
    MagicBidBridge.eventHandler = ^(NSString *json) {
        // Must match the GameObject + method created by the C# connector.
        UnitySendMessage("MagicBidAdsCallbacks", "OnNativeEvent", json.UTF8String);
    };
    [MagicBidBridge startWithAppKey:MBString(appKey) testMode:testMode];
}

void _MagicBid_SetConsent(int gdprConsent, int ccpaOptOut) {
    [MagicBidBridge setConsentWithGdprConsent:gdprConsent ccpaOptOut:ccpaOptOut];
}

void _MagicBid_LoadAd(int adId, const char *format, const char *placementId) {
    [MagicBidBridge loadAdWithAdId:adId format:MBString(format) placementId:MBString(placementId)];
}

void _MagicBid_ShowAd(int adId) {
    [MagicBidBridge showAdWithAdId:adId];
}

void _MagicBid_ShowBanner(int adId, const char *placementId, const char *position, int width, int height) {
    [MagicBidBridge showBannerWithAdId:adId placementId:MBString(placementId)
                              position:MBString(position) width:width height:height];
}

void _MagicBid_HideBanner(int adId) {
    [MagicBidBridge hideBannerWithAdId:adId];
}

void _MagicBid_DestroyAd(int adId) {
    [MagicBidBridge destroyAdWithAdId:adId];
}

}
