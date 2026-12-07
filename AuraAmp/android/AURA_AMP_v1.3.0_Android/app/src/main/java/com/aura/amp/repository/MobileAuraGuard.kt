package com.aura.amp.repository

import android.content.Context
import com.aura.amp.data.UserPreferences
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import no.aura.connect.guard.AndroidAuraGuardKey
import no.aura.connect.guard.AuraGuardEndpoint
import no.aura.connect.guard.AuraGuardProcess
import no.aura.connect.guard.AuraGuardRenewal
import no.aura.connect.guard.relayAuraGuardMedia
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.util.concurrent.Semaphore

internal object MobileAuraGuard {
    private val slots = Semaphore(12)
    private val renewal = AuraGuardRenewal()
    private fun preferences(context: Context) = context.getSharedPreferences("auraguard_certificates", Context.MODE_PRIVATE)
    private fun key(context: Context) = "v1/${UserPreferences.getAmcServerId(context)}/${UserPreferences.getAuraCorePin(context)}"

    @Volatile private var tailnet: no.aura.connect.tailnet.AppTailnet? = null

    fun tailnetRoute(url: java.net.URL): java.net.URL? = tailnet?.api(url)

    @Synchronized
    fun tailnet(context: Context): no.aura.connect.tailnet.AppTailnet {
        tailnet?.let { return it }
        val app = context.applicationContext
        val prefs = app.getSharedPreferences("auraamp-tailnet", Context.MODE_PRIVATE)
        return no.aura.connect.tailnet.AppTailnet(
            { File(app.applicationInfo.nativeLibraryDir, "libauraamptailscale.so").takeIf(File::canExecute) },
            File(app.filesDir, "tailnet"),
            { prefs.getString(it, null) },
            { name, value -> prefs.edit().putString(name, value).apply() },
            {
                val manager = app.getSystemService(android.net.ConnectivityManager::class.java)
                manager.getLinkProperties(manager.activeNetwork)?.dnsServers.orEmpty().mapNotNull { it.hostAddress?.substringBefore('%') }
            },
        ).also {
            tailnet = it
            observeNetworks(app, it)
        }
    }

