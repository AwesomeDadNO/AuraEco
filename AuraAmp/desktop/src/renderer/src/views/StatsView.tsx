import { useMemo, type JSX } from 'react'
import { useStore } from '../store'

export function StatsView(): JSX.Element {
  const lib = useStore((s) => s.library)
  const stats = lib?.stats
  const weekHours = stats ? stats.weekPlaybackMs / 3_600_000 : 0
  const totalHours = stats ? stats.totalPlaybackMs / 3_600_000 : 0

  const topArtists = useMemo(() => {
    const counts: Record<string, number> = {}
    for (const t of lib?.recentlyPlayed ?? []) counts[t.artist] = (counts[t.artist] ?? 0) + 1
    return Object.entries(counts)
      .sort((a, b) => b[1] - a[1])
      .slice(0, 6)
  }, [lib])

  const card = (label: string, value: string, sub: string): JSX.Element => (
    <div className="panel" style={{ padding: 22, flex: 1 }}>
      <div style={{ color: 'var(--muted)', fontSize: 13 }}>{label}</div>
      <div style={{ fontSize: 40, fontWeight: 800, margin: '6px 0' }}>{value}</div>
      <div style={{ color: 'var(--faint)', fontSize: 12 }}>{sub}</div>
    </div>
  )

  return (
    <div className="scroll">
      <div className="section-head" style={{ marginTop: 4 }}>
        <h2>Listening stats</h2>
      </div>
      <div style={{ display: 'flex', gap: 16 }}>
        {card('This week', `${weekHours.toFixed(1)}h`, 'resets every 7 days')}
        {card('All time', `${totalHours.toFixed(1)}h`, 'since you started')}
        {card('Liked', String(lib?.likedTrackIds.length ?? 0), 'songs in your library')}
        {card('Following', String(lib?.followedArtists.length ?? 0), 'artists')}
      </div>

      <div className="section-head">
        <h2 style={{ fontSize: 18 }}>Most played artists</h2>
      </div>
      {topArtists.length === 0 && <div className="empty">Play some music to build your stats</div>}
      <div className="panel" style={{ padding: 8 }}>
        {topArtists.map(([name, n], i) => (
          <div key={name} className="poptrack" style={{ gridTemplateColumns: '24px 1fr 80px' }}>
            <div className="idx">{i + 1}</div>
            <div style={{ fontWeight: 600 }}>{name}</div>
            <div className="cell-dim" style={{ textAlign: 'right' }}>
              {n} plays
            </div>
          </div>
        ))}
      </div>
    </div>
  )
}
