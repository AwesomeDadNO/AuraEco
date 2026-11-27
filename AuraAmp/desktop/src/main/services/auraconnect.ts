// AuraConnect — pair Aura devices by a persistent 6-digit code and exchange the Deezer ARL + playlists.
// Discovery: a UDP broadcast carries the target code; the device whose code matches replies with its
// HTTP port. Transfer: the sender POSTs the payload to that device. Receiving works the same way — this
// device always listens, so another device that knows this device's 6-digit code can push to it.
import dgram from 'node:dgram'
import http from 'node:http'
import { networkInterfaces } from 'node:os'
import * as storeSvc from './store'
import type { Track } from '@shared/types'

const DISCO_PORT = 47809
const HTTP_PORT = 47810
const MAGIC = 'AURACONNECT1'

export interface AuraPayload {
  arl?: string
  playlists?: { name: string; description?: string; tracks: Track[] }[]
}

let httpServer: http.Server | null = null
let udpSocket: dgram.Socket | null = null
let onReceived: ((p: AuraPayload) => void) | null = null

function myCode(): string {
  return storeSvc.getAuraConnectCode()
}

function applyPayload(p: AuraPayload): number {
  let n = 0
  if (p.arl) {
    storeSvc.setSettings({ deezerArlToken: p.arl })
    n++
  }
  for (const pl of p.playlists ?? []) {
    storeSvc.createPlaylistWithTracks(pl.name || 'Shared playlist', pl.description || 'via AuraConnect', pl.tracks || [])
    n++
  }
  return n
}

/** Start the receiver (UDP responder + HTTP endpoint). Safe to call once at startup. */
export function startReceiver(notify: (p: AuraPayload) => void): void {
  onReceived = notify
  if (!httpServer) {
    httpServer = http.createServer((req, res) => {
      if (req.method === 'POST' && req.url === '/auraconnect') {
        let body = ''
        req.on('data', (c) => (body += c))
        req.on('end', () => {
          try {
            const msg = JSON.parse(body)
            if (msg.code !== myCode()) {
              res.writeHead(403).end('bad code')
              return
            }
            const count = applyPayload(msg.payload || {})
            onReceived?.(msg.payload || {})
            res.writeHead(200).end(JSON.stringify({ ok: true, applied: count }))
          } catch {
            res.writeHead(400).end('bad request')
          }
        })
      } else {
        res.writeHead(404).end()
      }
    })
    httpServer.listen(HTTP_PORT, () => {})
    httpServer.on('error', () => {})
  }
  if (!udpSocket) {
    udpSocket = dgram.createSocket({ type: 'udp4', reuseAddr: true })
    udpSocket.on('message', (buf, rinfo) => {
      try {
        const msg = JSON.parse(buf.toString())
        if (msg.magic === MAGIC && msg.q === 'where' && msg.code === myCode()) {
          const reply = Buffer.from(JSON.stringify({ magic: MAGIC, a: 'here', code: myCode(), port: HTTP_PORT }))
          udpSocket!.send(reply, rinfo.port, rinfo.address)
        }
      } catch {
        /* ignore */
      }
    })
    udpSocket.on('error', () => {})
    udpSocket.bind(DISCO_PORT, () => {
      try {
        udpSocket!.setBroadcast(true)
      } catch {
        /* ignore */
      }
    })
  }
}

function broadcastAddrs(): string[] {
  const out = new Set<string>(['255.255.255.255'])
  const ifs = networkInterfaces()
  for (const list of Object.values(ifs)) {
    for (const i of list ?? []) {
      if (i.family === 'IPv4' && !i.internal) {
        const ip = i.address.split('.')
        out.add(`${ip[0]}.${ip[1]}.${ip[2]}.255`)
      }
    }
  }
  return [...out]
}

/** Find a device on the LAN by its 6-digit code; resolves to {address, port} or null. */
function discover(code: string, timeoutMs = 2500): Promise<{ address: string; port: number } | null> {
  return new Promise((resolve) => {
    const sock = dgram.createSocket({ type: 'udp4', reuseAddr: true })
    let done = false
    const finish = (v: { address: string; port: number } | null): void => {
      if (done) return
      done = true
      try {
        sock.close()
      } catch {
        /* ignore */
      }
      resolve(v)
    }
    sock.on('message', (buf, rinfo) => {
      try {
        const msg = JSON.parse(buf.toString())
        if (msg.magic === MAGIC && msg.a === 'here' && msg.code === code) finish({ address: rinfo.address, port: msg.port })
      } catch {
        /* ignore */
      }
    })
    sock.on('error', () => finish(null))
    sock.bind(() => {
      try {
        sock.setBroadcast(true)
      } catch {
        /* ignore */
      }
      const q = Buffer.from(JSON.stringify({ magic: MAGIC, q: 'where', code }))
      for (const addr of broadcastAddrs()) sock.send(q, DISCO_PORT, addr)
    })
    setTimeout(() => finish(null), timeoutMs)
  })
}

/** Scan the local network for AuraMusicEngine servers announcing themselves (best-effort). */
export function discoverEngines(timeoutMs = 2500): Promise<{ name: string; url: string }[]> {
  return new Promise((resolve) => {
    const sock = dgram.createSocket({ type: 'udp4', reuseAddr: true })
    const found = new Map<string, { name: string; url: string }>()
    const finish = (): void => {
      try {
        sock.close()
      } catch {
        /* ignore */
      }
      resolve([...found.values()])
    }
    sock.on('message', (buf) => {
      try {
        const m = JSON.parse(buf.toString())
        if (m.magic === MAGIC && m.a === 'engine' && m.url) found.set(m.url, { name: m.name || 'AuraMusicEngine', url: m.url })
      } catch {
        /* ignore */
      }
    })
    sock.on('error', () => finish())
    sock.bind(() => {
      try {
        sock.setBroadcast(true)
      } catch {
        /* ignore */
      }
      const q = Buffer.from(JSON.stringify({ magic: MAGIC, q: 'engine' }))
      for (const addr of broadcastAddrs()) sock.send(q, DISCO_PORT, addr)
    })
    setTimeout(finish, timeoutMs)
  })
}

/** Send a payload to a device identified by its 6-digit code. */
export async function send(code: string, payload: AuraPayload): Promise<{ ok: boolean; message: string }> {
  if (!/^\d{6}$/.test(code)) return { ok: false, message: 'Enter a 6-digit code' }
  const target = await discover(code)
  if (!target) return { ok: false, message: 'No device found with that code on your network' }
  try {
    const res = await fetch(`http://${target.address}:${target.port}/auraconnect`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ code, payload })
    })
    if (!res.ok) return { ok: false, message: `Device refused (${res.status})` }
    const j: any = await res.json()
    return { ok: true, message: `Sent — device applied ${j.applied ?? 0} item(s)` }
  } catch {
    return { ok: false, message: 'Could not reach the device' }
  }
}
