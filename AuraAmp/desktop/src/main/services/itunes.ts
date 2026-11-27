// iTunes RSS charts — ported from MusicRepository.fetchiTunesTopSongs/Albums (Norway by default).
// Each entry is mapped to a Deezer track/album so it plays full-length (keeping the hi-res iTunes cover).
import { httpJson } from './http'
import { searchBestTrack, searchAlbums } from './deezer'
import type { Track } from '@shared/types'

function hiRes(url: string): string {
  return url.replace('170x170bb', '600x600bb')
}

export async function topSongs(region = 'no', limit = 10): Promise<Track[]> {
  const json = await httpJson(`https://itunes.apple.com/${region}/rss/topsongs/limit=${limit}/json`)
  const entries = json?.feed?.entry
  if (!Array.isArray(entries)) return []
  const out: Track[] = []
  for (const entry of entries) {
    const idStr = entry.id?.attributes?.['im:id'] ?? ''
    const title = entry['im:name']?.label ?? 'Untitled'
    const artist = entry['im:artist']?.label ?? 'Unknown Artist'
    const images = entry['im:image']
    const cover = Array.isArray(images) ? hiRes(images[images.length - 1]?.label ?? '') : ''
    const deezer = await searchBestTrack(title, artist)
    if (deezer) out.push({ ...deezer, coverUrl: cover || deezer.coverUrl })
    else out.push({ id: idStr, title, artist, coverUrl: cover, origin: 'itunes' })
  }
  return out
}

export async function topAlbums(region = 'no', limit = 10): Promise<Track[]> {
  const json = await httpJson(`https://itunes.apple.com/${region}/rss/topalbums/limit=${limit}/json`)
  const entries = json?.feed?.entry
  if (!Array.isArray(entries)) return []
  const out: Track[] = []
  for (const entry of entries) {
    const idStr = entry.id?.attributes?.['im:id'] ?? ''
    const title = entry['im:name']?.label ?? 'Untitled Album'
    const artist = entry['im:artist']?.label ?? 'Unknown Artist'
    const images = entry['im:image']
    const cover = Array.isArray(images) ? hiRes(images[images.length - 1]?.label ?? '') : ''
    const matches = await searchAlbums(`${artist} ${title}`, 1)
    const dz = matches[0]
    if (dz) out.push({ id: dz.id, title, artist, album: title, coverUrl: cover || dz.coverUrl, origin: 'deezer', isAlbum: true })
    else out.push({ id: idStr, title, artist, album: title, coverUrl: cover, origin: 'itunes', isAlbum: true })
  }
  return out
}
