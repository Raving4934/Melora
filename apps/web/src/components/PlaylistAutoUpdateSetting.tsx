import { useId, useRef, useState } from 'react'
import { queryClient, useAPI } from '../lib/api'
import { currentDataSignal } from '../lib/data-identity'
import { errorMessage } from '../lib/format'
import {
  playlistImportSettingsPath as path,
  setPlaylistAutoUpdate,
  type PlaylistImportSettings,
} from '../lib/playlist-import'
import { notify } from '../stores/ui'
import { SectionHeader } from './UI'

export function PlaylistAutoUpdateSetting() {
  const settings = useAPI<PlaylistImportSettings>(path)
  const [saving, setSaving] = useState(false)
  const pending = useRef(false)
  const label = useId()
  const description = useId()
  const enabled = settings.data?.enabled === true
  async function toggle() {
    if (!settings.data || pending.current) return
    const owner = currentDataSignal()
    pending.current = true
    setSaving(true)
    try {
      const result = await setPlaylistAutoUpdate(!enabled, owner)
      owner.throwIfAborted()
      await queryClient.cancelQueries({ queryKey: [path], exact: true })
      owner.throwIfAborted()
      queryClient.setQueryData([path], result)
    } catch (cause) {
      if (!owner.aborted) notify(errorMessage(cause), 'error')
    } finally {
      pending.current = false
      if (!owner.aborted) setSaving(false)
    }
  }
  return (
    <section className="settings-section" aria-labelledby={label}>
      <SectionHeader title="在线歌单" />
      <div className="settings-card-body">
        <div className="settings-item" aria-busy={settings.isPending || saving}>
          <div className="settings-item-control">
            <strong id={label}>自动更新在线歌单</strong>
            <p id={description}>服务器每 24 小时检查已导入的歌单，关闭页面后仍可更新。</p>
            <button
              type="button"
              className="switch"
              role="switch"
              aria-labelledby={label}
              aria-describedby={description}
              aria-checked={enabled}
              aria-disabled={!settings.data || saving}
              onClick={() => void toggle()}
            >
              <span />
            </button>
          </div>
        </div>
        {settings.error && (
          <div className="discovery-inline-error" role="alert">
            <span>{errorMessage(settings.error)}</span>
            <button type="button" className="text-button" onClick={() => void settings.refetch()}>
              重试
            </button>
          </div>
        )}
      </div>
    </section>
  )
}
