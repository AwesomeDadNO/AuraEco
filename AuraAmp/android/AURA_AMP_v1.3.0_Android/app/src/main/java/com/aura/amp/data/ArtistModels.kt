package com.aura.amp.data

import com.aura.amp.ui.model.Track

data class ArtistInfo(val id: String, val name: String, val picture: String, val fans: Long, val albumCount: Int)

data class RelatedArtist(val id: String, val name: String, val picture: String)

/** An album / single / EP / compilation on an artist's discography. */
data class Release(
    val id: String, val title: String, val artist: String, val cover: String,
    val releaseDate: String, val type: String, val fans: Long = 0
) {
    val year: String get() = releaseDate.take(4)
    val typeLabel: String get() = when (type.lowercase()) {
        "single" -> "Single"; "ep" -> "EP"; "compile" -> "Compilation"; else -> "Album"
    }
    /** As a Track row with isAlbum = true, which is how the album page is opened. */
    fun asAlbumTrack() = Track(id = id, title = title, artist = artist, album = title, coverUrl = cover, origin = "deezer", isAlbum = true)
}

data class AlbumInfo(
    val id: String, val title: String, val artist: String, val artistPicture: String, val cover: String,
    val releaseDate: String, val type: String, val trackCount: Int, val durationSeconds: Int, val label: String
)

data class MusicVideo(val videoId: String, val title: String, val thumbnail: String, val channel: String, val published: String) {
    val url: String get() = "https://www.youtube.com/watch?v=$videoId"
}

data class ArtistEvent(
    val name: String, val date: String, val time: String, val venue: String, val city: String,
    val country: String, val url: String
)

data class ArtistLinks(val homepage: String?)
