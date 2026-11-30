# Add project specific ProGuard rules here.
# Glide
-keep public class * implements com.bumptech.glide.module.GlideModule
-keep class * extends com.bumptech.glide.module.AppGlideModule {
    <init>(...);
}
-keep public enum com.bumptech.glide.load.ImageHeaderParser$** {
    **[] $VALUES;
    public *;
}

# OkHttp / Okio
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**

# NanoHTTPD
-dontwarn fi.iki.elonen.**

# Media3 / ExoPlayer
-dontwarn androidx.media3.**
-keep class androidx.media3.** { *; }

# Our model classes are (de)serialized via reflection from JSON.
-keep class tv.miptv.max.core.model.** { *; }
-keep class tv.miptv.max.core.playlist.M3UParser$** { *; }
-keep class tv.miptv.max.core.epg.XmlTvParser$** { *; }
