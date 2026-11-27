// Deezer client — ported from com.aura.amp.repository.DeezerApi.kt
// Deezer's public API needs no key. All requests run in the main process (no browser CORS).
import { httpJson, enc } from './http'
import type { Track, ArtistInfo, AlbumInfo, RelatedArtist, Release } from '@shared/types'

const BASE = 'https://api.deezer.com'

function clamp(n: number, lo: number, hi: number): number {
  return Math.max(lo, Math.min(hi, n))
}

function parseTracks(json: any, fallbackCover = ''): Track[] {
  const out: Track[] = []
  const data = json?.data
  if (!Array.isArray(data)) return out
  for (const item of data) {
    const album = item.album
    const artist = item.artist
    const cover = (album?.cover_medium || '') || fallbackCover
    out.push({
      id: String(item.id ?? ''),
      title: item.title ?? '',
      artist: artist?.name ?? '',
      album: album?.title ?? '',
      coverUrl: cover,
      previewUrl: item.preview ?? '',
      origin: 'deezer',
      durationSeconds: item.duration ?? 0
    })
  }
  return out
}

export async function chartTracks(chartId: string, limit = 50): Promise<Track[]> {
  const json = await httpJson(`${BASE}/chart/${chartId}/tracks?limit=${clamp(limit, 1, 50)}`)
  return parseTracks(json)
}

export async function chartAlbums(chartId: string, limit = 50): Promise<Track[]> {
  const json = await httpJson(`${BASE}/chart/${chartId}/albums?limit=${clamp(limit, 1, 50)}`)
  const out: Track[] = []
  const data = json?.data
  if (!Array.isArray(data)) return out
  for (const album of data.slice(0, limit)) {
    out.push({
      id: String(album.id ?? ''),
      title: album.title ?? '',
      artist: album.artist?.name ?? '',
      album: album.title ?? '',
      coverUrl: album.cover_xl || album.cover_big || album.cover_medium || '',
      origin: 'deezer',
      isAlbum: true
    })
  }
  return out
}

export async function artistRadio(id: string, limit = 50, fallbackCover = ''): Promise<Track[]> {
  const json = await httpJson(`${BASE}/artist/${id}/radio?limit=${clamp(limit, 1, 50)}`)
  return parseTracks(json, fallbackCover)
}

export async function chartArtists(chartId = '0', limit = 12): Promise<RelatedArtist[]> {
  const json = await httpJson(`${BASE}/chart/${chartId}/artists?limit=${clamp(limit, 1, 50)}`)
  const out: RelatedArtist[] = []
  const data = json?.data
  if (!Array.isArray(data)) return out
  for (const a of data.slice(0, limit)) {
    out.push({ id: String(a.id ?? ''), name: a.name ?? '', picture: a.picture_medium ?? '' })
  }
  return out
}

export async function findArtist(name: string): Promise<{ id: string; picture: string } | null> {
  const json = await httpJson(`${BASE}/search/artist?q=${enc(name)}`)
  const data = json?.data
  if (!Array.isArray(data) || data.length === 0) return null
  const lower = name.toLowerCase()
  let best = data.find((a: any) => (a.name ?? '').toLowerCase() === lower)
  if (!best) best = data.find((a: any) => (a.name ?? '').toLowerCase().startsWith(lower))
  if (!best) best = data[0]
  return { id: String(best.id ?? ''), picture: best.picture_medium ?? '' }
}

export async function findArtistId(name: string): Promise<string | null> {
  return (await findArtist(name))?.id ?? null
}

export async function artistInfo(id: string): Promise<ArtistInfo | null> {
  const a = await httpJson(`${BASE}/artist/${id}`)
  if (!a || a.error) return null
  return {
    id: String(a.id ?? ''),
    name: a.name ?? '',
    picture: a.picture_xl || a.picture_big || '',
    fans: a.nb_fan ?? 0,
    albumCount: a.nb_album ?? 0
  }
}

export async function artistTop(id: string, limit = 25): Promise<Track[]> {
  return parseTracks(await httpJson(`${BASE}/artist/${id}/top?limit=${limit}`))
}

export async function artistReleases(id: string, artistName: string): Promise<Release[]> {
  const out: Release[] = []
  let url: string | null = `${BASE}/artist/${id}/albums?limit=100`
  let pages = 0
  while (url && pages++ < 5) {
    const o: any = await httpJson(url)
    const data = o?.data
    if (!Array.isArray(data)) break
    for (const al of data) {
      out.push({
        id: String(al.id ?? ''),
        title: al.title ?? '',
        artist: artistName,
        cover: al.cover_big || al.cover_medium || '',
        releaseDate: al.release_date ?? '',
        type: al.record_type ?? 'album',
        fans: al.fans ?? 0
      })
    }
    url = typeof o?.next === 'string' && o.next.startsWith('http') ? o.next : null
  }
  const seen = new Set<string>()
  return out
    .filter((r) => (seen.has(r.id) ? false : (seen.add(r.id), true)))
    .sort((a, b) => (b.releaseDate || '').localeCompare(a.releaseDate || ''))
}

