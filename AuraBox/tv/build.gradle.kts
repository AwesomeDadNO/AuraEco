import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

val local = Properties().apply {
    rootProject.file("local.properties").takeIf { it.isFile }?.inputStream()?.use { load(it) }
}
val tmdbToken = (local.getProperty("TMDB_READ_TOKEN") ?: System.getenv("TMDB_READ_TOKEN").orEmpty())
    .trim().removeSurrounding("\"")
require(tmdbToken.all { it.isLetterOrDigit() || it in "._-" }) { "Invalid TMDB read token format" }

val simklId = (local.getProperty("SIMKL_CLIENT_ID") ?: System.getenv("SIMKL_CLIENT_ID").orEmpty())
    .trim().removeSurrounding("\"")
require(simklId.all { it.isLetterOrDigit() || it in "_-" }) { "Invalid SIMKL client ID format" }

val omdbKey = (local.getProperty("OMDB_API_KEY") ?: System.getenv("OMDB_API_KEY").orEmpty()).trim()
require(omdbKey.all { it.isLetterOrDigit() }) { "Invalid OMDb API key format" }

val sportmonksKey = (local.getProperty("SPORTMONKS_API_KEY") ?: System.getenv("SPORTMONKS_API_KEY").orEmpty())
    .trim().removeSurrounding("\"")
require(sportmonksKey.all { it.isLetterOrDigit() || it in "._-" }) { "Invalid Sportmonks API key format" }

// The remaining TV launcher keeps its legacy adapters. Isolate their packages so the shared
// AuraBox runtime can coexist in the same APK while the launcher is migrated.
val legacyPackage = Regex("""no\.aura\.(cortex|os|corelink)\b""")
fun isolateLegacy(name: String, vararg sources: Any) = tasks.register<Sync>(name) {
    sources.forEach { from(it) }
    into(layout.buildDirectory.dir("generated/isolation/$name"))
    filter { line: String -> legacyPackage.replace(line) { match -> "no.aura.tvlegacy.${match.groupValues[1]}" } }
}
val tvSources = isolateLegacy("isolateTvRuntime", "src/main/java", rootProject.file("corelink/src"))
val tvTests = isolateLegacy("isolateTvTests", "src/test/java")

// Built-in Tailscale helper, packaged as a native library so Android installs it executable.
apply(from = rootProject.file("gradle/tailscale-helper.gradle.kts"))
apply(from = rootProject.file("gradle/auraguard-helper.gradle.kts"))
tasks.matching { it.name.startsWith("merge") && it.name.endsWith("JniLibFolders") }.configureEach { dependsOn("buildTailscaleHelperAndroid") }

android {
    packaging { jniLibs { useLegacyPackaging = true } }
    sourceSets.getByName("main").apply {
        jniLibs.srcDir(layout.buildDirectory.dir("tailscale-jni").get().asFile)
        jniLibs.srcDir(layout.buildDirectory.dir("auraguard-jni").get().asFile)
        java.setSrcDirs(emptyList<String>())
        kotlin.setSrcDirs(listOf(layout.buildDirectory.dir("generated/isolation/isolateTvRuntime")))
    }
    sourceSets.getByName("test").apply {
        java.setSrcDirs(emptyList<String>())
        kotlin.setSrcDirs(listOf(layout.buildDirectory.dir("generated/isolation/isolateTvTests")))
    }
    buildFeatures { buildConfig = true }
    buildTypes {
        debug {
            buildConfigField("String", "TMDB_READ_TOKEN", "\"$tmdbToken\"")
            buildConfigField("String", "SPORTMONKS_API_KEY", "\"$sportmonksKey\"")
        }
        release {
            buildConfigField("String", "TMDB_READ_TOKEN", "\"\"")
            buildConfigField("String", "SPORTMONKS_API_KEY", "\"\"")
        }
        // A release-speed build for testing on the TV: not debuggable (so ART
        // compiles the code instead of interpreting it), shrunk and optimised by
        // R8, signed with the debug key. It carries the local keys like debug, so
        // it is for this machine and TV only, not for distribution.
        create("preview") {
            initWith(getByName("release"))
            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
            buildConfigField("String", "TMDB_READ_TOKEN", "\"$tmdbToken\"")
            buildConfigField("String", "SPORTMONKS_API_KEY", "\"$sportmonksKey\"")
        }
    }
    namespace = "no.aura.launcher"
    compileSdk { version = release(37) }
    defaultConfig {
        buildConfigField("String", "SIMKL_CLIENT_ID", "\"$simklId\"")
        buildConfigField("String", "OMDB_API_KEY", "\"$omdbKey\"")
        applicationId = "no.aura.entertainment.preview"
        minSdk = 26
        targetSdk = 37
        versionCode = providers.gradleProperty("aura.buildNumber").get().toInt()
        versionName = "0.1"
    }
}

tasks.configureEach {
    if (name.startsWith("compile") && name.endsWith("Kotlin")) {
        dependsOn(tvSources)
        if (name.contains("UnitTest")) dependsOn(tvTests)
    }
}

dependencies {
    implementation(project(":shared"))
    implementation(platform("androidx.compose:compose-bom:2026.09.00"))
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui")
    implementation("io.coil-kt:coil-compose:2.7.0")
    testImplementation(kotlin("test-junit"))
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
}

dependencies {
    implementation("androidx.media3:media3-exoplayer:1.11.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.11.1")
    implementation("androidx.media3:media3-exoplayer-dash:1.11.1")
    implementation("androidx.media3:media3-ui:1.11.1")
}
