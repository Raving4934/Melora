export const audioTransportOptions = [
  { value: 'auto', label: '自动（推荐）' },
  { value: 'direct', label: '设备直连' },
  { value: 'relay', label: '服务器中转' },
] as const

export type AudioTransport = (typeof audioTransportOptions)[number]['value']
export const AUDIO_TRANSPORT_STORAGE_KEY = 'melora:audio-transport:v1'
const listeners = new Set<() => void>()
let sessionChoice: AudioTransport | undefined

function parseAudioTransport(value: string | null): AudioTransport {
  return audioTransportOptions.find((option) => option.value === value)?.value ?? 'auto'
}

export function getAudioTransport(): AudioTransport {
  if (sessionChoice) return sessionChoice
  try {
    return parseAudioTransport(window.localStorage.getItem(AUDIO_TRANSPORT_STORAGE_KEY))
  } catch {
    return 'auto'
  }
}

export function setAudioTransport(value: string): boolean {
  const choice = parseAudioTransport(value)
  let saved = false
  try {
    window.localStorage.setItem(AUDIO_TRANSPORT_STORAGE_KEY, choice)
    saved = true
  } catch {
    // 浏览器限制本地存储时仍允许当前标签页选择传输方式。
  }
  sessionChoice = saved ? undefined : choice
  for (const listener of listeners) listener()
  return saved
}

export function subscribeAudioTransport(listener: () => void) {
  const onStorage = (event: StorageEvent) => {
    if (event.key === null || event.key === AUDIO_TRANSPORT_STORAGE_KEY) listener()
  }
  listeners.add(listener)
  window.addEventListener('storage', onStorage)
  return () => {
    listeners.delete(listener)
    window.removeEventListener('storage', onStorage)
  }
}
