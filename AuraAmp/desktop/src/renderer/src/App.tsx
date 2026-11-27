import { useEffect, type JSX } from 'react'
import { useStore } from './store'
import { Sidebar } from './components/Sidebar'
import { TopBar } from './components/TopBar'
import { RightRail } from './components/RightRail'
import { PlayerBar } from './components/PlayerBar'
import { TrackMenu } from './components/TrackMenu'
import { BigScreenPlayer } from './components/BigScreenPlayer'
import { HomeView } from './views/HomeView'
import { SearchView } from './views/SearchView'
import { ArtistView } from './views/ArtistView'
import { AlbumView, PlaylistView, CollectionView } from './views/DetailViews'
import { LibraryView } from './views/LibraryView'
import { SettingsView } from './views/SettingsView'
import { ChartsView } from './views/ChartsView'
import { ServerView } from './views/ServerView'

function CurrentView(): JSX.Element {
  const route = useStore((s) => s.route)
  switch (route.name) {
    case 'home':
      return <HomeView />
    case 'search':
      return <SearchView q={route.q} />
    case 'artist':
      return <ArtistView id={route.id} name={route.artistName} picture={route.picture} />
    case 'album':
      return <AlbumView id={route.id} cover={route.cover} />
    case 'playlist':
      return <PlaylistView id={route.id} />
    case 'collection':
      return <CollectionView kind={route.kind} />
    case 'library':
      return <LibraryView />
    case 'charts':
      return <ChartsView />
    case 'server':
      return <ServerView serverId={route.serverId} />
    case 'stats':
    case 'auraconnect':
    case 'settings':
      return <SettingsView />
    default:
      return <HomeView />
  }
}

export default function App(): JSX.Element {
  const initData = useStore((s) => s.initData)
  const back = useStore((s) => s.back)

  useEffect(() => {
    initData()
  }, [initData])

  useEffect(() => {
    const onKey = (e: KeyboardEvent): void => {
      const tag = (e.target as HTMLElement)?.tagName
      if (tag === 'INPUT' || tag === 'TEXTAREA') return
      if (e.key === ' ') {
        e.preventDefault()
        useStore.getState().togglePlay()
      } else if (e.key === 'ArrowRight' && e.altKey) useStore.getState().next()
      else if (e.key === 'ArrowLeft' && e.altKey) useStore.getState().prev()
      else if ((e.key === 'Backspace' || (e.metaKey && e.key === '[')) ) back()
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [back])

  return (
    <div className="app">
      <TopBar />
      <div className="app-body">
        <Sidebar />
        <main className="center">
          <CurrentView />
        </main>
        <RightRail />
      </div>
      <PlayerBar />
      <TrackMenu />
      <BigScreenOverlay />
    </div>
  )
}

function BigScreenOverlay(): JSX.Element | null {
  const big = useStore((s) => s.bigScreen)
  return big ? <BigScreenPlayer /> : null
}
