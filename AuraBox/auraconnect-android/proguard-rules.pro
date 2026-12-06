# Proguard rules for auraconnect-android
-dontwarn org.slf4j.**
-dontwarn java.lang.management.**
-keep class io.ktor.client.engine.okhttp.OkHttpEngineContainer { *; }
-keepnames class io.ktor.** { *; }
-keep class coil3.network.ktor3.internal.** { *; }
-keep class no.aura.connect.** { *; }
-keep class no.aura.box.** { *; }
