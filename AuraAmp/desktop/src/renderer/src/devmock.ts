// Dev-only mock of window.aura so the renderer can be previewed in a plain browser
// (outside Electron) for visual/design iteration. In Electron, window.aura already exists,
// so this no-ops. Sample content mirrors the reference design images.
import type { Track, LibraryState, Settings } from '@shared/types'

function t(id: string, title: string, artist: string, album = '', cover = '', dur = 210): Track {
  return { id, title, artist, album: album || title, coverUrl: cover, origin: 'deezer', durationSeconds: dur, previewUrl: '' }
}

// Placeholder cover art with depth (diagonal gradient + soft highlight) so the preview
// reads like real artwork. Real covers come from Deezer in the running app.
function cov(a: string, b: string): string {
  return (
    'data:image/svg+xml;utf8,' +
    encodeURIComponent(
      `<svg xmlns="http://www.w3.org/2000/svg" width="400" height="400"><defs>` +
        `<linearGradient id="g" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="${a}"/><stop offset="1" stop-color="${b}"/></linearGradient>` +
        `<radialGradient id="h" cx="0.3" cy="0.25" r="0.8"><stop offset="0" stop-color="#ffffff" stop-opacity="0.35"/><stop offset="0.5" stop-color="#ffffff" stop-opacity="0"/></radialGradient></defs>` +
        `<rect width="400" height="400" fill="url(#g)"/><rect width="400" height="400" fill="url(#h)"/>` +
        `<circle cx="300" cy="320" r="150" fill="${a}" opacity="0.35"/></svg>`
    )
  )
}

const liked: Track[] = [
  t('l1', 'Zane Eclipse', 'Solar Flare', 'Solar Flare', cov('#ff5ea0', '#8a1f54')),
  t('l2', 'Crimson Skies', 'Aria Moon', 'Aria Moon', cov('#e8622d', '#7a3415')),
  t('l3', 'Fall Apart', 'Post Malone', 'Hollywood', cov('#d94f6a', '#3a1f2a')),
  t('l4', 'Short Circuit', 'Ryan Crest', 'Voltage', cov('#e8a42d', '#7a5415')),
  t('l5', 'Richter', 'Drakeo', 'Seismic', cov('#2d5de8', '#15297a')),
  t('l6', 'Neon Pulse', 'Lyria', 'Neon', cov('#e82db8', '#7a1560'))
]

const releases: Track[] = [
  { ...t('r1', 'Echoes of Tomorrow', 'Kade Horizon', 'Echoes of Tomorrow', cov('#3a5a52', '#16231f')), isAlbum: true },
  { ...t('r2', 'Neon Dreams', 'Kade Horizon', 'Neon Dreams', cov('#e82d6a', '#7a1538')), isAlbum: true },
  { ...t('r3', 'Fall Apart', 'Kade Horizon', 'Fall Apart', cov('#3a3f45', '#15171a')), isAlbum: true },
  { ...t('r4', 'Solar Flare', 'Kade Horizon', 'Solar Flare', cov('#2d6ae8', '#15317a')), isAlbum: true }
]

const popular: Track[] = [
  t('p1', 'Fall Apart', 'Kade Horizon', 'Echoes of Tomorrow', cov('#e82d6a', '#7a1538'), 237),
  t('p2', 'Neon Dreams', 'Kade Horizon', 'Neon Dreams', cov('#2d6ae8', '#15317a'), 231),
  t('p3', 'Solar Flare', 'Kade Horizon', 'Solar Flare', cov('#3a3f45', '#15171a'), 245)
]

const HERO_COVER = cov('#a9cfc4', '#1b3a33')
const trending: Track[] = [
  { ...t('h1', 'Echoes of Tomorrow', 'Kade Horizon', 'Echoes of Tomorrow', HERO_COVER, 237) },
  ...popular,
  ...liked
]

const settings: Settings = { deezerArlToken: '', theme: 'dark', streamQuality: 'preview', volume: 0.7, region: 'NO' }

const library: LibraryState = {
  likedTrackIds: liked.map((x) => x.id),
  likedTracks: Object.fromEntries(liked.map((x) => [x.id, { ...x, isLiked: true }])),
  playlists: [
    { id: 'pl1', name: 'Late Night Drive', subtitle: 'Playlist', description: 'Atmospheric electronic and alt finds for after dark drives.', trackCount: 48, coverUrl: cov('#1f3a4a', '#0d1a22'), trackIds: liked.map((x) => x.id) }
  ],
  followedArtists: [],
  recentlyPlayed: popular,
  downloads: {},
  servers: [],
  localTracks: [],
  stats: { totalPlaybackMs: 72_000_000, weekPlaybackMs: 18_000_000, weekStart: Date.now() }
}

