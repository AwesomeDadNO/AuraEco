import type { JSX } from 'react'
import { useStore, fmtTime } from '../store'
import { Cover, SeekBar, Waveform } from './ui'
import * as I from './Icons'

function PlayRing({
  progress,
  playing,
  buffering,
  onClick,
  size = 54
}: {
  progress: number
  playing: boolean
  buffering: boolean
  onClick: () => void
  size?: number
}): JSX.Element {
  const stroke = 3
  const r = (size - stroke) / 2
  const c = 2 * Math.PI * r
  const off = c * (1 - Math.max(0, Math.min(1, progress)))
  return (
    <button className="pb-play-ring" onClick={onClick} style={{ width: size, height: size }}>
      <svg width={size} height={size} className="ring-svg">
        <circle cx={size / 2} cy={size / 2} r={r} fill="none" stroke="rgba(255,255,255,0.16)" strokeWidth={stroke} />
        <circle
          cx={size / 2}
          cy={size / 2}
          r={r}
          fill="none"
          stroke="var(--accent)"
          strokeWidth={stroke}
          strokeLinecap="round"
          strokeDasharray={c}
          strokeDashoffset={off}
          transform={`rotate(-90 ${size / 2} ${size / 2})`}
        />
      </svg>
      <span className="ring-icon">
        {buffering ? <I.Repeat size={20} /> : playing ? <I.Pause size={22} /> : <I.Play size={22} />}
      </span>
    </button>
  )
}

export function PlayerBar(): JSX.Element {
  const store = useStore()
  const current = store.current()
  const liked = current ? store.isLiked(current.id) : false
  const progress = store.duration > 0 ? store.position / store.duration : 0

  return (
    <div className="playerbar">
      <div className="pb-now">
        {current && (
          <div className="pb-cover" onClick={() => store.setBigScreen(true)} title="Open full player">
            <Cover src={current.coverUrl} />
            <span className="pb-cover-expand"><I.Expand size={18} /></span>
          </div>
        )}
        <div className="t">
          <div className="n">{current?.title ?? 'AuraAmp'}</div>
          <div className="a">{current?.artist ?? 'Ready to play'}</div>
        </div>
        {current && (
          <button className={`icon-btn ${liked ? 'liked' : ''}`} onClick={() => store.toggleLike(current)}>
            <I.Heart size={18} fill={liked} />
          </button>
        )}
      </div>

      <div className="pb-transport">
        <button className={`c ${store.shuffle ? 'active' : ''}`} onClick={store.toggleShuffle} title="Shuffle">
          <I.Shuffle size={18} />
        </button>
        <button className="c" onClick={() => store.prev()} title="Previous">
          <I.Prev size={22} />
        </button>
        <PlayRing progress={progress} playing={store.playing} buffering={store.buffering} onClick={store.togglePlay} />
        <button className="c" onClick={() => store.next()} title="Next">
          <I.Next size={22} />
        </button>
        <button className={`c ${store.repeat !== 'off' ? 'active' : ''}`} onClick={store.cycleRepeat} title="Repeat">
          {store.repeat === 'one' ? <I.RepeatOne size={18} /> : <I.Repeat size={18} />}
        </button>
      </div>

      <div className="pb-right">
        {/* Scrobbler — a single short waveform scrubber, between controls and volume */}
        <div className="pb-scrub">
          <span className="time">{fmtTime(store.position)}</span>
          <Waveform bars={40} active={store.playing} progress={progress} onSeek={store.seek} max={store.duration} height={18} />
          <span className="time r">{fmtTime(store.duration)}</span>
        </div>

        <div className="pb-vol">
          <I.Volume size={18} />
          <SeekBar value={store.volume} max={1} onSeek={store.setVolume} />
          <button className="c" title="Queue">
            <I.Queue size={18} />
          </button>
        </div>
      </div>
    </div>
  )
}
