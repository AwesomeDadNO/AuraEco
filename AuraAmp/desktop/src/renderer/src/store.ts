import { create } from 'zustand'
import type { Track, LibraryState, Settings, RepeatMode, RelatedArtist } from '@shared/types'

// Lazily forward to window.aura so the renderer works both in Electron (preload sets it before
// load) and in browser preview (devmock installs it just after modules import).
const api: typeof window.aura = new Proxy({} as any, {
  get: (_t, prop: string) => (window as any).aura?.[prop]
})

// ---------- Audio engine (single HTMLAudioElement) ----------
const audio = new Audio()
audio.preload = 'auto'
let lastRecordedId = ''
let playedAccumMs = 0
let lastTs = 0

export type Route =
  | { name: 'home' }
  | { name: 'search'; q?: string }
  | { name: 'artist'; id: string; artistName?: string; picture?: string }
  | { name: 'album'; id: string; cover?: string }
  | { name: 'playlist'; id: string }
  | { name: 'collection'; kind: 'liked' | 'downloads' | 'recent' | 'following' }
  | { name: 'library' }
  | { name: 'stats' }
  | { name: 'settings' }
  | { name: 'auraconnect' }
  | { name: 'charts' }
  | { name: 'server'; serverId: string }

interface AppState {
  // nav
  route: Route
  history: Route[]
  navigate: (r: Route) => void
  back: () => void

  // big-screen player overlay
  bigScreen: boolean
  setBigScreen: (v: boolean) => void

  // data
  settings: Settings | null
  library: LibraryState | null
  initData: () => Promise<void>
  refreshLibrary: () => Promise<void>
  saveSettings: (patch: Partial<Settings>) => Promise<void>

  // player
  queue: Track[]
  index: number
  playing: boolean
  buffering: boolean
  position: number
  duration: number
  volume: number
  shuffle: boolean
  repeat: RepeatMode
  current: () => Track | null

  playQueue: (tracks: Track[], startIndex?: number) => Promise<void>
  playTrack: (track: Track, context?: Track[]) => Promise<void>
  togglePlay: () => void
  next: (auto?: boolean) => Promise<void>
  prev: () => Promise<void>
  seek: (seconds: number) => void
  setVolume: (v: number) => void
  toggleShuffle: () => void
  cycleRepeat: () => void
  playNext: (track: Track) => void
  addToQueue: (track: Track) => void

  // library actions
  toggleLike: (track: Track) => Promise<void>
  isLiked: (id: string) => boolean
  toggleFollow: (artist: RelatedArtist) => Promise<void>
  isFollowing: (id: string) => boolean
}

