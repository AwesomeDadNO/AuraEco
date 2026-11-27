import { contextBridge, ipcRenderer } from 'electron'
import type {
  Track,
  Playlist,
  ArtistInfo,
  AlbumInfo,
  RelatedArtist,
  Release,
  LibraryState,
  Settings,
  ServerAccount,
  LyricsResult
} from '@shared/types'

type Res<T> = { ok: true; data: T } | { ok: false; error: string }

async function invoke<T>(channel: string, ...args: any[]): Promise<T> {
  const res: Res<T> = await ipcRenderer.invoke(channel, ...args)
  if (!res.ok) throw new Error(res.error)
  return res.data
}

const api = {
  window: {
    minimize: () => ipcRenderer.send('window:minimize'),
    maximize: () => ipcRenderer.send('window:maximize'),
    close: () => ipcRenderer.send('window:close'),
    onState: (cb: (s: { maximized: boolean }) => void) => {
      const l = (_e: any, s: any) => cb(s)
      ipcRenderer.on('window:state', l)
      return () => ipcRenderer.removeListener('window:state', l)
    }
  },
  home: {
    hero: () => invoke<Track[]>('home:hero'),
    trending: () => invoke<Track[]>('home:trending'),
    playlistForYou: () => invoke<{ title: string; tracks: Track[] }[]>('home:playlistForYou'),
    latest: (region: string) => invoke<Track[]>('home:latest', region),
    itunesSongs: (region: string) => invoke<Track[]>('home:itunesSongs', region),
    itunesAlbums: (region: string) => invoke<Track[]>('home:itunesAlbums', region),
    top50: (region: string, albums: boolean) => invoke<Track[]>('home:top50', region, albums),
    recommend: (seeds: string[]) => invoke<Track[]>('home:recommend', seeds)
  },
  deezer: {
    search: (q: string) => invoke<Track[]>('deezer:search', q),
    searchArtists: (q: string) => invoke<RelatedArtist[]>('deezer:searchArtists', q),
    searchAlbums: (q: string) => invoke<Track[]>('deezer:searchAlbums', q),
    artistInfo: (id: string) => invoke<ArtistInfo | null>('deezer:artistInfo', id),
    artistTop: (id: string, limit = 25) => invoke<Track[]>('deezer:artistTop', id, limit),
    artistReleases: (id: string, name: string) => invoke<Release[]>('deezer:artistReleases', id, name),
    relatedArtists: (id: string) => invoke<RelatedArtist[]>('deezer:relatedArtists', id),
    findArtist: (name: string) => invoke<{ id: string; picture: string } | null>('deezer:findArtist', name),
    albumInfo: (id: string) => invoke<AlbumInfo | null>('deezer:albumInfo', id),
    albumTracks: (id: string, cover = '') => invoke<Track[]>('deezer:albumTracks', id, cover),
    albumIdOfTrack: (id: string) => invoke<string | null>('deezer:albumIdOfTrack', id),
    parsePlaylistId: (input: string) => invoke<string | null>('deezer:parsePlaylistId', input),
    playlistInfo: (id: string) =>
      invoke<{ id: string; title: string; cover: string; trackCount: number; creator: string } | null>('deezer:playlistInfo', id),
    playlistTracks: (id: string, cover = '') => invoke<Track[]>('deezer:playlistTracks', id, cover)
  },
  play: {
    resolve: (track: Track) => invoke<string>('play:resolve', track)
  },
  lyrics: {
    get: (track: Track) => invoke<LyricsResult>('lyrics:get', track)
  },
  settings: {
    get: () => invoke<Settings>('settings:get'),
    set: (patch: Partial<Settings>) => invoke<Settings>('settings:set', patch),
    validateArl: (arl: string) => invoke<boolean>('settings:validateArl', arl)
  },
  library: {
    get: () => invoke<LibraryState>('library:get'),
    toggleLike: (track: Track) => invoke<LibraryState>('library:toggleLike', track),
    createPlaylist: (name: string, desc = '') => invoke<Playlist>('library:createPlaylist', name, desc),
    renamePlaylist: (id: string, name: string, desc = '') => invoke<LibraryState>('library:renamePlaylist', id, name, desc),
    deletePlaylist: (id: string) => invoke<LibraryState>('library:deletePlaylist', id),
    addToPlaylist: (id: string, track: Track) => invoke<LibraryState>('library:addToPlaylist', id, track),
    removeFromPlaylist: (id: string, trackId: string) => invoke<LibraryState>('library:removeFromPlaylist', id, trackId),
    toggleFollow: (artist: RelatedArtist) => invoke<LibraryState>('library:toggleFollow', artist),
    recordPlay: (track: Track, ms: number) => invoke<LibraryState>('library:recordPlay', track, ms),
    createPlaylistWithTracks: (name: string, desc: string, tracks: Track[]) =>
      invoke<LibraryState>('library:createPlaylistWithTracks', name, desc, tracks)
  },
  servers: {
    connect: (kind: string, baseUrl: string, user: string, pass: string) =>
      invoke<ServerAccount>('servers:connect', kind, baseUrl, user, pass),
    songs: (acc: ServerAccount) => invoke<Track[]>('servers:songs', acc),
    remove: (id: string) => invoke<LibraryState>('servers:remove', id)
  },
  plex: {
    pinStart: () => invoke<{ id: number; code: string }>('plex:pinStart'),
    pinCheck: (id: number) => invoke<string | null>('plex:pinCheck', id),
    discover: (token: string) => invoke<ServerAccount | null>('plex:discover', token)
  },
  amc: {
    discover: () => invoke<{ serverId: string; name: string; base: string }[]>('amc:discover'),
    info: (base: string) => invoke<{ server_id: string; server_name: string } | null>('amc:info', base),
    claim: (base: string, code: string) => invoke<ServerAccount>('amc:claim', base, code)
  },
  auraconnect: {
    code: () => invoke<string>('auraconnect:code'),
    send: (code: string, payload: { arl?: string; playlists?: { name: string; description?: string; tracks: Track[] }[] }) =>
      invoke<{ ok: boolean; message: string }>('auraconnect:send', code, payload),
    onReceived: (cb: (p: any) => void) => {
      const l = (_e: any, p: any) => cb(p)
      ipcRenderer.on('auraconnect:received', l)
      return () => ipcRenderer.removeListener('auraconnect:received', l)
    }
  },
  local: {
    pickAndScan: () => invoke<Track[]>('local:pickAndScan'),
    clear: () => invoke<LibraryState>('local:clear')
  },
  downloads: {
    start: (track: Track) => invoke<{ ok: boolean; path?: string }>('downloads:start', track),
    remove: (id: string) => invoke<LibraryState>('downloads:remove', id),
    onProgress: (cb: (p: { id: string; progress: number }) => void) => {
      const l = (_e: any, p: any) => cb(p)
      ipcRenderer.on('download:progress', l)
      return () => ipcRenderer.removeListener('download:progress', l)
    }
  }
}

export type AuraApi = typeof api

contextBridge.exposeInMainWorld('aura', api)
