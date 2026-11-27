import { useEffect, useState, type JSX } from 'react'
import { useStore } from '../store'
import * as I from './Icons'

export function TopBar(): JSX.Element {
  const route = useStore((s) => s.route)
  const navigate = useStore((s) => s.navigate)
  const [q, setQ] = useState('')
  const isMac = navigator.platform.toLowerCase().includes('mac')

  useEffect(() => {
    if (route.name === 'search' && route.q !== undefined) setQ(route.q)
  }, [route])

  const submit = (): void => {
    if (q.trim()) navigate({ name: 'search', q: q.trim() })
  }

  return (
    <header className="topbar-full titlebar-drag">
      <div className="brand no-drag" onClick={() => navigate({ name: 'home' })} title="AuraAmp">
        <I.Logo size={34} />
      </div>
      <div className="search no-drag">
        <I.Search size={18} />
        <input
          value={q}
          placeholder="Search by artists, songs or albums"
          onChange={(e) => setQ(e.target.value)}
          onKeyDown={(e) => e.key === 'Enter' && submit()}
        />
      </div>
      {!isMac && (
        <div className="win-controls">
          <button onClick={() => window.aura.window.minimize()}>
            <I.Min />
          </button>
          <button onClick={() => window.aura.window.maximize()}>
            <I.Max />
          </button>
          <button className="close" onClick={() => window.aura.window.close()}>
            <I.Close />
          </button>
        </div>
      )}
    </header>
  )
}
