import { api, idPath } from './api'
import { apiURL } from './base'
import { readAttachment, saveAttachment } from './browser-download'
import { currentDataSignal } from './data-identity'

export const localMusicBatchLimit = 100

export async function downloadLocalMusic(ids: string[]) {
  if (!ids.length || ids.some((id) => !/^local:[0-9a-f]{64}$/.test(id))) throw new Error('请选择本地歌曲')
  if (ids.length === 1) {
    const link = document.createElement('a')
    link.href = apiURL('/local-music/' + idPath(ids[0]) + '/audio?download=1')
    link.download = ''
    document.body.append(link)
    try {
      link.click()
    } finally {
      link.remove()
    }
    return
  }
  const signal = currentDataSignal()
  const attachment = await api('/local-music/download', {
    signal,
    method: 'POST',
    timeoutMs: 30 * 60_000,
    body: JSON.stringify({ ids }),
    readResponse: readAttachment,
  })
  signal.throwIfAborted()
  saveAttachment(attachment)
}
