plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Built-in Tailscale helper, packaged as a native library so Android installs it executable.
apply(from = rootProject.file("gradle/tailscale-helper.gradle.kts"))
apply(from = rootProject.file("gradle/auraguard-helper.gradle.kts"))
tasks.matching { it.name.startsWith("merge") && it.name.endsWith("JniLibFolders") }.configureEach { dependsOn("buildTailscaleHelperAndroid") }

android {
    namespace = "no.aura.box.tablet"
    packaging { jniLibs { useLegacyPackaging = true } }
    sourceSets.getByName("main").jniLibs.srcDir(layout.buildDirectory.dir("tailscale-jni").get().asFile)
    sourceSets.getByName("main").jniLibs.srcDir(layout.buildDirectory.dir("auraguard-jni").get().asFile)
    compileSdk { version = release(37) }
    defaultConfig {
        applicationId = "no.aura.box.tablet"
        minSdk = 26
        targetSdk = 37
        versionCode = providers.gradleProperty("aura.buildNumber").get().toInt()
        versionName = "1.0.0"
        buildConfigField("boolean", "AURA_DEVELOPER", providers.gradleProperty("aura.developer").orNull ?: "false")
    }
    buildFeatures { buildConfig = true }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Signed with the debug key so it installs for testing; use a real key before distribution.
            signingConfig = signingConfigs.getByName("debug")
        }
        // Local test build installed side by side as no.aura.box.tablet.preview.
        create("preview") {
            initWith(getByName("release"))
            applicationIdSuffix = ".preview"
            isDebuggable = false
            // Faster local connection diagnosis; Android debugging stays off; transport security is unchanged.
            if (providers.gradleProperty("aura.connectionDiagnostics").orNull == "true") {
                isMinifyEnabled = false
                isShrinkResources = false
            }
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
        }
    }
}

dependencies {
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    implementation(project(":shared"))
    implementation("androidx.activity:activity-compose:1.13.0")
}
