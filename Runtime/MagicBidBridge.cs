using System;
using System.Collections;
using System.Collections.Generic;
using UnityEngine;
#if UNITY_IOS && !UNITY_EDITOR
using System.Runtime.InteropServices;
#endif

namespace MagicBid.Ads
{
    // ---- Event plumbing -------------------------------------------------------

    /// <summary>JSON event sent by the native core (same shape on Android and iOS).</summary>
    [Serializable]
    internal class NativeEvent
    {
        public int adId;
        public string @event;
        public string code;
        public string message;
        public string rewardType;
        public int rewardAmount;
        public bool success;
    }

    internal interface IAdEventReceiver
    {
        void Handle(NativeEvent e);
    }

    internal static class AdRegistry
    {
        private static int _nextId = 1;
        private static readonly Dictionary<int, IAdEventReceiver> _receivers = new Dictionary<int, IAdEventReceiver>();

        public static int Register(IAdEventReceiver r) { int id = _nextId++; _receivers[id] = r; return id; }
        public static void Unregister(int id) => _receivers.Remove(id);

        public static void Dispatch(NativeEvent e)
        {
            if (e.@event == "initialized") { MagicBidAds.HandleInitialized(e.success); return; }
            if (_receivers.TryGetValue(e.adId, out var r)) r.Handle(e);
        }
    }

    /// <summary>
    /// Hidden GameObject that receives native events (Android: from a Java thread via a
    /// queue; iOS: via UnitySendMessage) and raises them on Unity's main thread.
    /// The name must match MagicBidBridge.mm.
    /// </summary>
    internal class MagicBidCallbacks : MonoBehaviour
    {
        private const string ObjectName = "MagicBidAdsCallbacks";
        private static MagicBidCallbacks _instance;
        private static readonly Queue<string> _queue = new Queue<string>();

        public static MagicBidCallbacks Instance => _instance;

        public static void EnsureExists()
        {
            if (_instance != null) return;
            var go = new GameObject(ObjectName);
            DontDestroyOnLoad(go);
            _instance = go.AddComponent<MagicBidCallbacks>();
        }

        /// <summary>Thread-safe: may be called from any thread.</summary>
        public static void Enqueue(string json)
        {
            lock (_queue) _queue.Enqueue(json);
        }

        // Called by UnitySendMessage on iOS.
        public void OnNativeEvent(string json) => Enqueue(json);

        private void Update()
        {
            while (true)
            {
                string json;
                lock (_queue)
                {
                    if (_queue.Count == 0) break;
                    json = _queue.Dequeue();
                }
                try
                {
                    AdRegistry.Dispatch(JsonUtility.FromJson<NativeEvent>(json));
                }
                catch (Exception ex)
                {
                    // An exception in a game callback must not stop later events.
                    Debug.LogException(ex);
                }
            }
        }
    }

    // ---- Bridges to the native core -------------------------------------------

    internal interface IMagicBidBridge
    {
        void Initialize(string appKey, bool testMode);
        void SetConsent(int gdpr, int ccpaOptOut);
        void LoadAd(int adId, string format, string placementId);
        void ShowAd(int adId);
        void ShowBanner(int adId, string placementId, string position, int width, int height);
        void HideBanner(int adId);
        void DestroyAd(int adId);
    }

    internal static class Bridge
    {
        private static IMagicBidBridge _current;

        public static IMagicBidBridge Current
        {
            get
            {
                if (_current != null) return _current;
#if UNITY_EDITOR
                _current = new EditorBridge();
#elif UNITY_ANDROID
                _current = new AndroidBridge();
#elif UNITY_IOS
                _current = new IosBridge();
#else
                _current = new EditorBridge();
#endif
                return _current;
            }
        }
    }

#if UNITY_ANDROID && !UNITY_EDITOR
    internal class AndroidBridge : IMagicBidBridge
    {
        private readonly AndroidJavaClass _core = new AndroidJavaClass("com.magicbid.ads.MagicBid");

        private class Listener : AndroidJavaProxy
        {
            public Listener() : base("com.magicbid.ads.MagicBid$Listener") { }
            // Name must match the Java interface method. Called on a Java thread.
            public void onEvent(string json) => MagicBidCallbacks.Enqueue(json);
        }

        private static AndroidJavaObject Activity()
        {
            using (var player = new AndroidJavaClass("com.unity3d.player.UnityPlayer"))
                return player.GetStatic<AndroidJavaObject>("currentActivity");
        }

        // Kept in a field so the proxy isn't garbage-collected while Java holds it.
        private static Listener _listener;

        public void Initialize(string appKey, bool testMode)
        {
            if (_listener == null) _listener = new Listener();
            _core.CallStatic("initialize", Activity(), appKey, testMode, _listener);
        }

