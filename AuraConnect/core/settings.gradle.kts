// AuraConnect core: the one shared implementation of AuraConnect / AuraGuard / AuraPlay used by AuraBox
// (TV, desktop, Android tablet, iPad) and AuraAmp. Consumed with includeBuild("…/AuraConnect/core").
pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositories {
        mavenCentral()
    }
}

rootProject.name = "auraconnect-core"
