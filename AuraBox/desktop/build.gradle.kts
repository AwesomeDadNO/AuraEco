import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
}

kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }

// Skiko (Compose's graphics engine) ships one native library per OS and CPU.
// The app itself only needs this machine's; the portable jars below bundle the others.
val skikoTargets = mapOf("windows-x64" to "desktop-jvm-windows-x64", "linux-x64" to "desktop-jvm-linux-x64")
val composeVersion = "1.12.2"

dependencies {
    implementation(project(":shared"))
    implementation(compose.desktop.currentOs)
    // In-app video: libVLC through vlcj (libVLC is bundled from desktop/libvlc/<os> or found on the system).
    implementation("uk.co.caprica:vlcj:4.12.1")
    implementation("org.jetbrains.compose.material:material-icons-extended:1.7.3")
    testImplementation(kotlin("test"))
}

// One version for the DMG, the Windows installer and the Linux package (packaging/).
val appVersion = "1.1.0"
val appBuildNumber = providers.gradleProperty("aura.buildNumber").get().toInt()

// The JDK used for packaging must contain jpackage (Android Studio's JBR does not).
val packagingJdk = providers.gradleProperty("aura.packagingJdk").orNull
    ?: javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) }.get().metadata.installationPath.asFile.absolutePath

// Built-in Tailscale helper (gradle/tailscale-helper.gradle.kts), built with Go when Go is installed.
// -Paura.tailscaleBinary=<file> uses a prebuilt helper instead.
apply(from = rootProject.file("gradle/tailscale-helper.gradle.kts"))
val localTailnetBinary = providers.gradleProperty("aura.tailscaleBinary")
val guardMacBinaries = layout.buildDirectory.dir("auraguard-macos")
val guardModuleDir = rootProject.file("../AuraGuard")
val buildGuardMacTransport = tasks.register<Exec>("buildAuraGuardMacTransport") {
    val binary = guardMacBinaries.map { it.file("auraguard-client") }
    inputs.files(fileTree(guardModuleDir) { include("**/*.go", "go.mod", "go.sum"); exclude("**/*_test.go") })
    outputs.file(binary)
    workingDir = guardModuleDir
    environment(mapOf("CGO_ENABLED" to "0", "GOOS" to "darwin", "GOARCH" to "arm64"))
    val go = listOf("/opt/homebrew/bin/go", "/usr/local/go/bin/go").firstOrNull { file(it).canExecute() } ?: "go"
    commandLine(go, "build", "-mod=readonly", "-trimpath", "-o", binary.get().asFile.path, "./cmd/auraguard-client")
}
val buildGuardMacKeys = tasks.register<Exec>("buildAuraGuardMacKeys") {
    val source = File(guardModuleDir, "platform/desktop/keychain.swift")
    val binary = guardMacBinaries.map { it.file("auraguard-keychain") }
    inputs.file(source)
    outputs.file(binary)
    doFirst { binary.get().asFile.parentFile.mkdirs() }
    commandLine("xcrun", "swiftc", "-target", "arm64-apple-macos13.0", source.path, "-o", binary.get().asFile.path)
}
val guardWindowsBinaries = layout.buildDirectory.dir("auraguard-windows")
val buildGuardWindows = listOf(
    Triple("WindowsTransport", "auraguard-client.exe", guardModuleDir),
    Triple("WindowsKeys", "auraguard-keychain.exe", projectDir),
).map { (taskSuffix, name, directory) ->
    tasks.register<Exec>("buildAuraGuard$taskSuffix") {
        val output = guardWindowsBinaries.map { it.file(name) }
        val source = File(guardModuleDir, "platform/desktop/keychain_windows.go")
        val transport = directory == guardModuleDir
        if (transport) inputs.files(fileTree(guardModuleDir) { include("**/*.go", "go.mod", "go.sum"); exclude("**/*_test.go") })
        else inputs.file(source)
        outputs.file(output)
        workingDir = directory
        environment(mapOf("CGO_ENABLED" to "0", "GOOS" to "windows", "GOARCH" to "amd64"))
        doFirst { output.get().asFile.parentFile.mkdirs() }
        val go = listOf("/opt/homebrew/bin/go", "/usr/local/go/bin/go").firstOrNull { file(it).canExecute() } ?: "go"
        commandLine(go, "build", "-trimpath", "-ldflags=-H=windowsgui", "-o", output.get().asFile.path,
            if (transport) "./cmd/auraguard-client" else source.path)
    }
}
val stagedAppResources = tasks.register<Sync>("stageAppResources") {
    from(layout.projectDirectory.dir("resources"))
    if (System.getProperty("os.name").startsWith("Mac", ignoreCase = true)) {
        dependsOn(buildGuardMacTransport, buildGuardMacKeys)
        from(guardMacBinaries) { into("macos-arm64") }
    }
    if (localTailnetBinary.isPresent) {
        from(localTailnetBinary.map { file(it) }) { into("macos-arm64"); rename { "aurabox-tailscale" } }
    } else {
        dependsOn("buildTailscaleHelperMac")
        from(layout.buildDirectory.file("tailscale/aurabox-tailscale")) { into("macos-arm64") }
    }
    if (System.getProperty("os.name").startsWith("Windows", ignoreCase = true)) {
        dependsOn(buildGuardWindows)
        from(guardWindowsBinaries) { into("windows-x64") }
    }
    into(layout.buildDirectory.dir("aura-app-resources"))
}

