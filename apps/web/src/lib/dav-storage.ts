import type { DavSyncBaseline } from './dav-protocol'
import type { DavConfig } from './dav-address'

interface DavProgress {
  deviceId: string
  baseline?: DavSyncBaseline
  lastSync?: number
}

export interface DavLegacyProfile extends DavProgress {
  config: DavConfig
  enabled: boolean
}

export interface DavDevice extends DavProgress {
  connection: string
}

type DavLocalProfile = DavDevice | DavLegacyProfile

function database(): Promise<IDBDatabase> {
  return new Promise((resolve, reject) => {
    const request = indexedDB.open('melora-dav', 1)
    request.onupgradeneeded = () => request.result.createObjectStore('profiles')
    request.onsuccess = () => resolve(request.result)
    request.onerror = () => reject(new Error('无法读取此浏览器的同步设置'))
  })
}
interface Envelope {
  key: CryptoKey
  iv: Uint8Array<ArrayBuffer>
  data: ArrayBuffer
}
async function transaction(scope: string, write?: Envelope | null): Promise<Envelope | undefined> {
  const db = await database()
  try {
    return await new Promise((resolve, reject) => {
      const tx = db.transaction('profiles', write === undefined ? 'readonly' : 'readwrite')
      const store = tx.objectStore('profiles')
      const read = write === undefined ? store.get(scope) : null
      if (write === null) store.delete(scope)
      else if (write) store.put(write, scope)
      tx.oncomplete = () => resolve(read?.result)
      tx.onabort = () => reject(new Error('无法保存同步设置，请检查浏览器存储权限与剩余空间'))
    })
  } finally {
    db.close()
  }
}
// 仅保存当前设备的合并进度。原来加密保存的连接配置由首次迁移读取。
export async function saveDavProfile(scope: string, profile: DavDevice | null) {
  if (!profile) {
    await transaction(scope, null)
    return
  }
  const key = await crypto.subtle.generateKey({ name: 'AES-GCM', length: 256 }, false, ['encrypt', 'decrypt'])
  const iv = crypto.getRandomValues(new Uint8Array(12))
  const data = await crypto.subtle.encrypt(
    { name: 'AES-GCM', iv, additionalData: new TextEncoder().encode(scope) },
    key,
    new TextEncoder().encode(JSON.stringify(profile)),
  )
  await transaction(scope, { key, iv, data })
}
export async function loadDavProfile(scope: string): Promise<DavLocalProfile | null> {
  const saved = await transaction(scope)
  if (!saved) return null
  const data = await crypto.subtle.decrypt(
    { name: 'AES-GCM', iv: saved.iv, additionalData: new TextEncoder().encode(scope) },
    saved.key,
    saved.data,
  )
  return JSON.parse(new TextDecoder().decode(data)) as DavLocalProfile
}
