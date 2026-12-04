plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "no.aura.connect.remote"
    compileSdk { version = release(37) }
    defaultConfig {
        applicationId = "no.aura.connect.remote"
        minSdk = 30
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"
    }
}

dependencies {
    implementation(project(":shared"))
    implementation("no.aura.connect:auraconnect-core:4.0.0")
    implementation("androidx.activity:activity-compose:1.13.0")
}
