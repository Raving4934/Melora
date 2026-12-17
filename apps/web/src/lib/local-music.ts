import { api, idPath } from './api'
import { apiURL } from './base'
import { readAttachment, saveAttachment } from './browser-download'
import { player, usePlayer } from '../stores/player'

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
  saveAttachment(
    await api('/local-music/download', {
      method: 'POST',
      timeoutMs: 30 * 60_000,
      body: JSON.stringify({ ids }),
      readResponse: readAttachment,
    }),
  )
}

export function removeLocalTracks(ids: string[]) {
  const deleted = new Set(ids)
  const state = usePlayer.getState()
  const queue = state.queue.filter((item) => !deleted.has(item.id))
  if (state.track && deleted.has(state.track.id)) player.stop()
  usePlayer.setState({
    queue,
    nextTrackIds: state.nextTrackIds.filter((id) => !deleted.has(id)),
    trackIds: state.trackIds.filter((id) => !deleted.has(id)),
  })
}
