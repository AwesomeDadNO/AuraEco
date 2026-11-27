import type { JSX } from 'react'
import { useStore } from '../store'
import { useAsync } from '../hooks'
import { TrackRow, PosterCard } from '../components/TrackRow'
import { Cover } from '../components/ui'
import type { Track, RelatedArtist } from '@shared/types'

export function SearchView({ q }: { q?: string }): JSX.Element {
  const store = useStore()
  const query = q ?? ''
  const songs = useAsync(() => (query ? window.aura.deezer.search(query) : Promise.resolve([])), [query], [] as Track[])
  const artists = useAsync(() => (query ? window.aura.deezer.searchArtists(query) : Promise.resolve([])), [query], [] as RelatedArtist[])
  const albums = useAsync(() => (query ? window.aura.deezer.searchAlbums(query) : Promise.resolve([])), [query], [] as Track[])

  if (!query)
    return (
      <div className="scroll">
        <div className="empty">Search for artists, songs or albums</div>
      </div>
    )

  const tracks = songs.data.filter((t) => !t.isAlbum)

  return (
    <div className="scroll">
      <div className="section-head">
        <h2>Results for “{query}”</h2>
      </div>

      {artists.data.length > 0 && (
        <>
          <div className="section-head" style={{ marginTop: 6 }}>
            <h2 style={{ fontSize: 18 }}>Artists</h2>
          </div>
          <div className="rail-row" style={{ gridTemplateColumns: 'repeat(6, 1fr)' }}>
            {artists.data.slice(0, 6).map((ar) => (
              <div key={ar.id} className="poster" onClick={() => store.navigate({ name: 'artist', id: ar.id, artistName: ar.name, picture: ar.picture })}>
                <div className="art" style={{ borderRadius: '50%' }}>
                  <Cover src={ar.picture} />
                </div>
                <div className="ptitle" style={{ textAlign: 'center' }}>
                  {ar.name}
                </div>
              </div>
            ))}
          </div>
        </>
      )}

      {albums.data.length > 0 && (
        <>
          <div className="section-head">
            <h2 style={{ fontSize: 18 }}>Albums</h2>
          </div>
          <div className="rail-row" style={{ gridTemplateColumns: 'repeat(6, 1fr)' }}>
            {albums.data.slice(0, 6).map((al) => (
              <PosterCard key={al.id} track={al} />
            ))}
          </div>
        </>
      )}

      <div className="section-head">
        <h2 style={{ fontSize: 18 }}>Songs</h2>
      </div>
      <div>
        {songs.loading && Array.from({ length: 6 }).map((_, i) => <div key={i} className="skeleton" style={{ height: 56, marginBottom: 8 }} />)}
        {tracks.map((t, i) => (
          <TrackRow key={t.id} track={t} index={i} context={tracks} variant="compact" />
        ))}
      </div>
    </div>
  )
}
