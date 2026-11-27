import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Pure Kotlin Multiplatform (JVM + iOS) on purpose: no Android Gradle plugin, so apps on different AGP versions
// (AuraBox on AGP 9, AuraAmp on AGP 8) can both include this build. Android consumes the JVM variant.
plugins {
    kotlin("multiplatform") version "2.4.21"
}

group = "no.aura.connect"
version = "4.0.0"

val iosEnabled = providers.gradleProperty("aura.ios").orNull != "false"

kotlin {
    jvm {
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
        commonMain.dependencies {
            api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
        if (iosEnabled) {
            iosMain.dependencies {
                // TCP/UDP sockets and the same P-256 / AES-GCM crypto as the JVM's JCA (OpenSSL, built in).
                implementation("io.ktor:ktor-network:3.6.1")
                implementation("dev.whyoleg.cryptography:cryptography-core:0.6.0")
                implementation("dev.whyoleg.cryptography:cryptography-provider-openssl3-prebuilt:0.6.0")
            }
        }
    }
}
