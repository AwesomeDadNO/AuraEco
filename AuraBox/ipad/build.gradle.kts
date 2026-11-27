plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
}

// The iPad app's Kotlin side: a static framework "AuraBoxIpad" that the Xcode project in
// iosApp/ links. Xcode builds it through `embedAndSignAppleFrameworkForXcode`.
kotlin {
    listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
        target.binaries.framework {
            baseName = "AuraBoxIpad"
            isStatic = true
        }
    }
    compilerOptions { optIn.add("kotlin.time.ExperimentalTime") }
    sourceSets {
        iosMain.dependencies {
            implementation(project(":shared"))
        }
    }
}
