pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "AuraBox"

// tv/             – the original Android TV launcher (AuraOS), unchanged apart from the folder name
// shared/         – Compose Multiplatform code shared by desktop, tablet and iPad
// desktop/        – Mac, Windows and Linux (Compose for Desktop, JVM)
// android-tablet/ – Android tablets and phones (touch)
// ipad/           – iPad (Kotlin/Native framework + Xcode project in ipad/iosApp)
include(":tv", ":shared", ":desktop", ":android-tablet", ":auraconnect-android")

// Clean AuraConnect KMP core (no.aura.connect:AuraConnect:1.0.0)
includeBuild("../AuraConnect")
if (providers.gradleProperty("aura.ios").orNull != "false") include(":ipad")
