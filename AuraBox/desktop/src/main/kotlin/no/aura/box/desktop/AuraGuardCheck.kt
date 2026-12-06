package no.aura.box.desktop

import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.util.concurrent.TimeUnit

internal const val auraGuardCheckFlag = "--auraguard-check"

/**
 * Runs the AuraCore loopback acceptance client before starting the desktop UI.
 * Both paths are provided explicitly by the developer running the test.
 */
internal fun runAuraGuardCheck(arguments: List<String>): Int {
    if (arguments.size !in 2..3) {
        System.err.println("Usage: AuraBox --auraguard-check <guard-smoke> <private-test-directory> [local-test-video]")
        return 2
    }
    val helper: Path
    val testDirectory: Path
    try {
        helper = Path.of(arguments[0]).toAbsolutePath()
        testDirectory = Path.of(arguments[1]).toAbsolutePath()
    } catch (_: InvalidPathException) {
        System.err.println("AuraGuard check received an invalid path.")
        return 2
    }
    if (!Files.isRegularFile(helper) || !Files.isExecutable(helper) || !Files.isDirectory(testDirectory)) {
        System.err.println("AuraGuard check requires a built test client and a private test directory.")
        return 2
    }
    if (arguments.size == 3) {
        return try {
            val video = Path.of(arguments[2]).toAbsolutePath()
            require(Files.isRegularFile(video)) { "AuraGuard check requires a local test video." }
            checkAuraGuardVideo(helper, testDirectory, video)
        } catch (failure: Exception) {
            System.err.println(failure.message ?: "AuraGuard video check failed.")
            1
        }
    }
    val child = try {
        ProcessBuilder(helper.toString(), testDirectory.toString()).inheritIO().start()
    } catch (_: IOException) {
        System.err.println("AuraGuard test client could not start.")
        return 1
    }
    return try {
        if (child.waitFor(30, TimeUnit.SECONDS)) child.exitValue() else {
            child.destroyForcibly()
            System.err.println("AuraGuard check timed out.")
            1
        }
    } catch (_: InterruptedException) {
        child.destroyForcibly()
        Thread.currentThread().interrupt()
        1
    }
}
