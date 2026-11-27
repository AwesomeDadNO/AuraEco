import { type JSX } from 'react'
import { useStore } from '../store'
import { useAsync } from '../hooks'
import { TrackListPage } from './TrackListPage'
import type { Track } from '@shared/types'

export function ServerView({ serverId }: { serverId: string }): JSX.Element {
  const store = useStore()
  const acc = store.library?.servers.find((s) => s.id === serverId)
  const songs = useAsync(() => (acc ? window.aura.servers.songs(acc) : Promise.resolve([])), [serverId], [] as Track[])

  if (!acc)
    return (
      <div className="scroll">
        <div className="empty">Server not found — reconnect it in Settings.</div>
      </div>
    )

  return (
    <TrackListPage
      loading={songs.loading}
      tracks={songs.data}
      header={{
        kicker: acc.kind === 'amc' ? 'AuraMusicLibrary' : acc.kind.charAt(0).toUpperCase() + acc.kind.slice(1),
        title: acc.name,
        cover: songs.data[0]?.coverUrl,
        meta: '',
        description: acc.baseUrl,
        breadcrumb: (
          <>
            <a onClick={() => store.navigate({ name: 'home' })}>Home</a> / <b>{acc.name}</b>
          </>
        )
      }}
    />
  )
}
