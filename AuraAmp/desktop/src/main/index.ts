import { app, shell, BrowserWindow, ipcMain, nativeImage } from 'electron'
import { join } from 'path'
import * as deezer from './services/deezer'
import * as repo from './services/musicRepository'
import * as eclipse from './services/eclipse'
import * as servers from './services/servers'
import * as lyrics from './services/lyrics'
import * as storeSvc from './services/store'
import * as auraconnect from './services/auraconnect'
import { downloadTrack } from './services/downloads'
import type { ServerAccount, Track } from '@shared/types'

let mainWindow: BrowserWindow | null = null

function createWindow(): void {
  mainWindow = new BrowserWindow({
    width: 1360,
    height: 860,
    minWidth: 1040,
    minHeight: 680,
    show: false,
    backgroundColor: '#0c0f0d',
    titleBarStyle: process.platform === 'darwin' ? 'hiddenInset' : 'default',
    frame: process.platform === 'darwin',
    webPreferences: {
      preload: join(__dirname, '../preload/index.js'),
      sandbox: false,
      contextIsolation: true
    }
  })

  mainWindow.on('ready-to-show', () => mainWindow?.show())
  mainWindow.webContents.setWindowOpenHandler((details) => {
    shell.openExternal(details.url)
    return { action: 'deny' }
  })

  // Forward maximize state for custom window controls
  const notify = () => mainWindow?.webContents.send('window:state', { maximized: mainWindow?.isMaximized() })
  mainWindow.on('maximize', notify)
  mainWindow.on('unmaximize', notify)

  if (process.env['ELECTRON_RENDERER_URL']) {
    mainWindow.loadURL(process.env['ELECTRON_RENDERER_URL'])
  } else {
    mainWindow.loadFile(join(__dirname, '../renderer/index.html'))
  }
}

app.whenReady().then(() => {
  registerIpc()
  // AuraConnect receiver: always listening so other devices can push by our 6-digit code.
  try {
    auraconnect.startReceiver((payload) => {
      mainWindow?.webContents.send('auraconnect:received', payload)
    })
  } catch {
    /* non-fatal */
  }
  createWindow()
  app.on('activate', () => {
    if (BrowserWindow.getAllWindows().length === 0) createWindow()
  })
})

app.on('window-all-closed', () => {
  if (process.platform !== 'darwin') app.quit()
})

function ok<T>(data: T) {
  return { ok: true as const, data }
}
function fail(message: string) {
  return { ok: false as const, error: message }
}

