package no.aura.connect.modules.media

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.encodeToJsonElement
import no.aura.connect.model.AuraJson
import no.aura.connect.model.Envelope
import no.aura.connect.registry.AuraModule
import no.aura.connect.registry.AuraModuleContext
import no.aura.connect.util.currentTimeMillis

@Serializable
enum class MediaKind {
    MOVIE,
    EPISODE,
    MUSIC_VIDEO,
    LIVE,
}

@Serializable
data class TmdbMetadata(
    val tmdbId: Int,
    val title: String,
    val overview: String = "",
    val releaseYear: Int? = null,
    val posterUrl: String? = null,
    val backdropUrl: String? = null,
    val rating: Double? = null,
)

@Serializable
data class MediaVideoItem(
    val id: String,
    val title: String,
    val kind: MediaKind,
    val artistOrShow: String = "",
    val durationMs: Long = 0L,
    val resolution: String = "1080p",
    val tmdb: TmdbMetadata? = null,
    val posterUrl: String? = null,
)

@Serializable
data class TorBoxStreamSource(
    val itemId: String,
    val streamUrl: String,
    val quality: String = "4K",
    val codec: String? = null,
    val sizeBytes: Long? = null,
    val cached: Boolean = true,
)

@Serializable
data class MediaWatchProgress(
    val profileId: String,
    val mediaId: String,
    val positionMs: Long,
    val durationMs: Long,
    val completed: Boolean = false,
    val updatedAtMs: Long = currentTimeMillis(),
)

@Serializable
data class MediaLibraryRequest(
    val kind: MediaKind? = null,
    val query: String? = null,
    val limit: Int = 100,
)

@Serializable
data class MediaLibraryResponse(
    val items: List<MediaVideoItem> = emptyList(),
)

@Serializable
data class MediaStreamResolveRequest(
    val itemId: String,
    val tmdbId: Int? = null,
    val preferredQuality: String = "4K",
)

/**
 * AuraMediaCompanion contract (`media.*`):
 * Pure video, music-video, TMDB metadata, TorBox stream source, and watch-progress contract.
 */
class AuraMediaModule(
    private val onLibraryQuery: (suspend (MediaLibraryRequest) -> MediaLibraryResponse)? = null,
    private val onResolveStream: (suspend (MediaStreamResolveRequest) -> TorBoxStreamSource?)? = null,
    private val onWatchProgress: (suspend (MediaWatchProgress) -> Unit)? = null,
) : AuraModule {

    override val id: String = MODULE_ID
    override val capabilities: Set<String> = buildSet {
        add("media.client")
        if (onLibraryQuery != null) add("media.library")
        if (onResolveStream != null) add("media.torbox")
        if (onWatchProgress != null) add("media.progress")
    }

    private var ctx: AuraModuleContext? = null

    override fun onAttach(context: AuraModuleContext) {
        ctx = context
    }

    override fun onDetach() {
        ctx = null
    }

    suspend fun queryLibrary(
        targetId: String = Envelope.TARGET_CORE,
        request: MediaLibraryRequest = MediaLibraryRequest(),
    ): MediaLibraryResponse? {
        val context = ctx ?: return null
        val reply = context.request(
            Envelope.create(
                senderId = context.localDevice.id,
                targetId = targetId,
                module = MODULE_ID,
                action = ACTION_LIBRARY,
                payload = request,
            )
        ) ?: return null
        return runCatching { reply.decodePayload<MediaLibraryResponse>() }.getOrNull()
    }

    suspend fun resolveStream(
        request: MediaStreamResolveRequest,
        targetId: String = Envelope.TARGET_CORE,
    ): TorBoxStreamSource? {
        val context = ctx ?: return null
        val reply = context.request(
            Envelope.create(
                senderId = context.localDevice.id,
                targetId = targetId,
                module = MODULE_ID,
                action = ACTION_RESOLVE_STREAM,
                payload = request,
            )
        ) ?: return null
        return runCatching { reply.decodePayload<TorBoxStreamSource>() }.getOrNull()
    }

    suspend fun reportWatchProgress(
        progress: MediaWatchProgress,
        targetId: String = Envelope.TARGET_CORE,
    ): Boolean {
        val context = ctx ?: return false
        return context.send(
            Envelope.create(
                senderId = context.localDevice.id,
                targetId = targetId,
                module = MODULE_ID,
                action = ACTION_PROGRESS,
                payload = progress,
            )
        )
    }

    override suspend fun handle(envelope: Envelope): Envelope? {
        val context = ctx ?: return null
        return when (envelope.action) {
            ACTION_LIBRARY -> {
                val handler = onLibraryQuery ?: return null
                val req = runCatching { envelope.decodePayload<MediaLibraryRequest>() }
                    .getOrDefault(MediaLibraryRequest())
                envelope.reply(
                    fromDeviceId = context.localDevice.id,
                    action = "$ACTION_LIBRARY.reply",
                    payload = AuraJson.encodeToJsonElement(handler(req)),
                )
            }

            ACTION_RESOLVE_STREAM -> {
                val handler = onResolveStream ?: return null
                val req = runCatching { envelope.decodePayload<MediaStreamResolveRequest>() }.getOrNull()
                    ?: return null
                val source = handler(req) ?: return null
                envelope.reply(
                    fromDeviceId = context.localDevice.id,
                    action = "$ACTION_RESOLVE_STREAM.reply",
                    payload = AuraJson.encodeToJsonElement(source),
                )
            }

            ACTION_PROGRESS -> {
                val progress = runCatching { envelope.decodePayload<MediaWatchProgress>() }.getOrNull() ?: return null
                onWatchProgress?.invoke(progress)
                null
            }

            else -> null
        }
    }

    companion object {
        const val MODULE_ID: String = "media"
        const val ACTION_LIBRARY: String = "library"
        const val ACTION_RESOLVE_STREAM: String = "resolveStream"
        const val ACTION_PROGRESS: String = "progress"
    }
}
