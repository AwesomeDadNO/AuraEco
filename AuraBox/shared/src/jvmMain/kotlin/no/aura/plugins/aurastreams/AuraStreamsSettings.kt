package no.aura.plugins.aurastreams

data class StreamProviderConfig(
    val id: String,
    val name: String,
    val url: String,
    val isEnabled: Boolean = true,
    val priority: Int = 0,
)

data class DebridAccountConfig(
    val providerId: String,
    val providerName: String,
    val apiKey: String,
    val isValidated: Boolean = false,
    val username: String? = null,
    val expiresAt: String? = null,
) {
    val maskedApiKey: String
        get() = if (apiKey.length > 8) {
            "${apiKey.take(4)}••••••••${apiKey.takeLast(4)}"
        } else if (apiKey.isNotBlank()) {
            "••••••••"
        } else {
            ""
        }
}

data class AuraStreamsConfig(
    val providers: List<StreamProviderConfig> = emptyList(),
    val debridAccounts: List<DebridAccountConfig> = emptyList(),
    val cachedFirst: Boolean = true,
    val preferredResolution: StreamResolution = StreamResolution.R2160P,
    val maxResolution: StreamResolution = StreamResolution.R2160P,
    val preferHdr10OnSamsung: Boolean = true,
    val timeoutSeconds: Int = 7,
    val maxResults: Int = 40,
) {
    fun getDebridKey(providerId: String): String? =
        debridAccounts.firstOrNull { it.providerId.equals(providerId, ignoreCase = true) && it.apiKey.isNotBlank() }?.apiKey
}

interface AuraStreamsStorage {
    suspend fun loadConfig(): AuraStreamsConfig
    suspend fun saveConfig(config: AuraStreamsConfig)
    suspend fun saveApiKey(providerId: String, providerName: String, apiKey: String)
    suspend fun addProvider(provider: StreamProviderConfig)
    suspend fun removeProvider(providerId: String)
    suspend fun setProviderEnabled(providerId: String, enabled: Boolean)
}

class InMemoryAuraStreamsStorage(
    initialConfig: AuraStreamsConfig = AuraStreamsConfig()
) : AuraStreamsStorage {
    private var currentConfig = initialConfig

    override suspend fun loadConfig(): AuraStreamsConfig = currentConfig

    override suspend fun saveConfig(config: AuraStreamsConfig) {
        currentConfig = config
    }

    override suspend fun saveApiKey(providerId: String, providerName: String, apiKey: String) {
        val existing = currentConfig.debridAccounts.filterNot { it.providerId == providerId }
        val updated = existing + DebridAccountConfig(
            providerId = providerId,
            providerName = providerName,
            apiKey = apiKey.trim(),
            isValidated = apiKey.isNotBlank()
        )
        currentConfig = currentConfig.copy(debridAccounts = updated)
    }

    override suspend fun addProvider(provider: StreamProviderConfig) {
        val existing = currentConfig.providers.filterNot { it.id == provider.id }
        currentConfig = currentConfig.copy(providers = existing + provider)
    }

    override suspend fun removeProvider(providerId: String) {
        currentConfig = currentConfig.copy(providers = currentConfig.providers.filterNot { it.id == providerId })
    }

    override suspend fun setProviderEnabled(providerId: String, enabled: Boolean) {
        val updated = currentConfig.providers.map {
            if (it.id == providerId) it.copy(isEnabled = enabled) else it
        }
        currentConfig = currentConfig.copy(providers = updated)
    }
}
