import { useState, useRef, useEffect, useMemo, type JSX } from 'react'
import { useStore } from '../store'
import * as I from '../components/Icons'
import type { ServerAccount, Track } from '@shared/types'

export function SettingsView(): JSX.Element {
  const store = useStore()
  const s = store.settings
  const lib = store.library

  // ARL
  const [arl, setArl] = useState(s?.deezerArlToken ?? '')
  const [arlState, setArlState] = useState<'idle' | 'checking' | 'ok' | 'err'>('idle')

  // AuraConnect (6-digit)
  const [myCode, setMyCode] = useState('')
  const [peerCode, setPeerCode] = useState('')
  const [acArl, setAcArl] = useState(true)
  const [acPlaylists, setAcPlaylists] = useState(true)
  const [acMsg, setAcMsg] = useState('')
  const [acSending, setAcSending] = useState(false)

  // Spotify
  const [spotifyToken, setSpotifyToken] = useState(s?.spotifyToken ?? '')
  const [spotifyMsg, setSpotifyMsg] = useState('')

  // servers
  const [kind, setKind] = useState<'jellyfin' | 'emby' | 'plex'>('jellyfin')
  const [baseUrl, setBaseUrl] = useState('')
  const [user, setUser] = useState('')
  const [pass, setPass] = useState('')
  const [serverMsg, setServerMsg] = useState('')
  const [connecting, setConnecting] = useState(false)
  const [plexPin, setPlexPin] = useState<{ id: number; code: string } | null>(null)
  const [plexMsg, setPlexMsg] = useState('')
  const pollRef = useRef<ReturnType<typeof setInterval> | null>(null)

  // AuraMusicEngine = AMC server
  const [amcBase, setAmcBase] = useState('')
  const [amcCode, setAmcCode] = useState('')
  const [amcMsg, setAmcMsg] = useState('')
  const [amcBusy, setAmcBusy] = useState(false)
  const [scanning, setScanning] = useState(false)
  const [found, setFound] = useState<{ serverId: string; name: string; base: string }[]>([])

  useEffect(() => {
    window.aura.auraconnect.code().then(setMyCode)
    const off = window.aura.auraconnect.onReceived(() => {
      store.refreshLibrary()
      store.saveSettings({})
    })
    return () => {
      off()
      if (pollRef.current) clearInterval(pollRef.current)
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [])

  const stats = useMemo(() => {
    const st = lib?.stats
    return {
      week: st ? (st.weekPlaybackMs / 3_600_000).toFixed(1) : '0.0',
      total: st ? (st.totalPlaybackMs / 3_600_000).toFixed(1) : '0.0',
      liked: lib?.likedTrackIds.length ?? 0,
      following: lib?.followedArtists.length ?? 0
    }
  }, [lib])

  if (!s) return <div className="scroll" />

  const saveArl = async (): Promise<void> => {
    setArlState('checking')
    const ok = await window.aura.settings.validateArl(arl.trim())
    await store.saveSettings({ deezerArlToken: arl.trim() })
    setArlState(ok ? 'ok' : arl.trim() ? 'err' : 'idle')
  }

  const sendAura = async (): Promise<void> => {
    const payload: any = {}
    if (acArl && s.deezerArlToken) payload.arl = s.deezerArlToken
    if (acPlaylists && lib) payload.playlists = lib.playlists.map((p) => ({ name: p.name, description: p.description, tracks: (p.trackIds ?? []).map((id) => lib.likedTracks[id]).filter(Boolean) }))
    setAcSending(true)
    setAcMsg('Looking for device…')
    const res = await window.aura.auraconnect.send(peerCode.trim(), payload)
    setAcMsg(res.message)
    setAcSending(false)
    if (res.ok) setPeerCode('')
  }

  const connectSpotify = async (): Promise<void> => {
    await store.saveSettings({ spotifyToken: spotifyToken.trim() })
    setSpotifyMsg(spotifyToken.trim() ? 'Spotify token saved ✓' : 'Cleared')
  }

  const connectServer = async (): Promise<void> => {
    if (!baseUrl || !user) {
      setServerMsg('Enter a server URL and username')
      return
    }
    setConnecting(true)
    setServerMsg('')
    try {
      await window.aura.servers.connect(kind, baseUrl, user, pass)
      await store.refreshLibrary()
      setServerMsg('Connected ✓')
      setBaseUrl(''); setUser(''); setPass('')
    } catch (e: any) {
      setServerMsg(e?.message || 'Connection failed')
    } finally {
      setConnecting(false)
    }
  }

  const removeServer = async (acc: ServerAccount): Promise<void> => {
    await window.aura.servers.remove(acc.id)
    await store.refreshLibrary()
  }

  const startPlexPin = async (): Promise<void> => {
    setPlexMsg('')
    try {
      const pin = await window.aura.plex.pinStart()
      setPlexPin(pin)
      setPlexMsg('Enter the code at plex.tv/link — linking automatically…')
      if (pollRef.current) clearInterval(pollRef.current)
      pollRef.current = setInterval(async () => {
        const token = await window.aura.plex.pinCheck(pin.id)
        if (token) {
          if (pollRef.current) clearInterval(pollRef.current)
          const acc = await window.aura.plex.discover(token)
          await store.refreshLibrary()
          setPlexPin(null)
          setPlexMsg(acc ? `Linked to ${acc.name} ✓` : 'Linked, but no server found')
        }
      }, 2500)
    } catch (e: any) {
      setPlexMsg(e?.message || 'Could not start Plex linking')
    }
  }

  const scanAmc = async (): Promise<void> => {
    setScanning(true)
    setFound([])
    setAmcMsg('')
    const list = await window.aura.amc.discover()
    setFound(list)
    if (list.length === 1) setAmcBase(list[0].base)
    setScanning(false)
  }

  const pairAmc = async (): Promise<void> => {
    if (!amcBase.trim() || !/^\d{6}$/.test(amcCode.trim())) {
      setAmcMsg('Pick a server and enter its 6-digit code')
      return
    }
    setAmcBusy(true)
    setAmcMsg('Pairing…')
    try {
      await window.aura.amc.claim(amcBase.trim(), amcCode.trim())
      await store.refreshLibrary()
      setAmcMsg('Paired ✓ — opening its library button in the sidebar')
      setAmcCode('')
    } catch (e: any) {
      setAmcMsg(e?.message || 'Pairing failed')
    } finally {
      setAmcBusy(false)
    }
  }

  return (
    <div className="scroll">
      {/* Profile + listening stats */}
      <div className="section-head" style={{ marginTop: 4 }}>
        <h2>Profile</h2>
      </div>
      <div className="form-card" style={{ maxWidth: 980 }}>
        <div style={{ display: 'flex', alignItems: 'center', gap: 16, marginBottom: 18 }}>
          <div style={{ width: 64, height: 64, borderRadius: '50%', background: 'linear-gradient(135deg,#ff7a1a,#ff4d6d)', display: 'grid', placeItems: 'center', color: '#fff' }}>
            <I.Person size={30} />
          </div>
          <div>
            <div style={{ fontSize: 18, fontWeight: 700 }}>Your AuraAmp</div>
            <div style={{ color: 'var(--muted)', fontSize: 13 }}>Listening stats & connections</div>
          </div>
        </div>
        <div style={{ display: 'flex', gap: 12 }}>
          {[
            ['This week', `${stats.week}h`],
            ['All time', `${stats.total}h`],
            ['Liked', String(stats.liked)],
            ['Following', String(stats.following)]
          ].map(([l, v]) => (
            <div key={l} style={{ flex: 1, background: 'var(--panel-2)', borderRadius: 12, padding: '14px 16px' }}>
              <div style={{ color: 'var(--muted)', fontSize: 12 }}>{l}</div>
              <div style={{ fontSize: 26, fontWeight: 800, marginTop: 2 }}>{v}</div>
            </div>
          ))}
        </div>
      </div>

      {/* AuraConnect — 6-digit */}
      <div className="form-card" style={{ maxWidth: 980 }}>
        <h3 style={{ display: 'flex', alignItems: 'center', gap: 8 }}><I.Connect size={18} /> AuraConnect</h3>
        <p className="hint">Pair with another Aura device using a 6-digit code — send or receive your Deezer ARL and playlists over your network.</p>
        <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 18 }}>
          <div>
            <div style={{ color: 'var(--muted)', fontSize: 12, marginBottom: 6 }}>This device's code (share to receive)</div>
            <div style={{ fontSize: 40, fontWeight: 800, letterSpacing: '0.16em', color: 'var(--accent)' }}>{myCode || '——————'}</div>
            <div className="hint" style={{ marginTop: 6 }}>Another device sends to this code and it lands here automatically.</div>
          </div>
          <div>
            <div className="field">
              <label>Send to a device's 6-digit code</label>
              <input value={peerCode} onChange={(e) => setPeerCode(e.target.value.replace(/\D/g, '').slice(0, 6))} placeholder="000000" inputMode="numeric" />
            </div>
            <label className="check"><input type="checkbox" checked={acArl} onChange={(e) => setAcArl(e.target.checked)} /> Include Deezer ARL</label>
            <label className="check"><input type="checkbox" checked={acPlaylists} onChange={(e) => setAcPlaylists(e.target.checked)} /> Include playlists ({lib?.playlists.length ?? 0})</label>
            <button className="pill-btn" disabled={acSending || peerCode.length !== 6} onClick={sendAura}>
              {acSending ? 'Sending…' : 'Send'}
            </button>
          </div>
        </div>
        {acMsg && <div className={`badge ${acMsg.includes('Sent') ? 'ok' : ''}`} style={{ marginTop: 12 }}>{acMsg}</div>}
      </div>

      {/* Spotify */}
      <div className="form-card" style={{ maxWidth: 980 }}>
        <h3 style={{ display: 'flex', alignItems: 'center', gap: 8 }}><I.Spotify size={18} /> Spotify</h3>
        <p className="hint">Connect Spotify to import your playlists and liked songs (matched to Deezer for full playback).</p>
        <div className="field">
          <label>Spotify access token</label>
          <input type="password" value={spotifyToken} onChange={(e) => setSpotifyToken(e.target.value)} placeholder="Paste a Spotify access token" />
        </div>
        <div style={{ display: 'flex', gap: 12, alignItems: 'center' }}>
          <button className="pill-btn" onClick={connectSpotify}>{s.spotifyToken ? 'Update connection' : 'Connect Spotify'}</button>
          {s.spotifyToken && <span className="badge ok"><I.Check size={14} /> Connected</span>}
          {spotifyMsg && <span className="badge">{spotifyMsg}</span>}
        </div>
      </div>

      {/* Deezer ARL */}
      <div className="form-card" style={{ maxWidth: 980 }}>
        <h3>Full-quality streaming</h3>
        <p className="hint">Paste your Deezer ARL token for full-length playback via Eclipse. Without it, 30-second previews play. Stored locally only.</p>
        <div className="field">
          <label>Deezer ARL token</label>
          <input type="password" value={arl} onChange={(e) => setArl(e.target.value)} placeholder="ARL…" />
        </div>
        <div style={{ display: 'flex', gap: 12, alignItems: 'center' }}>
          <button className="pill-btn" onClick={saveArl}>{arlState === 'checking' ? 'Checking…' : 'Save & validate'}</button>
          {arlState === 'ok' && <span className="badge ok"><I.Check size={14} /> Valid token</span>}
          {arlState === 'err' && <span className="badge err">Could not validate</span>}
        </div>
        <div className="field" style={{ marginTop: 18 }}>
          <label>Playback quality</label>
          <select value={s.streamQuality} onChange={(e) => store.saveSettings({ streamQuality: e.target.value as any })}>
            <option value="full">Full (ARL / Eclipse)</option>
            <option value="preview">Previews (30s)</option>
          </select>
        </div>
      </div>

      {/* Region */}
      <div className="form-card" style={{ maxWidth: 980 }}>
        <h3>Charts & region</h3>
        <p className="hint">Country code used for iTunes and Deezer regional charts.</p>
        <div className="field">
          <label>Region (ISO country code)</label>
          <input value={s.region} onChange={(e) => store.saveSettings({ region: e.target.value.toUpperCase().slice(0, 2) })} placeholder="NO" />
        </div>
      </div>

      {/* Media servers */}
      <div className="form-card" style={{ maxWidth: 980 }}>
        <h3>Media servers</h3>
        <p className="hint">Connect Jellyfin, Emby or Plex. Each connected server gets its own button in the sidebar.</p>
        <div className="field">
          <label>Type</label>
          <select value={kind} onChange={(e) => setKind(e.target.value as any)}>
            <option value="jellyfin">Jellyfin</option>
            <option value="emby">Emby</option>
            <option value="plex">Plex</option>
          </select>
        </div>
        {kind === 'plex' ? (
          <>
            <p className="hint">Plex links with a PIN — no password. Click below, then enter the code at plex.tv/link.</p>
            {plexPin ? (
              <div style={{ display: 'flex', alignItems: 'center', gap: 16, marginBottom: 10 }}>
                <div style={{ fontSize: 30, fontWeight: 800, letterSpacing: '0.12em', color: 'var(--accent)' }}>{plexPin.code}</div>
                <div style={{ color: 'var(--muted)', fontSize: 13 }}>Go to <b style={{ color: 'var(--text)' }}>plex.tv/link</b> and enter this code.</div>
              </div>
            ) : (
              <button className="pill-btn" onClick={startPlexPin}>Link with PIN</button>
            )}
            {plexMsg && <div className={`badge ${plexMsg.includes('✓') ? 'ok' : ''}`} style={{ marginTop: 8 }}>{plexMsg}</div>}
          </>
        ) : (
          <>
            <div className="field">
              <label>Server URL</label>
              <input value={baseUrl} onChange={(e) => setBaseUrl(e.target.value)} placeholder="http://192.168.1.10:8096" />
            </div>
            <div style={{ display: 'flex', gap: 12 }}>
              <div className="field" style={{ flex: 1 }}><label>Username</label><input value={user} onChange={(e) => setUser(e.target.value)} /></div>
              <div className="field" style={{ flex: 1 }}><label>Password</label><input type="password" value={pass} onChange={(e) => setPass(e.target.value)} /></div>
            </div>
            <div style={{ display: 'flex', gap: 12, alignItems: 'center' }}>
              <button className="pill-btn" onClick={connectServer} disabled={connecting}>{connecting ? 'Connecting…' : 'Connect'}</button>
              {serverMsg && <span className={`badge ${serverMsg.includes('✓') ? 'ok' : 'err'}`}>{serverMsg}</span>}
            </div>
          </>
        )}
        {(lib?.servers.length ?? 0) > 0 && (
          <div style={{ marginTop: 18, display: 'flex', flexDirection: 'column', gap: 8 }}>
            {lib?.servers.map((acc) => (
              <div key={acc.id} style={{ display: 'flex', alignItems: 'center', gap: 12, background: 'var(--panel-2)', padding: '10px 14px', borderRadius: 10 }}>
                <div style={{ flex: 1 }}>
                  <div style={{ fontWeight: 600 }}>{acc.name} <span className="badge" style={{ marginLeft: 6 }}>{acc.kind}</span></div>
                  <div style={{ color: 'var(--muted)', fontSize: 12 }}>{acc.baseUrl}</div>
                </div>
                <button className="icon-btn" onClick={() => removeServer(acc)}><I.Trash size={18} /></button>
              </div>
            ))}
          </div>
        )}
      </div>

      {/* AuraMusicEngine (AMC server) */}
      <div className="form-card" style={{ maxWidth: 980 }}>
        <h3>AuraMusicEngine</h3>
        <p className="hint">Find your AuraMusic Companion server on the network, then enter the 6-digit code from its admin page to pair. Once paired it shows its whole library behind its own sidebar button.</p>
        <div style={{ display: 'flex', gap: 12, alignItems: 'center', marginBottom: 12 }}>
          <button className="pill-btn ghost" onClick={scanAmc} disabled={scanning}>{scanning ? 'Scanning…' : 'Search network'}</button>
          {found.length > 0 && <span className="badge ok">{found.length} server(s) found</span>}
          {!scanning && found.length === 0 && amcMsg === '' && <span className="badge">Click to scan, or enter the address below</span>}
        </div>
        {found.map((f) => (
          <div
            key={f.serverId}
            className="lib-row"
            onClick={() => setAmcBase(f.base)}
            style={{ cursor: 'pointer', border: amcBase === f.base ? '1px solid var(--accent)' : '1px solid transparent', borderRadius: 10 }}
          >
            <div className="lr-t"><div className="n">{f.name}</div><div className="a">{f.base}</div></div>
          </div>
        ))}
        <div className="field">
          <label>Server address</label>
          <input value={amcBase} onChange={(e) => setAmcBase(e.target.value)} placeholder="http://192.168.1.10:8484" />
        </div>
        <div className="field">
          <label>6-digit pairing code</label>
          <input value={amcCode} onChange={(e) => setAmcCode(e.target.value.replace(/\D/g, '').slice(0, 6))} placeholder="000000" inputMode="numeric" />
        </div>
        <div style={{ display: 'flex', gap: 12, alignItems: 'center' }}>
          <button className="pill-btn" onClick={pairAmc} disabled={amcBusy}>{amcBusy ? 'Pairing…' : 'Pair'}</button>
          {amcMsg && <span className={`badge ${amcMsg.includes('✓') ? 'ok' : amcMsg.includes('fail') || amcMsg.includes('Wrong') ? 'err' : ''}`}>{amcMsg}</span>}
        </div>
      </div>

      <div className="form-card" style={{ maxWidth: 980 }}>
        <h3>About</h3>
        <p className="hint">AuraAmp Desktop · v1.3.0 · ported from AuraAmp Android. Sources: Deezer, iTunes, Spotify, Jellyfin/Emby/Plex, AuraMusicEngine.</p>
      </div>
    </div>
  )
}
