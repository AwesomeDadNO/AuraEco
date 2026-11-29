package no.aura.box.jvm

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import no.aura.cortex.AuraGuard
import no.aura.os.v2.mediaserver.JsonOut
import no.aura.os.v2.tmdb.Json
import no.aura.os.v2.tmdb.obj

internal const val PluginProfileKey = "aurabox.plugins.v1"

internal class PluginProfiles(
    private val vault: AuraGuard.SecureStorage,
    private val legacy: JvmPrefs,
    private val legacyVault: AuraGuard.SecureStorage,
    private val now: () -> Long = { kotlin.time.Clock.System.now().toEpochMilliseconds() },
) {
    private data class Field(val time: Long, val value: String?)
    private val lock = SynchronizedObject()
    private val cache = mutableMapOf<String, Map<String, Field>>()
    private val legacyKeys = listOf("plugins", "open-films", "ultramax",
        "auraiptv.type", "auraiptv.m3u_url", "auraiptv.xtream_server", "auraiptv.xtream_user",
        "auraiptv.xtream_pass", "auraiptv.hdhomerun_ip", "auraiptv.epg_url",
        "aurastreams.cachedOnly", "aurastreams.samsungFix", "aurastreams.maxResolution",
        "aurastreams.source.torrentio", "aurastreams.source.comet", "aurastreams.source.mediafusion",
        "aurastreams.torrentioUrl") + listOf("torbox", "realdebrid", "alldebrid", "premiumize").map { "aurastreams.key.$it" }

    fun prefs(id: String): JvmPrefs = object : JvmPrefs {
        override fun getString(key: String): String? = if (key == "local-plugins") legacy.getString(key) else synchronized(lock) { fields(id)[key]?.value }
        override fun putString(key: String, value: String?): Boolean = synchronized(lock) {
            if (key == "local-plugins") return@synchronized legacy.putString(key, value)
            if (!allowed(key)) return@synchronized false
            val old = fields(id)
            if (old[key]?.value == value && key in old) return@synchronized true
            val time = maxOf(now(), (old[key]?.time ?: 0) + 1)
            save(id, old + (key to Field(time, value)))
        }
    }

    fun hasField(id: String, key: String) = synchronized(lock) { key in fields(id) }

    fun snapshot(id: String): String? = synchronized(lock) { fields(id).takeIf { it.isNotEmpty() }?.let(::encode) }

    fun merge(id: String, raw: String): Boolean = synchronized(lock) {
        val remote = decode(raw) ?: return@synchronized false
        val local = fields(id)
        val merged = local.toMutableMap()
        for ((key, next) in remote) {
            val before = merged[key]
            if (before == null || next.time > before.time ||
                (next.time == before.time && (next.value == null && before.value != null || next.value.orEmpty() > before.value.orEmpty() && before.value != null))) {
                merged[key] = next
            }
        }
        merged != local && save(id, merged)
    }

    private fun fields(id: String): Map<String, Field> = cache.getOrPut(id) {
        val key = storageKey(id) ?: return@getOrPut emptyMap()
        vault.get(key)?.let(::decode)?.let { return@getOrPut it }
        if (id != "p_admin") return@getOrPut emptyMap()
        val migrated = legacyKeys.mapNotNull { name ->
            val value = if (name == "plugins") legacyVault.get(name) ?: legacy.getString(name) else legacy.getString(name)
            value?.let { name to Field(0, it) }
        }.toMap()
        if (migrated.isNotEmpty() && save(id, migrated)) {
            legacyKeys.forEach { legacy.putString(it, null) }
            legacyVault.remove("plugins")
        }
        migrated
    }

    private fun storageKey(id: String) = id.takeIf { it.matches(Regex("[A-Za-z0-9_.-]{1,100}")) }?.let { "profile.$it" }

    private fun save(id: String, values: Map<String, Field>): Boolean {
        val key = storageKey(id) ?: return false
        val raw = encode(values)
        if (raw.length > 180_000 || values.size > 80) return false
        if (!runCatching { vault.put(key, raw); vault.get(key) == raw }.getOrDefault(false)) return false
        cache[id] = values
        return true
    }

    private fun encode(values: Map<String, Field>): String = JsonOut.write(mapOf("version" to 1, "fields" to
        values.toSortedMap().mapValues { (_, field) -> listOf(field.time, field.value) }))

    private fun decode(raw: String): Map<String, Field>? {
        if (raw.length > 180_000) return null
        val root = runCatching { Json.parse(raw).obj() }.getOrNull() ?: return null
        if (root["version"] != 1.0) return null
        val fields = root["fields"].obj()?.takeIf { it.size <= 80 } ?: return null
        return buildMap {
            fields.forEach { (key, item) ->
                if (!allowed(key)) return@forEach
                val row = item as? List<*> ?: return null
                if (row.size != 2) return null
                val time = (row[0] as? Double)?.takeIf { it.isFinite() && it >= 0 && it <= now() + 86_400_000 } ?: return null
                val value = row[1]
                if (value != null && value !is String) return null
                put(key, Field(time.toLong(), value as String?))
            }
        }
    }

    private fun allowed(key: String): Boolean =
        key in legacyKeys || key == "ultramax-code" || key.startsWith("remote-settings.") && key.length <= 330
}
