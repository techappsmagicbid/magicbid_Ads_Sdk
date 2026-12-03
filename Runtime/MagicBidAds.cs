using System;
using System.Collections.Generic;

namespace MagicBid.Ads
{
    /// <summary>Network-agnostic error codes. Raw network errors never reach game code.</summary>
    public enum MagicBidErrorCode
    {
        NotInitialized, InvalidPlacement, NoFill, NetworkError,
        LoadInProgress, AdNotReady, ShowFailed, InternalError
    }

    public sealed class MagicBidError
    {
        public MagicBidErrorCode Code { get; }
        public string Message { get; }

        public MagicBidError(MagicBidErrorCode code, string message) { Code = code; Message = message; }

        internal static MagicBidError FromNative(string code, string message)
        {
            MagicBidErrorCode c;
            switch (code)
            {
                case "NOT_INITIALIZED": c = MagicBidErrorCode.NotInitialized; break;
                case "INVALID_PLACEMENT": c = MagicBidErrorCode.InvalidPlacement; break;
                case "NO_FILL": c = MagicBidErrorCode.NoFill; break;
                case "NETWORK_ERROR": c = MagicBidErrorCode.NetworkError; break;
                case "LOAD_IN_PROGRESS": c = MagicBidErrorCode.LoadInProgress; break;
                case "AD_NOT_READY": c = MagicBidErrorCode.AdNotReady; break;
                case "SHOW_FAILED": c = MagicBidErrorCode.ShowFailed; break;
                default: c = MagicBidErrorCode.InternalError; break;
            }
            return new MagicBidError(c, message ?? "");
        }

        public override string ToString() => $"MagicBidError({Code}: {Message})";
    }

    public readonly struct MagicBidReward
    {
        public readonly string Type;
        public readonly int Amount;
        public MagicBidReward(string type, int amount) { Type = type; Amount = amount; }
    }

    public enum MagicBidBannerPosition { Top, Bottom }

    /// <summary>
    /// Entry point. Call <see cref="Initialize"/> once at startup.
    /// All callbacks and events are raised on Unity's main thread.
    /// </summary>
    public static class MagicBidAds
    {
        public static bool IsInitialized { get; private set; }

        /// <summary>Raised once initialization finishes. true = at least one demand source is ready.</summary>
        public static event Action<bool> OnInitialized;

        public static void Initialize(string appKey, bool testMode = false, Action<bool> onComplete = null)
        {
            MagicBidCallbacks.EnsureExists();
            if (onComplete != null) _pendingInit.Add(onComplete);
            Bridge.Current.Initialize(appKey, testMode);
        }

        /// <summary>Forward the user's consent (from your CMP) to every demand source. null = unknown.</summary>
        public static void SetConsent(bool? gdprConsent, bool? ccpaOptOut)
        {
            Bridge.Current.SetConsent(ToTri(gdprConsent), ToTri(ccpaOptOut));
        }

        // ---- internals ----

        private static readonly List<Action<bool>> _pendingInit = new List<Action<bool>>();
        private static int ToTri(bool? b) => b == null ? -1 : (b.Value ? 1 : 0);

        internal static void HandleInitialized(bool success)
        {
            IsInitialized = success;
            var callbacks = _pendingInit.ToArray();
            _pendingInit.Clear();
            foreach (var cb in callbacks) cb(success);
            OnInitialized?.Invoke(success);
        }
    }

    // ------------------------------------------------------------------------
    // Full-screen ads
    // ------------------------------------------------------------------------

    public abstract class MagicBidFullscreenAd : IAdEventReceiver, IDisposable
    {
        public string PlacementId { get; }
        public bool IsReady { get; private set; }
        public event Action OnLoaded;
        public event Action<MagicBidError> OnFailedToLoad;
        public event Action OnShown;
        public event Action<MagicBidError> OnFailedToShow;
        public event Action OnImpression;
        public event Action OnClicked;
        public event Action OnClosed;

        internal readonly int AdId;
        protected abstract string Format { get; }

        protected MagicBidFullscreenAd(string placementId)
        {
            PlacementId = placementId;
            AdId = AdRegistry.Register(this);
        }

