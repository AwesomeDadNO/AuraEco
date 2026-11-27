import { useMemo, useState, type JSX } from 'react'
import { useStore } from '../store'
import { Cover } from '../components/ui'
import { TrackRow } from '../components/TrackRow'
import * as I from '../components/Icons'
import type { Track } from '@shared/types'

export function LibraryView(): JSX.Element {
  const store = useStore()
  const lib = store.library
  const [showCreate, setShowCreate] = useState(false)
  const [name, setName] = useState('')
  const [desc, setDesc] = useState('')
  const [showImport, setShowImport] = useState(false)
  const [importUrl, setImportUrl] = useState('')
  const [importStatus, setImportStatus] = useState('')
  const [importing, setImporting] = useState(false)

  const liked: Track[] = useMemo(
    () => (lib ? lib.likedTrackIds.map((id) => lib.likedTracks[id]).filter(Boolean) : []),
    [lib]
  )
  const downloads: Track[] = useMemo(
    () =>
      lib
        ? Object.values(lib.downloads)
            .sort((a, b) => b.completedAt - a.completedAt)
            .map((d) => d.track)
        : [],
    [lib]
  )
  const recent: Track[] = lib?.recentlyPlayed ?? []
  const followed = lib?.followedArtists ?? []
  const localTracks = lib?.localTracks ?? []

  const Box = ({ title, icon, grad, tracks, kind }: { title: string; icon: JSX.Element; grad: string; tracks: Track[]; kind: 'liked' | 'downloads' | 'recent' }): JSX.Element => (
    <>
      <div className="section-head">
        <h2 style={{ fontSize: 20, display: 'flex', alignItems: 'center', gap: 10 }}>
          <span style={{ width: 30, height: 30, borderRadius: 8, display: 'grid', placeItems: 'center', background: grad, color: '#fff' }}>{icon}</span>
          {title} <span className="count">({tracks.length})</span>
        </h2>
        {tracks.length > 10 && (
          <span className="link" onClick={() => store.navigate({ name: 'collection', kind })}>See all</span>
        )}
      </div>
      {tracks.length === 0 && <div className="empty" style={{ padding: 20 }}>Nothing here yet</div>}
      {tracks.slice(0, 10).map((t, i) => (
        <TrackRow key={t.id + i} track={t} index={i} context={tracks} variant="compact" />
      ))}
    </>
  )

  const create = async (): Promise<void> => {
    if (!name.trim()) return
    const pl = await window.aura.library.createPlaylist(name.trim(), desc.trim())
    await store.refreshLibrary()
    setShowCreate(false); setName(''); setDesc('')
    store.navigate({ name: 'playlist', id: pl.id })
  }

  const addLocal = async (): Promise<void> => {
    await window.aura.local.pickAndScan()
    await store.refreshLibrary()
  }

  const importDeezer = async (): Promise<void> => {
    const id = await window.aura.deezer.parsePlaylistId(importUrl)
    if (!id) { setImportStatus('Could not read a Deezer playlist id/URL'); return }
    setImporting(true); setImportStatus('Fetching playlist…')
    try {
      const info = await window.aura.deezer.playlistInfo(id)
      const tracks = await window.aura.deezer.playlistTracks(id, info?.cover || '')
      if (tracks.length === 0) { setImportStatus('No tracks found'); return }
      await window.aura.library.createPlaylistWithTracks(info?.title || 'Deezer playlist', info?.creator ? `by ${info.creator}` : 'Imported from Deezer', tracks)
      await store.refreshLibrary()
      setShowImport(false); setImportUrl(''); setImportStatus('')
    } catch { setImportStatus('Import failed') } finally { setImporting(false) }
  }

  return (
    <div className="scroll">
      <div className="section-head" style={{ marginTop: 4 }}>
        <h2>Your Library</h2>
        <div style={{ display: 'flex', gap: 10 }}>
          <button className="btn btn-ghost" style={{ height: 40 }} onClick={() => setShowImport(true)}>
            <I.Download size={18} /> Import Deezer playlist
          </button>
          <button className="btn btn-ghost" style={{ height: 40 }} onClick={() => setShowCreate(true)}>
            <I.Plus size={18} /> New playlist
          </button>
        </div>
      </div>

      {/* Likes / Downloads / Recently played — each its own box with See all */}
      <Box title="Liked songs" kind="liked" tracks={liked} grad="linear-gradient(135deg,#ff7a1a,#ff4d6d)" icon={<I.Heart size={16} fill />} />
      <Box title="Downloads" kind="downloads" tracks={downloads} grad="linear-gradient(135deg,#fe6800,#ff8533)" icon={<I.Download size={16} />} />
      <Box title="Recently played" kind="recent" tracks={recent} grad="linear-gradient(135deg,#2d6ae8,#5fe3b8)" icon={<I.Clock size={16} />} />

      {/* Following */}
      <div className="section-head">
        <h2>Following <span className="count">({followed.length})</span></h2>
      </div>
      {followed.length === 0 && <div className="empty">You aren't following any artists yet</div>}
      {followed.length > 0 && (
        <div className="lib-grid">
          {followed.map((ar) => (
            <div key={ar.id} className="poster" onClick={() => store.navigate({ name: 'artist', id: ar.id, artistName: ar.name, picture: ar.picture })}>
              <div className="art" style={{ borderRadius: '50%' }}><Cover src={ar.picture} /></div>
              <div className="ptitle" style={{ textAlign: 'center' }}>{ar.name}</div>
            </div>
          ))}
        </div>
      )}

      {/* Playlists */}
      <div className="section-head">
        <h2>Playlists <span className="count">({lib?.playlists.length ?? 0})</span></h2>
      </div>
      {(lib?.playlists.length ?? 0) === 0 && <div className="empty">No playlists yet — create one to get started</div>}
      <div className="lib-grid">
        {lib?.playlists.map((p) => (
          <div key={p.id} className="poster" onClick={() => store.navigate({ name: 'playlist', id: p.id })}>
            <div className="art"><Cover src={p.coverUrl} /></div>
            <div className="ptitle">{p.name}</div>
            <div className="psub">{p.trackCount ?? 0} tracks</div>
          </div>
        ))}
      </div>

      {/* Local music */}
      <div className="section-head">
        <h2>Local music <span className="count">({localTracks.length})</span></h2>
        <button className="btn btn-ghost" style={{ height: 40 }} onClick={addLocal}>
          <I.Folder size={18} /> Add a folder
        </button>
      </div>
      {localTracks.length === 0 && <div className="empty">Add a folder of your own audio files to play them here</div>}
      {localTracks.slice(0, 50).map((t, i) => (
        <TrackRow key={t.id} track={t} index={i} context={localTracks} variant="compact" />
      ))}

      {showCreate && (
        <div className="modal-scrim" onClick={() => setShowCreate(false)}>
          <div className="modal" onClick={(e) => e.stopPropagation()}>
            <h3>New playlist</h3>
            <div className="field"><label>Name</label>
              <input autoFocus value={name} onChange={(e) => setName(e.target.value)} placeholder="My playlist" onKeyDown={(e) => e.key === 'Enter' && create()} />
            </div>
            <div className="field"><label>Description (optional)</label>
              <input value={desc} onChange={(e) => setDesc(e.target.value)} placeholder="What's this about?" />
            </div>
            <div className="modal-actions">
              <button className="pill-btn ghost" onClick={() => setShowCreate(false)}>Cancel</button>
              <button className="pill-btn" onClick={create}>Create</button>
            </div>
          </div>
        </div>
      )}

      {showImport && (
        <div className="modal-scrim" onClick={() => setShowImport(false)}>
          <div className="modal" onClick={(e) => e.stopPropagation()}>
            <h3>Import Deezer playlist</h3>
            <div className="field"><label>Deezer playlist URL or ID</label>
              <input autoFocus value={importUrl} onChange={(e) => setImportUrl(e.target.value)} placeholder="https://www.deezer.com/playlist/1234567" onKeyDown={(e) => e.key === 'Enter' && importDeezer()} />
            </div>
            {importStatus && <div className="badge" style={{ marginBottom: 6 }}>{importStatus}</div>}
            <div className="modal-actions">
              <button className="pill-btn ghost" onClick={() => setShowImport(false)}>Cancel</button>
              <button className="pill-btn" disabled={importing || !importUrl.trim()} onClick={importDeezer}>{importing ? 'Importing…' : 'Save as my playlist'}</button>
            </div>
          </div>
        </div>
      )}
    </div>
  )
}
