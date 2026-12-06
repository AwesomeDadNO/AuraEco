package core.security.sentinel

import java.io.Closeable
import java.io.File
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout
import java.lang.invoke.MethodHandle
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

enum class DeviceTrustState { TRUSTED, REKEYING, QUARANTINED }

data class AuraDeviceCert(
    val deviceId: String,
    val appType: String,
    val publicKeyBytes: ByteArray,
    val signature: ByteArray,
    val issuedAtMs: Long = System.currentTimeMillis()
)

data class SessionKeyMaterial(
    val sessionKey: SecretKey,
    val epoch: Long,
    val algorithm: String = "AES-256-GCM/local-state",
    val rotatedAtMs: Long = System.currentTimeMillis()
)

private object AuraGuardNative {
    private val linker = Linker.nativeLinker()
    private val arena = Arena.ofAuto()
    private val lookup: SymbolLookup by lazy {
        val os = System.getProperty("os.name").lowercase()
        val libName = when {
            os.contains("mac") -> "libsentinel_auraguard.dylib"
            os.contains("win") -> "sentinel_auraguard.dll"
            else -> "libsentinel_auraguard.so"
        }
        val path = File("native/$libName").absolutePath
        SymbolLookup.libraryLookup(path, arena)
    }

    val hybridRekey: MethodHandle by lazy {
        linker.downcallHandle(
            lookup.find("sentinel_hybrid_rekey").orElseThrow(),
            FunctionDescriptor.of(
                ValueLayout.JAVA_INT,
                ValueLayout.ADDRESS,
                ValueLayout.ADDRESS,
                ValueLayout.JAVA_LONG,
                ValueLayout.ADDRESS
            )
        )
    }

    const val SIGNATURE_SIZE = 3373

    val hybridSign: MethodHandle by lazy {
        linker.downcallHandle(
            lookup.find("sentinel_hybrid_sign_v2").orElseThrow(),
            FunctionDescriptor.of(
                ValueLayout.JAVA_INT,
                ValueLayout.ADDRESS,
                ValueLayout.JAVA_INT,
                ValueLayout.ADDRESS,
                ValueLayout.JAVA_INT
            )
        )
    }

    val hybridVerify: MethodHandle by lazy {
        linker.downcallHandle(
            lookup.find("sentinel_hybrid_verify_v2").orElseThrow(),
            FunctionDescriptor.of(
                ValueLayout.JAVA_INT,
                ValueLayout.ADDRESS,
                ValueLayout.JAVA_INT,
                ValueLayout.ADDRESS,
                ValueLayout.JAVA_INT
            )
        )
    }

    val revokeDevice: MethodHandle by lazy {
        linker.downcallHandle(
            lookup.find("sentinel_revoke_device").orElseThrow(),
            FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS)
        )
    }
}

class AuraGuardBridge {
    private val rng = SecureRandom()
    private val caKeyPair: KeyPair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
    private val devices = ConcurrentHashMap<String, AuraDeviceCert>()
    private val sessions = ConcurrentHashMap<String, SessionKeyMaterial>()
    private val quarantined = ConcurrentHashMap<String, String>()
    private val activeTransports = ConcurrentHashMap<String, CopyOnWriteArrayList<Closeable>>()

    fun attestDevice(deviceId: String, appType: String, devicePublicKey: PublicKey): AuraDeviceCert =
        registerDevice(deviceId, appType, devicePublicKey)

    fun registerDevice(deviceId: String, appType: String, devicePublicKey: PublicKey): AuraDeviceCert {
        val sig = Signature.getInstance("Ed25519").apply {
            initSign(caKeyPair.private)
            update("$deviceId:$appType".toByteArray())
            update(devicePublicKey.encoded)
        }.sign()
        val cert = AuraDeviceCert(deviceId, appType, devicePublicKey.encoded, sig)
        devices[deviceId] = cert
        quarantined.remove(deviceId)
        rotateSessionKey(deviceId, reason = "initial-attestation")
        return cert
    }

    fun registerTransport(deviceId: String, transport: Closeable) {
        check(!isQuarantined(deviceId)) { "Cannot attach transport for quarantined device $deviceId" }
        activeTransports.computeIfAbsent(deviceId) { CopyOnWriteArrayList() }.add(transport)
    }

