import { DrawerMenu } from '../components/DrawerMenu'
import { useEffect, useRef, useState } from 'react'
import { useSearchParams } from 'react-router'
import {
  AlertTriangle,
  Check,
  ChevronDown,
  Copy,
  Trash2,
  FolderOpen,
  ListX,
  LoaderCircle,
  Pause,
  Play,
  RefreshCw,
  X,
} from 'lucide-react'
import { useAPI, send, idPath, invalidate, queryClient } from '../lib/api'
import { errorMessage, formatBytes } from '../lib/format'
import { downloadQualityDisplay } from '../lib/download-quality'
import type { DownloadJob, Settings } from '../lib/types'
import { Cover, IconButton, Modal, PageHeader, QueryState } from '../components/UI'
import { notify } from '../stores/ui'
import { currentDataSignal } from '../lib/data-identity'
import { apiURL } from '../lib/base'
import { ChromeBackdrop } from '../components/ChromeBackdrop'
import { DownloadEmpty } from './DownloadEmpty'
import './Downloads.css'
const stateNames: Record<string, string> = {
  queued: '排队中',
  resolving: '获取下载地址',
  downloading: '正在下载',
  paused: '已暂停',
  retry_wait: '等待重试',
  waiting_for_url_refresh: '等待刷新地址',
  verifying: '正在校验',
  writing_metadata: '正在写入附加信息',
  finalizing: '正在归档',
  completed: '已完成',
  failed: '下载失败',
  cancelled: '已取消',
}
const active = new Set([
  'queued',
  'resolving',
  'downloading',
  'waiting_for_url_refresh',
  'retry_wait',
  'verifying',
  'writing_metadata',
  'finalizing',
])
type ClearRecordsResult = { cleared: number; remaining: number }
const clearSummary = (result: ClearRecordsResult) =>
  `已清除 ${result.cleared} 条下载记录，剩余 ${result.remaining} 条任务。文件未删除。`
const downloadTabs = [
  ['active', '进行中'],
  ['completed', '已完成'],
  ['failed', '失败与取消'],
] as const
type DownloadTab = (typeof downloadTabs)[number][0]

