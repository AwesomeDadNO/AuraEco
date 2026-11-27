import { create } from 'zustand'
import type { Track } from '@shared/types'

interface MenuState {
  open: boolean
  x: number
  y: number
  track: Track | null
  show: (x: number, y: number, track: Track) => void
  hide: () => void
}

export const useMenu = create<MenuState>((set) => ({
  open: false,
  x: 0,
  y: 0,
  track: null,
  show: (x, y, track) => set({ open: true, x, y, track }),
  hide: () => set({ open: false, track: null })
}))
