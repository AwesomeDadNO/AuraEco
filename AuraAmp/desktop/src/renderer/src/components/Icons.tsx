import type { JSX } from 'react'

type P = { size?: number; className?: string; fill?: boolean }
const s = (n = 20) => ({ width: n, height: n, viewBox: '0 0 24 24', fill: 'none', stroke: 'currentColor', strokeWidth: 1.9, strokeLinecap: 'round' as const, strokeLinejoin: 'round' as const })

// AuraAmp mark — symmetric sound-wave of rounded vertical bars (matches the app logo).
export const Logo = ({ size = 26 }: P): JSX.Element => {
  // Official AuraAmp mark: five rounded bars, symmetric single peak.
  const heights = [0.42, 0.78, 1, 0.78, 0.42]
  const bw = 2.7
  const gap = 1.5
  const pitch = bw + gap
  const total = heights.length * bw + (heights.length - 1) * gap
  const startX = (24 - total) / 2
  const maxH = 20
  return (
    <svg width={size} height={size} viewBox="0 0 24 24" fill="currentColor">
      {heights.map((h, i) => {
        const hh = h * maxH
        return <rect key={i} x={startX + i * pitch} y={12 - hh / 2} width={bw} height={hh} rx={bw / 2} />
      })}
    </svg>
  )
}
export const Home = (p: P): JSX.Element =>
  p.fill ? (
    <svg width={p.size ?? 20} height={p.size ?? 20} viewBox="0 0 24 24" fill="currentColor">
      <path d="M11.3 3.3a1 1 0 0 1 1.4 0l8 7.4a1 1 0 0 1 .3.74V20a1 1 0 0 1-1 1h-4.5a.5.5 0 0 1-.5-.5v-4.7a1 1 0 0 0-1-1h-3a1 1 0 0 0-1 1v4.7a.5.5 0 0 1-.5.5H4.5a1 1 0 0 1-1-1v-8.56a1 1 0 0 1 .32-.73l7.48-7.42z" />
    </svg>
  ) : (
    <svg {...s(p.size)}>
      <path d="M3.5 11.2 12 3.5l8.5 7.7" />
      <path d="M5.3 10v9.5a1 1 0 0 0 1 1H10v-5.3a1 1 0 0 1 1-1h2a1 1 0 0 1 1 1V20.5h3.7a1 1 0 0 0 1-1V10" />
    </svg>
  )
