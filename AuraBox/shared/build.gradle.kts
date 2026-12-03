import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("com.android.kotlin.multiplatform.library")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
}

val iosEnabled = providers.gradleProperty("aura.ios").orNull != "false"

// API keys come from the git-ignored local.properties (or the environment) and are
// written to a generated source file under build/, never into the source tree.
val keys: Map<String, String> = run {
    val local = Properties().apply {
        rootProject.file("local.properties").takeIf { it.isFile }?.inputStream()?.use { load(it) }
    }
    fun key(name: String, allowed: String): String {
        val value = (local.getProperty(name) ?: System.getenv(name).orEmpty()).trim().removeSurrounding("\"")
        require(value.all { it.isLetterOrDigit() || it in allowed }) { "Invalid $name format" }
        return value
    }
    mapOf(
        "AURA_SPORTS_URL" to key("AURA_SPORTS_URL", ":/._-").trimEnd('/').also {
            require(it.isEmpty() || it.startsWith("https://")) { "AURA_SPORTS_URL must use HTTPS" }
        },
        "TMDB_READ_TOKEN" to key("TMDB_READ_TOKEN", "._-"),
        "SPORTMONKS_API_KEY" to key("SPORTMONKS_API_KEY", "._-"),
        "OMDB_API_KEY" to key("OMDB_API_KEY", ""),
        "SIMKL_CLIENT_ID" to key("SIMKL_CLIENT_ID", "_-"),
        "SPOTIFY_CLIENT_ID" to key("SPOTIFY_CLIENT_ID", ""),
    )
}

val generateKeys by tasks.registering {
    val out = layout.buildDirectory.dir("generated/aura/kotlin")
    inputs.property("keys", keys.mapValues { it.value.hashCode() }) // re-run when a key changes, without the key in Gradle's cache
    outputs.dir(out)
    doLast {
        val file = out.get().file("no/aura/box/AuraKeys.kt").asFile
        file.parentFile.mkdirs()
        file.writeText(buildString {
            appendLine("package no.aura.box")
            appendLine("// Generated from local.properties by :shared:generateKeys. Do not commit.")
            appendLine("internal object AuraKeys {")
            keys.forEach { (k, v) -> appendLine("    const val $k = \"$v\"") }
            appendLine("}")
        })
    }
}

kotlin {
    android {
        namespace = "no.aura.box.shared"
        compileSdk = 37
        minSdk = 26
        androidResources { enable = true }
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    }
    jvm("desktop") {
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    }
    if (iosEnabled) {
        iosArm64()
        iosSimulatorArm64()
    }

    compilerOptions {
        optIn.add("kotlin.time.ExperimentalTime")
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }

    sourceSets {
        commonMain {
            kotlin.srcDir(generateKeys)
            kotlin.srcDir(rootProject.file("corelink/src"))
            dependencies {
                api("org.jetbrains.compose.runtime:runtime:1.12.2")
                api("org.jetbrains.compose.foundation:foundation:1.12.2")
                api("org.jetbrains.compose.ui:ui:1.12.2")
                api("org.jetbrains.compose.material3:material3:1.9.0")
                implementation("org.jetbrains.compose.material:material-icons-extended:1.7.3")
                implementation("org.jetbrains.compose.components:components-resources:1.12.2")
                implementation("io.coil-kt.coil3:coil-compose:3.6.3")
                implementation("io.coil-kt.coil3:coil-network-ktor3:3.6.3")
                implementation("io.ktor:ktor-client-core:3.6.1")
                api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
                // AuraConnect core (AuraCortex, AuraGuard, AuraPlay, no.aura.compat basics) — ../AuraConnect/core.
                api("no.aura.connect:auraconnect-core:4.0.0")
                implementation("org.jetbrains.kotlinx:kotlinx-datetime:0.8.0")
                implementation("org.jetbrains.kotlinx:atomicfu:0.33.0")
            }
        }
        // Android + desktop: the TV app's JVM code (AuraConnect/Coretex, AMC, AuraAmp, SIMKL, Spotify import, UltraMax).
        val jvmMain by creating {
            dependsOn(commonMain.get())
            dependencies { implementation("com.squareup.okhttp3:okhttp:5.5.1") }
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
        // Skia for this machine, so desktop tests can render composables off screen (ImageComposeScene).
        getByName("desktopTest").dependencies {
            implementation(compose.desktop.currentOs)
        }
        androidMain.get().dependsOn(jvmMain)
        androidMain.dependencies {
            // Media3 for music and video, with Jellyfin's FFmpeg audio decoders (DTS, TrueHD, AC3/E-AC3 …) as fallback when the
            // device has no decoder. Media3 is pinned to 1.9.0: the version the FFmpeg extension is built against.
            implementation("androidx.media3:media3-exoplayer:1.9.0")
            implementation("androidx.media3:media3-exoplayer-hls:1.9.0")
            implementation("androidx.media3:media3-exoplayer-dash:1.9.0")
            implementation("androidx.media3:media3-ui:1.9.0")
            implementation("org.jellyfin.media3:media3-ffmpeg-decoder:1.9.0+1")
            implementation("io.ktor:ktor-client-okhttp:3.6.1")
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
            implementation("androidx.activity:activity-compose:1.13.0")
        }
        val desktopMain by getting {
            dependsOn(jvmMain)
            dependencies {
                implementation("org.json:json:20250517") // part of Android itself; a library on desktop
                implementation("io.ktor:ktor-client-java:3.6.1")
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.11.0")
            }
        }
        // A hand-made jvmMain turns off Kotlin's default hierarchy, so iosMain is wired by hand too.
        if (iosEnabled) {
            val iosMain by creating {
                dependsOn(commonMain.get())
                dependencies {
                    implementation("io.ktor:ktor-client-darwin:3.6.1")
                    implementation("io.ktor:ktor-client-cio:3.6.1")
                    // AuraConnect on iPad: TCP/UDP sockets and the same P-256/AES-GCM crypto as the JVM's JCA (OpenSSL, built in).
                    implementation("io.ktor:ktor-network:3.6.1")
                    implementation("dev.whyoleg.cryptography:cryptography-core:0.6.0")
                    implementation("dev.whyoleg.cryptography:cryptography-provider-openssl3-prebuilt:0.6.0")
                }
            }
            getByName("iosArm64Main").dependsOn(iosMain)
            getByName("iosSimulatorArm64Main").dependsOn(iosMain)
        }
    }
}

compose.resources {
    publicResClass = false
    packageOfResClass = "no.aura.box.resources"
    generateResClass = always
}