function registerIpc(): void {
  const h = (channel: string, fn: (...args: any[]) => Promise<any> | any) =>
    ipcMain.handle(channel, async (_e, ...args) => {
      try {
        return ok(await fn(...args))
      } catch (err: any) {
        return fail(err?.message ?? String(err))
      }
    })

  // ---- Window controls ----
  ipcMain.on('window:minimize', () => mainWindow?.minimize())
  ipcMain.on('window:maximize', () => (mainWindow?.isMaximized() ? mainWindow?.unmaximize() : mainWindow?.maximize()))
  ipcMain.on('window:close', () => mainWindow?.close())

  // ---- Home / discovery ----
  h('home:hero', () => repo.heroRecommendations())
  h('home:trending', () => repo.trending())
  h('home:playlistForYou', () => repo.playlistForYou())
  h('home:latest', (region: string) => repo.latestReleases(region))
  h('home:itunesSongs', (region: string) => repo.iTunesSongs(region))
  h('home:itunesAlbums', (region: string) => repo.iTunesAlbums(region))
  h('home:top50', (region: string, albums: boolean) => repo.top50(region, albums))
  h('home:recommend', (seeds: string[]) => repo.auraRecommendations(seeds))

  // ---- Deezer entities ----
  h('deezer:search', (q: string) => deezer.search(q))
  h('deezer:searchArtists', (q: string) => deezer.searchArtists(q))
  h('deezer:searchAlbums', (q: string) => deezer.searchAlbums(q))
  h('deezer:artistInfo', (id: string) => deezer.artistInfo(id))
  h('deezer:artistTop', (id: string, limit: number) => deezer.artistTop(id, limit))
  h('deezer:artistReleases', (id: string, name: string) => deezer.artistReleases(id, name))
  h('deezer:relatedArtists', (id: string) => deezer.relatedArtists(id))
  h('deezer:findArtist', (name: string) => deezer.findArtist(name))
  h('deezer:albumInfo', (id: string) => deezer.albumInfo(id))
  h('deezer:albumTracks', (id: string, cover: string) => deezer.albumTracks(id, cover))
  h('deezer:albumIdOfTrack', (id: string) => deezer.albumIdOfTrack(id))
  h('deezer:parsePlaylistId', (input: string) => deezer.parsePlaylistId(input))
  h('deezer:playlistInfo', (id: string) => deezer.playlistInfo(id))
  h('deezer:playlistTracks', (id: string, cover: string) => deezer.playlistTracks(id, cover))

  // ---- Playback resolution ----
  h('play:resolve', async (track: Track) => {
    const s = storeSvc.getSettings()
    const fallback = track.previewUrl || ''
    if (track.streamUrl) return track.streamUrl // server-origin tracks carry a direct URL
    if (s.streamQuality === 'full' && s.deezerArlToken) {
      return eclipse.resolveFullStream(s.deezerArlToken, track, fallback)
    }
    return fallback
  })

  // ---- Lyrics ----
  h('lyrics:get', (track: Track) => lyrics.fetchLyrics(track))

  // ---- Settings ----
  h('settings:get', () => storeSvc.getSettings())
  h('settings:set', (patch: any) => storeSvc.setSettings(patch))
  h('settings:validateArl', (arl: string) => eclipse.validateArl(arl))

  // ---- Library ----
  h('library:get', () => storeSvc.getLibrary())
  h('library:toggleLike', (track: Track) => storeSvc.toggleLike(track))
  h('library:createPlaylist', (name: string, desc: string) => storeSvc.createPlaylist(name, desc))
  h('library:renamePlaylist', (id: string, name: string, desc: string) => storeSvc.renamePlaylist(id, name, desc))
  h('library:deletePlaylist', (id: string) => storeSvc.deletePlaylist(id))
  h('library:addToPlaylist', (id: string, track: Track) => storeSvc.addToPlaylist(id, track))
  h('library:removeFromPlaylist', (id: string, trackId: string) => storeSvc.removeFromPlaylist(id, trackId))
  h('library:toggleFollow', (artist: any) => storeSvc.toggleFollow(artist))
  h('library:recordPlay', (track: Track, ms: number) => storeSvc.recordPlay(track, ms))
  h('library:createPlaylistWithTracks', (name: string, desc: string, tracks: Track[]) =>
    storeSvc.createPlaylistWithTracks(name, desc, tracks)
  )

  // ---- Servers ----
  h('servers:connect', async (kind: string, baseUrl: string, user: string, pass: string) => {
    const acc =
      kind === 'plex'
        ? await servers.connectPlex(baseUrl, user, pass)
        : await servers.connectJellyfinEmby(kind as 'jellyfin' | 'emby', baseUrl, user, pass)
    storeSvc.upsertServer(acc)
    return acc
  })
  h('servers:songs', (acc: ServerAccount) => servers.serverSongs(acc))
  h('servers:remove', (id: string) => storeSvc.removeServer(id))

  // ---- Plex PIN (device link) ----
  h('plex:pinStart', () => servers.plexPinStart())
  h('plex:pinCheck', (id: number) => servers.plexPinCheck(id))
  h('plex:discover', async (token: string) => {
    const acc = await servers.plexDiscover(token)
    if (acc) storeSvc.upsertServer(acc)
    return acc
  })

  // ---- AuraMusicEngine = AuraMusic Companion (AMC) server ----
  h('amc:discover', async () => (await import('./services/amc')).discover())
  h('amc:info', async (base: string) => (await import('./services/amc')).info(base))
  h('amc:claim', async (base: string, code: string) => {
    const amc = await import('./services/amc')
    const acc = await amc.claim(base, code)
    storeSvc.upsertServer(acc)
    return acc
  })

  // ---- AuraConnect (6-digit code) ----
  h('auraconnect:code', () => storeSvc.getAuraConnectCode())
  h('auraconnect:send', (code: string, payload: any) => auraconnect.send(code, payload))

  // ---- Local music ----
  h('local:pickAndScan', async () => {
    const tracks = await (await import('./services/localmusic')).pickAndScan()
    if (tracks.length) storeSvc.addLocalTracks(tracks)
    return tracks
  })
  h('local:clear', () => storeSvc.clearLocalTracks())

  // ---- Downloads ----
  h('downloads:start', async (track: Track) => {
    const s = storeSvc.getSettings()
    const url = track.streamUrl || (await eclipse.resolveFullStream(s.deezerArlToken, track, track.previewUrl || ''))
    return downloadTrack(track, url)
  })
  h('downloads:remove', (id: string) => storeSvc.removeDownload(id))
}