    private fun observeNetworks(context: Context, node: no.aura.connect.tailnet.AppTailnet) {
        val manager = context.getSystemService(android.net.ConnectivityManager::class.java)
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO + kotlinx.coroutines.SupervisorJob())
        val networks = mutableSetOf<android.net.Network>()
        var retry: kotlinx.coroutines.Job? = null
        val callback = object : android.net.ConnectivityManager.NetworkCallback() {
            private fun change(network: android.net.Network, available: Boolean) = synchronized(networks) {
                val changed = if (available) networks.add(network) else networks.remove(network)
                if (changed) {
                    retry?.cancel()
                    if (networks.isNotEmpty()) retry = scope.launch {
                        kotlinx.coroutines.delay(1_500)
                        node.networkChanged()
                    }
                }
            }
            override fun onAvailable(network: android.net.Network) { change(network, true) }
            override fun onLost(network: android.net.Network) { change(network, false) }
        }
        val request = android.net.NetworkRequest.Builder()
            .addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build()
        manager.registerNetworkCallback(request, callback)
    }

    suspend fun refreshTailnet(context: Context, manual: Boolean = false) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val base = UserPreferences.getAmcServerUrl(context).trimEnd('/')
        val token = UserPreferences.getAmcAccessToken(context)
        val node = tailnet(context)
        if (token.isBlank()) { node.pause(); return@withContext }
        suspend fun response(path: String, method: String): no.aura.connect.tailnet.AppTailnet.Reply? {
            val result = if (active(context)) request(context, base, token, method, path) else runCatching {
                val conn = AuraCoreTls.openProtected(java.net.URL(base + path))
                try {
                    conn.requestMethod = method
                    conn.connectTimeout = 5_000
                    conn.readTimeout = 8_000
                    conn.setRequestProperty("Authorization", "Bearer $token")
                    val code = conn.responseCode
                    val input = if (code in 200..299) conn.inputStream else conn.errorStream
                    code to input?.bufferedReader()?.use { it.readText() }.orEmpty()
                } finally { conn.disconnect() }
            }.getOrNull()
            return result?.let { no.aura.connect.tailnet.AppTailnet.Reply(it.first, it.second) }
        }
        node.refresh(UserPreferences.getAmcServerId(context), base,
            security = { response("/api/v1/link/auraguard", "GET")?.takeIf { it.code in 200..299 }?.payload() },
            join = { response("/api/v1/tailnet/join", "POST") },
            manual = manual)
    }

    private fun endpoint(context: Context) = AuraGuardEndpoint(
        AuraGuardProcess(File(context.applicationInfo.nativeLibraryDir, "libauraguard_client.so")),
        { pin -> AndroidAuraGuardKey.open(context, pin).publicKeySpki() },
        { pin, digest -> AndroidAuraGuardKey.open(context, pin).signSha256Digest(digest) },
        dialRoute = tailnet(context)::dial,
    )

    fun available(context: Context) = UserPreferences.getAuraCorePin(context).isNotBlank()
    fun wanted(context: Context) = preferences(context).getBoolean("enabled", true)
    fun active(context: Context) = wanted(context) && preferences(context).contains(key(context))

    suspend fun setWanted(context: Context, enabled: Boolean): Boolean {
        val saved = enrollment.withLock {
            if (preferences(context).contains(key(context)) && wanted(context) != enabled) {
                val base = UserPreferences.getAmcServerUrl(context).trimEnd('/')
                val token = UserPreferences.getAmcAccessToken(context)
                val status = request(context, base, token, "PUT", "/api/v1/link/auraguard",
                    body = JSONObject().put("enabled", enabled).toString())?.first
                if (status !in 200..299) return@withLock false
            }
            preferences(context).edit().putBoolean("enabled", enabled).commit()
        }
        if (saved && enabled) ensureEnrolled(context)
        return saved
    }

    private val enrollment = kotlinx.coroutines.sync.Mutex()

    suspend fun ensureEnrolled(context: Context): Boolean = enrollment.withLock {
        if (active(context)) return@withLock true
        if (!wanted(context) || !available(context)) return@withLock false
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val base = UserPreferences.getAmcServerUrl(context).trimEnd('/')
            val token = UserPreferences.getAmcAccessToken(context)
            if (token.isBlank()) return@withContext false
            fun request(path: String, post: Boolean = false): JSONObject? = runCatching {
                val url = java.net.URL(base + path)
                val conn = AuraCoreTls.openProtected(url)
                try {
                    conn.connectTimeout = 5_000
                    conn.readTimeout = 8_000
                    conn.setRequestProperty("Authorization", "Bearer $token")
                    if (post) {
                        conn.requestMethod = "POST"
                        conn.setRequestProperty("Content-Type", "application/json")
                        conn.doOutput = true
                        conn.outputStream.use { it.write("{}".toByteArray()) }
                    }
                    if (conn.responseCode !in 200..299) return@runCatching null
                    JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                } finally {
                    conn.disconnect()
                }
            }.getOrNull()
            val status = request("/api/v1/link/auraguard") ?: return@withContext false
            if (!status.optBoolean("guard_available") || !status.optBoolean("guard_enabled")) return@withContext false
            val offer = request("/api/v1/link/auraguard/enroll", post = true) ?: return@withContext false
            if (token != UserPreferences.getAmcAccessToken(context) || base != UserPreferences.getAmcServerUrl(context).trimEnd('/')) {
                return@withContext false
            }
            activate(context, offer.toString())
        }
    }

    suspend fun activate(context: Context, offer: String): Boolean {
        if (!available(context) || offer.length > 12_000) return false
        val base = UserPreferences.getAmcServerUrl(context)
        val token = UserPreferences.getAmcAccessToken(context)
        val slot = key(context)
        val data = runCatching { objectMap(JSONObject(offer)) }.getOrNull() ?: return false
        tailnet(context).prepareGuard(base, setOfNotNull(AuraGuardEndpoint.port(data["port"]), AuraGuardEndpoint.port(data["device_port"])))
        val identity = endpoint(context).enroll(base, token, data) ?: return false
        if (key(context) != slot || UserPreferences.getAmcAccessToken(context) != token) return false
        return preferences(context).edit().putString(slot, JSONObject(identity).toString()).commit()
    }

    fun forget(context: Context) {
        preferences(context).edit().remove(key(context)).apply()
    }

    private fun identity(context: Context): Map<String, Any?>? =
        preferences(context).getString(key(context), null)?.let { runCatching { objectMap(JSONObject(it)) }.getOrNull() }

    private suspend fun currentIdentity(
        context: Context, endpoint: AuraGuardEndpoint, base: String, token: String,
    ): Map<String, Any?>? {
        val slot = key(context)
        fun load(): Map<String, Any?>? =
            if (slot == key(context) && token == UserPreferences.getAmcAccessToken(context)) identity(context) else null
        return renewal.current(endpoint, base, token, slot, ::load) { old, revised ->
            load() == old && preferences(context).edit().putString(slot, JSONObject(revised).toString()).commit()
        }
    }

    suspend fun read(context: Context, base: String, path: String, token: String): String? {
        val result = request(context, base, token, "GET", path) ?: return null
        return result.second.takeIf { result.first in 200..299 }
    }

    suspend fun request(
        context: Context, base: String, token: String, method: String, path: String,
        profile: String? = null, body: String? = null,
    ): Pair<Int, String>? {
        val result = exchange(context, base, token, mapOf(
            "Operation" to "request", "Method" to method, "Path" to path, "Body" to body,
            "Headers" to buildMap {
                put("Content-Type", listOf("application/json"))
                if (!profile.isNullOrBlank()) put("X-Profile-ID", listOf(profile))
            },
        )) ?: return null
        val status = (result["status"] as? Number)?.toInt() ?: return null
        return status to (result["body"] as? String).orEmpty()
    }

    suspend fun events(context: Context, base: String, token: String, path: String, profile: String, onEvent: suspend () -> Unit) {
        exchange(context, base, token, mapOf("Operation" to "events", "Path" to path, "Headers" to mapOf("X-Profile-ID" to listOf(profile)))) { onEvent() }
    }

    private suspend fun exchange(
        context: Context, base: String, token: String, command: Map<String, Any?>,
        onEvent: (suspend (Map<String, Any?>) -> Unit)? = null,
    ): Map<String, Any?>? {
        if (base != UserPreferences.getAmcServerUrl(context).trimEnd('/') ||
            token != UserPreferences.getAmcAccessToken(context)) return null
        val engine = endpoint(context)
        val stored = currentIdentity(context, engine, base, token) ?: return null
        val port = AuraGuardEndpoint.port(stored["Port"]) ?: return null
        val result = engine.exchange(base, port, stored + command + ("Token" to token), onEvent)
        return result.takeIf { token == UserPreferences.getAmcAccessToken(context) }
    }

    fun media(context: Context, relative: String): String {
        val app = context.applicationContext
        val base = UserPreferences.getAmcServerUrl(app)
        val token = UserPreferences.getAmcAccessToken(app)
        val slot = key(app)
        val path = runCatching { URI(relative) }.getOrNull() ?: return ""
        if (path.rawAuthority != null || path.isAbsolute || path.rawFragment != null ||
            !path.rawPath.matches(Regex("/api/(?:v1/)?library/(?:stream|cover)/[A-Za-z0-9_-]{1,128}")) ||
            path.rawQuery?.split('&')?.any { it.startsWith("ag=") } != true) return ""
        return DeezerHiFiProxy.proxyGuardedStream { method, range, output ->
            if (!slots.tryAcquire()) return@proxyGuardedStream false
            try {
                if (token != UserPreferences.getAmcAccessToken(app) || slot != key(app)) return@proxyGuardedStream false
                val engine = endpoint(app)
                val stored = runBlocking { currentIdentity(app, engine, base, token) }
                    ?: return@proxyGuardedStream false
                val port = AuraGuardEndpoint.port(stored["Port"]) ?: return@proxyGuardedStream false
                relayAuraGuardMedia(method, range, output) { requestHeaders, receive ->
                    runBlocking {
                        engine.exchange(base, port, stored + mapOf(
                            "Operation" to "media", "Token" to token, "Method" to method, "Path" to relative,
                            "Headers" to requestHeaders.mapValues { listOf(it.value) },
                        ), onMedia = { reply, input -> receive(reply, input) }) != null
                    }
                }
            } finally { slots.release() }
        }.orEmpty()
    }

    private fun objectMap(json: JSONObject): Map<String, Any?> =
        json.keys().asSequence().associateWith { decode(json.get(it)) }

    private fun decode(value: Any?): Any? = when (value) {
        JSONObject.NULL -> null
        is JSONObject -> objectMap(value)
        is JSONArray -> List(value.length()) { decode(value.get(it)) }
        else -> value
    }
}
