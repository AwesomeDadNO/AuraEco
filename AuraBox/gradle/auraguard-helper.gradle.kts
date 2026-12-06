val guardModule = listOf(rootProject.file("../AuraGuard"), rootProject.file("../../AuraGuard"), rootProject.file("../../../AuraGuard"))
    .first { File(it, "go.mod").isFile }
val guardGo = listOf("/opt/homebrew/bin/go", "/usr/local/go/bin/go", "/usr/local/bin/go")
    .firstOrNull { File(it).canExecute() }
    ?: System.getenv("PATH").orEmpty().split(File.pathSeparator)
        .map { File(it, if (System.getProperty("os.name").startsWith("Windows")) "go.exe" else "go") }
        .firstOrNull { it.canExecute() }?.path

val variants = mapOf(
    "arm64-v8a" to mapOf("GOOS" to "android", "GOARCH" to "arm64"),
    "armeabi-v7a" to mapOf("GOOS" to "linux", "GOARCH" to "arm", "GOARM" to "7"),
)
val guardBinaries = variants.entries.map { (abi, settings) ->
    tasks.register<Exec>("buildAuraGuardHelper$abi") {
        group = "build"
        val binary = layout.buildDirectory.file("auraguard-jni/$abi/libauraguard_client.so")
        inputs.files(fileTree(guardModule) {
            include("**/*.go", "go.mod", "go.sum")
            exclude("**/*_test.go")
        })
        outputs.file(binary)
        workingDir = guardModule
        environment(settings + ("CGO_ENABLED" to "0"))
        commandLine(guardGo ?: "go", "build", "-mod=readonly", "-trimpath", "-ldflags=-s -w",
            "-o", binary.get().asFile.absolutePath, "./cmd/auraguard-client")
    }
}
tasks.matching { it.name.startsWith("merge") && it.name.endsWith("JniLibFolders") }.configureEach {
    dependsOn(guardBinaries)
}
