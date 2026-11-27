// Shared data models — ported from AuraAmp Android (com.aura.amp.ui.model.Models.kt)
// Used across the Electron main process, preload bridge and React renderer.

export interface Track {
  id: string
  title: string
  artist: string
  album?: string
  coverUrl?: string
  previewUrl?: string
  streamUrl?: string
  origin?: string // deezer | itunes | jellyfin | emby | plex | local | amc
  durationSeconds?: number
  isLiked?: boolean
  isDownloaded?: boolean
  /** True when this row represents an album (its id is an album id), not a single track. */
  isAlbum?: boolean
}

export interface Playlist {
  id: string
  name: string
  subtitle?: string
  trackCount?: number
  coverUrl?: string
  description?: string
  trackIds?: string[]
  createdAt?: number
}

export interface ArtistInfo {
  id: string
  name: string
  picture: string
  fans: number
  albumCount: number
}

export interface AlbumInfo {
  id: string
  title: string
  artist: string
  artistPicture: string
  cover: string
  releaseDate: string
  type: string
  trackCount: number
  durationSeconds: number
  label: string
}

export interface RelatedArtist {
  id: string
  name: string
  picture: string
}

export interface Release {
  id: string
  title: string
  artist: string
  cover: string
  releaseDate: string
  type: string
  fans: number
}

export interface UserStats {
  listeningHours: number
  periodLabel: string
  totalPlaybackMs?: number
  weekPlaybackMs?: number
}

export type RepeatMode = 'off' | 'all' | 'one'

export interface ServerAccount {
  id: string
  kind: 'jellyfin' | 'emby' | 'plex' | 'amc'
  name: string
  baseUrl: string
  username?: string
  token?: string
  userId?: string
}

export interface LibraryState {
  likedTrackIds: string[]
  likedTracks: Record<string, Track>
  playlists: Playlist[]
  followedArtists: RelatedArtist[]
  recentlyPlayed: Track[]
  downloads: Record<string, { track: Track; path: string; completedAt: number }>
  servers: ServerAccount[]
  localTracks: Track[]
  stats: { totalPlaybackMs: number; weekPlaybackMs: number; weekStart: number }
}

export interface Settings {
  deezerArlToken: string
  theme: 'dark' | 'light'
  streamQuality: 'preview' | 'full'
  volume: number
  region: string // ISO country code for charts (e.g. NO)
  spotifyToken?: string
  auraEngineUrl?: string // AuraMusicEngine endpoint (shared engine / sync)
  auraConnectCode?: string // this device's persistent 6-digit AuraConnect code
}

export interface LyricsResult {
  synced: { timeMs: number; line: string }[]
  plain: string
  source: string
}
