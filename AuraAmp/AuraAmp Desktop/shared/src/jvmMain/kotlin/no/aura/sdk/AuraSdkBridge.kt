package no.aura.sdk

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.util.Base64

/**
 * JNA bridge to native `libaura_sdk` (built by `cargo build -p aura-sdk --release`).
 * Intended for AuraAmp (Android / Desktop / TV) shared protocol & crypto.
 *
 * All native pointers returned by `aura_sdk_*` C-ABI functions are owned by the caller
 * and freed immediately in `finally` blocks via `aura_sdk_free_string(ptr)`.
 */
interface AuraSdkNative : Library {
    fun aura_sdk_version(): Int
    fun aura_sdk_generate_device_identity_json(): Pointer?
    fun aura_sdk_compute_spki_pin(spkiBase64: String): Pointer?
    fun aura_sdk_build_claim_request_json(
        baseUrl: String,
        code: String,
        deviceId: String,
        name: String,
        deviceType: String?,
        publicKeySpkiBase64: String?,
    ): Pointer?
    fun aura_sdk_parse_sse_frame_json(rawBlock: String): Pointer?
    fun aura_sdk_free_string(ptr: Pointer?)
}

data class SdkDeviceIdentity(
    val pkcs8Base64: String,
    val publicKeySpkiBase64: String,
    val spkiPin: String,
)

data class SdkHttpRequestDescriptor(
    val method: String,
    val url: String,
    val headers: Map<String, String>,
    val bodyJson: String?,
)

data class SdkSseEvent(
    val id: String?,
    val event: String,
    val data: String,
)

object AuraSdkBridge {
    const val SDK_PROTOCOL_VERSION: Int = 1

    @Volatile
    private var resolvedNative: AuraSdkNative? = null

    @Volatile
    private var nativeAttempted: Boolean = false

    private val loadLock = Any()

    private fun nativeLibFileName(): String {
        val os = System.getProperty("os.name").orEmpty().lowercase()
        return when {
            os.startsWith("mac") -> "libaura_sdk.dylib"
            os.startsWith("win") -> "aura_sdk.dll"
            else -> "libaura_sdk.so"
        }
    }

    private fun candidateLibraryPaths(): List<File> {
        val fileName = nativeLibFileName()
        val dirs = listOfNotNull(
            System.getProperty("aura.sdk.lib.dir")?.takeIf { it.isNotBlank() }?.let(::File),
            System.getProperty("compose.application.resources.dir")?.takeIf { it.isNotBlank() }?.let(::File),
            File("../AuraServer/target/release"),
            File("../../AuraServer/target/release"),
            File("../../../AuraServer/target/release"),
        )
        return dirs.map { File(it, fileName) }.filter { it.isFile }
    }

    fun nativeInstance(): AuraSdkNative? {
        if (nativeAttempted) return resolvedNative
        synchronized(loadLock) {
            if (nativeAttempted) return resolvedNative
            val loaded = candidateLibraryPaths().firstNotNullOfOrNull { file ->
                runCatching { Native.load(file.absolutePath, AuraSdkNative::class.java) }.getOrNull()
            } ?: runCatching { Native.load("aura_sdk", AuraSdkNative::class.java) }.getOrNull()
            resolvedNative = loaded
            nativeAttempted = true
            return loaded
        }
    }

    /** True when the compiled Rust `libaura_sdk` C-ABI library is loaded in the current process. */
    val isNativeLoaded: Boolean
        get() = nativeInstance() != null

    private fun takeAndFree(native: AuraSdkNative, ptr: Pointer?): String {
        if (ptr == null) return ""
        return try {
            ptr.getString(0, "UTF-8")
        } finally {
            native.aura_sdk_free_string(ptr)
        }
    }

    fun protocolVersion(): Int {
        val native = nativeInstance()
        return native?.aura_sdk_version() ?: SDK_PROTOCOL_VERSION
    }

    fun computeSpkiPin(spkiDer: ByteArray): String {
        if (spkiDer.isEmpty()) return ""
        val spkiBase64 = Base64.getEncoder().encodeToString(spkiDer)
        return computeSpkiPin(spkiBase64)
    }

    fun computeSpkiPin(spkiBase64: String): String {
        val trimmed = spkiBase64.trim()
        if (trimmed.isEmpty()) return ""
        val native = nativeInstance()
        if (native != null) {
            val res = takeAndFree(native, native.aura_sdk_compute_spki_pin(trimmed))
            if (res.isNotEmpty()) return res
        }
        // Development fallback (identical SHA-256 over decoded SPKI DER; fails closed on invalid Base64)
        val der = runCatching { Base64.getDecoder().decode(trimmed) }.getOrNull() ?: return ""
        if (der.isEmpty()) return ""
        val hash = MessageDigest.getInstance("SHA-256").digest(der)
        return Base64.getEncoder().encodeToString(hash)
    }

