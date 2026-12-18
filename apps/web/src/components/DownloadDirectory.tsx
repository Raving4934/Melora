import { useEffect, useId, useState, type ReactNode } from 'react'
import { useMutation } from '@tanstack/react-query'
import { Check, ChevronRight, FolderOpen, RefreshCw } from 'lucide-react'
import { useAPI } from '../lib/api'
import { errorMessage } from '../lib/format'
import { openFnosSettings, useFnosHost } from '../lib/fnos'
import type { StorageDirectories } from '../lib/types'
import { Modal } from './UI'
import './DownloadDirectory.css'

export function DownloadDirectory({
  value,
  onChange,
  onCommit,
  feedback,
  description,
  dirty = false,
}: {
  value: string
  onChange: (path: string) => void
  onCommit: (path: string) => void
  feedback?: ReactNode
  description?: string
  dirty?: boolean
}) {
  const [open, setOpen] = useState(false)
  const [path, setPath] = useState('')
  return (
    <div className="download-directory">
      <div className="settings-item-title">
        <label htmlFor="download-root">下载保存目录</label>
        <div id="download-directory-feedback" className="download-directory-feedback">
          {feedback}
        </div>
      </div>
      {description && <p className="download-directory-description">{description}</p>}
      <div className="download-directory-inputs">
        <div className="download-directory-field">
          <input
            id="download-root"
            value={value}
            placeholder="选择或输入下载目录"
            aria-describedby="download-directory-feedback"
            onChange={(event) => onChange(event.target.value)}
            onBlur={() => onCommit(value)}
            onKeyDown={(event) => {
              if (event.key === 'Enter' && !event.nativeEvent.isComposing) {
                event.preventDefault()
                onCommit(value)
              }
            }}
          />
          <button
            type="button"
            className="download-directory-confirm"
            aria-label="确认下载目录"
            disabled={!dirty}
            data-visible={dirty}
            onClick={() => onCommit(value)}
          >
            <Check size={16} />
          </button>
        </div>
        <button
          type="button"
          className="button secondary small"
          aria-haspopup="dialog"
          aria-label="浏览"
          onClick={() => setOpen(true)}
        >
          <FolderOpen size={17} aria-hidden="true" />
          <span>浏览</span>
        </button>
      </div>
      {open && (
        <DirectoryBrowser
          title="选择下载目录"
          endpoint="/storage/directories"
          path={path}
          onBrowse={setPath}
          onSelect={onCommit}
          onClose={() => setOpen(false)}
          manualEntry
        />
      )}
    </div>
  )
}

