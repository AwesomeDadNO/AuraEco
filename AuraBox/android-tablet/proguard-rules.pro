# Ktor and coroutines reach a few classes by reflection / ServiceLoader.
-dontwarn org.slf4j.**
-dontwarn java.lang.management.**
-keep class io.ktor.client.engine.okhttp.OkHttpEngineContainer { *; }
-keepnames class io.ktor.** { *; }
-keep class coil3.network.ktor3.internal.** { *; }
# Media3 creates the FFmpeg audio renderer by reflection (DefaultRenderersFactory, EXTENSION_RENDERER_MODE_ON).
-keep class androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer { <init>(...); }
-keep class androidx.media3.decoder.ffmpeg.FfmpegLibrary { *; }
-keepclasseswithmembernames class androidx.media3.decoder.ffmpeg.** { native <methods>; }