export const Heart = (p: P): JSX.Element => (
  <svg
    width={p.size ?? 20}
    height={p.size ?? 20}
    viewBox="0 0 24 24"
    fill={p.fill ? 'currentColor' : 'none'}
    stroke="currentColor"
    strokeWidth={p.fill ? 0 : 1.9}
    strokeLinejoin="round"
  >
    <path d="M12 20.3c-.3 0-.6-.1-.84-.3C7.2 16.86 2.6 13.2 2.6 8.9 2.6 6.3 4.6 4.3 7.1 4.3c1.7 0 3.3.9 4.1 2.4l.8 1.4.8-1.4c.8-1.5 2.4-2.4 4.1-2.4 2.5 0 4.5 2 4.5 4.6 0 4.3-4.6 7.96-8.56 11.1-.24.2-.54.3-.84.3z" />
  </svg>
)
export const Grid = (p: P): JSX.Element => (
  <svg {...s(p.size)}><circle cx="6" cy="6" r="2" /><circle cx="18" cy="6" r="2" /><circle cx="6" cy="18" r="2" /><circle cx="18" cy="18" r="2" /><circle cx="12" cy="12" r="2" /></svg>
)
export const Connect = (p: P): JSX.Element => (
  <svg {...s(p.size)}><circle cx="6" cy="12" r="2.4" /><circle cx="18" cy="6" r="2.4" /><circle cx="18" cy="18" r="2.4" /><path d="M8.1 11 15.9 7M8.1 13l7.8 4" /></svg>
)
export const Gear = (p: P): JSX.Element => (
  <svg {...s(p.size)}><circle cx="12" cy="12" r="3" /><path d="M12 2.5v3M12 18.5v3M4.2 7l2.6 1.5M17.2 15.5l2.6 1.5M4.2 17l2.6-1.5M17.2 8.5l2.6-1.5" /></svg>
)
export const Robot = (p: P): JSX.Element => (
  <svg {...s(p.size)}><rect x="4" y="8" width="16" height="11" rx="3" /><path d="M12 4v4M9 13h.01M15 13h.01M9 16h6" /><circle cx="12" cy="3" r="1.3" /></svg>
)
export const Person = (p: P): JSX.Element => (
  <svg {...s(p.size)}><circle cx="12" cy="8" r="3.6" /><path d="M5 20c0-3.6 3.1-6 7-6s7 2.4 7 6" /></svg>
)
export const Server = (p: P): JSX.Element => (
  <svg {...s(p.size)}><ellipse cx="12" cy="6" rx="7" ry="2.6" /><path d="M5 6v6c0 1.4 3.1 2.6 7 2.6s7-1.2 7-2.6V6M5 12v6c0 1.4 3.1 2.6 7 2.6s7-1.2 7-2.6v-6" /></svg>
)
export const Bars = (p: P): JSX.Element => (
  <svg {...s(p.size)}><path d="M5 20V9M12 20V4M19 20v-7" /></svg>
)
export const Folder = (p: P): JSX.Element => (
  <svg {...s(p.size)}><path d="M4 7a2 2 0 0 1 2-2h3.2a2 2 0 0 1 1.4.6L12 7h6a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2V7z" /></svg>
)
// AuraMusicEngine — a hexagonal core with a live pulse inside (distinct from plain media servers)
export const Engine = (p: P): JSX.Element => (
  <svg width={p.size ?? 20} height={p.size ?? 20} viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth={1.7} strokeLinecap="round" strokeLinejoin="round">
    <path d="M12 2.4 20.2 7v10L12 21.6 3.8 17V7L12 2.4z" />
    <path d="M7.5 12.4h2l1.4-3.3 1.8 6 1.3-2.7h2.5" />
  </svg>
)
export const Stats = (p: P): JSX.Element => (
  <svg {...s(p.size)}><path d="M5 20V10M12 20V4M19 20v-7" /></svg>
)
export const Headphones = (p: P): JSX.Element => (
  <svg {...s(p.size)}><path d="M4 14v-2a8 8 0 0 1 16 0v2" /><rect x="3" y="13" width="4" height="7" rx="1.5" /><rect x="17" y="13" width="4" height="7" rx="1.5" /></svg>
)
export const Doc = (p: P): JSX.Element => (
  <svg {...s(p.size)}><rect x="5" y="3" width="14" height="18" rx="2" /><path d="M9 8h6M9 12h6M9 16h3" /></svg>
)
export const Clock = (p: P): JSX.Element => (
  <svg {...s(p.size)}><circle cx="12" cy="12" r="8.5" /><path d="M12 7.5V12l3 2" /></svg>
)
export const Calendar = (p: P): JSX.Element => (
  <svg {...s(p.size)}><rect x="4" y="5" width="16" height="16" rx="2" /><path d="M8 3v4M16 3v4M4 10h16" /></svg>
)
export const Search = (p: P): JSX.Element => (
  <svg {...s(p.size)}><circle cx="11" cy="11" r="7" /><path d="m20 20-3.2-3.2" /></svg>
)
export const Play = (p: P): JSX.Element => (
  <svg width={p.size ?? 20} height={p.size ?? 20} viewBox="0 0 24 24" fill="currentColor"><path d="M8 5.5v13a1 1 0 0 0 1.5.87l10-6.5a1 1 0 0 0 0-1.74l-10-6.5A1 1 0 0 0 8 5.5z" /></svg>
)
export const Pause = (p: P): JSX.Element => (
  <svg width={p.size ?? 20} height={p.size ?? 20} viewBox="0 0 24 24" fill="currentColor"><rect x="6.5" y="5" width="4" height="14" rx="1.3" /><rect x="13.5" y="5" width="4" height="14" rx="1.3" /></svg>
)
export const Prev = (p: P): JSX.Element => (
  <svg width={p.size ?? 20} height={p.size ?? 20} viewBox="0 0 24 24" fill="currentColor"><path d="M7 5v14a1 1 0 0 0 2 0v-5.5l8.5 5.4A1 1 0 0 0 19 18V6a1 1 0 0 0-1.5-.9L9 10.5V5a1 1 0 0 0-2 0z" /></svg>
)
export const Next = (p: P): JSX.Element => (
  <svg width={p.size ?? 20} height={p.size ?? 20} viewBox="0 0 24 24" fill="currentColor"><path d="M17 5v14a1 1 0 0 1-2 0v-5.5l-8.5 5.4A1 1 0 0 1 5 18V6a1 1 0 0 1 1.5-.9L15 10.5V5a1 1 0 0 1 2 0z" /></svg>
)
export const Shuffle = (p: P): JSX.Element => (
  <svg {...s(p.size)}><path d="M3 6h3.5l10 12H21M3 18h3.5l3-3.6M14.5 7.6 16.5 6H21M18 3l3 3-3 3M18 15l3 3-3 3" /></svg>
)
export const Repeat = (p: P): JSX.Element => (
  <svg {...s(p.size)}><path d="M17 3l3 3-3 3" /><path d="M20 6H8a4 4 0 0 0-4 4v1" /><path d="M7 21l-3-3 3-3" /><path d="M4 18h12a4 4 0 0 0 4-4v-1" /></svg>
)
export const RepeatOne = (p: P): JSX.Element => (
  <svg {...s(p.size)}><path d="M17 3l3 3-3 3" /><path d="M20 6H8a4 4 0 0 0-4 4v1" /><path d="M7 21l-3-3 3-3" /><path d="M4 18h12a4 4 0 0 0 4-4v-1" /><path d="M12 10.5 13.3 10v4" /></svg>
)
export const More = (p: P): JSX.Element => (
  <svg width={p.size ?? 20} height={p.size ?? 20} viewBox="0 0 24 24" fill="currentColor"><circle cx="5" cy="12" r="1.8" /><circle cx="12" cy="12" r="1.8" /><circle cx="19" cy="12" r="1.8" /></svg>
)
export const Volume = (p: P): JSX.Element => (
  <svg {...s(p.size)}><path d="M4 9v6h4l5 4V5L8 9H4z" /><path d="M16.5 8.5a5 5 0 0 1 0 7M19 6a8 8 0 0 1 0 12" /></svg>
)
export const Plus = (p: P): JSX.Element => (
  <svg {...s(p.size)}><path d="M12 5v14M5 12h14" /></svg>
)
export const Check = (p: P): JSX.Element => (
  <svg {...s(p.size)}><path d="M20 6 9 17l-5-5" /></svg>
)
export const Download = (p: P): JSX.Element => (
  <svg {...s(p.size)}><path d="M12 3v12M7 11l5 5 5-5" /><path d="M5 21h14" /></svg>
)
export const Queue = (p: P): JSX.Element => (
  <svg {...s(p.size)}><path d="M4 7h11M4 12h11M4 17h7" /><circle cx="18" cy="16" r="3" /><path d="M21 16V8l-2 1" /></svg>
)
export const Min = (): JSX.Element => <svg width={14} height={14} viewBox="0 0 14 14" stroke="currentColor" strokeWidth={1.4}><path d="M3 7h8" /></svg>
export const Max = (): JSX.Element => <svg width={12} height={12} viewBox="0 0 12 12" stroke="currentColor" strokeWidth={1.3} fill="none"><rect x="1.5" y="1.5" width="9" height="9" rx="1.5" /></svg>
export const Close = (): JSX.Element => <svg width={14} height={14} viewBox="0 0 14 14" stroke="currentColor" strokeWidth={1.4}><path d="M3 3l8 8M11 3l-8 8" /></svg>
export const Mic = (p: P): JSX.Element => (
  <svg {...s(p.size)}><rect x="9" y="3" width="6" height="11" rx="3" /><path d="M5 11a7 7 0 0 0 14 0M12 18v3" /></svg>
)
export const Expand = (p: P): JSX.Element => (
  <svg {...s(p.size)}><path d="M4 9V4h5M20 9V4h-5M4 15v5h5M20 15v5h-5" /></svg>
)
export const Edit = (p: P): JSX.Element => (
  <svg {...s(p.size)}><path d="M4 20h4L18.5 9.5a2 2 0 0 0-3-3L5 17v3z" /><path d="M13.5 6.5l3 3" /></svg>
)
export const Trash = (p: P): JSX.Element => (
  <svg {...s(p.size)}><path d="M4 7h16M9 7V5h6v2M6 7l1 13h10l1-13" /></svg>
)
export const Filter = (p: P): JSX.Element => (
  <svg {...s(p.size)}><path d="M4 5h16l-6 8v5l-4 2v-7L4 5z" /></svg>
)
// --- brand glyphs (filled, single-color) ---
const brand = (n = 20) => ({ width: n, height: n, viewBox: '0 0 24 24', fill: 'currentColor' })
export const Instagram = (p: P): JSX.Element => (
  <svg {...s(p.size)}><rect x="3.5" y="3.5" width="17" height="17" rx="5" /><circle cx="12" cy="12" r="4" /><circle cx="17.3" cy="6.7" r="1.1" fill="currentColor" stroke="none" /></svg>
)
export const YouTube = (p: P): JSX.Element => (
  <svg {...brand(p.size)}><path d="M23 12s0-3.2-.4-4.7a2.5 2.5 0 0 0-1.8-1.8C19.3 5 12 5 12 5s-7.3 0-8.8.5A2.5 2.5 0 0 0 1.4 7.3C1 8.8 1 12 1 12s0 3.2.4 4.7a2.5 2.5 0 0 0 1.8 1.8C4.7 19 12 19 12 19s7.3 0 8.8-.5a2.5 2.5 0 0 0 1.8-1.8C23 15.2 23 12 23 12zM9.8 15.3V8.7l6 3.3-6 3.3z" /></svg>
)
export const SoundCloud = (p: P): JSX.Element => (
  <svg {...brand(p.size)}><path d="M3 15v-3M5.5 16v-5M8 16v-6.5M10.5 16V8M13 16V7.5" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" fill="none" /><path d="M14.5 16h4.2a2.8 2.8 0 0 0 .3-5.6A5 5 0 0 0 10 9.5V16h4.5z" /></svg>
)
export const Spotify = (p: P): JSX.Element => (
  <svg {...brand(p.size)}><circle cx="12" cy="12" r="9.2" /><g stroke="var(--card)" strokeWidth="1.5" strokeLinecap="round" fill="none"><path d="M7.5 9.5c3-.8 6.2-.5 8.8 1" /><path d="M8 12.4c2.4-.6 5-.4 7 .8" /><path d="M8.5 15c1.8-.4 3.8-.3 5.4.6" /></g></svg>
)
export const XLogo = (p: P): JSX.Element => (
  <svg {...brand(p.size)}><path d="M4 4h3.8l4.2 5.6L16.6 4H20l-6.4 8.1L20.4 20h-3.8l-4.6-6.1L7.1 20H3.7l6.7-8.4L4 4z" /></svg>
)