export const useStore = create<AppState>((set, get) => {
  // ---- audio listeners ----
  audio.addEventListener('timeupdate', () => {
    const now = performance.now()
    if (get().playing && lastTs) playedAccumMs += now - lastTs
    lastTs = now
    set({ position: audio.currentTime || 0 })
  })
  audio.addEventListener('durationchange', () => set({ duration: isFinite(audio.duration) ? audio.duration : 0 }))
  audio.addEventListener('playing', () => set({ playing: true, buffering: false }))
  audio.addEventListener('pause', () => set({ playing: false }))
  audio.addEventListener('waiting', () => set({ buffering: true }))
  audio.addEventListener('ended', () => get().next(true))
  audio.addEventListener('error', () => set({ buffering: false }))

  async function load(index: number, autoplay = true): Promise<void> {
    const { queue } = get()
    const track = queue[index]
    if (!track) return
    // flush stats for previous track
    flushPlay()
    set({ index, buffering: true, position: 0, duration: track.durationSeconds || 0 })
    try {
      const url = await api.play.resolve(track)
      if (!url) {
        set({ buffering: false })
        return
      }
      if (get().queue[get().index]?.id !== track.id && get().index !== index) return
      audio.src = url
      audio.volume = get().volume
      lastRecordedId = track.id
      playedAccumMs = 0
      lastTs = performance.now()
      if (autoplay) await audio.play().catch(() => set({ buffering: false, playing: false }))
      api.library.recordPlay(track, 0).then((lib) => set({ library: lib }))
    } catch {
      set({ buffering: false })
    }
  }

  function flushPlay(): void {
    if (lastRecordedId && playedAccumMs > 1000) {
      const t = get().queue.find((x) => x.id === lastRecordedId)
      if (t) api.library.recordPlay(t, playedAccumMs).then((lib) => set({ library: lib }))
    }
    playedAccumMs = 0
  }

  function shuffled<T>(arr: T[]): T[] {
    const a = [...arr]
    for (let i = a.length - 1; i > 0; i--) {
      const j = Math.floor(Math.random() * (i + 1))
      ;[a[i], a[j]] = [a[j], a[i]]
    }
    return a
  }

  return {
    route: { name: 'home' },
    history: [],
    bigScreen: false,
    setBigScreen: (v) => set({ bigScreen: v }),
    navigate: (r) => set((st) => ({ route: r, history: [...st.history, st.route] })),
    back: () =>
      set((st) => {
        if (st.history.length === 0) return {}
        const prev = st.history[st.history.length - 1]
        return { route: prev, history: st.history.slice(0, -1) }
      }),

    settings: null,
    library: null,
    initData: async () => {
      const [settings, library] = await Promise.all([api.settings.get(), api.library.get()])
      set({ settings, library, volume: settings.volume ?? 0.8 })
      audio.volume = settings.volume ?? 0.8
    },
    refreshLibrary: async () => set({ library: await api.library.get() }),
    saveSettings: async (patch) => set({ settings: await api.settings.set(patch) }),

    queue: [],
    index: 0,
    playing: false,
    buffering: false,
    position: 0,
    duration: 0,
    volume: 0.8,
    shuffle: false,
    repeat: 'off',
    current: () => get().queue[get().index] ?? null,

    playQueue: async (tracks, startIndex = 0) => {
      const list = tracks.filter((t) => !t.isAlbum)
      if (list.length === 0) return
      const start = get().shuffle ? 0 : startIndex
      const ordered = get().shuffle ? [list[startIndex], ...shuffled(list.filter((_, i) => i !== startIndex))] : list
      set({ queue: ordered })
      await load(start, true)
    },
    playTrack: async (track, context) => {
      if (context && context.length) {
        const idx = context.findIndex((t) => t.id === track.id)
        await get().playQueue(context, idx >= 0 ? idx : 0)
      } else {
        set({ queue: [track] })
        await load(0, true)
      }
    },
    togglePlay: () => {
      if (!get().current()) return
      if (audio.paused) {
        lastTs = performance.now()
        audio.play().catch(() => {})
      } else {
        flushPlay()
        audio.pause()
      }
    },
    next: async (auto = false) => {
      const { index, queue, repeat } = get()
      if (queue.length === 0) return
      if (auto && repeat === 'one') {
        await load(index, true)
        return
      }
      if (index + 1 < queue.length) await load(index + 1, true)
      else if (repeat === 'all') await load(0, true)
      else {
        flushPlay()
        audio.pause()
        set({ playing: false, position: 0 })
      }
    },
    prev: async () => {
      if (audio.currentTime > 4) {
        audio.currentTime = 0
        return
      }
      const { index } = get()
      if (index > 0) await load(index - 1, true)
      else audio.currentTime = 0
    },
    seek: (seconds) => {
      if (isFinite(seconds)) audio.currentTime = seconds
    },
    setVolume: (v) => {
      const vol = Math.max(0, Math.min(1, v))
      audio.volume = vol
      set({ volume: vol })
      api.settings.set({ volume: vol })
    },
    toggleShuffle: () => set((st) => ({ shuffle: !st.shuffle })),
    cycleRepeat: () =>
      set((st) => ({ repeat: st.repeat === 'off' ? 'all' : st.repeat === 'all' ? 'one' : 'off' })),
    playNext: (track) =>
      set((st) => {
        const q = [...st.queue]
        q.splice(st.index + 1, 0, track)
        return { queue: q }
      }),
    addToQueue: (track) => set((st) => ({ queue: [...st.queue, track] })),

    toggleLike: async (track) => set({ library: await api.library.toggleLike(track) }),
    isLiked: (id) => !!get().library?.likedTrackIds.includes(id),
    toggleFollow: async (artist) => set({ library: await api.library.toggleFollow(artist) }),
    isFollowing: (id) => !!get().library?.followedArtists.some((a) => a.id === id)
  }
})

export function fmtTime(sec: number): string {
  if (!isFinite(sec) || sec < 0) sec = 0
  const m = Math.floor(sec / 60)
  const s = Math.floor(sec % 60)
  return `${m}:${s.toString().padStart(2, '0')}`
}
