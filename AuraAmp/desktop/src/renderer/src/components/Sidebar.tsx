import type { JSX } from 'react'
import { useStore, type Route } from '../store'
import * as I from './Icons'

interface Item {
  icon: (p: any) => JSX.Element
  route: Route
  match: (r: Route) => boolean
  label: string
  fillOnActive?: boolean
}

export function Sidebar(): JSX.Element {
  const route = useStore((s) => s.route)
  const navigate = useStore((s) => s.navigate)
  const servers = useStore((s) => s.library?.servers ?? [])

  const top: Item[] = [
    { icon: I.Home, route: { name: 'home' }, match: (r) => r.name === 'home', label: 'Home', fillOnActive: true },
    { icon: I.Doc, route: { name: 'library' }, match: (r) => ['library', 'playlist', 'artist', 'album', 'collection'].includes(r.name), label: 'Library' },
    { icon: I.Bars, route: { name: 'charts' }, match: (r) => r.name === 'charts', label: 'Charts' }
  ]

  // Dynamic libraries — one button per connected server (AMC / Plex / Emby / Jellyfin)
  const dyn: Item[] = servers.map((sv) => ({
    icon: sv.kind === 'amc' ? I.Engine : I.Server,
    route: { name: 'server', serverId: sv.id },
    match: (r) => r.name === 'server' && r.serverId === sv.id,
    label: sv.kind === 'amc' ? 'AuraMusicLibrary' : sv.name
  }))

  const Btn = (it: Item, key: string): JSX.Element => {
    const active = it.match(route)
    return (
      <button key={key} className={`rail-btn ${active ? 'active' : ''}`} title={it.label} onClick={() => navigate(it.route)}>
        <it.icon size={20} fill={active && it.fillOnActive} />
      </button>
    )
  }

  return (
    <div className="rail-wrap">
      <nav className="rail">
        {top.map((it, i) => Btn(it, 't' + i))}
        {dyn.length > 0 && <div className="rail-divider" />}
        {dyn.map((it, i) => Btn(it, 'd' + i))}
        <div className="rail-divider" />
        <button
          className={`rail-btn ${route.name === 'settings' ? 'active' : ''}`}
          title="Profile & settings"
          onClick={() => navigate({ name: 'settings' })}
        >
          <I.Person size={20} />
        </button>
      </nav>
    </div>
  )
}
