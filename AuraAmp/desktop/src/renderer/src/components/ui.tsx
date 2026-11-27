import { useRef, type JSX } from 'react'

const COVER_FALLBACK =
  'data:image/svg+xml;utf8,' +
  encodeURIComponent(
    `<svg xmlns="http://www.w3.org/2000/svg" width="80" height="80"><rect width="80" height="80" fill="#1c2024"/><path d="M30 52V30l22-5v22" stroke="#4a534f" stroke-width="2.4" fill="none" stroke-linecap="round"/><circle cx="28" cy="52" r="4.5" fill="#4a534f"/><circle cx="50" cy="47" r="4.5" fill="#4a534f"/></svg>`
  )

export function Cover({ src, alt, className }: { src?: string; alt?: string; className?: string }): JSX.Element {
  return (
    <img
      className={className}
      src={src || COVER_FALLBACK}
      alt={alt || ''}
      loading="lazy"
      draggable={false}
      onError={(e) => ((e.currentTarget as HTMLImageElement).src = COVER_FALLBACK)}
    />
  )
}

/** Waveform that doubles as the scrubber (yellow→orange played, click/drag to seek). */
export function Waveform({
  bars = 42,
  active = true,
  progress = 0,
  onSeek,
  max,
  height = 30
}: {
  bars?: number
  active?: boolean
  progress?: number
  onSeek?: (v: number) => void
  max?: number
  height?: number
}): JSX.Element {
  const heights = useRef<number[]>([])
  const ref = useRef<HTMLDivElement>(null)
  if (heights.current.length !== bars) {
    heights.current = Array.from({ length: bars }, (_, i) => 0.3 + 0.7 * Math.abs(Math.sin(i * 0.7) * Math.cos(i * 0.31)))
  }
  const seekable = !!onSeek && !!max && max > 0
  const seekTo = (clientX: number): void => {
    const el = ref.current
    if (!el || !onSeek || !max) return
    const rect = el.getBoundingClientRect()
    const p = Math.max(0, Math.min(1, (clientX - rect.left) / rect.width))
    onSeek(p * max)
  }
  return (
    <div
      ref={ref}
      onClick={seekable ? (e) => seekTo(e.clientX) : undefined}
      style={{ display: 'flex', alignItems: 'center', gap: 2, height, flex: 1, cursor: seekable ? 'pointer' : 'default' }}
    >
      {heights.current.map((h, i) => {
        const played = i / bars <= progress
        const color = played ? `linear-gradient(180deg,#f5e05a,#ff7a1a)` : 'rgba(255,255,255,0.18)'
        return (
          <div
            key={i}
            style={{
              flex: 1,
              height: `${(active ? h : h * 0.5) * 100}%`,
              minWidth: 2,
              borderRadius: 2,
              background: color,
              transition: 'height .25s'
            }}
          />
        )
      })}
    </div>
  )
}

export function SeekBar({
  value,
  max,
  onSeek
}: {
  value: number
  max: number
  onSeek: (v: number) => void
}): JSX.Element {
  const ref = useRef<HTMLDivElement>(null)
  const pct = max > 0 ? Math.min(1, value / max) : 0
  const handle = (e: React.MouseEvent): void => {
    const el = ref.current
    if (!el) return
    const rect = el.getBoundingClientRect()
    const p = Math.max(0, Math.min(1, (e.clientX - rect.left) / rect.width))
    onSeek(p * max)
  }
  return (
    <div className="bar" ref={ref} onClick={handle}>
      <div className="fill" style={{ width: `${pct * 100}%` }} />
      <div className="knob" style={{ left: `${pct * 100}%` }} />
    </div>
  )
}
