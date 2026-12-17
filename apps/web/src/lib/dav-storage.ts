import type { DavConfig } from './dav-address'

interface LegacyProfile {
  config?: DavConfig
  enabled?: boolean
  connection?: string
  baseline?: { version: number; rows?: Record<string, unknown> }
}

interface Envelope {
  key: CryptoKey
  iv: Uint8Array<ArrayBuffer>
  data: ArrayBuffer
}

async function legacyTransaction(scope: string, remove = false): Promise<Envelope | undefined> {
  const db = await new Promise<IDBDatabase>((resolve, reject) => {
    const request = indexedDB.open('melora-dav', 1)
    request.onupgradeneeded = () => request.result.createObjectStore('profiles')
    request.onsuccess = () => resolve(request.result)
    request.onerror = () => reject(request.error)
  })
  try {
    return await new Promise((resolve, reject) => {
      const tx = db.transaction('profiles', remove ? 'readwrite' : 'readonly')
      const store = tx.objectStore('profiles')
      const read = remove ? store.delete(scope) : store.get(scope)
      tx.oncomplete = () => resolve(remove ? undefined : read.result)
      tx.onabort = () => reject(tx.error)
    })
  } finally {
    db.close()
  }
}

// 此处只读取旧版加密配置，服务端同步无需浏览器的安全上下文。
export async function readLegacyDav(generation: string) {
  if (!globalThis.indexedDB || !globalThis.crypto?.subtle) return undefined
  const scope = 'melora:dav:' + generation
  const saved = await legacyTransaction(scope)
  if (!saved) return undefined
  const data = await crypto.subtle.decrypt(
    { name: 'AES-GCM', iv: saved.iv, additionalData: new TextEncoder().encode(scope) },
    saved.key,
    saved.data,
  )
  const profile: LegacyProfile = JSON.parse(new TextDecoder().decode(data))
  return {
    config: profile.config,
    enabled: profile.enabled,
    connection: profile.connection,
    favorites:
      profile.baseline?.version === 1
        ? Object.keys(profile.baseline.rows ?? {}).filter(
            (key) => key.length <= 2048 && /^\["favorite(?:Albums|Artists)",/.test(key),
          )
        : [],
    finish: () => legacyTransaction(scope, true),
  }
}
