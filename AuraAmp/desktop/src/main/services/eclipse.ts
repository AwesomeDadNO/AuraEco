// Eclipse full-stream resolver — ported from com.aura.amp.repository.EclipseManager.kt
// Uses the user's Deezer ARL token against the Eclipse proxy to turn a Deezer id into a
// full-length MP3 URL. With no ARL token, playback falls back to the 30s Deezer preview.
import { httpStatus, httpJson, enc } from './http'
import type { Track } from '@shared/types'

const HOST = 'https://eclipse.ultramax.vip'

export function manifestUrl(arl: string): string {
  if (!arl) return ''
  return `${HOST}/${arl}/manifest.json`
}

export async function validateArl(arl: string): Promise<boolean> {
  if (!arl.trim()) return false
  return (await httpStatus(`${HOST}/${arl}/manifest.json`, 5000)) === 200
}

/** Resolve a full-length stream URL for a track, mapping non-numeric ids to a Deezer id first. */
export async function resolveFullStream(arl: string, track: Track, fallbackUrl: string): Promise<string> {
  if (!arl.trim()) return fallbackUrl
  let deezerId = (track.id || '').replace(/^deezer:/, '')
  if (!/^\d+$/.test(deezerId)) {
    const json = await httpJson(`https://api.deezer.com/search?q=${enc(`${track.artist} ${track.title}`.trim())}`)
    const first = json?.data?.[0]
    if (first?.id) deezerId = String(first.id)
  }
  try {
    const res = await fetch(`${HOST}/${arl}/stream/${deezerId}`, {
      headers: { 'User-Agent': 'AURA-AMP/2.0' }
    })
    if (res.ok) {
      const body = await res.text()
      if (body.startsWith('{')) {
        const url = JSON.parse(body)?.url
        if (url) return url
      }
    }
  } catch {
    /* fall through */
  }
  return fallbackUrl
}
