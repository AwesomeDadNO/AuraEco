import { useEffect, useMemo, useState, type JSX } from 'react'
import { useStore } from '../store'
import { useAsync } from '../hooks'
import { Cover } from './ui'
import { useMenu } from './menu'
import * as I from './Icons'
import type { Track } from '@shared/types'

export function RightRail(): JSX.Element {
  const store = useStore()
  const menu = useMenu()
  const [tab, setTab] = useState<'liked' | 'playlists'>('liked')
  const lib = store.library
  const likedTracks: Track[] = useMemo(
    () => (lib ? lib.likedTrackIds.map((id) => lib.likedTracks[id]).filter(Boolean) : []),
    [lib]
  )

  // Top Hits = the top 5 on iTunes, as a second hero that scrolls through them.
  const topSongs = useAsync(() => window.aura.home.itunesSongs(store.settings?.region || 'NO'), [], [] as Track[])
  const top5 = useMemo(() => topSongs.data.filter((t) => !t.isAlbum).slice(0, 5), [topSongs.data])
  const [idx, setIdx] = useState(0)
  useEffect(() => {
    if (top5.length < 2) return
    const id = setInterval(() => setIdx((i) => (i + 1) % top5.length), 5000)
    return () => clearInterval(id)
  }, [top5.length])
  const featured = top5[Math.min(idx, Math.max(0, top5.length - 1))]
  const current = store.current()
  const isFeaturedPlaying = !!featured && current?.id === featured.id && store.playing

  return (
    <aside className="right">
      {/* Top Hits — second hero (iTunes #1), full-bleed art + overlay, previewable */}
      <section className="tophits-hero">
        {featured?.coverUrl && <div className="tophits-art" style={{ backgroundImage: `url(${featured.coverUrl})` }} />}
        <div className="tophits-shade" />
        <div className="tophits-content">
          <div className="tophits-top">
            <div className="tophits-label">
              Top Hits <span className="rank">#{idx + 1}</span>
            </div>
            <button className="icon-btn light" onClick={(e) => featured && menu.show(e.clientX, e.clientY, featured)}>
              <I.More size={18} />
            </button>
          </div>
          <div className="tophits-bottom">
            <div className="tophits-meta">
              <div className="tophits-title">{featured?.title ?? 'Top Hits'}</div>
              <div className="tophits-artist">{featured?.artist ?? 'Top 5 on iTunes'}</div>
              {top5.length > 1 && (
                <div className="tophits-dots">
                  {top5.map((_, i) => (
                    <span key={i} className={i === idx ? 'on' : ''} onClick={() => setIdx(i)} />
                  ))}
                </div>
              )}
            </div>
            <button
              className="tophits-play"
              title="Preview"
              onClick={() => featured && (isFeaturedPlaying ? store.togglePlay() : store.playTrack(featured, top5))}
            >
              {isFeaturedPlaying ? <I.Pause size={20} /> : <I.Play size={20} />}
            </button>
          </div>
        </div>
      </section>

      {/* My Library */}
      <section className="mylib">
        <h3>
          My Library <span className="count">({lib ? lib.likedTrackIds.length + lib.playlists.length : 0})</span>
        </h3>
        <div className="seg">
          <button className={tab === 'liked' ? 'active' : ''} onClick={() => setTab('liked')}>
            Liked songs
          </button>
          <button className={tab === 'playlists' ? 'active' : ''} onClick={() => setTab('playlists')}>
            Playlists
          </button>
        </div>
        {tab === 'liked' ? (
          <>
            <div className="sublabel">Liked songs</div>
            <div className="mylib-list">
              {likedTracks.length === 0 && <div className="empty">No liked songs yet</div>}
              {likedTracks.map((t) => (
                <div
                  key={t.id}
                  className="lib-row"
                  onDoubleClick={() => store.playTrack(t, likedTracks)}
                  onContextMenu={(e) => (e.preventDefault(), menu.show(e.clientX, e.clientY, t))}
                >
                  <Cover src={t.coverUrl} />
                  <div className="lr-t">
                    <div className="n">{t.title}</div>
                    <div className="a">{t.artist}</div>
                  </div>
                  <button className="icon-btn" onClick={(e) => menu.show(e.clientX, e.clientY, t)}>
                    <I.More size={18} />
                  </button>
                </div>
              ))}
            </div>
          </>
        ) : (
          <>
            <div className="sublabel">Playlists</div>
            <div className="mylib-list">
              {(lib?.playlists.length ?? 0) === 0 && <div className="empty">No playlists yet</div>}
              {lib?.playlists.map((p) => (
                <div key={p.id} className="lib-row" onClick={() => store.navigate({ name: 'playlist', id: p.id })}>
                  <Cover src={p.coverUrl} />
                  <div className="lr-t">
                    <div className="n">{p.name}</div>
                    <div className="a">{p.trackCount ?? 0} tracks</div>
                  </div>
                </div>
              ))}
            </div>
          </>
        )}
      </section>
    </aside>
  )
}
