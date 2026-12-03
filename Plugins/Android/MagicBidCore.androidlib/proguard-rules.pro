# Public entry point and its listener are called by name from C# (AndroidJavaClass /
# AndroidJavaProxy), which R8 can't see. Everything else in com.magicbid.ads is
# package-private and may be renamed.
-keep class com.magicbid.ads.MagicBid { public static *; }
-keep interface com.magicbid.ads.MagicBid$Listener { *; }

# Magnite In-App SDK: keep it intact (ad rendering uses reflection and JS bridges).
-keep class com.magnite.sdk.** { *; }
-dontwarn com.magnite.sdk.**
