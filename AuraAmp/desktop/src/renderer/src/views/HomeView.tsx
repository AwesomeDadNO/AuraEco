import { useState, type JSX } from 'react'
import { useStore } from '../store'
import { useAsync } from '../hooks'
import { TrackRow, PosterCard } from '../components/TrackRow'
import { Cover } from '../components/ui'
import * as I from '../components/Icons'
import type { Track } from '@shared/types'

export function HomeView(): JSX.Element {
  const store = useStore()
  const region = store.settings?.region || 'NO'
  const hero = useAsync(() => window.aura.home.trending(), [], [] as Track[])
  const rails = useAsync(() => window.aura.home.playlistForYou(), [], [] as { title: string; tracks: Track[] }[])
  const [chartTab, setChartTab] = useState<'songs' | 'albums'>('songs')
  const charts = useAsync(
    () => (chartTab === 'songs' ? window.aura.home.itunesSongs(region) : window.aura.home.itunesAlbums(region)),
    [chartTab, region],
    [] as Track[]
  )

  const heroTrack = hero.data[0]
  const heroList = hero.data

  return (
    <div className="scroll">
      {/* Hero — Trending */}
      <section className="hero">
        {heroTrack?.coverUrl && <div className="hero-bg" style={{ backgroundImage: `url(${heroTrack.coverUrl})` }} />}
        <div className="hero-shade" />
        <div className="hero-inner">
          <div className="hero-kicker">Trending</div>
          <div className="hero-sub" style={{ marginTop: 6 }}>
            {heroList.length} tracks · updated today
          </div>
          <div className="hero-title">{heroTrack?.title ?? 'Discover'}</div>
          <div className="hero-tags">{heroTrack?.artist ?? 'Global charts from Deezer'}</div>
          <div className="hero-actions">
            <button className="btn btn-primary" onClick={() => store.playQueue(heroList, 0)}>
              Play now
              <span className="circle">
                <I.Play size={16} />
              </span>
            </button>
            <button
              className="btn btn-ghost"
              onClick={() => heroTrack && window.aura.deezer.findArtist(heroTrack.artist).then((a) => a && store.navigate({ name: 'artist', id: a.id, artistName: heroTrack.artist, picture: a.picture }))}
            >
              View artist
            </button>
          </div>
        </div>
      </section>

      {/* Playlist for you */}
      <div className="section-head">
        <h2>Playlist for you</h2>
        <span className="link" onClick={() => store.navigate({ name: 'library' })}>
          View all
        </span>
      </div>
      <div className="rail-row" style={{ gridTemplateColumns: 'repeat(4, 1fr)' }}>
        {rails.loading
          ? Array.from({ length: 4 }).map((_, i) => <div key={i} className="skeleton" style={{ aspectRatio: '16/10' }} />)
          : rails.data.map((rail) => {
              const cover = rail.tracks[0]?.coverUrl
              return (
                <div key={rail.title} className="curated" onClick={() => store.playQueue(rail.tracks, 0)}>
                  <Cover src={cover} />
                  <div className="ov" />
                  <div className="ctitle">{rail.title}</div>
                  <div className="ccount">{rail.tracks.length} tracks</div>
                  <div className="cplay">
                    Play now
                    <span className="pf">
                      <I.Play size={14} />
                    </span>
                  </div>
                </div>
              )
            })}
      </div>

      {/* New Charts */}
      <div className="section-head">
        <h2>
          New Charts <span className="count">({charts.data.length})</span>
        </h2>
        <div style={{ display: 'flex', alignItems: 'center', gap: 10 }}>
          <button
            className="btn-round"
            title={chartTab === 'songs' ? 'Showing songs — switch to albums' : 'Showing albums — switch to songs'}
            style={{ width: 40, height: 40, color: 'var(--accent)' }}
            onClick={() => setChartTab(chartTab === 'songs' ? 'albums' : 'songs')}
          >
            <I.Filter size={18} />
          </button>
          <button className="btn-round" style={{ width: 40, height: 40 }}>
            <I.More size={18} />
          </button>
        </div>
      </div>
      <div>
        {charts.loading
          ? Array.from({ length: 6 }).map((_, i) => <div key={i} className="skeleton" style={{ height: 58, marginBottom: 8 }} />)
          : charts.data.map((t, i) =>
              t.isAlbum ? (
                <div key={t.id} className="poptrack" onClick={() => store.navigate({ name: 'album', id: t.id, cover: t.coverUrl })}>
                  <div className="idx">{i + 1}</div>
                  <div className="cell-title">
                    <Cover className="mini" src={t.coverUrl} />
                    <div className="t">
                      <div className="n">{t.title}</div>
                      <div className="a">{t.artist}</div>
                    </div>
                  </div>
                  <div className="cell-dim">Album</div>
                  <div className="cell-dim" />
                  <div className="cell-dim" />
                  <div className="row-actions">
                    <button className="icon-btn play">
                      <I.Play size={15} />
                    </button>
                  </div>
                </div>
              ) : (
                <TrackRow key={t.id} track={t} index={i} context={charts.data.filter((x) => !x.isAlbum)} variant="compact" />
              )
            )}
      </div>
    </div>
  )
}
