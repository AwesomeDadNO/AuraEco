import { useEffect, useState, type JSX } from 'react'
import { useMenu } from './menu'
import { useStore } from '../store'
import * as I from './Icons'

export function TrackMenu(): JSX.Element | null {
  const { open, x, y, track, hide } = useMenu()
  const store = useStore()
  const [sub, setSub] = useState(false)

  useEffect(() => {
    if (!open) return
    const close = (): void => hide()
    window.addEventListener('click', close)
    window.addEventListener('resize', close)
    return () => {
      window.removeEventListener('click', close)
      window.removeEventListener('resize', close)
    }
  }, [open, hide])

  useEffect(() => setSub(false), [open])

  if (!open || !track) return null
  const liked = store.isLiked(track.id)
  const playlists = store.library?.playlists ?? []
  const maxY = window.innerHeight - 320
  const top = Math.min(y, Math.max(20, maxY))
  const left = Math.min(x, window.innerWidth - 230)

  const act = (fn: () => void): ((e: React.MouseEvent) => void) => (e) => {
    e.stopPropagation()
    fn()
    hide()
  }

  return (
    <div className="ctx" style={{ top, left }} onClick={(e) => e.stopPropagation()}>
      <button onClick={act(() => store.playTrack(track))}>
        <I.Play size={16} /> Play
      </button>
      <button onClick={act(() => store.playNext(track))}>
        <I.Next size={16} /> Play next
      </button>
      <button onClick={act(() => store.addToQueue(track))}>
        <I.Queue size={16} /> Add to queue
      </button>
      <div className="sep" />
      <button onClick={act(() => store.toggleLike(track))}>
        <I.Heart size={16} fill={liked} /> {liked ? 'Remove from Liked' : 'Add to Liked songs'}
      </button>
      <div style={{ position: 'relative' }} onMouseEnter={() => setSub(true)} onMouseLeave={() => setSub(false)}>
        <button>
          <I.Plus size={16} /> Add to playlist…
        </button>
        {sub && (
          <div className="ctx" style={{ top: 0, left: 206, minWidth: 190, maxHeight: 260, overflowY: 'auto' }}>
            {playlists.length === 0 && <div style={{ padding: '10px 12px', color: 'var(--faint)', fontSize: 12 }}>No playlists yet</div>}
            {playlists.map((p) => (
              <button key={p.id} onClick={act(() => window.aura.library.addToPlaylist(p.id, track).then(store.refreshLibrary))}>
                {p.name}
              </button>
            ))}
          </div>
        )}
      </div>
      <button onClick={act(() => void window.aura.downloads.start(track).then(store.refreshLibrary))}>
        <I.Download size={16} /> Download
      </button>
      <div className="sep" />
      <button
        onClick={act(async () => {
          const found = await window.aura.deezer.findArtist(track.artist)
          if (found) store.navigate({ name: 'artist', id: found.id, artistName: track.artist, picture: found.picture })
        })}
      >
        <I.Mic size={16} /> Go to artist
      </button>
      <button
        onClick={act(async () => {
          const albumId = /^\d+$/.test(track.id) ? await window.aura.deezer.albumIdOfTrack(track.id) : null
          if (albumId) store.navigate({ name: 'album', id: albumId, cover: track.coverUrl })
        })}
      >
        <I.Doc size={16} /> Go to album
      </button>
    </div>
  )
}
