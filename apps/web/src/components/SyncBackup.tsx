import { useEffect, useRef, useState } from 'react'
import { Check, Download, Upload, Merge } from 'lucide-react'
import {
  exportAndroidBackup,
  encodeAndroidBackup,
  importAndroidBackup,
  previewAndroidImport,
  type AndroidImportPreview,
  type AndroidImportResult,
} from '../lib/android-sync'
import { mergeAndroidExport } from '../lib/android-merge-export'
import { invalidate } from '../lib/api'
import { currentDataSignal } from '../lib/data-identity'
import { errorMessage } from '../lib/format'
import { Modal } from './UI'
import './SyncBackup.css'

function counts(preview: AndroidImportPreview) {
  return [
    [
      '收藏',
      preview.tracks.length + preview.playlists.length + preview.albums.length + preview.artists.length,
    ],
    ['自建歌单', preview.own.length],
    ['最近播放', preview.recents.length + preview.recentContainers.length],
    ['听书断点', preview.checkpoints.length],
  ] as const
}

export function SyncBackup() {
  const input = useRef<HTMLInputElement>(null)
  const mergeInput = useRef<HTMLInputElement>(null)
  const [preview, setPreview] = useState<{
    name: string
    payload: AndroidImportPreview
    owner: AbortSignal
  }>()
  const [report, setReport] = useState<AndroidImportResult>()
  const [busy, setBusy] = useState<'' | 'read' | 'import' | 'export'>('')
  const [notice, setNotice] = useState<{ error?: boolean; text: string }>()
  const inProgress = useRef(false)
  const importController = useRef<AbortController | null>(null)
  useEffect(() => () => importController.current?.abort(), [])

  async function run(operation: 'read' | 'import' | 'export', task: (signal: AbortSignal) => Promise<void>) {
    if (inProgress.current) return
    inProgress.current = true
    const owner = currentDataSignal()
    setBusy(operation)
    setNotice(undefined)
    try {
      await task(owner)
    } catch (error) {
      setNotice({
        error: true,
        text: owner.aborted ? '资料库已切换，请重新选择备份文件' : errorMessage(error),
      })
      if (owner.aborted) setPreview(undefined)
    } finally {
      inProgress.current = false
      setBusy('')
    }
  }

  async function read(file: File, signal: AbortSignal) {
    const payload = await previewAndroidImport(file)
    signal.throwIfAborted()
    if (!counts(payload).some(([, count]) => count > 0))
      throw new Error(
        payload.skipped
          ? '备份中的资料来自网页暂不支持的平台'
          : '文件中没有可导入的收藏、歌单、最近播放或听书断点',
      )
    setReport(undefined)
    setPreview({ name: file.name, payload, owner: signal })
  }

  async function exportFile(signal: AbortSignal, phone?: File) {
    const data = phone
      ? await mergeAndroidExport(phone, (uidFor) => exportAndroidBackup(signal, uidFor))
      : await exportAndroidBackup(signal)
    const file = new Blob([encodeAndroidBackup(data)], { type: 'application/json' })
    if (file.size > 16 * 1024 * 1024) throw new Error('资料超过安卓版的备份大小限制')
    signal.throwIfAborted()
    const url = URL.createObjectURL(file)
    const link = document.createElement('a')
    link.href = url
    link.download =
      (phone ? 'melora-merged-' : 'melora-web-backup-') + new Date().toISOString().slice(0, 10) + '.json'
    document.body.append(link)
    try {
      link.click()
    } finally {
      link.remove()
      // 浏览器需要先取得文件内容，再回收临时地址。
      window.setTimeout(() => URL.revokeObjectURL(url), 1000)
    }
    setNotice({ text: '已导出备份。安卓版会按文件所含项目恢复，恢复前请保留当前安卓备份。' })
  }

  async function importFile(signal: AbortSignal) {
    if (!preview) return
    if (preview.owner !== signal || preview.owner.aborted) {
      setPreview(undefined)
      throw new Error('资料库已切换，请重新选择备份文件')
    }
    const controller = new AbortController()
    importController.current = controller
    const stop = () => controller.abort()
    signal.addEventListener('abort', stop, { once: true })
    let result: AndroidImportResult
    try {
      result = await importAndroidBackup(preview.payload, controller.signal)
      signal.throwIfAborted()
    } catch (error) {
      if (!controller.signal.aborted || signal.aborted) throw error
      void invalidate('/library')
      void invalidate('/recommendations')
      setPreview(undefined)
      setNotice({ text: '已停止导入。已合并的资料会保留，可再次导入同一文件继续。' })
      return
    } finally {
      signal.removeEventListener('abort', stop)
      importController.current = null
    }
    setReport(result)
    if (result.errors.length) return
    setPreview(undefined)
    setNotice({
      text: result.added ? '已合并 ' + result.added + ' 项资料' : '当前资料已包含这份备份中的记录',
    })
  }

  function close() {
    if (importController.current) {
      importController.current.abort()
      return
    }
    if (inProgress.current) return
    setPreview(undefined)
    if (report) setNotice({ text: '已合并 ' + report.added + ' 项资料，部分项目未导入', error: true })
  }

  return (
    <div className="sync-backup">
      <p>
        通过文件同步收藏、自建歌单、最近播放和听书断点。安卓恢复时会替换对应类别。请先备份手机资料，再选「合并导出」将两端记录保存到新文件。
      </p>
      <div className="sync-backup-actions" aria-busy={!!busy}>
        <input
          ref={input}
          type="file"
          aria-label="备份文件"
          accept=".zip,.json,application/zip,application/json"
          hidden
          onChange={(event) => {
            const file = event.currentTarget.files?.[0]
            event.currentTarget.value = ''
            if (file) void run('read', (signal) => read(file, signal))
          }}
        />
        <button
          className="button secondary"
          type="button"
          disabled={!!busy}
          onClick={() => input.current?.click()}
        >
          <Upload size={17} aria-hidden="true" />
          导入备份
        </button>
        <button
          className="button secondary"
          type="button"
          disabled={!!busy}
          onClick={() => void run('export', exportFile)}
        >
          <Download size={17} aria-hidden="true" />
          导出备份
        </button>
        <input
          ref={mergeInput}
          type="file"
          aria-label="合并用安卓备份"
          accept=".zip,.json,application/zip,application/json"
          hidden
          onChange={(event) => {
            const phone = event.currentTarget.files?.[0]
            event.currentTarget.value = ''
            if (phone) void run('export', (signal) => exportFile(signal, phone))
          }}
        />
        <button
          className="button secondary"
          type="button"
          disabled={!!busy}
          onClick={() => mergeInput.current?.click()}
        >
          <Merge size={17} aria-hidden="true" />
          合并导出
        </button>
      </div>
      <p className="sync-backup-status" role={!preview && notice?.error ? 'alert' : 'status'}>
        {busy === 'read' ? '正在读取备份…' : busy === 'export' ? '正在整理备份…' : !preview && notice?.text}
      </p>
      {preview && (
        <Modal title="合并备份" onClose={close} className="sync-backup-dialog">
          <p className="sync-backup-filename">{preview.name}</p>
          <dl className="sync-backup-counts">
            {counts(preview.payload).map(([label, count]) => (
              <div key={label}>
                <dt>{label}</dt>
                <dd>{count}</dd>
              </div>
            ))}
          </dl>
          <p>保留现有资料，同名歌单只补充缺少的曲目。歌手、专辑收藏和听书断点会保存到当前服务器。</p>
          {preview.payload.skipped > 0 && (
            <p>有 {preview.payload.skipped} 项来自网页暂不支持的平台或设备本地文件，将跳过。</p>
          )}
          {report && report.errors.length > 0 && (
            <div className="sync-backup-report" role="alert">
              <p>
                已合并 {report.added} 项资料。
                {report.stopped ? '连接或目录受限，导入已暂停。' : '部分项目未能导入。'}
              </p>
              <ul>
                {report.errors.slice(0, 3).map((message, index) => (
                  <li key={index}>{message}</li>
                ))}
              </ul>
            </div>
          )}
          {notice?.error && <p role="alert">{notice.text}</p>}
          <div className="modal-actions">
            <button type="button" className="button secondary" onClick={close}>
              {busy === 'import' ? '停止导入' : report ? '关闭' : '取消'}
            </button>
            <button
              type="button"
              className="button primary"
              onClick={() => void run('import', importFile)}
              disabled={!!busy}
            >
              <Check size={16} aria-hidden="true" />
              {busy === 'import' ? '正在合并' : report ? '重试导入' : '合并导入'}
            </button>
          </div>
        </Modal>
      )}
    </div>
  )
}
