import { useMemo, type JSX } from 'react'
import { useStore } from '../store'
import { useAsync } from '../hooks'
import { TrackListPage } from './TrackListPage'
import * as I from '../components/Icons'
import type { AlbumInfo, Track } from '@shared/types'

export function AlbumView({ id, cover }: { id: string; cover?: string }): JSX.Element {
  const store = useStore()
  const info = useAsync(() => window.aura.deezer.albumInfo(id), [id], null as AlbumInfo | null)
  const tracks = useAsync(() => window.aura.deezer.albumTracks(id, cover || ''), [id], [] as Track[])
  const a = info.data
  const withCover = tracks.data.map((t) => ({ ...t, coverUrl: t.coverUrl || a?.cover || cover, album: a?.title || t.album }))

  return (
    <TrackListPage
      loading={tracks.loading}
      tracks={withCover}
      header={{
        kicker: a?.type ? a.type[0].toUpperCase() + a.type.slice(1) : 'Album',
        title: a?.title || 'Album',
        cover: a?.cover || cover,
        meta: '',
        description: a ? `${a.artist} · ${a.releaseDate?.slice(0, 4) || ''}${a.label ? ' · ' + a.label : ''}` : undefined,
        breadcrumb: (
          <>
            <a onClick={() => store.navigate({ name: 'home' })}>Home</a> / <b>{a?.title || 'Album'}</b>
          </>
        ),
        actions: a && (
          <>
            <button
              className="btn-round"
              title="Save album as playlist"
              onClick={async () => {
                if (!withCover.length) return
                await window.aura.library.createPlaylistWithTracks(a.title, `${a.artist} · album`, withCover)
                await store.refreshLibrary()
              }}
            >
              <I.Plus size={20} />
            </button>
            <button
              className="btn-round"
              title="Go to artist"
              onClick={() => window.aura.deezer.findArtist(a.artist).then((r) => r && store.navigate({ name: 'artist', id: r.id, artistName: a.artist, picture: r.picture }))}
            >
              <I.Mic size={20} />
            </button>
          </>
        )
      }}
    />
  )
}

function resolveTrackIds(ids: string[]): Track[] {
  const lib = useStore.getState().library
  if (!lib) return []
  const pool: Record<string, Track> = { ...lib.likedTracks }
  for (const d of Object.values(lib.downloads)) pool[d.track.id] = d.track
  for (const t of lib.recentlyPlayed) pool[t.id] = t
  return ids.map((id) => pool[id]).filter(Boolean)
}

export function PlaylistView({ id }: { id: string }): JSX.Element {
  const store = useStore()
  const lib = store.library
  const pl = lib?.playlists.find((p) => p.id === id)
  const tracks = useMemo(() => resolveTrackIds(pl?.trackIds ?? []), [lib, id])

  if (!pl)
    return (
      <div className="scroll">
        <div className="empty">Playlist not found</div>
      </div>
    )

  return (
    <TrackListPage
      tracks={tracks}
      showDates
      header={{
        kicker: 'Playlist',
        title: pl.name,
        cover: pl.coverUrl || tracks[0]?.coverUrl,
        meta: '',
        description: pl.description,
        breadcrumb: (
          <>
            <a onClick={() => store.navigate({ name: 'library' })}>Your Library</a> / <b>Playlists</b>
          </>
        ),
        actions: (
          <>
            <button className="btn-round" title="Delete playlist" onClick={() => window.aura.library.deletePlaylist(id).then((l) => (store.refreshLibrary(), store.navigate({ name: 'library' })))}>
              <I.Trash size={18} />
            </button>
          </>
        )
      }}
    />
  )
}

export function CollectionView({ kind }: { kind: 'liked' | 'downloads' | 'recent' | 'following' }): JSX.Element {
  const store = useStore()
  const lib = store.library

  if (kind === 'following') {
    const artists = lib?.followedArtists ?? []
    return (
      <div className="scroll">
        <div className="section-head">
          <h2>
            Following <span className="count">({artists.length})</span>
          </h2>
        </div>
        {artists.length === 0 && <div className="empty">You aren't following any artists yet</div>}
        <div className="grid-posters">
          {artists.map((ar) => (
            <div key={ar.id} className="poster" onClick={() => store.navigate({ name: 'artist', id: ar.id, artistName: ar.name, picture: ar.picture })}>
              <div className="art" style={{ borderRadius: '50%' }}>
                <img src={ar.picture} alt="" draggable={false} />
              </div>
              <div className="ptitle" style={{ textAlign: 'center' }}>
                {ar.name}
              </div>
            </div>
          ))}
        </div>
      </div>
    )
  }

  const tracks: Track[] =
    kind === 'liked'
      ? (lib?.likedTrackIds.map((id) => lib.likedTracks[id]).filter(Boolean) ?? [])
      : kind === 'downloads'
        ? Object.values(lib?.downloads ?? {}).map((d) => d.track)
        : (lib?.recentlyPlayed ?? [])

  const titles = { liked: 'Liked songs', downloads: 'Downloads', recent: 'Recently played' }
  return (
    <TrackListPage
      tracks={tracks}
      header={{
        kicker: 'Collection',
        title: titles[kind],
        cover: tracks[0]?.coverUrl,
        meta: '',
        breadcrumb: (
          <>
            <a onClick={() => store.navigate({ name: 'library' })}>Your Library</a> / <b>{titles[kind]}</b>
          </>
        )
      }}
    />
  )
}
