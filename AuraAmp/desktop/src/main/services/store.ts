// Persistent library + settings — ports UserPreferences.kt, PlaylistManager.kt,
// FollowManager.kt, ListeningStatsManager.kt and DownloadManager.kt (metadata).
import Store from 'electron-store'
import type { LibraryState, Settings, Track, Playlist, RelatedArtist, ServerAccount } from '@shared/types'

const WEEK_MS = 7 * 24 * 60 * 60 * 1000

const defaults = {
  settings: {
    deezerArlToken: '',
    theme: 'dark',
    streamQuality: 'full',
    volume: 0.8,
    region: 'NO'
  } as Settings,
  library: {
    likedTrackIds: [],
    likedTracks: {},
    playlists: [],
    followedArtists: [],
    recentlyPlayed: [],
    downloads: {},
    servers: [],
    localTracks: [],
    stats: { totalPlaybackMs: 0, weekPlaybackMs: 0, weekStart: Date.now() }
  } as LibraryState
}

const store = new Store<typeof defaults>({ name: 'auraamp', defaults })

// ---- Settings ----
export function getSettings(): Settings {
  const s = store.get('settings')
  if (!s.auraConnectCode || !/^\d{6}$/.test(s.auraConnectCode)) {
    s.auraConnectCode = String(Math.floor(100000 + Math.random() * 900000))
    store.set('settings', s)
  }
  return s
}

/** This device's persistent 6-digit AuraConnect code. */
export function getAuraConnectCode(): string {
  return getSettings().auraConnectCode!
}
export function setSettings(patch: Partial<Settings>): Settings {
  const next = { ...store.get('settings'), ...patch }
  store.set('settings', next)
  return next
}

// ---- Library ----
export function getLibrary(): LibraryState {
  const lib = store.get('library')
  if (!lib.localTracks) lib.localTracks = []
  return lib
}

export function addLocalTracks(tracks: Track[]): LibraryState {
  const lib = getLibrary()
  const seen = new Set(lib.localTracks.map((t) => t.id))
  for (const t of tracks) {
    if (!seen.has(t.id)) {
      lib.localTracks.push(t)
      lib.likedTracks[t.id] = lib.likedTracks[t.id] ?? t
    }
  }
  return save(lib)
}

export function clearLocalTracks(): LibraryState {
  const lib = getLibrary()
  lib.localTracks = []
  return save(lib)
}
function save(lib: LibraryState): LibraryState {
  store.set('library', lib)
  return lib
}

export function toggleLike(track: Track): LibraryState {
  const lib = getLibrary()
  const liked = new Set(lib.likedTrackIds)
  if (liked.has(track.id)) {
    liked.delete(track.id)
    delete lib.likedTracks[track.id]
  } else {
    liked.add(track.id)
    lib.likedTracks[track.id] = { ...track, isLiked: true }
  }
  lib.likedTrackIds = [...liked]
  return save(lib)
}

export function isLiked(id: string): boolean {
  return getLibrary().likedTrackIds.includes(id)
}

// ---- Playlists ----
export function createPlaylist(name: string, description = ''): Playlist {
  const lib = getLibrary()
  const pl: Playlist = {
    id: `pl_${Date.now()}`,
    name,
    description,
    subtitle: 'Playlist',
    trackCount: 0,
    coverUrl: '',
    trackIds: [],
    createdAt: Date.now()
  }
  lib.playlists.unshift(pl)
  save(lib)
  return pl
}

/** Create a playlist pre-filled with tracks (used to save an album or a Deezer playlist as your own). */
export function createPlaylistWithTracks(name: string, description: string, tracks: Track[]): LibraryState {
  const lib = getLibrary()
  const pl: Playlist = {
    id: `pl_${Date.now()}`,
    name,
    description,
    subtitle: 'Playlist',
    trackCount: 0,
    coverUrl: '',
    trackIds: [],
    createdAt: Date.now()
  }
  for (const tr of tracks) {
    if (!pl.trackIds!.includes(tr.id)) pl.trackIds!.push(tr.id)
    lib.likedTracks[tr.id] = lib.likedTracks[tr.id] ?? tr
    if (!pl.coverUrl && tr.coverUrl) pl.coverUrl = tr.coverUrl
  }
  pl.trackCount = pl.trackIds!.length
  lib.playlists.unshift(pl)
  save(lib)
  return lib
}

export function renamePlaylist(id: string, name: string, description?: string): LibraryState {
  const lib = getLibrary()
  const pl = lib.playlists.find((p) => p.id === id)
  if (pl) {
    pl.name = name
    if (description !== undefined) pl.description = description
  }
  return save(lib)
}

export function deletePlaylist(id: string): LibraryState {
  const lib = getLibrary()
  lib.playlists = lib.playlists.filter((p) => p.id !== id)
  return save(lib)
}

export function addToPlaylist(id: string, track: Track): LibraryState {
  const lib = getLibrary()
  const pl = lib.playlists.find((p) => p.id === id)
  if (pl) {
    pl.trackIds = pl.trackIds ?? []
    if (!pl.trackIds.includes(track.id)) pl.trackIds.push(track.id)
    pl.trackCount = pl.trackIds.length
    if (!pl.coverUrl && track.coverUrl) pl.coverUrl = track.coverUrl
    lib.likedTracks[track.id] = lib.likedTracks[track.id] ?? track // keep a copy for resolution
  }
  return save(lib)
}

export function removeFromPlaylist(id: string, trackId: string): LibraryState {
  const lib = getLibrary()
  const pl = lib.playlists.find((p) => p.id === id)
  if (pl && pl.trackIds) {
    pl.trackIds = pl.trackIds.filter((t) => t !== trackId)
    pl.trackCount = pl.trackIds.length
  }
  return save(lib)
}

// ---- Follow ----
export function toggleFollow(artist: RelatedArtist): LibraryState {
  const lib = getLibrary()
  const exists = lib.followedArtists.some((a) => a.id === artist.id)
  lib.followedArtists = exists
    ? lib.followedArtists.filter((a) => a.id !== artist.id)
    : [artist, ...lib.followedArtists]
  return save(lib)
}

// ---- Recently played + stats ----
export function recordPlay(track: Track, playedMs: number): LibraryState {
  const lib = getLibrary()
  lib.recentlyPlayed = [track, ...lib.recentlyPlayed.filter((t) => t.id !== track.id)].slice(0, 50)
  const now = Date.now()
  if (now - lib.stats.weekStart > WEEK_MS) {
    lib.stats.weekStart = now
    lib.stats.weekPlaybackMs = 0
  }
  lib.stats.totalPlaybackMs += Math.max(0, playedMs)
  lib.stats.weekPlaybackMs += Math.max(0, playedMs)
  return save(lib)
}

// ---- Servers ----
export function upsertServer(acc: ServerAccount): LibraryState {
  const lib = getLibrary()
  lib.servers = [acc, ...lib.servers.filter((s) => s.id !== acc.id)]
  return save(lib)
}
export function removeServer(id: string): LibraryState {
  const lib = getLibrary()
  lib.servers = lib.servers.filter((s) => s.id !== id)
  return save(lib)
}

// ---- Downloads (metadata; file handled by downloads service) ----
export function recordDownload(track: Track, path: string): LibraryState {
  const lib = getLibrary()
  lib.downloads[track.id] = { track: { ...track, isDownloaded: true }, path, completedAt: Date.now() }
  return save(lib)
}
export function removeDownload(id: string): LibraryState {
  const lib = getLibrary()
  delete lib.downloads[id]
  return save(lib)
}