    fun generateDeviceIdentityJson(): String {
        val native = nativeInstance()
        if (native != null) {
            return takeAndFree(native, native.aura_sdk_generate_device_identity_json())
        }
        return runCatching {
            val kpg = KeyPairGenerator.getInstance("EC")
            kpg.initialize(ECGenParameterSpec("secp256r1"), SecureRandom())
            val kp = kpg.generateKeyPair()
            val pkcs8B64 = Base64.getEncoder().encodeToString(kp.private.encoded)
            val spkiDer = kp.public.encoded
            val spkiB64 = Base64.getEncoder().encodeToString(spkiDer)
            val pin = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(spkiDer))
            JSONObject()
                .put("pkcs8_base64", pkcs8B64)
                .put("public_key_spki_base64", spkiB64)
                .put("spki_pin", pin)
                .toString()
        }.getOrElse { e ->
            JSONObject().put("error", e.message ?: "keygen_failed").toString()
        }
    }

    fun generateDeviceIdentity(): Result<SdkDeviceIdentity> = runCatching {
        val raw = generateDeviceIdentityJson()
        val obj = JSONObject(raw)
        if (obj.has("error")) throw IllegalStateException(obj.optString("error"))
        val pkcs8 = obj.optString("pkcs8_base64")
        val spki = obj.optString("public_key_spki_base64")
        val pin = obj.optString("spki_pin")
        require(pkcs8.isNotBlank() && spki.isNotBlank() && pin.length == 44) { "Invalid device identity bundle" }
        SdkDeviceIdentity(pkcs8, spki, pin)
    }

    fun buildClaimRequestJson(
        baseUrl: String,
        code: String,
        deviceId: String,
        name: String,
        deviceType: String = "DESKTOP",
        publicKeySpkiBase64: String? = null,
    ): String {
        val native = nativeInstance()
        if (native != null) {
            return takeAndFree(
                native,
                native.aura_sdk_build_claim_request_json(
                    baseUrl,
                    code,
                    deviceId,
                    name,
                    deviceType,
                    publicKeySpkiBase64 ?: "",
                ),
            )
        }
        val trimmedBase = baseUrl.trim().trimEnd('/')
        val uri = runCatching { URI(trimmedBase) }.getOrNull()
        if (uri == null || (uri.scheme != "http" && uri.scheme != "https") || uri.host.isNullOrBlank()) {
            return """{"error":"invalid_base_url"}"""
        }
        val reqBody = JSONObject().apply {
            put("code", code)
            put("application", "aura-sdk")
            put("device_id", deviceId)
            put("name", name)
            put("type", deviceType)
            put("public_key_base64", if (publicKeySpkiBase64.isNullOrBlank()) JSONObject.NULL else publicKeySpkiBase64)
            put("capabilities", JSONArray(listOf("stream", "remote", "sync", "smarthub")))
        }
        val headers = JSONObject()
            .put("Accept", "application/json")
            .put("Content-Type", "application/json")
        return JSONObject()
            .put("method", "POST")
            .put("url", "$trimmedBase/api/v1/link/claim")
            .put("headers", headers)
            .put("body_json", reqBody.toString())
            .toString()
    }

    fun buildClaimRequest(
        baseUrl: String,
        code: String,
        deviceId: String,
        name: String,
        deviceType: String = "DESKTOP",
        publicKeySpkiBase64: String? = null,
    ): Result<SdkHttpRequestDescriptor> = runCatching {
        val raw = buildClaimRequestJson(baseUrl, code, deviceId, name, deviceType, publicKeySpkiBase64)
        val obj = JSONObject(raw)
        if (obj.has("error")) throw IllegalArgumentException(obj.optString("error"))
        val headersObj = obj.optJSONObject("headers") ?: JSONObject()
        val headers = headersObj.keys().asSequence().associateWith { k -> headersObj.optString(k) }
        SdkHttpRequestDescriptor(
            method = obj.optString("method", "POST"),
            url = obj.optString("url"),
            headers = headers,
            bodyJson = if (obj.isNull("body_json")) null else obj.optString("body_json"),
        )
    }

    fun parseSseFrameJson(rawBlock: String): String {
        val native = nativeInstance()
        if (native != null) {
            return takeAndFree(native, native.aura_sdk_parse_sse_frame_json(rawBlock))
        }
        val parsed = parseSseFrameFallback(rawBlock) ?: return "{}"
        return JSONObject().apply {
            put("id", parsed.id ?: JSONObject.NULL)
            put("event", parsed.event)
            put("data", parsed.data)
        }.toString()
    }

    fun parseSseFrame(rawBlock: String): SdkSseEvent? {
        val raw = parseSseFrameJson(rawBlock)
        if (raw.isBlank() || raw == "{}") return null
        return runCatching {
            val obj = JSONObject(raw)
            val data = obj.optString("data", "")
            if (!obj.has("data") || data.isEmpty()) return null
            val id = if (obj.isNull("id")) null else obj.optString("id").takeIf { it.isNotEmpty() }
            val event = obj.optString("event", "message").ifBlank { "message" }
            SdkSseEvent(id = id, event = event, data = data)
        }.getOrNull()
    }

    private fun parseSseFrameFallback(rawBlock: String): SdkSseEvent? {
        var id: String? = null
        var event = "message"
        val dataLines = mutableListOf<String>()
        for (line in rawBlock.lines()) {
            val trimmed = line.trimEnd('\r')
            if (trimmed.isEmpty() || trimmed.startsWith(':')) continue
            when {
                trimmed.startsWith("id:") -> id = trimmed.removePrefix("id:").trim()
                trimmed.startsWith("event:") -> event = trimmed.removePrefix("event:").trim()
                trimmed.startsWith("data:") -> dataLines.add(trimmed.removePrefix("data:").trimStart())
            }
        }
        if (dataLines.isEmpty()) return null
        return SdkSseEvent(id = id, event = event, data = dataLines.joinToString("\n"))
    }
}
