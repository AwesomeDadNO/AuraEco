// Media-server connectors — ported from JellyfinManager/EmbyManager/PlexManager.kt
// Jellyfin and Emby share the same API surface; Plex uses its own.
import type { ServerAccount, Track } from '@shared/types'

const CLIENT = 'AuraAmp Desktop'
const DEVICE = 'AuraAmp'
const VERSION = '1.3.0'
const DEVICE_ID = 'auraamp-desktop-0001'

function embyAuthHeader(token?: string): Record<string, string> {
  const base = `MediaBrowser Client="${CLIENT}", Device="${DEVICE}", DeviceId="${DEVICE_ID}", Version="${VERSION}"`
  const h: Record<string, string> = { 'X-Emby-Authorization': base, 'Content-Type': 'application/json' }
  if (token) h['X-Emby-Token'] = token
  return h
}

/** Authenticate against a Jellyfin or Emby server; returns a usable ServerAccount with token + userId. */
export async function connectJellyfinEmby(
  kind: 'jellyfin' | 'emby',
  baseUrl: string,
  username: string,
  password: string
): Promise<ServerAccount> {
  const base = baseUrl.replace(/\/+$/, '')
  const res = await fetch(`${base}/Users/AuthenticateByName`, {
    method: 'POST',
    headers: embyAuthHeader(),
    body: JSON.stringify({ Username: username, Pw: password })
  })
  if (!res.ok) throw new Error(`${kind} auth failed (${res.status})`)
  const json: any = await res.json()
  return {
    id: `${kind}:${base}`,
    kind,
    name: json?.ServerName || json?.User?.Name || kind,
    baseUrl: base,
    username,
    token: json?.AccessToken,
    userId: json?.User?.Id
  }
}

function embyItemToTrack(base: string, token: string, userId: string, it: any): Track {
  const tag = it?.ImageTags?.Primary
  const cover = tag ? `${base}/Items/${it.Id}/Images/Primary?maxHeight=600&tag=${tag}` : ''
  const stream = `${base}/Audio/${it.Id}/universal?UserId=${userId}&api_key=${token}&MaxStreamingBitrate=320000&Container=mp3,aac,flac&TranscodingContainer=ts&AudioCodec=aac`
  return {
    id: `emby:${it.Id}`,
    title: it.Name ?? '',
    artist: (it.Artists && it.Artists[0]) || it.AlbumArtist || '',
    album: it.Album ?? '',
    coverUrl: cover,
    streamUrl: stream,
    origin: 'jellyfin',
    durationSeconds: it.RunTimeTicks ? Math.round(it.RunTimeTicks / 10_000_000) : 0
  }
}

export async function jellyfinEmbySongs(acc: ServerAccount, limit = 200): Promise<Track[]> {
  if (!acc.token || !acc.userId) return []
  const url = `${acc.baseUrl}/Users/${acc.userId}/Items?IncludeItemTypes=Audio&Recursive=true&SortBy=DateCreated&SortOrder=Descending&Limit=${limit}&Fields=Artists,Album,RunTimeTicks`
  const res = await fetch(url, { headers: embyAuthHeader(acc.token) })
  if (!res.ok) return []
  const json: any = await res.json()
  const items = json?.Items
  if (!Array.isArray(items)) return []
  return items.map((it) => embyItemToTrack(acc.baseUrl, acc.token!, acc.userId!, it))
}

/** Plex sign-in via plex.tv; returns an auth token stored on the account. */
export async function connectPlex(baseUrl: string, username: string, password: string): Promise<ServerAccount> {
  const base = baseUrl.replace(/\/+$/, '')
  const res = await fetch('https://plex.tv/api/v2/users/signin', {
    method: 'POST',
    headers: {
      Accept: 'application/json',
      'Content-Type': 'application/x-www-form-urlencoded',
      'X-Plex-Client-Identifier': DEVICE_ID,
      'X-Plex-Product': CLIENT,
      'X-Plex-Version': VERSION
    },
    body: new URLSearchParams({ login: username, password }).toString()
  })
  if (!res.ok) throw new Error(`Plex auth failed (${res.status})`)
  const json: any = await res.json()
  return { id: `plex:${base}`, kind: 'plex', name: 'Plex', baseUrl: base, username, token: json?.authToken }
}

export async function plexSongs(acc: ServerAccount, limit = 200): Promise<Track[]> {
  if (!acc.token) return []
  const res = await fetch(`${acc.baseUrl}/library/sections/all?type=10&X-Plex-Token=${acc.token}`, {
    headers: { Accept: 'application/json' }
  })
  if (!res.ok) return []
  const json: any = await res.json()
  const items = json?.MediaContainer?.Metadata
  if (!Array.isArray(items)) return []
  return items.slice(0, limit).map((it: any) => {
    const part = it?.Media?.[0]?.Part?.[0]?.key
    return {
      id: `plex:${it.ratingKey}`,
      title: it.title ?? '',
      artist: it.grandparentTitle ?? '',
      album: it.parentTitle ?? '',
      coverUrl: it.thumb ? `${acc.baseUrl}${it.thumb}?X-Plex-Token=${acc.token}` : '',
      streamUrl: part ? `${acc.baseUrl}${part}?X-Plex-Token=${acc.token}` : '',
      origin: 'plex',
      durationSeconds: it.duration ? Math.round(it.duration / 1000) : 0
    } as Track
  })
}

export async function serverSongs(acc: ServerAccount): Promise<Track[]> {
  if (acc.kind === 'amc') return (await import('./amc')).library(acc)
  return acc.kind === 'plex' ? plexSongs(acc) : jellyfinEmbySongs(acc)
}

// ----- Plex PIN (device-link) auth -----

const PLEX_HEADERS: Record<string, string> = {
  Accept: 'application/json',
  'X-Plex-Client-Identifier': DEVICE_ID,
  'X-Plex-Product': CLIENT,
  'X-Plex-Version': VERSION,
  'X-Plex-Device': DEVICE,
  'X-Plex-Device-Name': CLIENT,
  'X-Plex-Platform': 'Desktop'
}

/** Request a short link PIN (4-char code for plex.tv/link). Not a strong pin — that returns a long key. */
export async function plexPinStart(): Promise<{ id: number; code: string }> {
  const res = await fetch('https://plex.tv/api/v2/pins', { method: 'POST', headers: PLEX_HEADERS })
  if (!res.ok) throw new Error(`Plex PIN request failed (${res.status})`)
  const j: any = await res.json()
  return { id: j.id, code: j.code }
}

/** Poll a PIN; returns the authToken once the user has linked, else null. */
export async function plexPinCheck(id: number): Promise<string | null> {
  const res = await fetch(`https://plex.tv/api/v2/pins/${id}`, { headers: PLEX_HEADERS })
  if (!res.ok) return null
  const j: any = await res.json()
  return j.authToken || null
}

/** Find the first owned Plex Media Server and build a usable account from the token. */
export async function plexDiscover(token: string): Promise<ServerAccount | null> {
  const res = await fetch('https://plex.tv/api/v2/resources?includeHttps=1', {
    headers: { ...PLEX_HEADERS, 'X-Plex-Token': token }
  })
  if (!res.ok) return null
  const list: any[] = await res.json()
  const server = list.find((r) => r.provides?.includes('server') && r.owned)
  if (!server) return null
  const conn = (server.connections || []).find((c: any) => !c.relay && c.local) || (server.connections || [])[0]
  if (!conn) return null
  return {
    id: `plex:${conn.uri}`,
    kind: 'plex',
    name: server.name || 'Plex',
    baseUrl: String(conn.uri).replace(/\/+$/, ''),
    token
  }
}
