// AuraMusic Companion (AMC) client — the "AuraMusicEngine" server.
// Protocol per AuraCompanion/AMC/docs: UDP discovery on 47132, 6-digit pairing via /api/link/claim,
// then a Bearer-token library API (GET /api/library). Plain HTTP on the LAN (like Plex/Jellyfin).
import dgram from 'node:dgram'
import { networkInterfaces } from 'node:os'
import type { ServerAccount, Track } from '@shared/types'
import * as storeSvc from './store'

const DISCOVERY_PORT = 47132
const PROBE = 'AURA-DISCOVER|1'

export interface AmcServer {
  serverId: string
  name: string
  base: string
}

// AMC fields are percent-escaped (per AuraOS decodeAuraField): %0D %0A %7C %25.
function decodeField(v: string): string {
  return v
    .replace(/%0D/gi, '\r')
    .replace(/%0A/gi, '\n')
    .replace(/%7C/gi, '|')
    .replace(/%25/gi, '%')
}

function broadcastAddrs(): string[] {
  const out = new Set<string>(['255.255.255.255'])
  for (const list of Object.values(networkInterfaces())) {
    for (const i of list ?? []) {
      if (i.family === 'IPv4' && !i.internal) {
        const p = i.address.split('.')
        out.add(`${p[0]}.${p[1]}.${p[2]}.255`)
      }
    }
  }
  return [...out]
}

/** Discover AMC servers on the LAN (device type SERVER). */
export function discover(timeoutMs = 2500): Promise<AmcServer[]> {
  return new Promise((resolve) => {
    const sock = dgram.createSocket({ type: 'udp4', reuseAddr: true })
    const found = new Map<string, AmcServer>()
    const finish = (): void => {
      try {
        sock.close()
      } catch {
        /* ignore */
      }
      resolve([...found.values()])
    }
    sock.on('message', (buf, rinfo) => {
      const msg = buf.toString().trim()
      // AURA-HERE|1|<server_id>|<server_name>|SERVER|<http_port>  (fields percent-escaped)
      if (!msg.startsWith('AURA-HERE|')) return
      const f = msg.slice('AURA-HERE|'.length).split('|').map(decodeField)
      // f = [version, id, name, type, port]
      if (f.length === 5 && f[0] === '1' && f[3] === 'SERVER') {
        const port = parseInt(f[4], 10)
        if (port > 0 && port < 65536) {
          const base = `http://${rinfo.address}:${port}`
          found.set(f[1], { serverId: f[1], name: (f[2] || 'AuraMusic Companion').slice(0, 48), base })
        }
      }
    })
    sock.on('error', () => finish())
    sock.bind(() => {
      try {
        sock.setBroadcast(true)
      } catch {
        /* ignore */
      }
      const msg = Buffer.from(PROBE)
      for (const addr of broadcastAddrs()) sock.send(msg, DISCOVERY_PORT, addr)
    })
    setTimeout(finish, timeoutMs)
  })
}

function deviceId(): string {
  const s = storeSvc.getSettings() as any
  if (!s.amcDeviceId) {
    s.amcDeviceId = 'auraamp-desktop-' + Math.random().toString(36).slice(2, 10)
    storeSvc.setSettings({ amcDeviceId: s.amcDeviceId } as any)
  }
  return s.amcDeviceId
}

/** Confirm a base URL is an AMC server. */
export async function info(base: string): Promise<{ server_id: string; server_name: string; type?: string } | null> {
  try {
    const res = await fetch(`${base.replace(/\/+$/, '')}/api/link/info`)
    if (!res.ok) return null
    return await res.json()
  } catch {
    return null
  }
}

/** Pair with a 6-digit code; returns a ServerAccount holding the device token. */
export async function claim(base: string, code: string, name = 'AuraAmp Desktop'): Promise<ServerAccount> {
  const b = base.replace(/\/+$/, '')
  // Confirm it is an AMC server before claiming (like AuraOS does).
  const probe = await info(b)
  if (!probe || (probe as any).type !== 'SERVER') throw new Error('No AuraMusic Companion at that address')
  const res = await fetch(`${b}/api/link/claim`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ code: code.trim(), device_id: deviceId(), name, type: 'DESKTOP' })
  })
  if (res.status === 403) throw new Error('Wrong, used or expired code')
  if (res.status === 429) throw new Error('Too many attempts — wait a moment')
  if (!res.ok) throw new Error(`Pairing failed (${res.status})`)
  const j: any = await res.json()
  return {
    id: `amc:${j.server?.server_id || b}`,
    kind: 'amc',
    name: j.server?.server_name || 'AuraMusic Companion',
    baseUrl: b,
    token: j.token
  }
}

function toTrack(base: string, t: any): Track {
  const cover = t.cover_url ? `${base}${t.cover_url}${t.cover_url.includes('?') ? '&' : '?'}size=512` : ''
  const stream = t.stream_url ? `${base}${t.stream_url}` : ''
  return {
    id: 'amc:' + t.id,
    title: t.title ?? '',
    artist: t.artist ?? t.album_artist ?? '',
    album: t.album ?? '',
    coverUrl: cover,
    streamUrl: stream,
    origin: 'amc',
    durationSeconds: t.duration_ms ? Math.round(t.duration_ms / 1000) : 0
  }
}

/** Fetch the server's tracks (newest first). */
export async function library(acc: ServerAccount, limit = 500): Promise<Track[]> {
  if (!acc.token) return []
  const res = await fetch(`${acc.baseUrl}/api/library/tracks?offset=0&limit=${limit}`, {
    headers: { Authorization: `Bearer ${acc.token}` }
  })
  if (!res.ok) return []
  const j: any = await res.json()
  const items = j.items ?? j.tracks ?? []
  return (items as any[]).map((t) => toTrack(acc.baseUrl, t))
}
