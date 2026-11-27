// Lyrics client — synced + plain, via the free lrclib.net API (no key).
// Mirrors AuraLyricsClient in coretex.kt (time-tagged lines for the player's lyric view).
import { httpJson, enc } from './http'
import type { LyricsResult, Track } from '@shared/types'

function parseLrc(lrc: string): { timeMs: number; line: string }[] {
  const out: { timeMs: number; line: string }[] = []
  for (const raw of lrc.split('\n')) {
    const m = raw.match(/^((?:\[\d{1,2}:\d{2}(?:\.\d{1,3})?\])+)(.*)$/)
    if (!m) continue
    const text = m[2].trim()
    const tags = m[1].match(/\[\d{1,2}:\d{2}(?:\.\d{1,3})?\]/g) ?? []
    for (const tag of tags) {
      const tm = tag.match(/\[(\d{1,2}):(\d{2})(?:\.(\d{1,3}))?\]/)
      if (!tm) continue
      const ms =
        parseInt(tm[1], 10) * 60000 + parseInt(tm[2], 10) * 1000 + (tm[3] ? parseInt(tm[3].padEnd(3, '0'), 10) : 0)
      out.push({ timeMs: ms, line: text })
    }
  }
  return out.sort((a, b) => a.timeMs - b.timeMs)
}

export async function fetchLyrics(track: Track): Promise<LyricsResult> {
  const url =
    `https://lrclib.net/api/get?artist_name=${enc(track.artist)}&track_name=${enc(track.title)}` +
    (track.album ? `&album_name=${enc(track.album)}` : '') +
    (track.durationSeconds ? `&duration=${track.durationSeconds}` : '')
  const json: any = await httpJson(url)
  if (json && !json.error) {
    const synced = json.syncedLyrics ? parseLrc(json.syncedLyrics) : []
    return { synced, plain: json.plainLyrics || '', source: 'lrclib.net' }
  }
  // Fallback: search endpoint
  const list: any = await httpJson(`https://lrclib.net/api/search?q=${enc(`${track.artist} ${track.title}`)}`)
  const hit = Array.isArray(list) ? list[0] : null
  if (hit) {
    return { synced: hit.syncedLyrics ? parseLrc(hit.syncedLyrics) : [], plain: hit.plainLyrics || '', source: 'lrclib.net' }
  }
  return { synced: [], plain: '', source: '' }
}
