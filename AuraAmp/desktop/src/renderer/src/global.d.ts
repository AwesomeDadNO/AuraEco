import type { AuraApi } from '../../preload/index'

declare global {
  interface Window {
    aura: AuraApi
  }
}

export {}
