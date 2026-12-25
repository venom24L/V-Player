# Keep source file and line numbers for readable crash stack traces
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

# App entry points, widgets, and PlaybackService
-keep class com.example.VPlayerApplication { *; }
-keep class com.example.MainActivity { *; }
-keep class com.example.widget.** { *; }
-keep class com.vplayer.core.player.service.PlaybackService { *; }

# Room database & entities / migrations
-keep class * extends androidx.room.RoomDatabase { *; }
-keep @androidx.room.Entity class * { *; }
-keep class com.vplayer.core.data.local.db.** { *; }
-keep class com.vplayer.core.data.model.** { *; }

# Hilt / Dagger generated factories & entry points
-keep class dagger.hilt.** { *; }
-keep class javax.inject.** { *; }
-keep class * extends dagger.hilt.internal.GeneratedComponent { *; }
-keep class **_Factory { *; }
-keep class **_HiltComponents* { *; }

# Media3 / ExoPlayer & MediaSession
-keep class androidx.media3.common.** { *; }
-keep class androidx.media3.session.** { *; }
-keep class androidx.media3.exoplayer.** { *; }
-dontwarn androidx.media3.**

# Coil 3 image loading & custom artwork fetcher
-keep class coil3.** { *; }
-keep class * implements coil3.fetch.Fetcher { *; }
-keep class * implements coil3.fetch.Fetcher$Factory { *; }
-dontwarn coil3.**

# Jetpack Glance widgets
-keep class androidx.glance.** { *; }
-dontwarn androidx.glance.**

# DataStore & kotlinx.coroutines
-keep class androidx.datastore.** { *; }
-keepclassmembers class kotlinx.coroutines.** { *; }
-dontwarn kotlinx.coroutines.**

# Audio metadata / TagLib JNI bindings & platform codecs
-keep class com.kyant.taglib.** { *; }
-dontwarn com.kyant.taglib.**
-dontwarn java.awt.**
-dontwarn javax.swing.**