export function installDevMock(): void {
  if ((window as any).aura) return
  const api: any = {
    window: { minimize() {}, maximize() {}, close() {}, onState: () => () => {} },
    home: {
      hero: async () => trending.filter((x) => !x.isAlbum),
      trending: async () => trending,
      playlistForYou: async () => [
        { title: 'Top Hits', tracks: liked },
        { title: 'Déjàvu', tracks: popular },
        { title: 'Popular', tracks: liked },
        { title: 'Trending', tracks: popular }
      ],
      latest: async () => releases,
      itunesSongs: async () => liked,
      itunesAlbums: async () => releases,
      top50: async () => liked,
      recommend: async () => trending
    },
    deezer: {
      search: async () => liked,
      searchArtists: async () => [],
      searchAlbums: async () => releases,
      artistInfo: async () => ({ id: 'a1', name: 'Kade Horizon', picture: cov('#1f3a35', '#0d1714'), fans: 12500, albumCount: 18 }),
      artistTop: async () => popular.concat(liked),
      artistReleases: async () => releases.map((r) => ({ id: r.id, title: r.title, artist: r.artist, cover: r.coverUrl || '', releaseDate: '2024', type: r.id === 'r2' || r.id === 'r3' ? 'single' : 'ep', fans: 0 })),
      relatedArtists: async () => [],
      findArtist: async () => ({ id: 'a1', picture: cov('#1f3a35', '#0d1714') }),
      albumInfo: async () => ({ id: 'r1', title: 'Echoes of Tomorrow', artist: 'Kade Horizon', artistPicture: '', cover: cov('#3a5a52', '#16231f'), releaseDate: '2024', type: 'ep', trackCount: 8, durationSeconds: 1800, label: 'Aura' }),
      albumTracks: async () => popular.concat(liked),
      albumIdOfTrack: async () => 'r1',
      parsePlaylistId: async (v: string) => (/(\d{3,})/.exec(v)?.[1] ?? '908622995'),
      playlistInfo: async () => ({ id: '908622995', title: 'Deezer Hits', cover: cov('#2d6ae8', '#15317a'), trackCount: liked.length, creator: 'Deezer' }),
      playlistTracks: async () => liked
    },
    play: { resolve: async () => '' },
    lyrics: { get: async () => ({ synced: [], plain: '', source: '' }) },
    settings: { get: async () => settings, set: async (p: any) => Object.assign(settings, p), validateArl: async () => false },
    library: {
      get: async () => library,
      toggleLike: async () => library,
      createPlaylist: async () => library.playlists[0],
      renamePlaylist: async () => library,
      deletePlaylist: async () => library,
      addToPlaylist: async () => library,
      removeFromPlaylist: async () => library,
      toggleFollow: async () => library,
      recordPlay: async () => library,
      createPlaylistWithTracks: async (name: string) => {
        library.playlists.unshift({ id: 'pl_' + Date.now(), name, subtitle: 'Playlist', trackCount: liked.length, coverUrl: liked[0].coverUrl, trackIds: liked.map((x) => x.id) })
        return library
      }
    },
    servers: { connect: async () => ({}), songs: async () => [], remove: async () => library },
    plex: {
      pinStart: async () => ({ id: 1, code: 'ABCD' }),
      pinCheck: async () => null,
      discover: async () => null
    },
    amc: {
      discover: async () => [{ serverId: 'amc-1', name: 'Living Room AMC', base: 'http://192.168.1.50:8484' }],
      info: async () => ({ server_id: 'amc-1', server_name: 'Living Room AMC' }),
      claim: async () => ({ id: 'amc:amc-1', kind: 'amc', name: 'Living Room AMC', baseUrl: 'http://192.168.1.50:8484', token: 'amc_demo' })
    },
    auraconnect: {
      code: async () => '428731',
      send: async () => ({ ok: false, message: 'Preview — no device on this network' }),
      onReceived: () => () => {}
    },
    local: { pickAndScan: async () => [], clear: async () => library },
    downloads: { start: async () => ({ ok: false }), remove: async () => library, onProgress: () => () => {} }
  }
  ;(window as any).aura = api
  // Seed a now-playing track so the Top Hits card + player bar match the images.
  ;(window as any).__auraPreviewTrack = t('np', 'Neon Dreams', 'Lynora', 'Neon Dreams', cov('#e82d8a', '#5a1540'), 234)
}
