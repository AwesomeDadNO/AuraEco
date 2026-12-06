// Builds AuraBox's built-in Tailscale helper (desktop/packaging/tailscale/main.go) with Go, inside AuraCore's
// Go module (which already depends on tailscale.com). Applied by desktop, tv and android-tablet.
//   buildTailscaleHelperMac      → build/tailscale/aurabox-tailscale              (macOS arm64)
//   buildTailscaleHelperAndroid  → build/tailscale-jni/<abi>/libauraboxtailscale.so (arm64-v8a, armeabi-v7a)
// Without Go on the machine the tasks do nothing and the app is built without the helper.

val goBinary: String? = listOf("/opt/homebrew/bin/go", "/usr/local/go/bin/go", "/usr/local/bin/go")
    .firstOrNull { File(it).canExecute() }
    ?: System.getenv("PATH").orEmpty().split(File.pathSeparator).map { File(it, "go") }.firstOrNull { it.canExecute() }?.path
val goModule = rootProject.file("../AuraCompanion/AuraCore")
val helperSource = rootProject.file("desktop/packaging/tailscale/main.go")
val androidSupport = rootProject.file("desktop/packaging/tailscale/android_support.go")

fun Project.goBuild(name: String, output: File, env: Map<String, String>) = tasks.register<Exec>(name) {
    group = "build"
    description = "Builds the built-in Tailscale helper for ${env["GOOS"]}/${env["GOARCH"]}"
    onlyIf { goBinary != null && goModule.isDirectory }
    inputs.file(helperSource)
    if(env["GOOS"] in setOf("android","linux")) inputs.file(androidSupport)
    inputs.file(File(goModule, "go.sum"))
    outputs.file(output)
    workingDir = goModule
    environment(env + mapOf("CGO_ENABLED" to "0"))
    val sources=listOf(helperSource.absolutePath)+if(env["GOOS"] in setOf("android","linux")) listOf(androidSupport.absolutePath) else emptyList()
    commandLine(listOf(goBinary ?: "go", "build", "-mod=readonly", "-trimpath", "-ldflags=-s -w", "-o", output.absolutePath)+sources)
}

val jni = layout.buildDirectory.dir("tailscale-jni").get().asFile
val arm64 = goBuild("buildTailscaleHelperArm64", File(jni, "arm64-v8a/libauraboxtailscale.so"),
    mapOf("GOOS" to "android", "GOARCH" to "arm64"))
// android/arm needs the NDK for cgo linking; a static linux/arm binary runs on Android just the same.
val arm32 = goBuild("buildTailscaleHelperArm32", File(jni, "armeabi-v7a/libauraboxtailscale.so"),
    mapOf("GOOS" to "linux", "GOARCH" to "arm", "GOARM" to "7"))
tasks.register("buildTailscaleHelperAndroid") { dependsOn(arm64, arm32) }
goBuild("buildTailscaleHelperMac", layout.buildDirectory.file("tailscale/aurabox-tailscale").get().asFile,
    mapOf("GOOS" to "darwin", "GOARCH" to "arm64"))
