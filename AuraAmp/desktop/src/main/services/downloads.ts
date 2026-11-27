// File downloads — ports the metadata/progress side of DownloadManager.kt/DownloadService.kt.
// Saves resolved streams to the user's app data so they play offline.
import { app, BrowserWindow } from 'electron'
import { createWriteStream } from 'fs'
import { mkdir } from 'fs/promises'
import { join } from 'path'
import type { Track } from '@shared/types'
import * as storeSvc from './store'

function dir(): string {
  return join(app.getPath('userData'), 'downloads')
}

function safeName(track: Track): string {
  return `${track.artist} - ${track.title}`.replace(/[^\w.\- ]+/g, '_').slice(0, 120) + '.mp3'
}

export async function downloadTrack(track: Track, streamUrl: string): Promise<{ ok: boolean; path?: string }> {
  if (!streamUrl) return { ok: false }
  await mkdir(dir(), { recursive: true })
  const dest = join(dir(), safeName(track))
  const res = await fetch(streamUrl)
  if (!res.ok || !res.body) return { ok: false }
  const total = Number(res.headers.get('content-length') || 0)
  let received = 0
  const file = createWriteStream(dest)
  const reader = (res.body as any as ReadableStream<Uint8Array>).getReader()
  const win = BrowserWindow.getAllWindows()[0]
  // eslint-disable-next-line no-constant-condition
  while (true) {
    const { done, value } = await reader.read()
    if (done) break
    received += value.length
    file.write(Buffer.from(value))
    if (total && win) win.webContents.send('download:progress', { id: track.id, progress: received / total })
  }
  file.end()
  storeSvc.recordDownload(track, dest)
  if (win) win.webContents.send('download:progress', { id: track.id, progress: 1 })
  return { ok: true, path: dest }
}
