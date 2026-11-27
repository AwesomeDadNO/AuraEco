import { useState, type JSX } from 'react'
import { useStore } from '../store'
import { useAsync } from '../hooks'
import { TrackRow, PosterCard } from '../components/TrackRow'
import * as I from '../components/Icons'
import type { Track } from '@shared/types'

const REGION_NAMES: Record<string, string> = { NO: 'Norway', SE: 'Sweden', DK: 'Denmark', US: 'USA', GB: 'UK', DE: 'Germany' }

export function ChartsView(): JSX.Element {
  const store = useStore()
  const region = store.settings?.region || 'NO'
  const [tab, setTab] = useState<'deezer' | 'songs' | 'albums'>('songs')

  const deezer = useAsync(() => window.aura.home.trending(), [], [] as Track[])
  const songs = useAsync(() => window.aura.home.itunesSongs(region), [region], [] as Track[])
  const albums = useAsync(() => window.aura.home.itunesAlbums(region), [region], [] as Track[])

  const heroList = songs.data.filter((t) => !t.isAlbum)
  const hero = heroList[0]
  const regionName = REGION_NAMES[region] || region

  return (
    <div className="scroll">
      {/* Hero — trending #1 on the local (region) chart */}
      <section className="hero" style={{ minHeight: 300 }}>
        {hero?.coverUrl && <div className="hero-bg" style={{ backgroundImage: `url(${hero.coverUrl})` }} />}
        <div className="hero-shade" />
        <div className="hero-inner">
          <div className="hero-kicker">Top chart · {regionName}</div>
          <div className="hero-sub" style={{ marginTop: 6 }}>#1 trending right now</div>
          <div className="hero-title" style={{ fontSize: 48 }}>{hero?.title ?? 'Charts'}</div>
          <div className="hero-tags">{hero?.artist ?? 'iTunes & Deezer top lists'}</div>
          <div className="hero-actions">
            <button className="btn btn-primary" onClick={() => store.playQueue(heroList, 0)}>
              Play top {Math.min(heroList.length, 10)}
              <span className="circle"><I.Play size={16} /></span>
            </button>
          </div>
        </div>
      </section>

      <div className="section-head">
        <h2>Charts</h2>
        <div className="seg" style={{ margin: 0 }}>
          <button className={tab === 'songs' ? 'active' : ''} onClick={() => setTab('songs')}>
            {regionName} Top
          </button>
          <button className={tab === 'albums' ? 'active' : ''} onClick={() => setTab('albums')}>
            {regionName} Albums
          </button>
          <button className={tab === 'deezer' ? 'active' : ''} onClick={() => setTab('deezer')}>
            Global
          </button>
        </div>
      </div>

      {tab === 'albums' ? (
        <div className="grid-posters">
          {albums.loading && Array.from({ length: 10 }).map((_, i) => <div key={i} className="skeleton" style={{ aspectRatio: '1/1' }} />)}
          {albums.data.map((a) => (
            <PosterCard key={a.id} track={a} />
          ))}
        </div>
      ) : (
        <div>
          {(tab === 'deezer' ? deezer : songs).loading &&
            Array.from({ length: 8 }).map((_, i) => <div key={i} className="skeleton" style={{ height: 58, marginBottom: 8 }} />)}
          {(tab === 'deezer' ? deezer.data : songs.data)
            .filter((t) => !t.isAlbum)
            .map((t, i, arr) => (
              <TrackRow key={t.id + i} track={t} index={i} context={arr} variant="compact" />
            ))}
        </div>
      )}
    </div>
  )
}
