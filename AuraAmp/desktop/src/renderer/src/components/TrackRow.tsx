import type { JSX } from 'react'
import type { Track } from '@shared/types'
import { useStore, fmtTime } from '../store'
import { useMenu } from './menu'
import { Cover } from './ui'
import * as I from './Icons'

interface Props {
  track: Track
  index: number
  context: Track[]
  album?: string
  dateAdded?: string
  variant?: 'table' | 'compact'
}

export function TrackRow({ track, index, context, album, dateAdded, variant = 'table' }: Props): JSX.Element {
  const store = useStore()
  const menu = useMenu()
  const current = store.current()
  const isPlaying = current?.id === track.id
  const liked = store.isLiked(track.id)

  const play = (): void => void store.playQueue(context, context.findIndex((t) => t.id === track.id))
  const openMenu = (e: React.MouseEvent): void => {
    e.preventDefault()
    e.stopPropagation()
    menu.show(e.clientX, e.clientY, track)
  }

  if (variant === 'compact') {
    return (
      <div className="poptrack" onDoubleClick={play} onContextMenu={openMenu}>
        <div className="idx" style={{ color: isPlaying ? 'var(--mint)' : 'var(--faint)' }}>
          {index + 1}
        </div>
        <div className="cell-title">
          <Cover className="mini" src={track.coverUrl} />
          <div className="t">
            <div className="n" style={isPlaying ? { color: 'var(--mint)' } : undefined}>
              {track.title}
            </div>
            <div className="a">{track.artist}</div>
          </div>
        </div>
        <div className="cell-dim">{track.album}</div>
        <div className="cell-dim">{dateAdded || ''}</div>
        <div className="cell-dim">{fmtTime(track.durationSeconds || 0)}</div>
        <div className="row-actions">
          <button className={`icon-btn ${liked ? 'liked' : ''}`} onClick={() => store.toggleLike(track)}>
            <I.Heart size={17} fill={liked} />
          </button>
          <button className="icon-btn play" onClick={play}>
            <I.Play size={15} />
          </button>
          <button className="icon-btn" onClick={openMenu}>
            <I.More size={18} />
          </button>
        </div>
      </div>
    )
  }

  return (
    <div className={`trow ${isPlaying ? 'playing' : ''}`} onDoubleClick={play} onContextMenu={openMenu}>
      <div className="idx">{index + 1}</div>
      <div className="cell-title">
        <Cover className="mini" src={track.coverUrl} />
        <div className="t">
          <div className="n">{track.title}</div>
          <div className="a">{track.artist}</div>
        </div>
      </div>
      <div className="cell-dim">{album ?? track.album}</div>
      <div className="cell-dim">{dateAdded || ''}</div>
      <div className="row-actions">
        <button className={`icon-btn ${liked ? 'liked' : ''}`} onClick={() => store.toggleLike(track)}>
          <I.Heart size={17} fill={liked} />
        </button>
        <span className="cell-dim" style={{ width: 40, textAlign: 'right' }}>
          {fmtTime(track.durationSeconds || 0)}
        </span>
        <button className="icon-btn play" onClick={play}>
          <I.Play size={15} />
        </button>
        <button className="icon-btn" onClick={openMenu}>
          <I.More size={18} />
        </button>
      </div>
    </div>
  )
}

export function PosterCard({ track, context, subtitle }: { track: Track; context?: Track[]; subtitle?: string }): JSX.Element {
  const store = useStore()
  const menu = useMenu()
  const open = (): void => {
    if (track.isAlbum) store.navigate({ name: 'album', id: track.id, cover: track.coverUrl })
    else store.playTrack(track, context)
  }
  return (
    <div className="poster" onClick={open} onContextMenu={(e) => (e.preventDefault(), menu.show(e.clientX, e.clientY, track))}>
      <div className="art">
        <Cover src={track.coverUrl} />
        <button
          className="play-fab"
          onClick={(e) => {
            e.stopPropagation()
            if (track.isAlbum) store.navigate({ name: 'album', id: track.id, cover: track.coverUrl })
            else store.playTrack(track, context)
          }}
        >
          <I.Play size={16} />
        </button>
      </div>
      <div className="ptitle">{track.title}</div>
      <div className="psub">{subtitle ?? (track.isAlbum ? `Album · ${track.artist}` : track.artist)}</div>
    </div>
  )
}
