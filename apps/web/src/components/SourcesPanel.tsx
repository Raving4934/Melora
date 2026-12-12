import { useState, type FormEvent } from 'react'
import {
  Check,
  ClipboardPaste,
  Download,
  FileCode2,
  Link2,
  LoaderCircle,
  Plus,
  RefreshCw,
  Trash2,
} from 'lucide-react'
import { api, idPath, invalidate, send, useAPI } from '../lib/api'
import { currentDataSignal } from '../lib/data-identity'
import type { LXSource, SourcesState } from '../lib/source-types'
export type { LXSource, SourcesState } from '../lib/source-types'
import { errorMessage } from '../lib/format'
import { notify } from '../stores/ui'
import { IconButton, Modal, SectionHeader } from './UI'

const platformNames: Record<string, string> = {
  wy: '网抑云',
  tx: '扣扣',
  kw: '酷沃',
  kg: '酷购',
  mg: '米咕',
  local: '自定义',
}
async function refreshSources(owner: AbortSignal) {
  owner.throwIfAborted()
  await Promise.all([invalidate('/sources'), invalidate('/providers')])
  if (!owner.aborted) void invalidate('/')
}
export function SourcesPanel() {
  const query = useAPI<SourcesState>('/sources')
  const [importing, setImporting] = useState(false)
  const [deleting, setDeleting] = useState<LXSource | null>(null)
  const [busy, setBusy] = useState('')
  const [failures, setFailures] = useState<
    Record<string, { message: string; action: 'select' | 'check' | 'delete' | 'export' }>
  >({})
  const perform = async (source: LXSource, action: 'select' | 'check' | 'delete' | 'export') => {
    if (busy) return
    const owner = currentDataSignal()
    setBusy(source.id)
    setFailures((previous) => {
      const next = { ...previous }
      delete next[source.id]
      return next
    })
    try {
      if (action === 'select') await send('/sources/active', 'PUT', { id: source.id }, owner)
      if (action === 'check') {
        const result = await send<LXSource>(`/sources/${idPath(source.id)}/check`, 'POST', undefined, owner)
        if (result.status !== 'ready') {
          await refreshSources(owner)
          throw new Error(result.error || '初始化未通过')
        }
      }
      if (action === 'export') {
        const result = await api<{ filename: string; content: string }>(
          `/sources/${idPath(source.id)}/export`,
          { signal: owner },
        )
        if (typeof result.content !== 'string' || !result.content || typeof result.filename !== 'string')
          throw new Error('导出内容无效，请重新尝试')
        const blob = new Blob([result.content], { type: 'text/javascript;charset=utf-8' })
        if (blob.size > 512 * 1024) throw new Error('导出的音源超出大小限制')
        const url = URL.createObjectURL(blob)
        const link = document.createElement('a')
        link.href = url
        link.download = result.filename.replace(/[\/\\\u0000-\u001f\u007f]/g, '_') || 'melora-source.js'
        document.body.append(link)
        try {
          link.click()
        } finally {
          link.remove()
          setTimeout(() => URL.revokeObjectURL(url), 1000)
        }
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
  return (
    <section
      id="lx-source-settings"
      className="settings-section source-manager settings-lx"
      aria-label="LX音源管理"
    >
      <SectionHeader title="LX 音源配置" subtitle="管理在线音频检索源与第三方插件">
        <button
          type="button"
          className="button primary settings-source-import"
          aria-label="导入 LX 音源"
          disabled={query.data?.available === false}
          onClick={() => setImporting(true)}
        >
          <Plus size={15} />
          导入音源
        </button>
      </SectionHeader>
      <div className="lx-sources-table" role="table" aria-label="已导入 LX 音源">
        {queryError || query.data?.available === false || query.isPending || !query.data?.items.length ? (
          <div role="row">
            <div className="lx-table-state" role="cell" aria-colspan={4}>
              <span
                role="status"
                className={query.isPending ? 'loading-status-copy' : undefined}
                title={queryError ? errorMessage(queryError) : undefined}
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
        {query.data?.items.map((source) => (
          <div className="lx-source-row" role="row" key={source.id}>
            <div className="lx-source-name" role="cell">
              <strong title={source.name}>{source.name}</strong>
              <small title={source.author || source.filename}>
                {[source.version, source.author || source.filename].filter(Boolean).join(' · ')}
              </small>
            </div>
            <div
              className="lx-source-platforms"
              role="cell"
              title={Object.keys(source.platforms || {})
                .map((platform) => platformNames[platform] || platform)
                .join(' / ')}
            >
              {Object.keys(source.platforms || {}).length ? (
                Object.keys(source.platforms || {}).map((platform) => (
                  <span className="lx-platform-chip" key={platform}>
                    {platformNames[platform] || platform}
                  </span>
                ))
              ) : (
                <span className="lx-platform-empty">未声明平台</span>
              )}
            </div>
            <div className="lx-source-state" role="cell">
              <span
                className={`lx-status-pill ${
                  failures[source.id] || source.status === 'error' ? 'is-error' : `is-${source.status}`
                }`}
                title={failures[source.id]?.message || source.error}
                role="status"
              >
                {busy === source.id
                  ? '处理中…'
                  : failures[source.id]?.message ||
                    (source.status === 'ready'
                      ? '已初始化（正常）'
                      : source.status === 'checking'
                        ? '初始化中'
                        : source.error || '初始化失败')}
              </span>
            </div>
            <div className="lx-source-actions" role="cell">
              {failures[source.id] ? (
                <button
                  type="button"
                  className="button secondary small source-select"
                  disabled={!!busy}
                  aria-label={`重试音源 ${source.name}`}
                  onClick={() => void perform(source, failures[source.id].action)}
                >
                  重试
                </button>
              ) : (
                <button
                  type="button"
                  className={`button secondary small source-select ${
                    query.data?.activeSourceId === source.id ? 'is-active' : ''
                  }`}
                  disabled={!!busy || source.status !== 'ready' || query.data?.activeSourceId === source.id}
                  onClick={() => void perform(source, 'select')}
                >
                  {query.data?.activeSourceId === source.id ? (
                    <>
                      <Check size={13} />
                      使用中
                    </>
                  ) : (
                    '设为当前'
                  )}
                </button>
              )}
              <IconButton
                label={`检查音源 ${source.name}`}
                disabled={!!busy}
                onClick={() => void perform(source, 'check')}
              >
                <RefreshCw size={15} className={busy === source.id ? 'spin' : ''} />
              </IconButton>
              <IconButton
                label={`导出音源 ${source.name}`}
                disabled={!!busy}
                onClick={() => void perform(source, 'export')}
              >
                <Download size={15} />
              </IconButton>
              <IconButton
                label={`删除音源 ${source.name}`}
                disabled={!!busy}
                onClick={() => setDeleting(source)}
              >
                <Trash2 size={15} />
              </IconButton>
            </div>
          </div>
        ))}
      </div>
      {importing && <ImportSource onClose={() => setImporting(false)} />}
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

type SourceImportMode = 'file' | 'url'

function ImportSource({ onClose }: { onClose: () => void }) {
  const [mode, setMode] = useState<SourceImportMode>('file')
  const [file, setFile] = useState<File | null>(null)
  const [url, setURL] = useState('')
  const [pending, setPending] = useState(false)
  const [error, setError] = useState('')

  const submit = async (event: FormEvent) => {
    event.preventDefault()
    if (pending) return
    const sourceURL = url.trim()
    if (mode === 'file' && (!file || !file.name.toLowerCase().endsWith('.js') || file.size > 512 * 1024)) {
      setError('请选择不超过 512 KiB 的 .js 文件')
      return
    }
    if (mode === 'url') {
      try {
        const parsed = new URL(sourceURL)
        if (
          !['http:', 'https:'].includes(parsed.protocol) ||
          parsed.username ||
          parsed.password ||
          parsed.hash
        )
          throw new Error()
      } catch {
        setError('请输入不含凭据或片段的公网 HTTP/HTTPS 音源链接')
        return
      }
    }
    const owner = currentDataSignal()
    setPending(true)
    setError('')
    try {
      const body = mode === 'file' ? new FormData() : JSON.stringify({ url: sourceURL })
      if (body instanceof FormData) body.append('file', file!)
      const source = await api<LXSource>(mode === 'file' ? '/sources/import' : '/sources/import-url', {
        method: 'POST',
        body,
        signal: owner,
        timeoutMs: 20_000,
      })
      await refreshSources(owner)
      if (owner.aborted) return
      notify(
        source.status === 'ready'
          ? `已导入 ${source.name}`
          : `${mode === 'file' ? '文件' : '链接'}已导入，但初始化未通过：${source.error || '请重新检查'}`,
        source.status === 'ready' ? 'success' : 'info',
      )
      onClose()
    } catch (cause) {
      if (!owner.aborted) setError(errorMessage(cause))
    } finally {
      if (!owner.aborted) setPending(false)
    }
  }

  const httpWarning = mode === 'url' && isHTTPSourceURL(url)

  const pasteURL = async () => {
    if (pending) return
    try {
      const clipboard = navigator.clipboard
      if (!clipboard) throw new Error()
      const value = (await clipboard.readText()).trim()
      if (!value) throw new Error()
      setURL(value)
      setError('')
    } catch {
      setError('无法读取剪贴板，请手动粘贴链接')
    }
  }

  return (
    <Modal className="settings-source-modal" title="导入 LX 音源" onClose={() => !pending && onClose()}>
      <form
        onSubmit={(event) => {
          void submit(event)
        }}
      >
        <p className="modal-description">仅导入可信的 LX .js 文件或 HTTP/HTTPS 直链。</p>
        <div className="source-import-modes" role="tablist" aria-label="导入方式">
          <button
            type="button"
            role="tab"
            aria-selected={mode === 'file'}
            className={mode === 'file' ? 'active' : ''}
            disabled={pending}
            onClick={() => {
              setMode('file')
              setError('')
            }}
          >
            本地文件
          </button>
          <button
            type="button"
            role="tab"
            aria-selected={mode === 'url'}
            className={mode === 'url' ? 'active' : ''}
            disabled={pending}
            onClick={() => {
              setMode('url')
              setError('')
            }}
          >
            在线链接
          </button>
        </div>
        <div className="source-import-panel">
          {mode === 'file' ? (
            <label className="source-file-input">
              <div className="source-file-icon-plate">
                <FileCode2 size={24} />
              </div>
              <strong>{file?.name || '选择 .js 音源文件'}</strong>
              <span>最大 512 KiB</span>
              <input
                aria-label="LX音源文件"
                type="file"
                title=""
                accept=".js,application/javascript,text/javascript"
                disabled={pending}
                onChange={(event) => {
                  setFile(event.target.files?.[0] || null)
                  setError('')
                }}
              />
            </label>
          ) : (
            <div className="source-url-panel">
              <div className="source-url-row">
                <Link2 size={20} aria-hidden="true" />
                <input
                  aria-label="LX音源链接"
                  className="source-url-input"
                  type="url"
                  inputMode="url"
                  autoComplete="off"
                  spellCheck={false}
                  placeholder="粘贴 HTTP/HTTPS 音源链接"
                  value={url}
                  disabled={pending}
                  onChange={(event) => {
                    setURL(event.target.value)
                    setError('')
                  }}
                />
                <button
                  type="button"
                  className="source-url-paste"
                  disabled={pending}
                  onClick={() => void pasteURL()}
                >
                  <ClipboardPaste size={15} />
                  粘贴
                </button>
              </div>
              <span>支持公网 HTTP/HTTPS；GitHub 请使用 Raw 原始文件链接</span>
              <span
                className={`source-url-warning${httpWarning ? '' : ' is-hidden'}`}
                role="note"
                aria-hidden={!httpWarning}
              >
                HTTP 明文传输风险：内容可能被窃听或篡改，请确认来源可信。
              </span>
            </div>
          )}
        </div>
        <p className="form-feedback" role={error ? 'alert' : undefined}>
          {error || '\u00a0'}
        </p>
        <div className="modal-actions">
          <button type="button" className="button secondary" disabled={pending} onClick={onClose}>
            取消
          </button>
          <button
            className="button primary fixed-action"
            type="submit"
            disabled={pending || (mode === 'file' ? !file : !url.trim())}
          >
            {pending ? <LoaderCircle size={15} className="spin" /> : <Plus size={15} />}导入并检查
          </button>
        </div>
      </form>
    </Modal>
  )
}

function isHTTPSourceURL(raw: string) {
  try {
    return new URL(raw.trim()).protocol === 'http:'
  } catch {
    return false
  }
}
