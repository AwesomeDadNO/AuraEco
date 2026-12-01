package no.aura.box.jvm

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import no.aura.cortex.AuraGuard
import no.aura.os.v2.mediaserver.JsonOut
import no.aura.os.v2.tmdb.Json
import no.aura.os.v2.tmdb.obj

internal const val MaxInstalledPlugins = 50
internal const val PluginCapacityWarning = 40
internal const val DisabledPluginsKey = "disabled-plugins"
private const val Owner = "p_admin"
private const val Grants = "plugin-share-grants"
private const val Revocations = "plugin-share-revocations"
private const val Demo = "demo"
private const val MaxPluginProfileSize = 1_000_000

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
    private val legacyKeys = listOf("plugins", "open-films", "ultramax", DisabledPluginsKey,
        "auraiptv.type", "auraiptv.m3u_url", "auraiptv.xtream_server", "auraiptv.xtream_user",
        "auraiptv.xtream_pass", "auraiptv.hdhomerun_ip", "auraiptv.epg_url",
        "aurastreams.cachedOnly", "aurastreams.samsungFix", "aurastreams.maxResolution",
        "aurastreams.source.torrentio", "aurastreams.source.comet", "aurastreams.source.mediafusion",
        "aurastreams.torrentioUrl") + listOf("torbox", "realdebrid", "alldebrid", "premiumize").map { "aurastreams.key.$it" }

    fun prefs(id: String): JvmPrefs = object : JvmPrefs {
        override fun getString(key: String): String? = if (key == "local-plugins") legacy.getString(key) else synchronized(lock) { activeFields(id)[key]?.value }
        override fun putString(key: String, value: String?): Boolean = synchronized(lock) {
            if (key == "local-plugins") return@synchronized legacy.putString(key, value)
            if (!allowed(key)) return@synchronized false
            val old = activeFields(id)
            if (old[key]?.value == value && key in old) return@synchronized true
            val time = maxOf(now(), (old[key]?.time ?: 0) + 1)
            val next = old + (key to Field(time, value))
            val removed = if (key == "plugins" || key == "open-films") installed(old) - installed(next) else emptySet()
            if (removed.isEmpty()) return@synchronized save(id, next)
            if (id == Owner) {
                val revoked = timestamps(old[Revocations]?.value).toMutableMap()
                for (keyRemoved in removed) revoked[keyRemoved] = maxOf(time, (revoked[keyRemoved] ?: 0) + 1)
                save(id, next + timestampField(old, Revocations, revoked, time))
            } else {
                val grants = timestamps(old[Grants]?.value) - removed
                save(id, next + timestampField(old, Grants, grants, time))
            }
        }
    }

    fun share(id: String, url: String?, manifest: String?): Boolean = synchronized(lock) {
        if (id == Owner) return@synchronized false
        val owner = fields(Owner)
        val target = activeFields(id)
        val incoming = if (url == null && manifest == null) Demo else pluginIdentity(url, manifest) ?: return@synchronized false
        if (incoming !in installed(owner)) return@synchronized false
        val rows = pluginRows(target["plugins"]?.value)
        val alreadyInstalled = incoming in installed(target)
        if (!alreadyInstalled && installed(target).size >= MaxInstalledPlugins) return@synchronized false
        val grants = timestamps(target[Grants]?.value)
        if (alreadyInstalled && incoming in grants) return@synchronized true
        val revoked = timestamps(owner[Revocations]?.value)[incoming] ?: 0
        val time = maxOf(now(), (target[Grants]?.time ?: 0) + 1)
        val next = when {
            alreadyInstalled -> target
            incoming == Demo -> target + ("open-films" to Field(maxOf(time, (target["open-films"]?.time ?: 0) + 1), "true"))
            else -> target + ("plugins" to Field(maxOf(time, (target["plugins"]?.time ?: 0) + 1),
                JsonOut.write(rows + mapOf("url" to url, "manifest" to manifest))))
        }
        save(id, next + timestampField(target, Grants, grants + (incoming to revoked), time))
    }

    fun hasField(id: String, key: String) = synchronized(lock) { key in fields(id) }

    fun snapshot(id: String): String? = synchronized(lock) { activeFields(id).takeIf { it.isNotEmpty() }?.let(::encode) }

    fun merge(id: String, raw: String): Boolean = synchronized(lock) {
        val remote = decode(raw) ?: return@synchronized false
        val local = fields(id)
        val merged = local.toMutableMap()
        for ((key, next) in remote) {
            val before = merged[key]
            if (key == Revocations && id == Owner && before != null) {
                val times = timestamps(before.value).toMutableMap()
                timestamps(next.value).forEach { (plugin, time) -> times[plugin] = maxOf(time, times[plugin] ?: 0) }
                if (times != timestamps(before.value)) merged[key] = Field(maxOf(before.time, next.time), JsonOut.write(times))
                continue
            }
            if (before == null || next.time > before.time ||
                (next.time == before.time && (next.value == null && before.value != null || next.value.orEmpty() > before.value.orEmpty() && before.value != null))) {
                merged[key] = next
            }
        }
        merged != local && save(id, merged)
    }

    private fun activeFields(id: String): Map<String, Field> {
        val current = fields(id)
        if (id == Owner || Grants !in current) return current
        val grants = timestamps(current[Grants]?.value)
        val revoked = timestamps(fields(Owner)[Revocations]?.value)
        val removed = grants.filter { (key, granted) -> (revoked[key] ?: 0) > granted }.keys
        if (removed.isEmpty()) return current
        val time = removed.maxOf { revoked.getValue(it) }
        val next = current.toMutableMap()
        if (Demo in removed) next["open-films"] = Field(maxOf(time, (current["open-films"]?.time ?: 0) + 1), "false")
        if (removed.any { it != Demo }) {
            val rows = pluginRows(current["plugins"]?.value).filterNot { it.identity() in removed }
            next["plugins"] = Field(maxOf(time, (current["plugins"]?.time ?: 0) + 1), JsonOut.write(rows))
        }
        next += timestampField(current, Grants, grants - removed, time)
        save(id, next)
        return next
    }

    private fun installed(values: Map<String, Field>) = buildSet {
        pluginRows(values["plugins"]?.value).mapNotNullTo(this) { it.identity() }
        if (values["open-films"]?.value == "true") add(Demo)
    }

    private fun timestamps(raw: String?) = runCatching { Json.parse(raw).obj() }.getOrNull().orEmpty()
        .mapNotNull { (key, value) -> (value as? Number)?.toLong()?.let { key to it } }.toMap()

    private fun timestampField(values: Map<String, Field>, key: String, times: Map<String, Long>, at: Long) =
        key to Field(maxOf(at, (values[key]?.time ?: 0) + 1), JsonOut.write(times))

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
        if (raw.length > MaxPluginProfileSize || values.size > 80) return false
        if (!runCatching { vault.put(key, raw); vault.get(key) == raw }.getOrDefault(false)) return false
        cache[id] = values
        return true
    }

    private fun encode(values: Map<String, Field>): String = JsonOut.write(mapOf("version" to 1, "fields" to
        values.toSortedMap().mapValues { (_, field) -> listOf(field.time, field.value) }))

    private fun decode(raw: String): Map<String, Field>? {
        if (raw.length > MaxPluginProfileSize) return null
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
        key in legacyKeys || key in setOf("ultramax-code", Grants, Revocations) || key.startsWith("remote-settings.") && key.length <= 330
}

internal fun pluginRows(prefs: JvmPrefs) = pluginRows(prefs.getString("plugins"))

private fun pluginRows(raw: String?) = (runCatching { Json.parse(raw) }.getOrNull() as? List<*>)
    .orEmpty().take(MaxInstalledPlugins).mapNotNull { it.obj() }

private fun Map<String, Any?>.identity() = pluginIdentity(this["url"] as? String, this["manifest"] as? String)

private fun pluginIdentity(url: String?, manifest: String?): String? {
    val address = runCatching { io.ktor.http.Url(url ?: return null) }.getOrNull() ?: return null
    val id = no.aura.box.pluginJson(manifest)?.get("id") as? String ?: return null
    return "$id|${address.protocol.name}://${address.host.lowercase()}:${address.port}"
}
