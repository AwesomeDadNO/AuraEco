# AuraOS keeps no classes for reflection beyond what the libraries declare.
# Media3, Compose and Coil ship their own consumer rules.
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Ktor’s optional JVM debugger check falls back when these classes are absent on Android.
-dontwarn java.lang.management.ManagementFactory
-dontwarn java.lang.management.RuntimeMXBean
