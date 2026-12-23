import { create } from 'zustand'
import type { Track } from '../lib/types'
import { trackKey } from '../lib/track-key'
export type SourceGateOperation = 'play' | 'download' | 'batch'
type TrackSelection = Track | readonly Track[] | null

function selectedTracks(selection: TrackSelection) {
  if (!selection) return null
  const tracks = 'id' in selection ? [selection] : selection
  const ids = new Set<string>()
  const unique = tracks.filter((track) => {
    const key = trackKey(track)
    if (ids.has(key)) return false
    ids.add(key)
    return true
  })
  return unique.length ? unique : null
}

interface UIState {
  toast: { id: number; message: string; kind: 'success' | 'error' | 'info' } | null
  playlistTracks: Track[] | null
  openPlaylist: (selection: TrackSelection) => void
  downloadTracks: Track[] | null
  notify: (message: string, kind?: 'success' | 'error' | 'info') => void
  openDownload: (selection: TrackSelection) => void
  sourceGate: SourceGateOperation | null
  openSourceGate: (operation: SourceGateOperation | null) => void
}
let toastTimer: ReturnType<typeof setTimeout>
export const useUI = create<UIState>((set) => ({
  toast: null,
  playlistTracks: null,
  openPlaylist: (selection) => set({ playlistTracks: selectedTracks(selection) }),
  downloadTracks: null,
  sourceGate: null,
  notify: (message, kind = 'info') => {
    clearTimeout(toastTimer)
    set({ toast: { id: Date.now(), message, kind } })
    toastTimer = setTimeout(() => set({ toast: null }), 5000)
  },
  openDownload: (selection) => set({ downloadTracks: selectedTracks(selection) }),
  openSourceGate: (sourceGate) => set({ sourceGate }),
}))
export const notify = (message: string, kind: 'success' | 'error' | 'info' = 'info') =>
  useUI.getState().notify(message, kind)
