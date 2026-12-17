import { useId, useRef, useState, type FormEvent } from 'react'
import { ClipboardPaste, Download, FileCode2, Link2, LoaderCircle, Plus } from 'lucide-react'
import { importSourceURL } from '../lib/source-update'
import { currentDataSignal } from '../lib/data-identity'
import { errorMessage } from '../lib/format'
import type { LXSource } from '../lib/source-types'
import {
  createSourceBundle,
  importSourceFile,
  prepareSourceFiles,
  readSourceExport,
  saveSourceDownload,
} from '../lib/source-transfer'
import { notify } from '../stores/ui'
import { Modal } from './UI'
import './SourceTransfer.css'

type ImportMode = 'file' | 'url'
type ImportFailure = { file: File; error: string }
const importModes = [
  ['file', '本地文件'],
  ['url', '在线链接'],
] as const

export function ImportSource({
  onClose,
  onImported,
}: {
  onClose: () => void
  onImported: (owner: AbortSignal) => Promise<void>
}) {
  const [mode, setMode] = useState<ImportMode>('file')
  const [files, setFiles] = useState<File[]>([])
  const [url, setURL] = useState('')
  const [pending, setPending] = useState(false)
  const [error, setError] = useState('')
  const [status, setStatus] = useState('')
  const [failures, setFailures] = useState<ImportFailure[]>([])
  const stop = useRef(false)
  const importId = useId()
  const canStop = files.length > 1 || files.some((file) => /\.json$/i.test(file.name))

  function resetFeedback() {
    setError('')
    setStatus('')
    setFailures([])
  }

  function selectMode(value: ImportMode) {
    setMode(value)
    resetFeedback()
  }

  async function submit(event: FormEvent) {
    event.preventDefault()
    if (pending) return
    const owner = currentDataSignal()
    setPending(true)
    resetFeedback()
    stop.current = false
    try {
      if (mode === 'url') {
        const source = await importSourceURL(url, owner)
        await onImported(owner)
        owner.throwIfAborted()
        notifyImported(source)
        onClose()
        return
      }
      // 先检查完整合集。串行提交，避免同时初始化多个脚本。
      const uploads = await prepareSourceFiles(files)
      const imported: LXSource[] = []
      const issues: ImportFailure[] = []
      let next = 0
      for (; next < uploads.length && !stop.current; next++) {
        owner.throwIfAborted()
        const file = uploads[next]!
        if (uploads.length > 1) setStatus('正在导入 ' + (next + 1) + ' / ' + uploads.length)
        try {
          imported.push(await importSourceFile(file, owner))
        } catch (cause) {
          owner.throwIfAborted()
          issues.push({ file, error: errorMessage(cause) })
        }
      }
      if (next) await onImported(owner)
      owner.throwIfAborted()
      const skipped = uploads.slice(next)
      const needsCheck = imported.filter((source) => source.status !== 'ready').length
      const count = '已导入 ' + imported.length + ' 个音源'
      const summary = needsCheck ? count + '，' + needsCheck + ' 个待重新检查' : count
      if (issues.length || skipped.length) {
        if (uploads.length === 1 && issues.length) throw new Error(issues[0]!.error)
        setFiles([...issues.map(({ file }) => file), ...skipped])
        setFailures(issues)
        setStatus(
          [
            summary,
            issues.length ? issues.length + ' 个失败' : '',
            skipped.length ? skipped.length + ' 个未导入' : '',
          ]
            .filter(Boolean)
            .join('，'),
        )
        return
      }
      if (imported.length === 1) notifyImported(imported[0]!)
      else notify(summary, needsCheck ? 'info' : 'success')
      onClose()
    } catch (cause) {
      if (!owner.aborted) {
        setStatus('')
        setError(errorMessage(cause))
      }
    } finally {
      if (!owner.aborted) setPending(false)
    }
  }

  async function pasteURL() {
    if (pending) return
    try {
      const value = (await navigator.clipboard?.readText())?.trim()
      if (!value) throw new Error()
      setURL(value)
      resetFeedback()
    } catch {
      setError('无法读取剪贴板，请手动粘贴链接')
    }
  }

  const httpWarning = mode === 'url' && /^http:\/\//i.test(url.trim())
  return (
    <Modal className="settings-source-modal" title="导入 LX 音源" onClose={() => !pending && onClose()}>
      <form onSubmit={(event) => void submit(event)}>
        <p className="source-trust">仅导入你信任的音源文件或链接。</p>
        <div
          className="source-import-modes"
          role="tablist"
          aria-label="导入方式"
          onKeyDown={(event) => {
            if (pending || !['ArrowLeft', 'ArrowRight', 'Home', 'End'].includes(event.key)) return
            event.preventDefault()
            const next =
              event.key === 'Home' ? 'file' : event.key === 'End' ? 'url' : mode === 'file' ? 'url' : 'file'
            selectMode(next)
            document.getElementById(importId + '-' + next)?.focus()
          }}
        >
          {importModes.map(([value, label]) => (
            <button
              key={value}
              id={importId + '-' + value}
              type="button"
              role="tab"
              aria-selected={mode === value}
              aria-controls={importId + '-panel'}
              className={mode === value ? 'active' : ''}
              tabIndex={mode === value ? 0 : -1}
              disabled={pending}
              onClick={() => selectMode(value)}
            >
              {label}
            </button>
          ))}
        </div>
        <div
          id={importId + '-panel'}
          className="source-import-panel"
          role="tabpanel"
          aria-labelledby={importId + '-' + mode}
        >
          {mode === 'file' ? (
            <label className="source-file-input">
              <div className="source-file-icon-plate">
                <FileCode2 size={24} aria-hidden="true" />
              </div>
              <strong>
                {files.length > 1 ? '已选择 ' + files.length + ' 个文件' : files[0]?.name || '选择音源文件'}
              </strong>
              <span>可多选 .js，或选择一个安卓音源合集 .json</span>
              <input
                aria-label="LX音源文件"
                type="file"
                title=""
                accept=".js,.json,application/javascript,text/javascript,application/json"
                multiple
                disabled={pending}
                onChange={(event) => {
                  const selected = Array.from(event.target.files || [])
                  if (!selected.length) return
                  setFiles(selected)
                  // 允许再次选择同一份文件。
                  event.target.value = ''
                  resetFeedback()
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
                  placeholder="输入音源链接"
                  value={url}
                  disabled={pending}
                  onChange={(event) => {
                    setURL(event.target.value)
                    resetFeedback()
                  }}
                />
                <button
                  type="button"
                  className="source-url-paste"
                  disabled={pending}
                  onClick={() => void pasteURL()}
                >
                  <ClipboardPaste size={15} aria-hidden="true" />
                  粘贴
                </button>
              </div>
              <span>
                {url.includes('?')
                  ? '带参数的链接仅在当前页面可检查更新。'
                  : '支持公网 HTTP/HTTPS 链接。GitHub 请使用 Raw 文件地址。'}
              </span>
              <span
                className={httpWarning ? 'source-url-warning' : 'source-url-warning is-hidden'}
                role="note"
                aria-hidden={!httpWarning}
              >
                HTTP 明文传输风险。请确认来源可信。
              </span>
            </div>
          )}
        </div>
        <p className="form-feedback" role={error ? 'alert' : 'status'}>
          {error || status || '\u00a0'}
        </p>
        {failures.length > 0 && (
          <ul className="source-transfer-issues">
            {failures.map(({ file, error: detail }, index) => (
              <li key={file.name + ':' + index}>
                {file.name} · {detail}
              </li>
            ))}
          </ul>
        )}
        <div className="modal-actions source-transfer-actions">
          <button
            type="button"
            className="button secondary"
            disabled={pending && (!canStop || stop.current)}
            onClick={() => {
              if (pending) {
                stop.current = true
                setStatus('当前文件处理完成后停止')
              } else onClose()
            }}
          >
            {pending && canStop ? '停止导入' : '取消'}
          </button>
          <button
            className="button primary fixed-action"
            type="submit"
            disabled={pending || (mode === 'file' ? !files.length : !url.trim())}
          >
            {pending ? <LoaderCircle size={15} className="spin" /> : <Plus size={15} />}
            导入并检查
          </button>
        </div>
      </form>
    </Modal>
  )
}

function notifyImported(source: LXSource) {
  if (source.status === 'ready') notify('已导入 ' + source.name, 'success')
  else notify('已导入 ' + source.name + '，请重新检查音源', 'info')
}

export function ExportSources({ items, onClose }: { items: LXSource[]; onClose: () => void }) {
  const [selected, setSelected] = useState(() => new Set(items.map((item) => item.id)))
  const [pending, setPending] = useState(false)
  const [error, setError] = useState('')
  const chosen = items.filter((item) => selected.has(item.id))
  const all = chosen.length === items.length
  async function submit(event: FormEvent) {
    event.preventDefault()
    if (pending || !chosen.length) return
    const owner = currentDataSignal()
    setPending(true)
    setError('')
    try {
      const scripts = await Promise.all(
        chosen.map(async (item) => {
          try {
            return await readSourceExport(item.id, owner)
          } catch (cause) {
            owner.throwIfAborted()
            throw new Error(item.name + ' · ' + errorMessage(cause))
          }
        }),
      )
      owner.throwIfAborted()
      const stamp = new Date().toISOString().slice(0, 19).replace(/[-:]/g, '').replace('T', '-')
      saveSourceDownload('melora-sources-' + stamp + '.json', createSourceBundle(scripts))
      notify('已导出 ' + scripts.length + ' 个音源，请妥善保管文件中的个人配置', 'success')
      onClose()
    } catch (cause) {
      if (!owner.aborted) setError(errorMessage(cause))
    } finally {
      if (!owner.aborted) setPending(false)
    }
  }
  return (
    <Modal className="settings-source-modal" title="批量导出音源" onClose={() => !pending && onClose()}>
      <form onSubmit={(event) => void submit(event)}>
        <p className="modal-description">
          导出为安卓可读取的 .json 音源合集。文件可能含有脚本配置，请妥善保管。
        </p>
        <div className="source-export-header">
          <span>
            已选 {chosen.length} / {items.length}
          </span>
          <button
            type="button"
            className="text-button"
            disabled={pending || !items.length}
            onClick={() => setSelected(new Set(all ? [] : items.map((item) => item.id)))}
          >
            {all ? '取消全选' : '全选'}
          </button>
        </div>
        <div className="source-export-choices">
          {items.map((item) => (
            <label className="source-export-choice" key={item.id}>
              <input
                type="checkbox"
                checked={selected.has(item.id)}
                disabled={pending}
                onChange={(event) => {
                  const checked = event.target.checked
                  setSelected((current) => {
                    const next = new Set(current)
                    if (checked) next.add(item.id)
                    else next.delete(item.id)
                    return next
                  })
                }}
              />
              <span>{item.name}</span>
            </label>
          ))}
        </div>
        <p className="form-feedback" role={error ? 'alert' : 'status'}>
          {error || (pending ? '正在打包音源…' : '\u00a0')}
        </p>
        <div className="modal-actions source-transfer-actions">
          <button type="button" className="button secondary" disabled={pending} onClick={onClose}>
            取消
          </button>
          <button className="button primary fixed-action" type="submit" disabled={pending || !chosen.length}>
            {pending ? <LoaderCircle size={15} className="spin" /> : <Download size={15} />}
            导出合集
          </button>
        </div>
      </form>
    </Modal>
  )
}
