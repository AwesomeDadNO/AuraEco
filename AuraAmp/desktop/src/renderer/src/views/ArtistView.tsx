import { useState, type JSX } from 'react'
import { useStore } from '../store'
import { useAsync } from '../hooks'
import { PosterCard, TrackRow } from '../components/TrackRow'
import { Cover } from '../components/ui'
import * as I from '../components/Icons'
import type { ArtistInfo, Track, Release, RelatedArtist } from '@shared/types'

function fans(n: number): string {
  if (n >= 1_000_000) return `${(n / 1_000_000).toFixed(1)}M`
  if (n >= 1000) return `${(n / 1000).toFixed(1)}k`
  return String(n)
}

function releaseSubtitle(r: Release): string {
  const type = r.type ? r.type.toUpperCase() === 'EP' ? 'EP' : r.type[0].toUpperCase() + r.type.slice(1) : 'Album'
  const year = (r.releaseDate || '').slice(0, 4)
  return year ? `${type} · ${year}` : type
}

export function ArtistView({ id, name, picture }: { id: string; name?: string; picture?: string }): JSX.Element {
  const store = useStore()
  const [tab, setTab] = useState<'overview' | 'releases' | 'similar' | 'about'>('overview')
  const info = useAsync(() => window.aura.deezer.artistInfo(id), [id], null as ArtistInfo | null)
  const top = useAsync(() => window.aura.deezer.artistTop(id, 25), [id], [] as Track[])
  const releases = useAsync(() => window.aura.deezer.artistReleases(id, name || ''), [id, name], [] as Release[])
  const similar = useAsync(() => window.aura.deezer.relatedArtists(id), [id], [] as RelatedArtist[])

  const a = info.data
  const artistName = a?.name || name || 'Artist'
  const pic = a?.picture || picture
  const following = store.isFollowing(id)
  const follow = (): void => void store.toggleFollow({ id, name: artistName, picture: pic || '' })

  const releaseTracks: Track[] = releases.data.slice(0, 8).map((r) => ({
    id: r.id,
    title: r.title,
    artist: r.artist,
    album: r.title,
    coverUrl: r.cover,
    isAlbum: true,
    origin: 'deezer'
  }))

  return (
    <div className="scroll">
      <section className="hero" style={{ minHeight: 360 }}>
        {pic && <div className="hero-bg" style={{ backgroundImage: `url(${pic})`, backgroundPosition: 'center 25%' }} />}
        <div className="hero-shade" />
        <div className="hero-inner">
          <div className="hero-kicker">Artist</div>
          <div className="hero-title" style={{ fontSize: 64 }}>
            {artistName}
          </div>
          {a && (
            <div className="hero-sub" style={{ fontSize: 15 }}>
              <b style={{ color: 'var(--text)' }}>{fans(a.fans)}</b> followers
            </div>
          )}
          <div className="hero-tags">{a ? `${a.albumCount} releases · Deezer` : 'Loading…'}</div>
          <div className="hero-actions">
            <button className="btn btn-primary" onClick={() => store.playQueue(top.data, 0)}>
              Play
              <span className="circle">
                <I.Play size={16} />
              </span>
            </button>
            <button className="btn btn-ghost" onClick={follow}>
              {following ? <I.Check size={18} /> : <I.Heart size={18} />}
              {following ? 'Following' : 'Follow'}
            </button>
            <button className="btn-round">
              <I.More size={20} />
            </button>
          </div>
        </div>
      </section>

      <div className="tabs">
        {(['overview', 'releases', 'similar', 'about'] as const).map((t) => (
          <button key={t} className={`tab ${tab === t ? 'active' : ''}`} onClick={() => setTab(t)}>
            {t === 'overview' ? 'Overview' : t === 'releases' ? 'Releases' : t === 'similar' ? 'Similar artists' : 'About'}
          </button>
        ))}
      </div>

      {tab === 'overview' && (
        <>
          <div style={{ display: 'grid', gridTemplateColumns: '1fr 300px', gap: 40 }}>
            <div>
              <div className="section-head" style={{ marginTop: 22 }}>
                <h2>Latest releases</h2>
                <span className="link" onClick={() => setTab('releases')}>
                  View all
                </span>
              </div>
              <div className="rail-row" style={{ gridTemplateColumns: 'repeat(4, 1fr)' }}>
                {releases.data.slice(0, 4).map((r) => (
                  <PosterCard
                    key={r.id}
                    track={{ id: r.id, title: r.title, artist: r.artist, album: r.title, coverUrl: r.cover, isAlbum: true }}
                    subtitle={releaseSubtitle(r)}
                  />
                ))}
              </div>

              <div className="section-head">
                <h2>Popular tracks</h2>
              </div>
              <div>
                {top.data.slice(0, 6).map((t, i) => (
                  <TrackRow key={t.id} track={t} index={i} context={top.data} variant="compact" />
                ))}
              </div>
            </div>

            <div>
              <div className="section-head" style={{ marginTop: 22 }}>
                <h2 style={{ fontSize: 18 }}>Official links</h2>
              </div>
              <div style={{ display: 'flex', gap: 10, flexWrap: 'wrap' }}>
                {([
                  ['Instagram', I.Instagram],
                  ['YouTube', I.YouTube],
                  ['SoundCloud', I.SoundCloud],
                  ['Spotify', I.Spotify],
                  ['X', I.XLogo]
                ] as const).map(([label, Ic]) => (
                  <div key={label} className="social-btn" title={label}>
                    <Ic size={19} />
                  </div>
                ))}
              </div>
            </div>
          </div>
        </>
      )}

      {tab === 'releases' && (
        <div className="grid-posters" style={{ marginTop: 22 }}>
          {releases.data.map((r) => (
            <PosterCard
              key={r.id}
              track={{ id: r.id, title: r.title, artist: r.artist, album: r.title, coverUrl: r.cover, isAlbum: true }}
              subtitle={releaseSubtitle(r)}
            />
          ))}
        </div>
      )}

      {tab === 'similar' && (
        <div className="grid-posters" style={{ marginTop: 22 }}>
          {similar.data.map((ar) => (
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
      )}

      {tab === 'about' && (
        <div className="form-card" style={{ marginTop: 22 }}>
          <h3>{artistName}</h3>
          <p className="hint">
            {a ? `${fans(a.fans)} followers · ${a.albumCount} releases on Deezer.` : 'Artist details from Deezer.'}
          </p>
        </div>
      )}
    </div>
  )
}
