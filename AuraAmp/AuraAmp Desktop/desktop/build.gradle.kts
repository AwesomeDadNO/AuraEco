import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    implementation(project(":shared"))
    implementation(compose.desktop.currentOs)
    implementation("uk.co.caprica:vlcj:4.12.1")
    testImplementation(kotlin("test"))
    testImplementation(compose.desktop.currentOs)
}

val packagingJdk = providers.gradleProperty("aura.packagingJdk").orNull
    ?: javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) }.get().metadata.installationPath.asFile.absolutePath

val onMac = System.getProperty("os.name").startsWith("Mac", ignoreCase = true)
val macArch = if (System.getProperty("os.arch") == "aarch64") "arm64" else "x64"
val macMediaLibrary = layout.buildDirectory.file("native/libauraamp-media-keys.dylib")
val compileMacMediaKeys = tasks.register<Exec>("compileMacMediaKeys") {
    onlyIf { onMac }
    val source = layout.projectDirectory.file("src/main/native/AuraMediaKeys.m")
    inputs.file(source)
    outputs.file(macMediaLibrary)
    doFirst { macMediaLibrary.get().asFile.parentFile.mkdirs() }
    commandLine(
        "xcrun", "clang", "-dynamiclib", "-fobjc-arc", "-mmacosx-version-min=11.0",
        "-framework", "Foundation", "-framework", "MediaPlayer", source.asFile.absolutePath,
        "-o", macMediaLibrary.get().asFile.absolutePath,
    )
}

val stagedAppResources = tasks.register<Sync>("stageAppResources") {
    val resourcesDir = layout.projectDirectory.dir("resources")
    val localLibVlc = layout.projectDirectory.dir("resources/macos-$macArch/libvlc").asFile
    val siblingLibVlc = rootProject.file("../../AuraBox/desktop/resources/macos-$macArch/libvlc")
    if (resourcesDir.asFile.isDirectory) {
        from(resourcesDir)
    }
    if (onMac) {
        dependsOn(compileMacMediaKeys)
        from(macMediaLibrary) { into("macos-$macArch") }
        if (!localLibVlc.isDirectory && siblingLibVlc.isDirectory) {
            from(siblingLibVlc) { into("macos-$macArch/libvlc") }
        }
    }
    into(layout.buildDirectory.dir("aura-app-resources"))
}

compose.desktop {
    application {
        mainClass = "no.aura.amp.desktop.MainKt"
        javaHome = packagingJdk

        nativeDistributions {
            targetFormats(TargetFormat.Dmg, TargetFormat.Msi, TargetFormat.Deb)
            packageName = "AuraAmp Desktop"
            appResourcesRootDir.set(layout.dir(stagedAppResources.map { it.destinationDir }))
            packageVersion = "1.0.0"
            description = "AuraAmp – Hi-Res Desktop & TV Music Player"
            vendor = "AuraSystems"
            modules("java.net.http", "java.prefs", "jdk.unsupported")

            macOS {
                bundleID = "no.aura.amp.desktop"
                dockName = "AuraAmp"
                iconFile.set(project.file("icons/AuraAmp.icns"))
            }
            windows {
                menuGroup = "AuraSystems"
                upgradeUuid = "A4B7C2D1-6E31-48F2-9D1C-8A5E7F0B2C19"
            }
            linux {
                packageName = "auraamp-desktop"
            }
        }
        buildTypes.release.proguard { isEnabled.set(false) }
    }
}

tasks.withType<JavaExec>().configureEach {
    if (name == "run") {
        dependsOn(stagedAppResources)
        if (onMac) {
            systemProperty(
                "compose.application.resources.dir",
                layout.buildDirectory.dir("aura-app-resources/macos-$macArch").get().asFile.absolutePath,
            )
        }
    }
}

// Off-screen visual verification task (renders Artist Showcase, RemotePlay, Search, Lyrics, Server PNGs).
tasks.register<JavaExec>("snapshot") {
    group = "verification"
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("no.aura.amp.desktop.SnapshotKt")
    args(layout.buildDirectory.dir("snapshots").get().asFile.absolutePath)
    javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) })
}

// Headless end-to-end check of the bundled libVLC audio engine (loads dylibs and plays a generated WAV).
tasks.register<JavaExec>("vlcSmoke") {
    group = "verification"
    dependsOn(stagedAppResources)
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("no.aura.amp.desktop.VlcSmokeKt")
    if (onMac) {
        systemProperty(
            "compose.application.resources.dir",
            layout.buildDirectory.dir("aura-app-resources/macos-$macArch").get().asFile.absolutePath,
        )
    }
    systemProperty("aura.vlcDebug", "1")
    javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) })
}
