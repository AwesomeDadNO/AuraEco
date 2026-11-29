package no.aura.plugins.aurastreams

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import no.aura.box.AuraStoreSource
import no.aura.os.v2.tmdb.Json
import no.aura.os.v2.tmdb.MediaType
import no.aura.os.v2.tmdb.TitleRef
import no.aura.os.v2.tmdb.obj
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

class AuraStreamsRepository(
    private val storage: AuraStreamsStorage = InMemoryAuraStreamsStorage(),
    private val customHttpFetcher: (suspend (url: String, headers: Map<String, String>) -> String?)? = null,
) : AuraStreamPluginContract {

    companion object {
        const val PLUGIN_ID = "no.aura.streams"
        const val PLUGIN_NAME = "AuraStreams"
        const val PLUGIN_VERSION = "1.0.0"
        const val DEFAULT_TIMEOUT_MS = 7_000L
        private const val USER_AGENT = "AuraStreams/1.0 (Android TV; AuraBox)"

        val shared = AuraStreamsRepository()
    }

    override val manifest: PluginManifest = PluginManifest(
        id = PLUGIN_ID,
        name = PLUGIN_NAME,
        version = PLUGIN_VERSION,
        description = "Modulær flerkildeløser for film og serier med debrid-støtte og parallell innhenting.",
        endpoints = PluginEndpoints(
            streamEndpoint = "aurastreams://streams",
            manifestEndpoint = "aurastreams://manifest",
            healthEndpoint = "aurastreams://health",
            debridValidationEndpoint = "aurastreams://validate-debrid",
        )
    )

    override suspend fun resolveStreams(
        request: StreamRequest,
        config: Map<String, Any?>,
    ): Result<List<StreamSource>> = withContext(Dispatchers.IO) {
        try {
            val appConfig = storage.loadConfig()
            val effectiveConfig = mergeConfig(appConfig, config)

            val activeProviders = effectiveConfig.providers.filter { it.isEnabled && it.url.isNotBlank() }
            if (activeProviders.isEmpty()) {
                return@withContext Result.success(emptyList())
            }

            val allSources = withTimeoutOrNull(DEFAULT_TIMEOUT_MS) {
                coroutineScope {
                    val deferredList = activeProviders.map { provider ->
                        async {
                            queryProvider(provider, request, effectiveConfig)
                        }
                    }
                    deferredList.awaitAll().flatten()
                }
            } ?: emptyList()

            val sortedSources = postProcessStreams(allSources, effectiveConfig)
            Result.success(sortedSources)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun validateConfig(config: Map<String, Any?>): ConfigValidationResult {
        val apiKey = (config["debrid_api_key"] as? String)?.trim().orEmpty()
        val providerUrls = (config["provider_urls"] as? String)?.trim().orEmpty()

        val errors = mutableMapOf<String, String>()

        if (apiKey.isNotBlank() && apiKey.length < 8) {
            errors["debrid_api_key"] = "API-nøkkel må være minst 8 tegn lang."
        }

        if (providerUrls.isNotBlank()) {
            val urls = providerUrls.split(',', ';', '\n').map { it.trim() }.filter { it.isNotEmpty() }
            val invalidUrls = urls.filterNot { it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true) }
            if (invalidUrls.isNotEmpty()) {
                errors["provider_urls"] = "Ugyldig URL: ${invalidUrls.first()} (må starte med http:// eller https://)"
            }
        }

        return if (errors.isEmpty()) {
            ConfigValidationResult(isValid = true, message = "Konfigurasjonen er gyldig.")
        } else {
            ConfigValidationResult(isValid = false, message = "Feil i oppgitte verdier.", fieldErrors = errors)
        }
    }

    private suspend fun queryProvider(
        provider: StreamProviderConfig,
        request: StreamRequest,
        config: AuraStreamsConfig,
    ): List<StreamSource> {
        val targetUrl = buildProviderUrl(provider.url, request, config) ?: return emptyList()

        val rawJson = try {
            fetchHttp(targetUrl, mapOf("User-Agent" to USER_AGENT, "Accept" to "application/json"))
        } catch (_: Exception) {
            null
        } ?: return emptyList()

        @Suppress("UNCHECKED_CAST")
        val jsonMap = (try { Json.parse(rawJson) } catch (_: Exception) { null }).obj() ?: return emptyList()
        return AuraStreamsParser.parseStreams(jsonMap, defaultIndexer = provider.name)
    }

    private fun buildProviderUrl(
        templateOrBase: String,
        request: StreamRequest,
        config: AuraStreamsConfig,
    ): String? {
        var url = templateOrBase.trim()
        val debridKey = config.debridAccounts.firstOrNull()?.apiKey.orEmpty()

        if (url.contains("{imdbId}") || url.contains("{season}") || url.contains("{apiKey}")) {
            url = url.replace("{imdbId}", request.imdbId.orEmpty())
                .replace("{tmdbId}", request.tmdbId.orEmpty())
                .replace("{season}", (request.season ?: 1).toString())
                .replace("{episode}", (request.episode ?: 1).toString())
                .replace("{apiKey}", debridKey)
            return url
        }

        val cleanBase = url.removeSuffix("/").removeSuffix("/manifest.json")
        val id = request.imdbId ?: request.tmdbId ?: return null

        return when (request.type) {
            StreamRequestType.MOVIE -> "$cleanBase/stream/movie/$id.json"
            StreamRequestType.SERIES -> {
                val s = request.season ?: 1
                val e = request.episode ?: 1
                "$cleanBase/stream/series/$id:$s:$e.json"
            }
        }
    }

    private suspend fun fetchHttp(targetUrl: String, headers: Map<String, String>): String? = withContext(Dispatchers.IO) {
        customHttpFetcher?.let { return@withContext it(targetUrl, headers) }

        var connection: HttpURLConnection? = null
        try {
            val url = URL(targetUrl)
            connection = url.openConnection() as HttpURLConnection
            connection.connectTimeout = 4_000
            connection.readTimeout = 5_000
            connection.instanceFollowRedirects = true
            connection.requestMethod = "GET"

            headers.forEach { (k, v) -> connection.setRequestProperty(k, v) }

            val responseCode = connection.responseCode
            if (responseCode !in 200..299) {
                return@withContext null
            }

            val reader = BufferedReader(InputStreamReader(connection.inputStream, StandardCharsets.UTF_8))
            val sb = java.lang.StringBuilder()
            val buffer = CharArray(4096)
            var charsRead: Int
            var totalRead = 0
            val maxBytes = 4 * 1024 * 1024

            while (reader.read(buffer).also { charsRead = it } != -1) {
                sb.append(buffer, 0, charsRead)
                totalRead += charsRead * 2
                if (totalRead > maxBytes) break
            }
            reader.close()
            sb.toString()
        } catch (_: Exception) {
            null
        } finally {
            connection?.disconnect()
        }
    }

    private fun postProcessStreams(
        sources: List<StreamSource>,
        config: AuraStreamsConfig,
    ): List<StreamSource> {
        val distinctSources = sources.distinctBy { it.url }

        val comparator = Comparator<StreamSource> { a, b ->
            if (config.cachedFirst && a.isCached != b.isCached) {
                return@Comparator if (a.isCached) -1 else 1
            }

            if (a.resolution.weight != b.resolution.weight) {
                return@Comparator b.resolution.weight.compareTo(a.resolution.weight)
            }

            if (config.preferHdr10OnSamsung) {
                val aIsPureDv = a.hdrType == StreamHdrType.DOLBY_VISION
                val bIsPureDv = b.hdrType == StreamHdrType.DOLBY_VISION
                if (aIsPureDv != bIsPureDv) {
                    return@Comparator if (aIsPureDv) 1 else -1
                }
            } else {
                val aHdrScore = if (a.hdrType != StreamHdrType.SDR) 1 else 0
                val bHdrScore = if (b.hdrType != StreamHdrType.SDR) 1 else 0
                if (aHdrScore != bHdrScore) {
                    return@Comparator bHdrScore.compareTo(aHdrScore)
                }
            }

            val aSeeders = a.seeders ?: 0
            val bSeeders = b.seeders ?: 0
            if (aSeeders != bSeeders) {
                return@Comparator bSeeders.compareTo(aSeeders)
            }

            val aSize = a.fileSizeBytes ?: 0L
            val bSize = b.fileSizeBytes ?: 0L
            bSize.compareTo(aSize)
        }

        return distinctSources.sortedWith(comparator).take(config.maxResults)
    }

    private fun mergeConfig(base: AuraStreamsConfig, overrides: Map<String, Any?>): AuraStreamsConfig {
        var result = base
        (overrides["cached_first"] as? Boolean)?.let { result = result.copy(cachedFirst = it) }
        (overrides["prefer_hdr10_on_samsung"] as? Boolean)?.let { result = result.copy(preferHdr10OnSamsung = it) }
        return result
    }
}

fun TitleRef.toStreamRequest(imdbId: String?, season: Int?, episode: Int?): StreamRequest {
    val reqType = if (type == MediaType.MOVIE) StreamRequestType.MOVIE else StreamRequestType.SERIES
    return StreamRequest(
        type = reqType,
        tmdbId = id.toString(),
        imdbId = imdbId,
        season = season,
        episode = episode
    )
}

fun StreamSource.toAuraStoreSource(): AuraStoreSource {
    val cachedPrefix = if (isCached) "⚡ " else ""
    val prov = debridProvider?.let { "[$it] " }.orEmpty()
    val label = "$cachedPrefix$prov${resolution.label} · ${hdrType.badge}".trim()
    return AuraStoreSource(
        label = label,
        provider = indexerName ?: "AuraStreams",
        height = resolution.height,
        url = url
    )
}