export function DownloadsPage() {
  const [params, setParams] = useSearchParams()
  const requestedTab = params.get('tab') || 'active'
  const tab = downloadTabs.find(([id]) => id === requestedTab)?.[0] ?? 'active'
  const selectTab = (value: DownloadTab) => {
    setParams({ tab: value })
    document.getElementById('downloads-tab-' + value)?.focus({ preventScroll: true })
    document.getElementById('main-content')?.scrollTo(0, 0)
  }
  useEffect(() => {
    if (requestedTab !== tab) setParams({ tab }, { replace: true })
  }, [requestedTab, setParams, tab])
  const [live, setLive] = useState<'connecting' | 'live' | 'polling'>('connecting')
  const [clearOpen, setClearOpen] = useState(false)
  const [clearing, setClearing] = useState(false)
  const [clearError, setClearError] = useState('')
  const [clearResult, setClearResult] = useState<ClearRecordsResult | null>(null)
  const clearInFlight = useRef(false)
  const jobs = useAPI<DownloadJob[]>('/downloads')
  const { refetch } = jobs
  const settings = useAPI<Settings>('/settings')
  useEffect(() => {
    const owner = currentDataSignal()
    let source: EventSource | undefined
    let received = false
    const receive = (event: MessageEvent<string>) => {
      if (owner.aborted) return
      try {
        const data: unknown = JSON.parse(event.data)
        if (Array.isArray(data)) {
          // 先同步取消旧读取，再应用权威快照；即使 HTTP 不响应 abort 也不能回流覆盖 SSE。
          void queryClient.cancelQueries({ queryKey: ['/downloads'], exact: true })
          queryClient.setQueryData(['/downloads'], data)
          received = true
          setLive('live')
        }
      } catch {
        /* 无效事件不覆盖已有任务。 */
      }
    }
    const fallback = () => {
      received = false
      setLive('polling')
    }
    try {
      source = new EventSource(apiURL('/downloads/events'))
      source.addEventListener('downloads', receive)
      source.onerror = fallback
    } catch {
      fallback()
    }
    // 网关可能已接通但还在缓冲首份快照。轮询不得打断尚未返回的慢请求。
    const poll = setInterval(() => {
      if (received || owner.aborted) return
      setLive('polling')
      void refetch({ cancelRefetch: false })
    }, 8000)
    return () => {
      if (source) {
        source.removeEventListener('downloads', receive)
        source.onerror = null
        source.close()
      }
      clearInterval(poll)
    }
  }, [refetch])
  const counts = {
    active: jobs.data?.filter((job) => active.has(job.state) || job.state === 'paused').length || 0,
    completed: jobs.data?.filter((job) => job.state === 'completed').length || 0,
    failed: jobs.data?.filter((job) => ['failed', 'cancelled'].includes(job.state)).length || 0,
  }
  // 不依赖当前标签或行选择；只展示服务器允许清除的三种终态总数。
  const clearableCount = counts.completed + counts.failed
  const clearDisabled = clearing || (!clearResult && (jobs.isPending || !jobs.data || clearableCount === 0))
  const closeClear = () => {
    if (clearInFlight.current) return
    setClearOpen(false)
    if (!clearResult) setClearError('')
  }
  const clearRecords = async () => {
    // ref 同步防重入，覆盖同一 render 内的连续提交；不乐观移除缓存或重置标签。
    if (clearInFlight.current || clearDisabled) return
    clearInFlight.current = true
    setClearing(true)
    setClearError('')
    const owner = currentDataSignal()
    let result = clearResult
    try {
      // 一旦 POST 已成功，失败/关闭/重开后的按钮只重试读取，不能再清除后来完成的任务。
      if (!result) {
        const response = await send<ClearRecordsResult>('/downloads/clear-records', 'POST', {}, owner)
        if (owner.aborted) return
        if (
          !Number.isSafeInteger(response?.cleared) ||
          response.cleared < 0 ||
          !Number.isSafeInteger(response?.remaining) ||
          response.remaining < 0
        ) {
          throw new Error('服务返回的清除数量无效，请刷新后确认记录状态。')
        }
        result = response
      }
      // 全局 invalidate 默认吞掉后台读取错误；此处必须区分清除结果与列表同步结果。
      await queryClient.invalidateQueries({ queryKey: ['/downloads'], exact: true }, { throwOnError: true })
      if (owner.aborted) return
      setClearOpen(false)
      setClearResult(null)
      notify(clearSummary(result), 'success')
    } catch (error) {
      if (owner.aborted) return
      if (result) {
        setClearResult(result)
        setClearError(
          `${clearSummary(result)} 列表刷新失败：${errorMessage(error)} 请重试刷新，无需再次清除。`,
        )
      } else {
        setClearError(errorMessage(error))
      }
    } finally {
      clearInFlight.current = false
      setClearing(false)
    }
  }
  const visible =
    jobs.data?.filter((job) =>
      tab === 'active'
        ? active.has(job.state) || job.state === 'paused'
        : tab === 'completed'
          ? job.state === 'completed'
          : ['failed', 'cancelled'].includes(job.state),
    ) || []
  return (
    <div className="downloads-page">
      <PageHeader title="下载任务" />
      <header className="downloads-overview chrome-strip">
        <DrawerMenu />
        <div className="tab-bar downloads-tabs" role="tablist" aria-label="下载任务分类">
          {downloadTabs.map(([value, label], index) => (
            <button
              key={value}
              type="button"
              id={'downloads-tab-' + value}
              role="tab"
              aria-selected={tab === value}
              aria-controls="downloads-panel"
              className={tab === value ? 'active' : ''}
              tabIndex={tab === value ? 0 : -1}
              onClick={() => selectTab(value)}
              onKeyDown={(event) => {
                const length = downloadTabs.length
                const at = (
                  {
                    ArrowLeft: (index + length - 1) % length,
                    ArrowRight: (index + 1) % length,
                    Home: 0,
                    End: length - 1,
                  } as Record<string, number>
                )[event.key]
                if (at === undefined) return
                event.preventDefault()
                selectTab(downloadTabs[at]![0])
              }}
            >
              {label}
              <span className="tab-count">{counts[value]}</span>
            </button>
          ))}
        </div>
        <div className="download-records-toolbar">
          <span className={`live-status ${live === 'live' ? 'connected' : ''}`} role="status">
            <i aria-hidden="true" />
            <span>{live === 'connecting' ? '正在连接' : live === 'live' ? '实时更新' : '定时更新'}</span>
          </span>
          <span className="download-limit">
            {settings.data && `最多同时下载 ${settings.data.concurrency} 首`}
          </span>
          <button
            type="button"
            className="download-clear-trigger"
            aria-label={clearResult ? '刷新记录列表（清除已成功）' : `清除记录，共 ${clearableCount} 条`}
            aria-description={clearResult ? '上次列表的终态数量，等待刷新确认' : undefined}
            data-tooltip={clearResult ? '刷新记录列表' : `清除记录（${clearableCount} 条）`}
            disabled={clearDisabled}
            onClick={() => {
              if (!clearResult) setClearError('')
              setClearOpen(true)
            }}
          >
            {clearResult ? (
              <RefreshCw size={17} aria-hidden="true" />
            ) : (
              <Trash2 size={17} aria-hidden="true" />
            )}
            <span>{clearResult ? '刷新记录' : '清除记录'}</span>
          </button>
        </div>
        <ChromeBackdrop />
      </header>
      <div
        id="downloads-panel"
        role="tabpanel"
        tabIndex={0}
        aria-labelledby={`downloads-tab-${tab}`}
        aria-busy={jobs.isFetching}
      >
        <QueryState
          pending={jobs.isPending}
          error={jobs.error}
          retry={jobs.refetch}
          fallback={<DownloadListSkeleton active={tab === 'active'} />}
        >
          {!visible.length ? (
            <DownloadEmpty tab={tab} />
          ) : (
            <div className="download-list">
              {visible.map((job) => (
                <DownloadRow key={job.id} job={job} />
              ))}
            </div>
          )}
        </QueryState>
      </div>
      {clearOpen && (
        <Modal title="清除下载记录" className="download-clear-modal" onClose={closeClear}>
          <div aria-busy={clearing}>
            <p className="modal-description">
              {clearResult ? '上次列表共有' : '当前共有'}{' '}
              <strong className="download-clear-total">{clearableCount}</strong> 条可清除记录。
            </p>
            <ul className="download-clear-boundaries">
              <li>清除全部已完成、失败和已取消记录，与当前标签页无关。</li>
              <li>进行中和已暂停任务会保留，不会停止或取消下载。</li>
              <li>不会删除音频、歌词、封面附件或任何文件。</li>
            </ul>
            <div
              className={`download-clear-feedback ${clearError ? 'has-error' : ''}`}
              role={clearError ? 'alert' : 'status'}
              tabIndex={clearError ? 0 : undefined}
            >
              {clearError ||
                (clearing
                  ? clearResult
                    ? '正在刷新列表，不会再次清除记录…'
                    : '正在清除记录，请稍候…'
                  : '实际清除数量以服务器处理结果为准。')}
            </div>
            <div className="modal-actions download-clear-actions">
              <button type="button" className="button secondary" disabled={clearing} onClick={closeClear}>
                {clearResult ? '稍后刷新' : '保留记录'}
              </button>
              <button
                type="button"
                className="button danger download-clear-confirm"
                disabled={clearDisabled}
                onClick={() => void clearRecords()}
              >
                {clearing ? (
                  <LoaderCircle size={16} className="spin" aria-hidden="true" />
                ) : (
                  <ListX size={16} aria-hidden="true" />
                )}
                <span>
                  {clearResult ? (clearing ? '刷新中…' : '重试刷新') : clearing ? '清除中…' : '确认清除'}
                </span>
              </button>
            </div>
          </div>
        </Modal>
      )}
    </div>
  )
}
function DownloadListSkeleton({ active }: { active: boolean }) {
  return (
    <div className="download-list">
      {Array.from({ length: 4 }, (_, index) => (
        <div className="download-row download-skeleton-row" key={index}>
          <span className="cover skeleton-block" />
          <div className="download-detail">
            <strong className="skeleton-block" />
            <span className="skeleton-block" />
          </div>
          <div className="download-quality">
            <span className="skeleton-block" />
            <span className="skeleton-block" />
          </div>
          <div className="download-transfer">
            <div className="download-meta">
              <span className="skeleton-block" />
            </div>
            {active && (
              <div className="download-progress">
                <div />
                <span className="skeleton-block" />
              </div>
            )}
          </div>
          <div className="download-actions">
            {active && <span className="skeleton-block" />}
            <span className="skeleton-block" />
          </div>
        </div>
      ))}
    </div>
  )
}

