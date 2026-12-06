plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

apply(from = rootProject.file("gradle/auraguard-helper.gradle.kts"))

android {
    packaging { jniLibs { useLegacyPackaging = true } }
    sourceSets.getByName("main").jniLibs.srcDir(layout.buildDirectory.dir("auraguard-jni").get().asFile)
    namespace = "no.aura.connect.remote"
    compileSdk { version = release(37) }
    defaultConfig {
        applicationId = "no.aura.connect.remote"
        minSdk = 30
        targetSdk = 37
        versionCode = 4
        versionName = "1.0.3"
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("debug")
        }
        create("preview") {
            initWith(getByName("release"))
            isDebuggable = false
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
        }
    }
}

dependencies {
    implementation(project(":shared"))
    implementation("no.aura.connect:AuraConnect:1.0.0")
    implementation("androidx.activity:activity-compose:1.13.0")
    testImplementation(kotlin("test-junit"))
    testImplementation("junit:junit:4.13.2")
}
