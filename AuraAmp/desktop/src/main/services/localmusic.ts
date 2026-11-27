// Local music — pick a folder, scan for audio files, expose them as playable tracks (file:// URLs).
import { dialog } from 'electron'
import { readdir } from 'fs/promises'
import { join, extname, basename } from 'path'
import { pathToFileURL } from 'url'
import type { Track } from '@shared/types'

const EXT = new Set(['.mp3', '.flac', '.m4a', '.aac', '.wav', '.ogg', '.opus'])

async function walk(dir: string, depth: number, out: string[]): Promise<void> {
  if (depth > 6 || out.length > 5000) return
  let entries: any[]
  try {
    entries = await readdir(dir, { withFileTypes: true })
  } catch {
    return
  }
  for (const e of entries) {
    const full = join(dir, e.name)
    if (e.isDirectory()) await walk(full, depth + 1, out)
    else if (EXT.has(extname(e.name).toLowerCase())) out.push(full)
  }
}

function toTrack(path: string): Track {
  const name = basename(path, extname(path))
  // "Artist - Title" when present, else just the filename as the title
  const m = name.match(/^\s*(.+?)\s*[-–]\s*(.+?)\s*$/)
  const artist = m ? m[1] : 'Local'
  const title = m ? m[2] : name
  return {
    id: 'local:' + path,
    title,
    artist,
    album: 'Local files',
    coverUrl: '',
    streamUrl: pathToFileURL(path).toString(),
    origin: 'local',
    isDownloaded: true
  }
}

/** Open a folder picker and return the audio tracks found inside. */
export async function pickAndScan(): Promise<Track[]> {
  const r = await dialog.showOpenDialog({ properties: ['openDirectory'], title: 'Choose your music folder' })
  if (r.canceled || r.filePaths.length === 0) return []
  const files: string[] = []
  await walk(r.filePaths[0], 0, files)
  return files.sort().map(toTrack)
}
