import type { JSX, ReactNode } from 'react'
import { useStore, fmtTime } from '../store'
import { TrackRow } from '../components/TrackRow'
import { Cover } from '../components/ui'
import * as I from '../components/Icons'
import type { Track } from '@shared/types'

export interface HeaderInfo {
  kicker: string
  title: string
  cover?: string
  meta: string
  description?: string
  round?: boolean
  breadcrumb?: ReactNode
  actions?: ReactNode
}

export function TrackListPage({
  header,
  tracks,
  loading,
  showDates
}: {
  header: HeaderInfo
  tracks: Track[]
  loading?: boolean
  showDates?: boolean
}): JSX.Element {
  const store = useStore()
  const total = tracks.reduce((s, t) => s + (t.durationSeconds || 0), 0)
  const dur = total > 3600 ? `${Math.floor(total / 3600)}h ${Math.round((total % 3600) / 60)}m` : `${Math.round(total / 60)}m`

  return (
    <div className="scroll">
      {header.breadcrumb && <div className="breadcrumb">{header.breadcrumb}</div>}
      <section className="panel" style={{ display: 'flex', gap: 28, padding: 24, alignItems: 'center' }}>
        <div style={{ width: 210, height: 210, borderRadius: header.round ? '50%' : 16, overflow: 'hidden', flex: 'none', background: 'var(--panel-2)' }}>
          <Cover src={header.cover} />
        </div>
        <div style={{ minWidth: 0 }}>
          <div className="hero-kicker">{header.kicker}</div>
          <div className="hero-title" style={{ fontSize: 52, margin: '8px 0 10px' }}>
            {header.title}
          </div>
          <div className="hero-sub">
            {header.kicker} · {tracks.length} tracks · {dur}
          </div>
          {header.description && <div className="hero-tags" style={{ marginTop: 8, maxWidth: 560 }}>{header.description}</div>}
          <div className="hero-actions" style={{ marginTop: 18 }}>
            <button className="btn btn-primary" onClick={() => store.playQueue(tracks, 0)}>
              Play
              <span className="circle">
                <I.Play size={16} />
              </span>
            </button>
            <button
              className="btn btn-ghost"
              onClick={() => {
                store.toggleShuffle()
                store.playQueue(tracks, Math.floor(Math.random() * Math.max(1, tracks.length)))
              }}
            >
              <I.Shuffle size={18} /> Shuffle
            </button>
            {header.actions}
          </div>
        </div>
      </section>

      <div className="section-head">
        <h2>
          Tracks <span className="count">({tracks.length})</span>
        </h2>
      </div>
      <div className="track-head">
        <div>#</div>
        <div>TITLE</div>
        <div>ALBUM</div>
        <div>{showDates ? 'DATE ADDED' : ''}</div>
        <div style={{ textAlign: 'right' }}>
          <I.Clock size={15} />
        </div>
      </div>
      {loading && Array.from({ length: 8 }).map((_, i) => <div key={i} className="skeleton" style={{ height: 56, margin: '8px 0' }} />)}
      {!loading && tracks.length === 0 && <div className="empty">No tracks here yet</div>}
      {tracks.map((t, i) => (
        <TrackRow key={`${t.id}-${i}`} track={t} index={i} context={tracks} variant="table" />
      ))}
    </div>
  )
}