        public void SetConsent(int gdpr, int ccpaOptOut) => _core.CallStatic("setConsent", gdpr, ccpaOptOut);

        public void LoadAd(int adId, string format, string placementId) =>
            _core.CallStatic("loadAd", Activity(), adId, format, placementId);

        public void ShowAd(int adId) => _core.CallStatic("showAd", Activity(), adId);

        public void ShowBanner(int adId, string placementId, string position, int width, int height) =>
            _core.CallStatic("showBanner", Activity(), adId, placementId, position, width, height);

        public void HideBanner(int adId) => _core.CallStatic("hideBanner", adId);

        public void DestroyAd(int adId) => _core.CallStatic("destroyAd", adId);
    }
#endif

#if UNITY_IOS && !UNITY_EDITOR
    internal class IosBridge : IMagicBidBridge
    {
        [DllImport("__Internal")] private static extern void _MagicBid_Initialize(string appKey, bool testMode);
        [DllImport("__Internal")] private static extern void _MagicBid_SetConsent(int gdpr, int ccpaOptOut);
        [DllImport("__Internal")] private static extern void _MagicBid_LoadAd(int adId, string format, string placementId);
        [DllImport("__Internal")] private static extern void _MagicBid_ShowAd(int adId);
        [DllImport("__Internal")] private static extern void _MagicBid_ShowBanner(int adId, string placementId, string position, int width, int height);
        [DllImport("__Internal")] private static extern void _MagicBid_HideBanner(int adId);
        [DllImport("__Internal")] private static extern void _MagicBid_DestroyAd(int adId);

        public void Initialize(string appKey, bool testMode) => _MagicBid_Initialize(appKey, testMode);
        public void SetConsent(int gdpr, int ccpaOptOut) => _MagicBid_SetConsent(gdpr, ccpaOptOut);
        public void LoadAd(int adId, string format, string placementId) => _MagicBid_LoadAd(adId, format, placementId);
        public void ShowAd(int adId) => _MagicBid_ShowAd(adId);
        public void ShowBanner(int adId, string placementId, string position, int width, int height) =>
            _MagicBid_ShowBanner(adId, placementId, position, width, height);
        public void HideBanner(int adId) => _MagicBid_HideBanner(adId);
        public void DestroyAd(int adId) => _MagicBid_DestroyAd(adId);
    }
#endif

    /// <summary>
    /// Editor (and unsupported platforms): no real ads. Simulates fills so game flow
    /// can be tested in Play Mode. Set SimulateNoFill = true to test the failure path.
    /// </summary>
    internal class EditorBridge : IMagicBidBridge
    {
        public static bool SimulateNoFill = false;
        private readonly Dictionary<int, string> _formats = new Dictionary<int, string>();

        public void Initialize(string appKey, bool testMode)
        {
            Debug.Log($"[MagicBidAds] Editor: initialize appKey={appKey} (simulated, no real ads)");
            Emit(0, "initialized", success: true);
        }

        public void SetConsent(int gdpr, int ccpaOptOut) { }

        public void LoadAd(int adId, string format, string placementId)
        {
            _formats[adId] = format;
            Later(0.5f, () =>
            {
                if (SimulateNoFill) Emit(adId, "failedToLoad", code: "NO_FILL", message: "No fill");
                else Emit(adId, "loaded");
            });
        }

        public void ShowAd(int adId)
        {
            Emit(adId, "shown");
            Emit(adId, "impression");
            if (_formats.TryGetValue(adId, out var f) && f == "rewarded")
                Emit(adId, "reward", rewardType: "reward", rewardAmount: 1);
            Later(0.2f, () => Emit(adId, "closed"));
        }

        public void ShowBanner(int adId, string placementId, string position, int width, int height) =>
            Later(0.3f, () =>
            {
                if (SimulateNoFill) Emit(adId, "failedToLoad", code: "NO_FILL", message: "No fill");
                else Emit(adId, "loaded");
            });

        public void HideBanner(int adId) { }
        public void DestroyAd(int adId) => _formats.Remove(adId);

        private static void Emit(int adId, string ev, string code = "", string message = "",
                                 string rewardType = "", int rewardAmount = 0, bool success = false)
        {
            MagicBidCallbacks.Enqueue(JsonUtility.ToJson(new NativeEvent
            {
                adId = adId, @event = ev, code = code, message = message,
                rewardType = rewardType, rewardAmount = rewardAmount, success = success
            }));
        }

        private static void Later(float seconds, Action action)
        {
            MagicBidCallbacks.EnsureExists();
            MagicBidCallbacks.Instance.StartCoroutine(Delay(seconds, action));
        }

        private static IEnumerator Delay(float seconds, Action action)
        {
            yield return new WaitForSecondsRealtime(seconds);
            action();
        }
    }
}
