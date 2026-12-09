# Keep source file and line numbers for readable stack traces.
-keepattributes SourceFile,LineNumberTable,Signature,InnerClasses,EnclosingMethod,*Annotation*

# kotlinx.serialization
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class com.songguomusic.app.**$$serializer { *; }
-keepclassmembers class com.songguomusic.app.** { *** Companion; }
-keepclasseswithmembers class com.songguomusic.app.** { kotlinx.serialization.KSerializer serializer(...); }
-keep @kotlinx.serialization.Serializable class com.songguomusic.app.** { *; }
-keepclassmembers enum com.songguomusic.app.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# WebView @JavascriptInterface bridges (Emily stage, Daily CD, Plugin runtime, Qishui login)
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keepclassmembers class com.songguomusic.app.data.plugins.MusicPluginRuntime$Bridge { *; }
-keepclassmembers class com.songguomusic.app.ui.screens.home.DailyCdSceneView$Bridge { *; }
-keepclassmembers class com.songguomusic.app.visual.emily.EmilySceneView$Bridge { *; }
-keepclassmembers class com.songguomusic.app.data.remote.QishuiPassportWebRuntime** { *; }

# Retrofit API interfaces
-keep,allowobfuscation,allowshrinking interface com.songguomusic.app.data.remote.** { *; }
-keepattributes RuntimeVisibleAnnotations,RuntimeVisibleParameterAnnotations

# Room entities, DAOs & generated implementations
-keep class * extends androidx.room.RoomDatabase { *; }
-keep class com.songguomusic.app.data.**_Impl { *; }

# OpenCC4j loads conversion tables via classpath reflection
-keep class com.github.houbb.opencc4j.** { *; }
-keep class com.github.houbb.heaven.** { *; }
-dontwarn com.github.houbb.**

# Kyant Backdrop runtime shader & shapes
-keep class com.kyant.backdrop.** { *; }
-keep class com.kyant.shapes.** { *; }

# OkHttp / Okio / Conscrypt optional platform references
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn javax.annotation.**
-dontwarn java.lang.invoke.StringConcatFactory

# Strip verbose/debug logging in release builds to avoid hot-path string allocations
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}
