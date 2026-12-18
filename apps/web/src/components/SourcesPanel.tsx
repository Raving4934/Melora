import { useEffect, useId, useState, type ReactNode } from 'react'
import { Check, Download, LoaderCircle, Plus, RefreshCw, Trash2, Ellipsis, CloudDownload } from 'lucide-react'
import { idPath, invalidate, send, useAPI } from '../lib/api'
import { currentDataSignal } from '../lib/data-identity'
import type { LXSource, SourcesState } from '../lib/source-types'
export type { LXSource, SourcesState } from '../lib/source-types'
import { errorMessage } from '../lib/format'
import { setPreference, usePreference } from '../lib/preferences'
import { readSourceExport, saveSourceDownload } from '../lib/source-transfer'
import {
  forgetSourceUpdateURL,
  canCheckSourceUpdate,
  clearMigratedSourceLinks,
  checkSourceUpdate,
  applySourceUpdate,
  type SourceUpdate,
} from '../lib/source-update'
import { notify } from '../stores/ui'
import { ExportSources, ImportSource } from './SourceTransfer'
import { IconButton, Modal, SectionHeader, SourceName } from './UI'
import './SourcesPanel.css'

type SourceAction = 'select' | 'check' | 'delete' | 'export' | 'update'
type SourceCommand = { action: SourceAction; title: string; icon: ReactNode; disabled?: boolean }
function commands(source: LXSource, selected: boolean): SourceCommand[] {
  const actions: SourceCommand[] = [
    {
      action: 'select',
      title: selected ? '使用中' : '设为当前',
      icon: <Check size={16} />,
      disabled: selected || source.status !== 'ready',
    },
  ]
  if (canCheckSourceUpdate(source))
    actions.push({ action: 'update', title: '检查更新', icon: <CloudDownload size={17} /> })
  actions.push(
    { action: 'check', title: '检查音源', icon: <RefreshCw size={16} /> },
    { action: 'export', title: '导出音源', icon: <Download size={16} /> },
    { action: 'delete', title: '删除音源', icon: <Trash2 size={16} /> },
  )
  return actions
}
async function refreshSources(owner: AbortSignal) {
  owner.throwIfAborted()
  await Promise.all([invalidate('/sources'), invalidate('/providers')])
  if (!owner.aborted) void invalidate('/')
}
export function SourcesPanel({ children }: { children?: ReactNode }) {
  const query = useAPI<SourcesState>('/sources')
  useEffect(() => {
    if (query.data) clearMigratedSourceLinks(query.data.items)
  }, [query.data])
  const aliases = usePreference('sourceAliases')
  const namingId = useId()
  const [importing, setImporting] = useState(false)
  const [exporting, setExporting] = useState(false)
  const [deleting, setDeleting] = useState<LXSource | null>(null)
  const [menuId, setMenuId] = useState<string | null>(null)
  const [pendingUpdate, setPendingUpdate] = useState<{ source: LXSource; update: SourceUpdate } | null>(null)
  const [busy, setBusy] = useState('')
  const [failures, setFailures] = useState<Record<string, { message: string; action: SourceAction }>>({})
  const perform = async (source: LXSource, action: SourceAction, approved?: SourceUpdate) => {
    if (busy) return
    const owner = currentDataSignal()
    setBusy(source.id)
    setFailures((previous) => {
      const next = { ...previous }
      delete next[source.id]
      return next
    })
    try {
      if (action === 'update') {
        if (!approved) {
          const update = await checkSourceUpdate(source, owner)
          owner.throwIfAborted()
          if (update) setPendingUpdate({ source, update })
          else {
            notify('已是最新版本', 'success')
            if (!source.canCheckUpdate) await invalidate('/sources')
          }
          return
        }
        try {
          const next = await applySourceUpdate(source, approved, owner)
          owner.throwIfAborted()
          notify('已更新 ' + next.name, 'success')
        } finally {
          if (!owner.aborted) {
            setPendingUpdate(null)
            await refreshSources(owner)
          }
        }
        return
      }
      if (action === 'select') await send('/sources/active', 'PUT', { id: source.id }, owner)
      if (action === 'check') {
        const result = await send<LXSource>(`/sources/${idPath(source.id)}/check`, 'POST', undefined, owner)
        if (result.status !== 'ready') {
          await refreshSources(owner)
          throw new Error(result.error || '初始化未通过')
        }
      }
      if (action === 'export') {
        const entry = await readSourceExport(source.id, owner)
        owner.throwIfAborted()
        saveSourceDownload(entry.name, new Blob([entry.code], { type: 'text/javascript;charset=utf-8' }))
        notify('已导出音源，请妥善保管文件中的个人配置', 'success')
        return
      }
      if (action === 'delete') {
        const result = await send<{ warning?: string }>(
          `/sources/${idPath(source.id)}`,
          'DELETE',
          undefined,
          owner,
        )
        owner.throwIfAborted()
        forgetSourceUpdateURL(source.id)
        if (result.warning) notify(result.warning, 'info')
        setDeleting(null)
      }
      await refreshSources(owner)
    } catch (error) {
      if (owner.aborted) return
      setFailures((previous) => ({ ...previous, [source.id]: { message: errorMessage(error), action } }))
    } finally {
      if (!owner.aborted) setBusy('')
    }
  }
  const queryError = query.error || query.backgroundError
  const items = query.data?.items || []
  const menuSource = items.find((item) => item.id === menuId)
  const activeId = query.data?.activeSourceId
  function invoke(source: LXSource, action: SourceAction) {
    setMenuId(null)
    if (action === 'delete') setDeleting(source)
    else void perform(source, action)
  }
  const blocked = !!busy || importing || exporting || !!deleting || !!pendingUpdate
  return (
    <section
      id="lx-source-settings"
      className="settings-section source-manager settings-lx"
      aria-label="LX音源管理"
    >
      <SectionHeader title="自定义源管理" subtitle="管理 LX 音源和换源规则">
        <button
          type="button"
          className="button source-transfer-trigger"
          aria-label="导入 LX 音源"
          disabled={blocked || query.data?.available === false}
          onClick={() => setImporting(true)}
        >
          <Plus size={15} />
          导入音源
        </button>
      </SectionHeader>
      <div className="settings-card-body">
        {children}
        <div className="settings-item">
          <div className="settings-item-control source-naming-control">
            <strong id={namingId}>歌曲来源显示名称</strong>
            <div className="source-naming-options" role="radiogroup" aria-labelledby={namingId}>
              {(['原名', '假名'] as const).map((label) => {
                const useAlias = label === '假名'
                return (
                  <label key={label}>
                    <input
                      className="sr-only"
                      type="radio"
                      name={namingId}
                      checked={aliases === useAlias}
                      onChange={() => {
                        if (!setPreference('sourceAliases', useAlias))
                          notify('当前窗口已应用，无法保存偏好', 'info')
                      }}
                    />
                    <span>{label}</span>
                  </label>
                )
              })}
            </div>
          </div>
        </div>
      </div>
      <div className="source-library-heading">
        <h3>
          已安装音源 <span>{items.length || ''}</span>
        </h3>
        <button
          type="button"
          className="button source-transfer-trigger"
          disabled={blocked || !items.length || query.data?.available === false}
          onClick={() => setExporting(true)}
        >
          <Download size={15} aria-hidden="true" />
          批量导出
        </button>
      </div>
      <div className="lx-sources-table" role="table" aria-label="已导入 LX 音源">
        {queryError || query.data?.available === false || query.isPending || !query.data?.items.length ? (
          <div role="row">
            <div className="lx-table-state" role="cell" aria-colspan={4}>
              <span
                role="status"
                className={query.isPending ? 'loading-status-copy' : undefined}
                data-tooltip={queryError ? errorMessage(queryError) : undefined}
              >
                {queryError
                  ? errorMessage(queryError)
                  : query.data?.available === false
                    ? 'LX 解析服务不可用'
                    : query.isPending
                      ? '正在读取音源…'
                      : '尚未导入音源'}
              </span>
              {query.isPending && (
                <span className="loading-rail" aria-hidden="true">
                  <span />
                </span>
              )}
              {queryError && (
                <button
                  type="button"
                  className="text-button"
                  disabled={query.isFetching}
                  onClick={() => void query.refetch()}
                >
                  重试
                </button>
              )}
            </div>
          </div>
        ) : (
          <div className="lx-table-header" role="row">
            <span role="columnheader">音源名称</span>
            <span role="columnheader">适配平台</span>
            <span role="columnheader">运行状态</span>
            <span role="columnheader">操作</span>
          </div>
        )}
        {items.map((source) => (
          <div className="lx-source-row" role="row" key={source.id} data-current={source.id === activeId}>
            <div className="lx-source-name" role="cell">
              <strong>{source.name}</strong>
              <small>{[source.version, source.author || source.filename].filter(Boolean).join(' · ')}</small>
            </div>
            <div className="lx-source-platforms" role="cell">
              {Object.keys(source.platforms || {}).length ? (
                Object.keys(source.platforms || {}).map((platform) => (
                  <span className="lx-platform-chip" key={platform}>
                    <SourceName id={platform} />
                  </span>
                ))
              ) : (
                <span className="lx-platform-empty">未声明平台</span>
              )}
            </div>
            <div className="lx-source-state" role="cell">
              <span
                className={`lx-status-pill is-${source.status}`}
                data-tooltip={source.error}
                role="status"
              >
                {busy === source.id ? (
                  '处理中…'
                ) : source.status === 'ready' ? (
                  <>
                    <span className="lx-status-wide">已初始化（正常）</span>
                    <span className="lx-status-short">{activeId === source.id ? '使用中' : '正常'}</span>
                  </>
                ) : source.status === 'checking' ? (
                  '初始化中'
                ) : (
                  source.error || '初始化失败'
                )}
              </span>
            </div>
            <div className="lx-source-actions" role="cell">
              <div className="lx-direct-actions">
                {commands(source, source.id === activeId).map(({ action, title, icon, disabled }) =>
                  action === 'select' ? (
                    <button
                      key={action}
                      type="button"
                      className={
                        'button secondary small source-select' + (activeId === source.id ? ' is-active' : '')
                      }
                      disabled={blocked || disabled}
                      onClick={() => invoke(source, action)}
                    >
                      {activeId === source.id && icon}
                      {title}
                    </button>
                  ) : (
                    <IconButton
                      key={action}
                      label={title + ' ' + source.name}
                      disabled={blocked}
                      onClick={() => invoke(source, action)}
                    >
                      {icon}
                    </IconButton>
                  ),
                )}
              </div>
              <IconButton
                className="lx-more"
                label={'更多操作 ' + source.name}
                aria-haspopup="dialog"
                aria-expanded={menuId === source.id}
                disabled={blocked}
                onClick={() => setMenuId(source.id)}
              >
                <Ellipsis size={20} />
              </IconButton>
            </div>
            {failures[source.id] && (
              <div className="lx-failure" role="cell">
                <span>{failures[source.id].message}</span>
                <button
                  type="button"
                  className="text-button"
                  disabled={blocked}
                  aria-label={'重试音源 ' + source.name}
                  onClick={() => invoke(source, failures[source.id].action)}
                >
                  重试
                </button>
              </div>
            )}
          </div>
        ))}
      </div>
      {pendingUpdate && (
        <Modal
          title="发现音源更新"
          className="settings-source-modal"
          onClose={() => !busy && setPendingUpdate(null)}
        >
          <div className="source-update-detail">
            <strong>{pendingUpdate.source.name}</strong>
            <span>
              {pendingUpdate.update.currentVersion || '当前版本'} →{' '}
              {pendingUpdate.update.remoteVersion || '新版本'}
            </span>
            <p>
              {new URL(pendingUpdate.update.originUrl).host}{' '}
              的脚本内容已变化。更新将运行新脚本，旧版保留，可切回使用。
            </p>
            {pendingUpdate.update.originUrl.startsWith('http:') && (
              <p className="source-url-warning">该链接使用 HTTP 明文传输，请确认来源可信。</p>
            )}
          </div>
          <div className="modal-actions">
            <button
              type="button"
              className="button secondary"
              disabled={!!busy}
              onClick={() => setPendingUpdate(null)}
            >
              取消
            </button>
            <button
              type="button"
              className="button primary fixed-action"
              disabled={!!busy}
              onClick={() => void perform(pendingUpdate.source, 'update', pendingUpdate.update)}
            >
              {busy ? <LoaderCircle size={16} className="spin" /> : <CloudDownload size={16} />}确认更新
            </button>
          </div>
        </Modal>
      )}
      {menuSource && (
        <Modal title={menuSource.name} className="lx-action-sheet" onClose={() => setMenuId(null)}>
          <p className="lx-sheet-meta">
            {[menuSource.version, menuSource.author || menuSource.filename].filter(Boolean).join(' · ')}
          </p>
          <div className="lx-sheet-actions">
            {commands(menuSource, menuSource.id === activeId).map(({ action, title, icon, disabled }) => (
              <button
                key={action}
                type="button"
                className={'lx-command is-' + action}
                aria-current={action === 'select' && menuSource.id === activeId ? true : undefined}
                onClick={() => invoke(menuSource, action)}
                disabled={blocked || disabled}
              >
                <span aria-hidden="true">{icon}</span>
                {title}
              </button>
            ))}
          </div>
        </Modal>
      )}
      {importing && <ImportSource onClose={() => setImporting(false)} onImported={refreshSources} />}
      {exporting && <ExportSources items={items} onClose={() => setExporting(false)} />}
      {deleting && (
        <Modal
          title="删除 LX 音源？"
          className="settings-source-modal"
          onClose={() => !busy && setDeleting(null)}
        >
          <p className="modal-description">删除「{deleting.name}」？收藏与下载文件不受影响。</p>
          <p className="form-feedback" role="status">
            {failures[deleting.id]?.message || '\u00a0'}
          </p>
          <div className="modal-actions">
            <button
              type="button"
              className="button secondary"
              disabled={!!busy}
              onClick={() => setDeleting(null)}
            >
              取消
            </button>
            <button
              type="button"
              className="button danger fixed-action"
              disabled={!!busy}
              onClick={() => void perform(deleting, 'delete')}
            >
              {busy ? <LoaderCircle size={15} className="spin" /> : <Trash2 size={15} />}确认删除
            </button>
          </div>
        </Modal>
      )}
    </section>
  )
}
