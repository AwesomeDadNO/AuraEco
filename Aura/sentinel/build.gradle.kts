plugins {
    application
    kotlin("jvm") version "2.3.0"
}

group = "com.aurasystems.core"
version = "1.0.0"

repositories {
    mavenCentral()
}

dependencies {
    implementation("org.xerial:sqlite-jdbc:3.47.1.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
    testImplementation(kotlin("test"))
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
}

tasks.withType<JavaCompile> {
    options.release.set(22)
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_22)
    }
}

tasks.test {
    useJUnitPlatform()
}

application { mainClass.set("core.security.sentinel.JarvisMainKt") }

tasks.named<Sync>("installDist") {
    from("native") { into("native") }
}

val osName = System.getProperty("os.name").lowercase()
val nativeName = when {
    osName.contains("mac") -> "libsentinel_auraguard.dylib"
    osName.contains("win") -> "sentinel_auraguard.dll"
    else -> "libsentinel_auraguard.so"
}
val guardSource = layout.projectDirectory.dir("../../../AuraGuard")
val buildNative by tasks.registering(Exec::class) {
    workingDir(guardSource)
    inputs.files(fileTree(guardSource) { include("cmd/sentinel-ffi/*.go", "go.mod", "go.sum") })
    outputs.file(layout.projectDirectory.file("native/$nativeName"))
    environment("GOPROXY", "off")
    commandLine("go", "build", "-buildmode=c-shared", "-o", layout.projectDirectory.file("native/$nativeName").asFile.absolutePath, "./cmd/sentinel-ffi")
}
val runtimeDirectory = layout.buildDirectory.dir("jarvis-runtime")
// Android Studio's bundled JBR is already a runtime image without linkable jmods.
// Ship that complete runtime so Core never depends on a separately installed JDK.
val buildRuntime by tasks.registering(Sync::class) {
    from(System.getProperty("java.home")) { exclude("lib/src.zip", "jmods/**", "demo/**", "sample/**") }
    into(runtimeDirectory)
}
tasks.test { dependsOn(buildNative); jvmArgs("--enable-native-access=ALL-UNNAMED") }
tasks.named<Sync>("installDist") {
    dependsOn(buildNative, buildRuntime)
    from(runtimeDirectory) { into("runtime") }
}