    fun verifyCertificate(cert: AuraDeviceCert): Boolean {
        if (quarantined.containsKey(cert.deviceId)) return false
        return runCatching {
            Signature.getInstance("Ed25519").apply {
                initVerify(caKeyPair.public)
                update("${cert.deviceId}:${cert.appType}".toByteArray())
                update(cert.publicKeyBytes)
            }.verify(cert.signature)
        }.getOrDefault(false)
    }

    fun rotateSessionKey(deviceId: String, reason: String = "scheduled"): SessionKeyMaterial {
        check(!quarantined.containsKey(deviceId)) { "Device $deviceId is quarantined" }
        val nextEpoch = (sessions[deviceId]?.epoch ?: 0L) + 1L
        val derived = Arena.ofConfined().use { arena ->
            val devSeg = arena.allocateFrom(deviceId)
            val reasonSeg = arena.allocateFrom(reason)
            val outKey = arena.allocate(32L)
            val rc = AuraGuardNative.hybridRekey.invokeExact(devSeg, reasonSeg, nextEpoch, outKey) as Int
            check(rc == 0) { "AuraGuard hybrid rekey failed with code $rc" }
            outKey.toArray(ValueLayout.JAVA_BYTE)
        }
        val material = SessionKeyMaterial(
            sessionKey = SecretKeySpec(derived, "AES"),
            epoch = nextEpoch
        )
        sessions[deviceId] = material
        return material
    }

    fun revokeAndIsolate(deviceId: String, reason: String) {
        quarantined[deviceId] = reason
        sessions.remove(deviceId)
        devices.remove(deviceId)
        activeTransports.remove(deviceId)?.forEach { transport ->
            runCatching { transport.close() }
        }
        Arena.ofConfined().use { arena ->
            val devSeg = arena.allocateFrom(deviceId)
            AuraGuardNative.revokeDevice.invokeExact(devSeg) as Int
        }
    }

    fun isQuarantined(deviceId: String): Boolean = quarantined.containsKey(deviceId)
    fun hasActiveSession(deviceId: String): Boolean = sessions.containsKey(deviceId) && !isQuarantined(deviceId)
    fun trustState(deviceId: String): DeviceTrustState =
        if (isQuarantined(deviceId)) DeviceTrustState.QUARANTINED else DeviceTrustState.TRUSTED

    fun currentEpoch(deviceId: String): Long = sessions[deviceId]?.epoch ?: 0L
    fun trustedDeviceIds(): Set<String> = devices.keys.filterNot { isQuarantined(it) }.toSet()
    fun quarantinedDevices(): Map<String, String> = quarantined.toMap()

    fun signLocalPayload(payload: ByteArray): ByteArray {
        return Arena.ofConfined().use { arena ->
            val payloadSeg = arena.allocateFrom(ValueLayout.JAVA_BYTE, *payload)
            val outSig = arena.allocate(AuraGuardNative.SIGNATURE_SIZE.toLong())
            val len = AuraGuardNative.hybridSign.invokeExact(payloadSeg, payload.size, outSig, AuraGuardNative.SIGNATURE_SIZE) as Int
            check(len == AuraGuardNative.SIGNATURE_SIZE) { "AuraGuard hybrid sign failed with code $len" }
            outSig.toArray(ValueLayout.JAVA_BYTE)
        }
    }

    fun verifyLocalPayload(payload: ByteArray, signature: ByteArray): Boolean {
        if (signature.size != AuraGuardNative.SIGNATURE_SIZE) return false
        return Arena.ofConfined().use { arena ->
            val payloadSeg = arena.allocateFrom(ValueLayout.JAVA_BYTE, *payload)
            val sigSeg = arena.allocateFrom(ValueLayout.JAVA_BYTE, *signature)
            val ok = AuraGuardNative.hybridVerify.invokeExact(payloadSeg, payload.size, sigSeg, signature.size) as Int
            ok == 1
        }
    }

    fun sealLocalData(key: SecretKey, plaintext: ByteArray): ByteArray {
        val iv = ByteArray(12).also { rng.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        return iv + cipher.doFinal(plaintext)
    }

    fun openLocalData(key: SecretKey, sealed: ByteArray): ByteArray {
        require(sealed.size > 12) { "Invalid sealed payload" }
        val iv = sealed.copyOfRange(0, 12)
        val ciphertext = sealed.copyOfRange(12, sealed.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
        return cipher.doFinal(ciphertext)
    }
}