export async function relatedArtists(id: string): Promise<RelatedArtist[]> {
  const json = await httpJson(`${BASE}/artist/${id}/related?limit=20`)
  const out: RelatedArtist[] = []
  const data = json?.data
  if (!Array.isArray(data)) return out
  for (const a of data) out.push({ id: String(a.id ?? ''), name: a.name ?? '', picture: a.picture_medium ?? '' })
  return out
}

export async function albumInfo(albumId: string): Promise<AlbumInfo | null> {
  const a = await httpJson(`${BASE}/album/${albumId}`)
  if (!a || a.error) return null
  return {
    id: String(a.id ?? ''),
    title: a.title ?? '',
    artist: a.artist?.name ?? '',
    artistPicture: a.artist?.picture_medium ?? '',
    cover: a.cover_xl || a.cover_big || '',
    releaseDate: a.release_date ?? '',
    type: a.record_type ?? 'album',
    trackCount: a.nb_tracks ?? 0,
    durationSeconds: a.duration ?? 0,
    label: a.label ?? ''
  }
}

export async function albumTracks(albumId: string, fallbackCover = ''): Promise<Track[]> {
  return parseTracks(await httpJson(`${BASE}/album/${albumId}/tracks`), fallbackCover)
}

export async function albumIdOfTrack(trackId: string): Promise<string | null> {
  const json = await httpJson(`${BASE}/track/${trackId}`)
  const id = json?.album?.id
  return id ? String(id) : null
}

export async function search(query: string, limit = 40): Promise<Track[]> {
  return parseTracks(await httpJson(`${BASE}/search?q=${enc(query)}&limit=${limit}`))
}

export async function searchArtists(query: string, limit = 12): Promise<RelatedArtist[]> {
  const json = await httpJson(`${BASE}/search/artist?q=${enc(query)}&limit=${limit}`)
  const out: RelatedArtist[] = []
  const data = json?.data
  if (!Array.isArray(data)) return out
  for (const a of data) out.push({ id: String(a.id ?? ''), name: a.name ?? '', picture: a.picture_medium ?? '' })
  return out
}

export async function searchAlbums(query: string, limit = 12): Promise<Track[]> {
  const json = await httpJson(`${BASE}/search/album?q=${enc(query)}&limit=${limit}`)
  const out: Track[] = []
  const data = json?.data
  if (!Array.isArray(data)) return out
  for (const al of data) {
    out.push({
      id: String(al.id ?? ''),
      title: al.title ?? '',
      artist: al.artist?.name ?? '',
      album: al.title ?? '',
      coverUrl: al.cover_big || al.cover_medium || '',
      origin: 'deezer',
      isAlbum: true
    })
  }
  return out
}

export async function searchBestTrack(title: string, artist: string): Promise<Track | null> {
  return (await search(`${artist} ${title}`, 5))[0] ?? null
}

// ----- Deezer playlists (to save as your own) -----

export interface DeezerPlaylist {
  id: string
  title: string
  cover: string
  trackCount: number
  creator: string
}

/** Extract a numeric Deezer playlist id from a raw id or a deezer.com URL. */
export function parsePlaylistId(input: string): string | null {
  const s = input.trim()
  if (/^\d+$/.test(s)) return s
  const m = s.match(/playlist[/:](\d+)/i) || s.match(/(\d{6,})/)
  return m ? m[1] : null
}

export async function playlistInfo(id: string): Promise<DeezerPlaylist | null> {
  const a = await httpJson(`${BASE}/playlist/${id}`)
  if (!a || a.error) return null
  return {
    id: String(a.id ?? id),
    title: a.title ?? 'Playlist',
    cover: a.picture_xl || a.picture_big || a.picture_medium || '',
    trackCount: a.nb_tracks ?? 0,
    creator: a.creator?.name ?? ''
  }
}

export async function playlistTracks(id: string, fallbackCover = ''): Promise<Track[]> {
  const out: Track[] = []
  let url: string | null = `${BASE}/playlist/${id}/tracks?limit=100`
  let pages = 0
  while (url && pages++ < 20) {
    const o: any = await httpJson(url)
    const page = parseTracks(o, fallbackCover)
    out.push(...page)
    url = typeof o?.next === 'string' && o.next.startsWith('http') ? o.next : null
  }
  return out
}
