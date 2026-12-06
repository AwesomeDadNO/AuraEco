package no.aura.amp.desktop.core

data class EditableTrackMetadata(
    val title: String,
    val artist: String,
    val album: String,
)

expect object LocalMetadataStore {
    fun get(localPath: String): EditableTrackMetadata?
    fun save(localPath: String, metadata: EditableTrackMetadata): Boolean
}