compose.desktop {
    application {
        mainClass = "no.aura.box.desktop.MainKt"
        javaHome = packagingJdk
        nativeDistributions {
            targetFormats(TargetFormat.Dmg, TargetFormat.Msi, TargetFormat.Exe, TargetFormat.Deb, TargetFormat.Rpm)
            packageName = "AuraBox"
            // resources/<os-arch>/libvlc is copied into the app (see resources/README.md): in-app playback without installing VLC.
            appResourcesRootDir.set(layout.dir(stagedAppResources.map { it.destinationDir }))
            packageVersion = appVersion
            description = "AuraBox – AuraOS for PC og Mac"
            vendor = "Aura"
            modules("java.net.http", "java.prefs", "jdk.unsupported")
            macOS { packageBuildVersion = appBuildNumber.toString(); bundleID = "no.aura.box.desktop"; dockName = "AuraBox"; iconFile.set(project.file("icons/AuraBox.icns")) }
            windows { menuGroup = "Aura"; upgradeUuid = "4F0A9A47-6C55-4D0B-9E0E-1B4A8E2B7C11"; iconFile.set(project.file("icons/AuraBox.ico")) }
            linux { packageName = "aurabox"; iconFile.set(project.file("icons/AuraBox.png")) }
        }
        buildTypes.release.proguard { isEnabled.set(false) }
    }
}