export function DirectoryBrowser({
  title,
  endpoint,
  path,
  onBrowse,
  onSelect,
  onClose,
  emptyRootMessage = '没有可浏览的授权目录。',
  manualEntry = false,
  mobileSheet = false,
  fnos = false,
}: {
  title: string
  endpoint: string
  path: string
  onBrowse: (path: string) => void
  onSelect: (path: string) => void
  onClose: () => void
  emptyRootMessage?: string
  manualEntry?: boolean
  mobileSheet?: boolean
  fnos?: boolean
}) {
  const listing = useAPI<StorageDirectories>(`${endpoint}${path ? `?path=${encodeURIComponent(path)}` : ''}`)
  const { refetch } = listing
  const hasFnosHost = useFnosHost()
  const permissionHint = useId()
  const hostSettings = useMutation({ mutationFn: openFnosSettings, networkMode: 'always' })
  const watchHostReturn = hostSettings.isPending || hostSettings.isSuccess
  useEffect(() => {
    if (!watchHostReturn) return
    const refresh = () => {
      if (!document.hidden) void refetch({ cancelRefetch: false })
    }
    document.addEventListener('visibilitychange', refresh)
    window.addEventListener('focus', refresh)
    return () => {
      document.removeEventListener('visibilitychange', refresh)
      window.removeEventListener('focus', refresh)
    }
  }, [refetch, watchHostReturn])
  const listingError = listing.error || listing.backgroundError
  const current = listing.data?.path === path && !listing.isPlaceholderData
  const canSelect = current && !listing.isFetching && !listingError
  const refreshing = listing.isFetching && current
  const directories = listing.data?.directories ?? []
  return (
    <Modal title={title} className="download-directory-modal" onClose={onClose} mobileSheet={mobileSheet}>
      <section
        className="authorized-directory-browser"
        aria-label="目录浏览器"
        aria-busy={listing.isFetching}
        data-refreshing={refreshing || undefined}
      >
        <div className="directory-browser-toolbar">
          <button type="button" className="text-button" disabled={!path} onClick={() => onBrowse('')}>
            全部目录
          </button>
          <button
            type="button"
            className="text-button"
            disabled={!canSelect || !listing.data?.parent}
            onClick={() => onBrowse(listing.data!.parent)}
          >
            上一级
          </button>
          <button
            type="button"
            className="text-button directory-browser-refresh"
            disabled={listing.isFetching}
            onClick={() => void listing.refetch()}
          >
            <RefreshCw size={14} aria-hidden="true" />
            刷新列表
          </button>
        </div>
        <p className="directory-browser-path">{path || '全部目录'}</p>
        {listing.isFetching && (current || !!directories.length) && (
          <span className="sr-only" role="status">
            {refreshing ? '正在刷新目录…' : '正在读取目录…'}
          </span>
        )}
        <div className="directory-browser-list" data-roots={!path || undefined}>
          {listingError ? (
            <p className="directory-browser-error" role="alert">
              {errorMessage(listingError)}
            </p>
          ) : !current && !directories.length ? (
            <p className="directory-browser-loading" role="status">
              正在读取目录…
            </p>
          ) : !directories.length ? (
            <p>{path ? '此目录没有可浏览的子目录。' : emptyRootMessage}</p>
          ) : listing.data?.truncated ? (
            <p role="status">
              {manualEntry ? '目录较多，可手动填写完整路径。' : '目录较多，只显示部分子目录。'}
            </p>
          ) : null}
          {!!directories.length && (
            <ul>
              {directories.map((directory) => (
                <li key={directory.path}>
                  <button
                    type="button"
                    disabled={!canSelect}
                    onClick={() => onBrowse(directory.path)}
                    aria-label={`打开目录 ${directory.path}`}
                  >
                    <div className="directory-item-icon">
                      <FolderOpen size={16} />
                    </div>
                    <span>
                      <strong>{directory.name}</strong>
                      <small>{directory.path}</small>
                    </span>
                    <ChevronRight size={16} className="directory-item-chevron" />
                  </button>
                </li>
              ))}
            </ul>
          )}
        </div>
        {fnos && (
          <p
            id={permissionHint}
            className="directory-browser-host-note"
            data-error={hostSettings.isError}
            role="status"
          >
            {hostSettings.isError
              ? '请从飞牛应用中心打开乐屿的应用设置，在「可访问文件」中授权。'
              : '更改权限后可刷新列表。若仍未看到新目录，请在飞牛应用中心重启乐屿。'}
          </p>
        )}
        <div className="directory-browser-footer">
          {fnos && hasFnosHost ? (
            <button
              type="button"
              className="text-button directory-browser-host-settings"
              aria-describedby={permissionHint}
              aria-disabled={hostSettings.isPending || undefined}
              onClick={() => {
                if (!hostSettings.isPending) hostSettings.mutate()
              }}
            >
              飞牛应用设置
            </button>
          ) : (
            <span>选择后自动保存。</span>
          )}
          <button
            type="button"
            className="button secondary small"
            disabled={!canSelect || !path}
            onClick={() => {
              onSelect(listing.data!.path)
              onClose()
            }}
          >
            <Check size={15} />
            选择此目录
          </button>
        </div>
      </section>
    </Modal>
  )
}
