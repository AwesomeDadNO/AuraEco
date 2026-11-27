// Tiny HTTP helper for the main process. Mirrors the blocking httpGet() used in the
// Android repositories (MusicRepository.kt / DeezerApi.kt), but async via global fetch.

const UA = 'AURA-AMP/2.0 (Desktop)'

export async function httpGet(url: string, timeoutMs = 8000): Promise<string | null> {
  const ctrl = new AbortController()
  const t = setTimeout(() => ctrl.abort(), timeoutMs)
  try {
    const res = await fetch(url, {
      method: 'GET',
      headers: { 'User-Agent': UA, Accept: 'application/json, */*' },
      signal: ctrl.signal
    })
    if (!res.ok) return null
    return await res.text()
  } catch {
    return null
  } finally {
    clearTimeout(t)
  }
}

export async function httpJson<T = any>(url: string, timeoutMs = 8000): Promise<T | null> {
  const txt = await httpGet(url, timeoutMs)
  if (!txt) return null
  try {
    return JSON.parse(txt) as T
  } catch {
    return null
  }
}

export async function httpStatus(url: string, timeoutMs = 5000): Promise<number> {
  const ctrl = new AbortController()
  const t = setTimeout(() => ctrl.abort(), timeoutMs)
  try {
    const res = await fetch(url, { headers: { 'User-Agent': UA }, signal: ctrl.signal })
    return res.status
  } catch {
    return 0
  } finally {
    clearTimeout(t)
  }
}

export function enc(s: string): string {
  return encodeURIComponent(s)
}
