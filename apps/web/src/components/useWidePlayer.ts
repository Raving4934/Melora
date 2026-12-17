import { useState, useEffect } from 'react'

const splitPlayer = '(min-width:840px), (min-width:540px) and (orientation:landscape) and (max-height:479px)'

export function useWidePlayer(enabled = true) {
  const [wide, setWide] = useState(() => enabled && !!window.matchMedia?.(splitPlayer).matches)
  useEffect(() => {
    if (!enabled) return
    const media = window.matchMedia?.(splitPlayer)
    const update = () => setWide(!!media?.matches)
    update()
    media?.addEventListener?.('change', update)
    return () => media?.removeEventListener?.('change', update)
  }, [enabled])
  return wide
}
