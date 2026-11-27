import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import App from './App'
import { installDevMock } from './devmock'
import { useStore } from './store'
import './styles.css'

// Visual-preview mode: when running the renderer in a plain browser (no Electron),
// install a mock API + a seeded now-playing track so the design can be screenshotted.
// In Electron, window.aura already exists, so installDevMock() no-ops.
if (!(window as any).aura) {
  installDevMock()
  const np = (window as any).__auraPreviewTrack
  if (np) useStore.setState({ queue: [np], index: 0, duration: 234, position: 105, playing: true })
}

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <App />
  </StrictMode>
)
