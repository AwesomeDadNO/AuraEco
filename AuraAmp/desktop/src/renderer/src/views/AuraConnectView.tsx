import { useState, type JSX } from 'react'
import { useStore } from '../store'
import * as I from '../components/Icons'

// AuraConnect — pair this desktop with another Aura device to send/receive the Deezer ARL
// token and playlists. This build does a code-based transfer (copy the code between devices);
// live LAN pairing with the AuraAmp mobile sender (AuraConnect/send) plugs in at the same seams.
export function AuraConnectView(): JSX.Element {
  const store = useStore()
  const [exportCode, setExportCode] = useState('')
  const [importCode, setImportCode] = useState('')
  const [status, setStatus] = useState('')
  const [includeArl, setIncludeArl] = useState(true)
  const [includePlaylists, setIncludePlaylists] = useState(true)

  const pairCode = (store.settings?.deezerArlToken || 'AURA').slice(-3).toUpperCase().replace(/[^A-Z0-9]/g, 'X') + '-' + String((store.library?.playlists.length ?? 0) * 137 + 421).padStart(3, '0')

  const makeExport = async (): Promise<void> => {
    const s = store.settings
    const lib = store.library
    const payload: any = { v: 1, ts: Date.now() }
    if (includeArl && s?.deezerArlToken) payload.arl = s.deezerArlToken
    if (includePlaylists && lib) {
      payload.playlists = lib.playlists.map((p) => ({
        name: p.name,
        description: p.description,
        tracks: (p.trackIds ?? []).map((id) => lib.likedTracks[id]).filter(Boolean)
      }))
    }
    const code = btoa(unescape(encodeURIComponent(JSON.stringify(payload))))
    setExportCode(code)
    setStatus('Transfer code ready — paste it on your other device.')
  }

  const applyImport = async (): Promise<void> => {
    try {
      const payload = JSON.parse(decodeURIComponent(escape(atob(importCode.trim()))))
      let changed = 0
      if (payload.arl) {
        await store.saveSettings({ deezerArlToken: payload.arl })
        changed++
      }
      if (Array.isArray(payload.playlists)) {
        for (const pl of payload.playlists) {
          const created = await window.aura.library.createPlaylist(pl.name || 'Imported', pl.description || '')
          for (const tr of pl.tracks || []) await window.aura.library.addToPlaylist(created.id, tr)
          changed++
        }
        await store.refreshLibrary()
      }
      setStatus(changed ? `Received ${changed} item(s) — applied to this device.` : 'Nothing to import from that code.')
      setImportCode('')
    } catch {
      setStatus('That transfer code could not be read.')
    }
  }

  const copy = (text: string): void => {
    navigator.clipboard?.writeText(text).then(() => setStatus('Copied to clipboard.')).catch(() => {})
  }

  return (
    <div className="scroll">
      <div className="section-head" style={{ marginTop: 4 }}>
        <h2>AuraConnect</h2>
      </div>
      <p className="hint" style={{ color: 'var(--muted)', fontSize: 14, marginBottom: 18, maxWidth: 640 }}>
        Move your Deezer ARL and playlists between your Aura devices. Generate a transfer code here, then
        paste it on the other device — or paste a code you got from the AuraAmp app.
      </p>

      <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 16, maxWidth: 980 }}>
        {/* Send */}
        <div className="form-card" style={{ margin: 0 }}>
          <h3 style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
            <I.Connect size={18} /> Send from this device
          </h3>
          <p className="hint">Pairing code <b style={{ color: 'var(--accent)' }}>{pairCode}</b></p>
          <label className="check">
            <input type="checkbox" checked={includeArl} onChange={(e) => setIncludeArl(e.target.checked)} /> Include Deezer ARL token
          </label>
          <label className="check">
            <input type="checkbox" checked={includePlaylists} onChange={(e) => setIncludePlaylists(e.target.checked)} /> Include playlists ({store.library?.playlists.length ?? 0})
          </label>
          <button className="pill-btn" style={{ marginTop: 6 }} onClick={makeExport}>
            Generate transfer code
          </button>
          {exportCode && (
            <div style={{ marginTop: 14 }}>
              <textarea className="code-area" readOnly value={exportCode} onFocus={(e) => e.currentTarget.select()} />
              <button className="pill-btn ghost" style={{ marginTop: 8 }} onClick={() => copy(exportCode)}>
                Copy code
              </button>
            </div>
          )}
        </div>

        {/* Receive */}
        <div className="form-card" style={{ margin: 0 }}>
          <h3 style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
            <I.Download size={18} /> Receive on this device
          </h3>
          <p className="hint">Paste a transfer code from another Aura device.</p>
          <textarea
            className="code-area"
            placeholder="Paste transfer code…"
            value={importCode}
            onChange={(e) => setImportCode(e.target.value)}
          />
          <button className="pill-btn" style={{ marginTop: 8 }} disabled={!importCode.trim()} onClick={applyImport}>
            Receive & apply
          </button>
        </div>
      </div>

      {status && (
        <div className="badge ok" style={{ marginTop: 16 }}>
          {status}
        </div>
      )}

      <div className="form-card" style={{ marginTop: 16, maxWidth: 980 }}>
        <h3>Live pairing (mobile)</h3>
        <p className="hint">
          Live LAN pairing with the AuraAmp mobile app (AuraConnect sender) — scan/enter the 6-digit code to stream
          and push playlists in real time — connects through this same screen. Coming in the next build.
        </p>
      </div>
    </div>
  )
}