// Windows and Linux builds made on this Mac: one runnable jar per OS with its own Java runtime, as a portable
// zip/tar.gz and as installers (packaging/build-installers.sh: AuraBox-Setup.exe with NSIS, a .deb for Ubuntu/Debian).
skikoTargets.forEach { (os, artifact) ->
    val runtime = configurations.create("portable-$os") {
        extendsFrom(configurations.getByName("implementation"))
        isCanBeResolved = true
        isCanBeConsumed = false
        attributes {
            attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
            attribute(org.gradle.api.attributes.java.TargetJvmEnvironment.TARGET_JVM_ENVIRONMENT_ATTRIBUTE, objects.named(org.gradle.api.attributes.java.TargetJvmEnvironment.STANDARD_JVM))
            attribute(org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType.attribute, org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType.jvm)
        }
        // This Mac's own Skiko runtime is left out of the Windows/Linux jars.
        exclude(group = "org.jetbrains.skiko", module = "skiko-awt-runtime-macos-arm64")
        exclude(group = "org.jetbrains.skiko", module = "skiko-awt-runtime-macos-x64")
    }
    dependencies.add(runtime.name, "org.jetbrains.compose.desktop:$artifact:$composeVersion")
    val jar = tasks.register<Jar>("portableJar-$os") {
        group = "distribution"
        description = "Runnable AuraBox jar for $os"
        archiveBaseName.set("AuraBox-$os")
        archiveVersion.set("") // AuraBox-<os>.jar: the start scripts, the installer and the .deb point to it
        destinationDirectory.set(layout.buildDirectory.dir("portable"))
        duplicatesStrategy = DuplicatesStrategy.EXCLUDE
        manifest { attributes("Main-Class" to "no.aura.box.desktop.MainKt") }
        from(sourceSets.main.get().output)
        if (os == "windows-x64") {
            dependsOn(buildGuardWindows)
            from(guardWindowsBinaries) { into("auraguard/windows-x64") }
        }
        dependsOn(runtime)
        from({ runtime.filter { it.name.endsWith(".jar") }.map { zipTree(it) } }) {
            exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA", "META-INF/versions/9/module-info.class", "module-info.class")
        }
    }
    // Windows: a zip with Java (runtimes/windows-x64/runtime) and libVLC. Linux: a tar.gz with Java (libVLC from the system).
    val pack: AbstractArchiveTask.() -> Unit = {
        group = "distribution"
        description = "AuraBox for $os: jar, Java runtime and start script"
        destinationDirectory.set(layout.buildDirectory.dir("portable"))
        from(jar)
        from("scripts") { include(if (os.startsWith("windows")) "AuraBox.bat" else "AuraBox.sh"); filePermissions { unix("rwxr-xr-x") } }
        from("resources/$os/libvlc") { into("libvlc") }
        from("runtimes/$os/runtime") { into("runtime"); filePermissions { unix("rwxr-xr-x") } }
        into("AuraBox")
    }
    if (os.startsWith("windows")) tasks.register<Zip>("portableZip-$os") { archiveFileName.set("AuraBox-$os.zip"); pack() }
    else tasks.register<Tar>("portableZip-$os") { archiveFileName.set("AuraBox-$os.tar.gz"); compression = Compression.GZIP; pack() }
}
tasks.register("appVersion") { doLast { println(appVersion) } }
tasks.register("appBuildNumber") { doLast { println(appBuildNumber) } }
tasks.register("portableAll") {
    group = "distribution"
    dependsOn(skikoTargets.keys.map { "portableZip-$it" })
}

// Off-screen screenshots of the UI at desktop, tablet, iPad and phone sizes (see src/test/.../Snapshot.kt).
tasks.register<JavaExec>("snapshot") {
    group = "verification"
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("no.aura.box.desktop.SnapshotKt")
    args(layout.buildDirectory.dir("snapshots").get().asFile.absolutePath)
    javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) })
    maxHeapSize = "2g"
    providers.gradleProperty("aura.only").orNull?.let { systemProperty("aura.only", it) }
}

// Headless check that the bundled libVLC decodes video frames.
tasks.register<JavaExec>("vlcSmoke") {
    group = "verification"
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("no.aura.box.desktop.VlcSmokeKt")
    systemProperty("compose.application.resources.dir", project.file("resources/macos-arm64").absolutePath)
    systemProperty("aura.vlcDebug", "1")
    args(providers.gradleProperty("video").getOrElse(""))
    javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) })
}

tasks.register<JavaExec>("videoSnapshot") {
    group = "verification"
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("no.aura.box.desktop.VideoSnapshotKt")
    systemProperty("compose.application.resources.dir", project.file("resources/macos-arm64").absolutePath)
    args(providers.gradleProperty("video").getOrElse(""), layout.buildDirectory.file("snapshots/video.png").get().asFile.absolutePath)
    javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) })
}
