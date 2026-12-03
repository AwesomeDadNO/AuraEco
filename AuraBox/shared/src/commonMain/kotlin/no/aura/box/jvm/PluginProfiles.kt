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
private const val UltraMax = "builtin.ultramax"
private const val UltraMaxCode = "ultramax-code"
private const val SharedSettings = "shared-plugin-settings"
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
        "aurastreams.torrentioUrl", AuraHomeProfileSettings.DoorbellKey) + listOf("torbox", "realdebrid", "alldebrid", "premiumize").map { "aurastreams.key.$it" }

    fun prefs(id: String): JvmPrefs = object : JvmPrefs {
        override fun getString(key: String): String? {
            if (key == "local-plugins") return legacy.getString(key)
            return synchronized(lock) {
                val current = activeFields(id)
                if (key in current) current[key]?.value else inheritedSetting(current, key)
            }
        }
        override fun putString(key: String, value: String?): Boolean = synchronized(lock) {
            if (key == "local-plugins") return@synchronized legacy.putString(key, value)
            if (!allowed(key)) return@synchronized false
            val old = activeFields(id)
            if (old[key]?.value == value && key in old) return@synchronized true
            val time = maxOf(now(), (old[key]?.time ?: 0) + 1)
            val next = old + (key to Field(time, value))
            val removed = when {
                key == "plugins" || key == "open-films" -> installed(old) - installed(next)
                id == Owner && key == UltraMaxCode && old[key]?.value != null && value == null -> setOf(UltraMax)
                else -> emptySet()
            }
            if (removed.isEmpty()) return@synchronized save(id, next)
            if (id == Owner) {
                val revoked = timestamps(old[Revocations]?.value).toMutableMap()
                for (keyRemoved in removed) revoked[keyRemoved] = maxOf(time, (revoked[keyRemoved] ?: 0) + 1)
                save(id, next + timestampField(old, Revocations, revoked, time))
            } else {
                val grants = timestamps(old[Grants]?.value) - removed
                save(id, next + timestampField(old, Grants, grants, time) +
                    settingsField(old, sharedSettings(old) - removed, time))
            }
        }
    }

    fun share(id: String, url: String?, manifest: String?): Boolean {
        val identity = if (url == null && manifest == null) Demo else pluginIdentity(url, manifest) ?: return false
        return shareInstalled(id, identity)
    }

    fun shareUltraMax(id: String): Boolean = shareInstalled(id, UltraMax)

    private fun shareInstalled(id: String, identity: String): Boolean = synchronized(lock) {
        if (id == Owner) return@synchronized false
        val owner = fields(Owner)
        val ownerRow = pluginRows(owner["plugins"]?.value).firstOrNull { it.identity() == identity }
        val code = owner[UltraMaxCode]?.value
        when (identity) {
            Demo -> if (owner["open-films"]?.value != "true") return@synchronized false
            UltraMax -> if (no.aura.os.v2.ultramax.UltraCode.parse(code) == null) return@synchronized false
            else -> if (ownerRow == null) return@synchronized false
        }
        val target = activeFields(id)
        val alreadyInstalled = identity in installed(target)
        if (identity != UltraMax && !alreadyInstalled && installed(target).size >= MaxInstalledPlugins) return@synchronized false
        val grants = timestamps(target[Grants]?.value)
        val revoked = timestamps(owner[Revocations]?.value)[identity] ?: 0
        val time = maxOf(now(), (target[Grants]?.time ?: 0) + 1)
        val next = when {
            alreadyInstalled || identity == UltraMax -> target
            identity == Demo -> target + ("open-films" to Field(maxOf(time, (target["open-films"]?.time ?: 0) + 1), "true"))
            else -> target + ("plugins" to Field(maxOf(time, (target["plugins"]?.time ?: 0) + 1),
                JsonOut.write(pluginRows(target["plugins"]?.value) + checkNotNull(ownerRow))))
        }
        val settings = sharedSettings(target)
        val config = settingsFor(identity, ownerRow, owner)
        if (next == target && grants[identity] == revoked && settings[identity].orEmpty() == config) return@synchronized true
        save(id, next + timestampField(target, Grants, grants + (identity to revoked), time) +
            settingsField(target, settings + (identity to config), time))
    }

    private fun inheritedSetting(current: Map<String, Field>, key: String): String? {
        if (key != UltraMaxCode && !key.startsWith("aurastreams.") && !key.startsWith("auraiptv.") &&
            !key.startsWith("remote-settings.")) return null
        val grants = timestamps(current[Grants]?.value)
        if (grants.isEmpty()) return null
        val local = fields(Owner)
        val localRows = pluginRows(local["plugins"]?.value)
        val saved = sharedSettings(current)
        for (identity in grants.keys) {
            val row = localRows.firstOrNull { it.identity() == identity }
            val configuredLocally = row != null || identity == UltraMax && UltraMaxCode in local
            val candidate = if (configuredLocally) settingsFor(identity, row, local) else saved[identity].orEmpty()
            candidate[key]?.let { return it }
        }
        return null
    }

    private fun settingsFor(identity: String, row: Map<String, Any?>?, owner: Map<String, Field>): Map<String, String> {
        val remote = (row?.get("url") as? String)?.let { raw ->
            runCatching { io.ktor.http.Url(raw) }.getOrNull()?.let { address ->
                val port = if (address.port == address.protocol.defaultPort) "" else ":${address.port}"
                "remote-settings.${identity.substringBefore('|')}|${address.protocol.name}://${address.host.lowercase()}$port"
            }
        }
        return owner.mapNotNull { (key, field) ->
            val share = when {
                identity == UltraMax -> key == UltraMaxCode
                identity.startsWith("no.aura.streams|") -> key.startsWith("aurastreams.")
                identity.startsWith("no.aura.iptv|") -> key.startsWith("auraiptv.")
                else -> key == remote
            }
            field.value?.takeIf { share }?.let { key to it }
        }.toMap()
    }

    private fun sharedSettings(values: Map<String, Field>): Map<String, Map<String, String>> =
        runCatching { Json.parse(values[SharedSettings]?.value).obj() }.getOrNull().orEmpty()
            .mapValues { (_, row) -> row.obj().orEmpty().mapNotNull { (key, value) ->
                (value as? String)?.let { key to it }
            }.toMap() }

    private fun settingsField(values: Map<String, Field>, settings: Map<String, Map<String, String>>, time: Long) =
        SharedSettings to Field(maxOf(time, (values[SharedSettings]?.time ?: 0) + 1), JsonOut.write(settings))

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
        if (removed.any { it != Demo && it != UltraMax }) {
            val rows = pluginRows(current["plugins"]?.value).filterNot { it.identity() in removed }
            next["plugins"] = Field(maxOf(time, (current["plugins"]?.time ?: 0) + 1), JsonOut.write(rows))
        }
        next += timestampField(current, Grants, grants - removed, time)
        next += settingsField(current, sharedSettings(current) - removed, time)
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
        values.entries.sortedBy { it.key }.associate { (key, field) -> key to listOf(field.time, field.value) }))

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
        key in legacyKeys || key in setOf(UltraMaxCode, Grants, Revocations, SharedSettings) || key.startsWith("remote-settings.") && key.length <= 330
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