function DownloadRow({ job }: { job: DownloadJob }) {
  const [pending, setPending] = useState(false)
  const [cancel, setCancel] = useState(false)
  const [pathDialog, setPathDialog] = useState(false)
  const quality = downloadQualityDisplay(job)
  const canPause = ['queued', 'resolving', 'downloading', 'waiting_for_url_refresh', 'retry_wait'].includes(
    job.state,
  )
  const progress = job.bytesTotal > 0 ? Math.min(100, (job.bytesDone / job.bytesTotal) * 100) : 0
  const action = async (name: string) => {
    const owner = currentDataSignal()
    setPending(true)
    try {
      await send(`/downloads/${idPath(job.id)}/${name}`, 'POST', undefined, owner)
      if (owner.aborted) return
      await invalidate('/downloads')
      if (!owner.aborted) setCancel(false)
    } catch (error) {
      if (!owner.aborted) notify(errorMessage(error), 'error')
    } finally {
      setPending(false)
    }
  }
  return (
    <article className="download-row" data-state={job.state} aria-label={job.track.title}>
      <Cover src={job.track.coverUrl} />
      <button
        type="button"
        className="download-detail"
        onClick={() => setPathDialog(true)}
        aria-label={'查看任务信息 ' + job.track.title}
        aria-haspopup="dialog"
      >
        <strong>{job.track.title}</strong>
        <span>{[job.track.artist, job.track.album].filter(Boolean).join(' · ')}</span>
      </button>
      <div
        className="download-quality"
        role="group"
        aria-label="下载音质与文件格式"
        aria-description={quality.description}
        data-tooltip={quality.description}
      >
        <span className="download-requested-quality">{quality.requestedLabel}</span>
        <span className="download-file-format">{quality.fileLabel}</span>
      </div>
      <div className="download-transfer">
        <div className="download-meta">
          <span className="download-state">
            {job.state === 'completed' && <Check size={14} aria-hidden="true" />}
            {stateNames[job.state] || job.state}
          </span>
          <span className="download-bytes">
            {formatBytes(job.bytesDone)}
            {job.bytesTotal > 0 && ` / ${formatBytes(job.bytesTotal)}`}
          </span>
          <span className="download-speed" aria-hidden={job.state !== 'downloading'}>
            {formatBytes(job.speed)}/s
          </span>
        </div>
        {active.has(job.state) || job.state === 'paused' ? (
          <div className="download-progress">
            <div
              role="progressbar"
              aria-label={`${job.track.title} 下载进度`}
              aria-valuemin={0}
              aria-valuemax={100}
              aria-valuenow={job.bytesTotal > 0 ? Math.round(progress) : undefined}
              aria-valuetext={job.bytesTotal > 0 ? undefined : '大小未知'}
            >
              <span style={{ transform: `scaleX(${progress / 100})` }} />
            </div>
            <span>{job.bytesTotal > 0 ? `${progress.toFixed(1)}%` : '大小未知'}</span>
          </div>
        ) : null}
        {(job.lyricsPath || job.coverPath || job.tagsWritten) && (
          <div className="download-extras">
            {job.lyricsPath && <span>歌词</span>}
            {job.coverPath && <span>封面</span>}
            {job.tagsWritten && <span>已写入标签</span>}
          </div>
        )}
      </div>
      <div className="download-actions">
        {canPause && (
          <IconButton
            label={`暂停 ${job.track.title}`}
            data-tooltip="暂停下载"
            disabled={pending}
            onClick={() => {
              void action('pause')
            }}
          >
            <Pause size={17} />
          </IconButton>
        )}
        {active.has(job.state) && !canPause && (
          <span className="download-action-placeholder" aria-hidden="true" />
        )}
        {job.state === 'paused' && (
          <IconButton
            label={`继续 ${job.track.title}`}
            data-tooltip="继续下载"
            disabled={pending}
            onClick={() => {
              void action('resume')
            }}
          >
            <Play size={17} />
          </IconButton>
        )}
        {job.state === 'failed' && (
          <IconButton
            label={`重试 ${job.track.title}`}
            data-tooltip="重试下载"
            disabled={pending}
            onClick={() => {
              void action('retry')
            }}
          >
            <RefreshCw size={17} />
          </IconButton>
        )}
        {(active.has(job.state) || job.state === 'paused') && (
          <IconButton
            label={`取消 ${job.track.title}`}
            data-tooltip="取消下载"
            disabled={pending}
            onClick={() => setCancel(true)}
          >
            <X size={17} />
          </IconButton>
        )}
        {job.state === 'completed' && (
          <IconButton
            label={`查看 ${job.track.title} 保存位置`}
            data-tooltip="保存位置"
            onClick={() => setPathDialog(true)}
          >
            <FolderOpen size={17} />
          </IconButton>
        )}
      </div>
      {job.error && <p className="inline-error">{job.error}</p>}
      {job.warning &&
        (job.state === 'completed' ? (
          <DownloadNotes warning={job.warning} />
        ) : (
          <p className="download-warning">
            <AlertTriangle size={14} aria-hidden="true" />
            {job.warning}
          </p>
        ))}
      {cancel && (
        <Modal title="取消这首歌的下载？" onClose={() => !pending && setCancel(false)}>
          <p className="modal-description">将停止下载并移除此任务的临时文件，不会删除已经保存的其他音乐。</p>
          <div className="modal-actions">
            <button className="button secondary" disabled={pending} onClick={() => setCancel(false)}>
              继续下载
            </button>
            <button
              className="button danger"
              disabled={pending}
              onClick={() => {
                void action('cancel')
              }}
            >
              确认取消
            </button>
          </div>
        </Modal>
      )}
      {pathDialog && (
        <Modal
          className="download-info-modal"
          title={job.state === 'completed' ? '音乐保存位置' : '下载任务信息'}
          onClose={() => setPathDialog(false)}
        >
          <div className="download-info-song">
            <Cover src={job.track.coverUrl} />
            <div>
              <strong>{job.track.title}</strong>
              <p>{job.track.artist}</p>
            </div>
          </div>
          <p className="download-info-meta">
            {stateNames[job.state] || job.state} · {quality.requestedLabel} · {quality.fileLabel}
          </p>
          <p className="download-info-label">{job.state === 'completed' ? '音频文件' : '目标路径'}</p>
          <code className="path-display">{job.targetPath || '等待分配保存路径'}</code>
          {(
            [
              ['歌词文件', job.lyricsPath],
              ['封面文件', job.coverPath],
            ] as const
          ).map(([label, path]) =>
            path ? (
              <div key={label}>
                <p className="download-info-label">{label}</p>
                <code className="path-display">{path}</code>
              </div>
            ) : null,
          )}
          {job.tagsWritten && <p className="download-info-label success-text">音频内嵌标签已写入</p>}
          {job.warning && <DownloadNotes warning={job.warning} />}
          <button
            className="button secondary"
            disabled={!job.targetPath}
            onClick={async () => {
              try {
                await navigator.clipboard.writeText(job.targetPath)
                notify('路径已复制', 'success')
              } catch {
                notify('无法自动复制，请选中上方路径手动复制。')
              }
            }}
          >
            <Copy size={15} />
            复制路径
          </button>
        </Modal>
      )}
    </article>
  )
}

// 完成文件的附加诊断默认收起；原生 details 保留键盘操作及同任务刷新时的展开状态。
function DownloadNotes({ warning }: { warning: string }) {
  return (
    <details className="download-notes">
      <summary>
        <span>下载详情</span>
        <ChevronDown size={14} aria-hidden="true" />
      </summary>
      <p className="download-notes-content">{warning}</p>
    </details>
  )
}
