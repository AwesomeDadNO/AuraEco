import { useEffect, useMemo, useRef, useState, type JSX } from 'react'
import { useStore, fmtTime } from '../store'
import { Cover, Waveform } from './ui'
import * as I from './Icons'
import type { ArtistInfo, LyricsResult } from '@shared/types'

function PlayRing({ progress, playing, onClick }: { progress: number; playing: boolean; onClick: () => void }): JSX.Element {
  const size = 68
  const stroke = 3.5
  const r = (size - stroke) / 2
  const c = 2 * Math.PI * r
  return (
    <button className="pb-play-ring" onClick={onClick} style={{ width: size, height: size }}>
      <svg width={size} height={size} className="ring-svg">
        <circle cx={size / 2} cy={size / 2} r={r} fill="none" stroke="rgba(255,255,255,0.18)" strokeWidth={stroke} />
        <circle cx={size / 2} cy={size / 2} r={r} fill="none" stroke="var(--accent)" strokeWidth={stroke} strokeLinecap="round" strokeDasharray={c} strokeDashoffset={c * (1 - Math.max(0, Math.min(1, progress)))} transform={`rotate(-90 ${size / 2} ${size / 2})`} />
      </svg>
      <span className="ring-icon">{playing ? <I.Pause size={26} /> : <I.Play size={26} />}</span>
    </button>
  )
}

export function BigScreenPlayer(): JSX.Element | null {
  const store = useStore()
  const current = store.current()
  const [tab, setTab] = useState<'lyrics' | 'queue'>('lyrics')
  const [lyrics, setLyrics] = useState<LyricsResult | null>(null)
  const [artist, setArtist] = useState<ArtistInfo | null>(null)
  const lyricRef = useRef<HTMLDivElement>(null)

  useEffect(() => {
    if (!current) return
    setLyrics(null)
    setArtist(null)
    window.aura.lyrics.get(current).then((l) => {
      setLyrics(l)
      if (l.synced.length === 0 && !l.plain) {
        window.aura.deezer.findArtist(current.artist).then((f) => f && window.aura.deezer.artistInfo(f.id).then(setArtist))
      }
    })
  }, [current?.id])

  const progress = store.duration > 0 ? store.position / store.duration : 0
  const liked = current ? store.isLiked(current.id) : false

  // active synced-lyric line
  const activeLine = useMemo(() => {
    if (!lyrics?.synced.length) return -1
    const ms = store.position * 1000
    let idx = -1
    for (let i = 0; i < lyrics.synced.length; i++) if (lyrics.synced[i].timeMs <= ms) idx = i
    return idx
  }, [lyrics, store.position])

  useEffect(() => {
    const el = lyricRef.current?.querySelector('.ly.active') as HTMLElement | null
    if (el) el.scrollIntoView({ block: 'center', behavior: 'smooth' })
  }, [activeLine])

  if (!current) return null

  const hasLyrics = !!(lyrics && (lyrics.synced.length || lyrics.plain))

  return (
    <div className="bigscreen">
      <div className="bs-bg" style={{ backgroundImage: current.coverUrl ? `url(${current.coverUrl})` : undefined }} />
      <div className="bs-scrim" />
      <button className="bs-close" onClick={() => store.setBigScreen(false)} title="Close">
        <I.Close />
      </button>

      <div className="bs-grid">
        {/* Left: cover + meta + scrobbler + controls */}
        <div className="bs-left">
          <div className="bs-cover"><Cover src={current.coverUrl} /></div>
          <div className="bs-meta">
            <div className="bs-title">{current.title}</div>
            <div className="bs-artist">{current.artist}</div>
          </div>
          <div className="bs-wave">
            <span className="time">{fmtTime(store.position)}</span>
            <Waveform bars={72} active={store.playing} progress={progress} onSeek={store.seek} max={store.duration} height={34} />
            <span className="time r">{fmtTime(store.duration)}</span>
          </div>
          <div className="bs-controls">
            <button className={`c ${store.shuffle ? 'active' : ''}`} onClick={store.toggleShuffle}><I.Shuffle size={22} /></button>
            <button className="c" onClick={() => store.prev()}><I.Prev size={28} /></button>
            <PlayRing progress={progress} playing={store.playing} onClick={store.togglePlay} />
            <button className="c" onClick={() => store.next()}><I.Next size={28} /></button>
            <button className={`c ${store.repeat !== 'off' ? 'active' : ''}`} onClick={store.cycleRepeat}>
              {store.repeat === 'one' ? <I.RepeatOne size={22} /> : <I.Repeat size={22} />}
            </button>
            <button className={`c ${liked ? 'active' : ''}`} onClick={() => store.toggleLike(current)} style={liked ? { color: 'var(--red)' } : undefined}>
              <I.Heart size={22} fill={liked} />
            </button>
          </div>
        </div>

        {/* Right: lyrics or artist info + queue toggle */}
        <div className="bs-right">
          <div className="bs-tabs">
            <button className={tab === 'lyrics' ? 'active' : ''} onClick={() => setTab('lyrics')}>
              {hasLyrics ? 'Lyrics' : 'About'}
            </button>
            <button className={tab === 'queue' ? 'active' : ''} onClick={() => setTab('queue')}>
              <I.Queue size={16} /> Up next
            </button>
          </div>

          {tab === 'lyrics' ? (
            <div className="bs-lyrics" ref={lyricRef}>
              {!lyrics && <div className="empty">Loading…</div>}
              {lyrics && lyrics.synced.length > 0 &&
                lyrics.synced.map((l, i) => (
                  <div key={i} className={`ly ${i === activeLine ? 'active' : ''}`}>{l.line || '♪'}</div>
                ))}
              {lyrics && lyrics.synced.length === 0 && lyrics.plain &&
                lyrics.plain.split('\n').map((l, i) => <div key={i} className="ly">{l || '♪'}</div>)}
              {lyrics && !hasLyrics && (
                <div className="bs-about">
                  {artist?.picture && <img src={artist.picture} alt="" className="bs-about-img" />}
                  <div className="bs-about-name">{current.artist}</div>
                  {artist && <div className="bs-about-meta">{(artist.fans >= 1000 ? `${(artist.fans / 1000).toFixed(0)}k` : artist.fans)} followers · {artist.albumCount} releases</div>}
                  <div className="bs-about-note">No lyrics found for this track.</div>
                </div>
              )}
            </div>
          ) : (
            <div className="bs-queue">
              {store.queue.slice(store.index).map((t, i) => (
                <div key={t.id + i} className={`bs-q-row ${i === 0 ? 'now' : ''}`} onDoubleClick={() => store.playQueue(store.queue, store.index + i)}>
                  <Cover src={t.coverUrl} />
                  <div className="lr-t"><div className="n">{t.title}</div><div className="a">{t.artist}</div></div>
                  <span className="time">{fmtTime(t.durationSeconds || 0)}</span>
                </div>
              ))}
            </div>
          )}
        </div>
      </div>
    </div>
  )
}
