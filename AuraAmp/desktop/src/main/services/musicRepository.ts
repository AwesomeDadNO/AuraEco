// Home-screen content aggregator — ported from com.aura.amp.repository.MusicRepository.kt
import * as deezer from './deezer'
import * as itunes from './itunes'
import type { Track } from '@shared/types'

export async function heroRecommendations(): Promise<Track[]> {
  // Deezer global chart, top 5 — the "Aura Recommended" / Trending hero.
  return (await deezer.chartTracks('0', 50)).slice(0, 5)
}

export async function trending(): Promise<Track[]> {
  return deezer.chartTracks('0', 50)
}

export async function top50(region: string, albumsAndEps: boolean): Promise<Track[]> {
  const chartId = region || 'NO'
  if (!albumsAndEps) return (await deezer.chartTracks(chartId, 50)).slice(0, 50)
  const albums = await deezer.chartAlbums(chartId, 50)
  if (albums.length >= 50) return albums.slice(0, 50)
  return albums
}

/** Artist-radio recommendations seeded by followed/liked artists (falls back to chart artists). */
export async function auraRecommendations(seedArtistNames: string[]): Promise<Track[]> {
  let seeds = seedArtistNames.filter((v, i, a) => a.indexOf(v) === i).slice(0, 3)
  if (seeds.length === 0) seeds = (await deezer.chartArtists('0', 3)).map((a) => a.name)
  const result: Track[] = []
  for (const name of seeds) {
    const id = await deezer.findArtistId(name)
    if (!id) continue
    result.push(...(await deezer.artistRadio(id, 50)))
    if (dedupe(result).length >= 50) break
  }
  const distinct = dedupe(result).slice(0, 50)
  if (distinct.length >= 50) return distinct
  return dedupe([...distinct, ...(await deezer.chartTracks('0', 50))]).slice(0, 50)
}

export async function latestReleases(region: string): Promise<Track[]> {
  const albums = await deezer.chartAlbums('0', 50)
  return albums.slice(0, 20)
}

export async function playlistForYou(): Promise<{ title: string; tracks: Track[] }[]> {
  // Four curated rails for the "Playlist for you" strip, matching the design.
  const [topHits, deja, popular, trending] = await Promise.all([
    deezer.chartTracks('0', 30),
    deezer.artistRadio((await deezer.chartArtists('0', 1))[0]?.id ?? '', 24),
    deezer.chartTracks('0', 45),
    deezer.chartTracks('0', 36)
  ])
  return [
    { title: 'Top Hits', tracks: topHits },
    { title: 'Déjàvu', tracks: deja },
    { title: 'Popular', tracks: popular },
    { title: 'Trending', tracks: trending }
  ]
}

function dedupe(list: Track[]): Track[] {
  const seen = new Set<string>()
  return list.filter((t) => (seen.has(t.id) ? false : (seen.add(t.id), true)))
}

export async function iTunesSongs(region: string): Promise<Track[]> {
  return itunes.topSongs((region || 'no').toLowerCase(), 10)
}

export async function iTunesAlbums(region: string): Promise<Track[]> {
  return itunes.topAlbums((region || 'no').toLowerCase(), 10)
}
