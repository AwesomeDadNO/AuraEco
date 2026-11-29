plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "no.aura.box.tablet"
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
    }
}

dependencies {
    implementation(project(":shared"))
    implementation("androidx.activity:activity-compose:1.13.0")
}