        public void Load()
        {
            if (!MagicBidAds.IsInitialized)
            {
                OnFailedToLoad?.Invoke(new MagicBidError(MagicBidErrorCode.NotInitialized, "Call MagicBidAds.Initialize first"));
                return;
            }
            IsReady = false;
            Bridge.Current.LoadAd(AdId, Format, PlacementId);
        }

        public void Show()
        {
            if (!IsReady)
            {
                OnFailedToShow?.Invoke(new MagicBidError(MagicBidErrorCode.AdNotReady, "Ad is not loaded"));
                return;
            }
            IsReady = false;
            Bridge.Current.ShowAd(AdId);
        }

        public void Destroy()
        {
            AdRegistry.Unregister(AdId);
            Bridge.Current.DestroyAd(AdId);
        }

        public void Dispose() => Destroy();

        void IAdEventReceiver.Handle(NativeEvent e)
        {
            switch (e.@event)
            {
                case "loaded": IsReady = true; OnLoaded?.Invoke(); break;
                case "failedToLoad": IsReady = false; OnFailedToLoad?.Invoke(MagicBidError.FromNative(e.code, e.message)); break;
                case "shown": OnShown?.Invoke(); break;
                case "failedToShow": OnFailedToShow?.Invoke(MagicBidError.FromNative(e.code, e.message)); break;
                case "impression": OnImpression?.Invoke(); break;
                case "clicked": OnClicked?.Invoke(); break;
                case "closed": OnClosed?.Invoke(); break;
                case "reward": HandleReward(new MagicBidReward(e.rewardType, e.rewardAmount)); break;
            }
        }

        protected virtual void HandleReward(MagicBidReward reward) { }
    }

    public sealed class MagicBidInterstitialAd : MagicBidFullscreenAd
    {
        public MagicBidInterstitialAd(string placementId) : base(placementId) { }
        protected override string Format => "interstitial";
    }

    /// <summary>Rewarded ad. OnUserEarnedReward fires only if the user watched to the end.</summary>
    public sealed class MagicBidRewardedAd : MagicBidFullscreenAd
    {
        public event Action<MagicBidReward> OnUserEarnedReward;
        public MagicBidRewardedAd(string placementId) : base(placementId) { }
        protected override string Format => "rewarded";
        protected override void HandleReward(MagicBidReward reward) => OnUserEarnedReward?.Invoke(reward);
    }

    // ------------------------------------------------------------------------
    // Banner
    // ------------------------------------------------------------------------

    /// <summary>Banner pinned to the top or bottom of the screen. Show() runs the waterfall each time.</summary>
    public sealed class MagicBidBannerAd : IAdEventReceiver, IDisposable
    {
        public string PlacementId { get; }
        public MagicBidBannerPosition Position { get; }
        public int Width { get; }
        public int Height { get; }

        public event Action OnLoaded;
        public event Action<MagicBidError> OnFailedToLoad;
        public event Action OnImpression;
        public event Action OnClicked;

        private readonly int _adId;

        public MagicBidBannerAd(string placementId, MagicBidBannerPosition position = MagicBidBannerPosition.Bottom,
                                int width = 320, int height = 50)
        {
            PlacementId = placementId;
            Position = position;
            Width = width;
            Height = height;
            _adId = AdRegistry.Register(this);
        }

        public void Show()
        {
            if (!MagicBidAds.IsInitialized)
            {
                OnFailedToLoad?.Invoke(new MagicBidError(MagicBidErrorCode.NotInitialized, "Call MagicBidAds.Initialize first"));
                return;
            }
            Bridge.Current.ShowBanner(_adId, PlacementId, Position == MagicBidBannerPosition.Top ? "top" : "bottom", Width, Height);
        }

        public void Hide() => Bridge.Current.HideBanner(_adId);

        public void Destroy()
        {
            AdRegistry.Unregister(_adId);
            Bridge.Current.DestroyAd(_adId);
        }

        public void Dispose() => Destroy();

        void IAdEventReceiver.Handle(NativeEvent e)
        {
            switch (e.@event)
            {
                case "loaded": OnLoaded?.Invoke(); break;
                case "failedToLoad": OnFailedToLoad?.Invoke(MagicBidError.FromNative(e.code, e.message)); break;
                case "impression": OnImpression?.Invoke(); break;
                case "clicked": OnClicked?.Invoke(); break;
            }
        }
    }
}
