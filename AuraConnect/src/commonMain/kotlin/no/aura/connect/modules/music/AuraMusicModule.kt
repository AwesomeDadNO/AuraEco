package no.aura.connect.modules.music

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.encodeToJsonElement
import no.aura.connect.model.AuraJson
import no.aura.connect.model.Envelope
import no.aura.connect.registry.AuraModule
import no.aura.connect.registry.AuraModuleContext

@Serializable
data class MusicTrack(
    val id: String,
    val title: String,
    val artist: String,
    val album: String = "",
    val durationMs: Long = 0L,
    val bitrateKbps: Int? = null,
    val sampleRateHz: Int? = null,
    val codec: String? = null,
    val coverUrl: String? = null,
    val isLossless: Boolean = false,
)

@Serializable
data class MusicAlbum(
    val id: String,
    val title: String,
    val artist: String,
    val year: Int? = null,
    val trackCount: Int = 0,
    val coverUrl: String? = null,
)

@Serializable
data class MusicLibraryRequest(
    val limit: Int = 200,
    val offset: Int = 0,
    val query: String? = null,
)

@Serializable
data class MusicLibraryResponse(
    val tracks: List<MusicTrack> = emptyList(),
    val albums: List<MusicAlbum> = emptyList(),
    val totalTracks: Int = tracks.size,
)

@Serializable
data class MusicStreamRequest(
    val trackId: String,
    val preferredQuality: String = "LOSSLESS",
)

@Serializable
data class MusicStreamDescriptor(
    val trackId: String,
    val url: String,
    val mimeType: String = "audio/flac",
    val codec: String = "FLAC",
    val isLocalFile: Boolean = false,
)

/**
 * AuraMusicCompanion contract (`music.*`):
 * Pure library, search, metadata, and stream resolution contract over AuraConnect.
 */
class AuraMusicModule(
    private val onLibraryQuery: (suspend (MusicLibraryRequest) -> MusicLibraryResponse)? = null,
    private val onResolveStream: (suspend (MusicStreamRequest) -> MusicStreamDescriptor?)? = null,
) : AuraModule {

    override val id: String = MODULE_ID
    override val capabilities: Set<String> = buildSet {
        add("music.client")
        if (onLibraryQuery != null) add("music.library")
        if (onResolveStream != null) add("music.stream")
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
        request: MusicLibraryRequest = MusicLibraryRequest(),
    ): MusicLibraryResponse? {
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
        return runCatching { reply.decodePayload<MusicLibraryResponse>() }.getOrNull()
    }

    suspend fun resolveStream(
        trackId: String,
        preferredQuality: String = "LOSSLESS",
        targetId: String = Envelope.TARGET_CORE,
    ): MusicStreamDescriptor? {
        val context = ctx ?: return null
        val reply = context.request(
            Envelope.create(
                senderId = context.localDevice.id,
                targetId = targetId,
                module = MODULE_ID,
                action = ACTION_RESOLVE_STREAM,
                payload = MusicStreamRequest(trackId = trackId, preferredQuality = preferredQuality),
            )
        ) ?: return null
        return runCatching { reply.decodePayload<MusicStreamDescriptor>() }.getOrNull()
    }

    override suspend fun handle(envelope: Envelope): Envelope? {
        val context = ctx ?: return null
        return when (envelope.action) {
            ACTION_LIBRARY -> {
                val handler = onLibraryQuery ?: return null
                val req = runCatching { envelope.decodePayload<MusicLibraryRequest>() }
                    .getOrDefault(MusicLibraryRequest())
                val resp = handler(req)
                envelope.reply(
                    fromDeviceId = context.localDevice.id,
                    action = "$ACTION_LIBRARY.reply",
                    payload = AuraJson.encodeToJsonElement(resp),
                )
            }

            ACTION_RESOLVE_STREAM -> {
                val handler = onResolveStream ?: return null
                val req = runCatching { envelope.decodePayload<MusicStreamRequest>() }.getOrNull() ?: return null
                val desc = handler(req) ?: return null
                envelope.reply(
                    fromDeviceId = context.localDevice.id,
                    action = "$ACTION_RESOLVE_STREAM.reply",
                    payload = AuraJson.encodeToJsonElement(desc),
                )
            }

            else -> null
        }
    }

    companion object {
        const val MODULE_ID: String = "music"
        const val ACTION_LIBRARY: String = "library"
        const val ACTION_RESOLVE_STREAM: String = "resolveStream"
    }
}
