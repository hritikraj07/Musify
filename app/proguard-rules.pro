# MUSIFY ProGuard / R8 rules
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,Exceptions

# Keep kotlinx.serialization generated serializers and Companion.serializer() across all modules
-keep,allowobfuscation,allowshrinking class * {
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclassmembers class * {
    *** Companion;
}
-keepclassmembers class *$$serializer {
    static ** INSTANCE;
}
-keep @kotlinx.serialization.Serializable class com.musify.** { *; }

# Keep domain models and remote/local DTO packages used with MusifyJson
-keep class com.musify.domain.model.** { *; }
-keep class com.musify.data.local.** { *; }
-keep class com.musify.data.remote.audius.** { *; }
-keep class com.musify.data.remote.itunes.** { *; }
-keep class com.musify.data.remote.jamendo.** { *; }
-keep class com.musify.data.remote.archive.** { *; }
-keep class com.musify.data.remote.ytmusic.** { *; }
-keep class com.musify.data.remote.charts.** { *; }
-keep class com.musify.data.remote.lyrics.** { *; }
-keep class com.musify.data.remote.auth.** { *; }
-keep class com.musify.data.remote.freetouse.** { *; }
-keep class com.musify.data.remote.ccmixter.** { *; }
-keep class com.musify.data.remote.metabrainz.** { *; }
-keep class com.musify.data.remote.discogs.** { *; }
-keep class com.musify.data.remote.radiobrowser.** { *; }
-keep class com.musify.data.remote.youtube.** { *; }

# Strip Android verbose/debug logs in release builds
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}

-dontwarn kotlinx.serialization.**
-dontwarn io.ktor.**
-dontwarn org.slf4j.**
