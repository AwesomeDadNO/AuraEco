import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("multiplatform") version "2.4.21"
    kotlin("plugin.serialization") version "2.4.21"
    id("com.android.kotlin.multiplatform.library") version "9.4.1"
}

group = "no.aura.connect"
version = "1.0.0"

kotlin {
    applyDefaultHierarchyTemplate()

    jvm {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }

    android {
        namespace = "no.aura.connect"
        compileSdk = 37
        minSdk = 26
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }

    iosArm64()
    iosSimulatorArm64()

    compilerOptions {
        optIn.add("kotlin.time.ExperimentalTime")
        optIn.add("kotlin.io.encoding.ExperimentalEncodingApi")
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }

    sourceSets {
        commonMain.dependencies {
            api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
            api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
            implementation("io.ktor:ktor-client-core:3.6.1")
            implementation("io.ktor:ktor-client-websockets:3.6.1")
            implementation("dev.whyoleg.cryptography:cryptography-core:0.6.0")
        }

        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
        }

        val jvmCommonMain = create("jvmCommonMain") {
            dependsOn(commonMain.get())
            dependencies {
                implementation("io.ktor:ktor-client-cio:3.6.1")
                implementation("io.ktor:ktor-server-core:3.6.1")
                implementation("io.ktor:ktor-server-cio:3.6.1")
                implementation("io.ktor:ktor-server-websockets:3.6.1")
                implementation("dev.whyoleg.cryptography:cryptography-provider-jdk:0.6.0")
            }
        }

        jvmMain {
            dependsOn(jvmCommonMain)
        }

        androidMain {
            dependsOn(jvmCommonMain)
        }

        iosMain.dependencies {
            implementation("io.ktor:ktor-client-darwin:3.6.1")
            implementation("dev.whyoleg.cryptography:cryptography-provider-openssl3-prebuilt:0.6.0")
        }
    }
}
