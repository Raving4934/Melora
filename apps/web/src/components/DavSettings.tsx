import { useState } from 'react'
import { Cloud, RefreshCw, Settings2, LoaderCircle, Unplug } from 'lucide-react'
import { davAction, useDavStatus } from '../lib/dav-sync'
import { defaultFolder } from '../lib/dav-address'
import { Modal } from './UI'
import './DavSettings.css'

export function DavSettings() {
  const state = useDavStatus()
  const [panel, setPanel] = useState<'config' | 'clear' | null>(null)
  const [edited, setEdited] = useState(false)
  const [address, setAddress] = useState(state.server || '')
  const [account, setAccount] = useState(state.account || '')
  const same = state.hasPassword && state.server === address && state.account === account
  function open() {
    setAddress(state.server || '')
    setAccount(state.account || '')
    setEdited(false)
    setPanel('config')
  }
  function close() {
    if (!state.busy) setPanel(null)
  }
  const detail = state.configured
    ? new URL(state.server!).host + ' / ' + state.folder + ' / records'
    : '使用与安卓相同的服务器和子文件夹'
  const last = state.lastSync
    ? '上次同步 ' +
      new Date(state.lastSync).toLocaleString('zh-CN', {
        month: 'numeric',
        day: 'numeric',
        hour: '2-digit',
        minute: '2-digit',
      })
    : ''
  return (
    <section className="settings-section dav-card" aria-label="WebDAV 同步">
      <div className="dav-heading">
        <div className="dav-cloud">
          <Cloud size={23} />
        </div>
        <div>
          <h2>WebDAV 同步</h2>
          <p>{detail}</p>
        </div>
        <button className="dav-config" type="button" disabled={state.busy} onClick={open}>
          <Settings2 size={16} />
          {state.configured ? '编辑连接' : '配置连接'}
        </button>
      </div>
      <div className="settings-item">
        <div className="settings-item-control">
          <strong id="dav-auto-label">同步我的记录</strong>
          <p id="dav-auto-help">
            打开乐屿、回到前台及使用期间，自动合并收藏、歌单、最近播放和听书断点。删除仅影响本端。
          </p>
          <button
            type="button"
            className="switch"
            role="switch"
            aria-checked={state.enabled}
            aria-labelledby="dav-auto-label"
            aria-describedby="dav-auto-help"
            disabled={state.busy}
            onClick={() => (state.configured ? void davAction(state.enabled ? 'disable' : 'enable') : open())}
          >
            <span />
          </button>
        </div>
      </div>
      <div className="dav-toolbar">
        <div className="dav-status" role="status" data-error={state.problem}>
          {state.busy || state.problem
            ? state.message
            : last || state.message || (state.configured ? '可手动同步' : '未连接')}
          {last && !state.busy && !state.problem && state.message && <small>{state.message}</small>}
        </div>
        <button
          type="button"
          className="dav-sync"
          disabled={state.busy || !state.configured}
          onClick={() => void davAction('manual')}
        >
          {state.busy ? <LoaderCircle size={16} className="spin" /> : <RefreshCw size={16} />}立即同步
        </button>
      </div>
      {panel === 'config' && (
        <Modal title="WebDAV 连接" className="dav-modal" onClose={close}>
          <form
            onSubmit={async (e) => {
              e.preventDefault()
              const fields = new FormData(e.currentTarget)
              const test = (e.nativeEvent as SubmitEvent).submitter?.getAttribute('value') === 'test'
              setEdited(true)
              const ok = await davAction(test ? 'test' : 'save', {
                server: address,
                account,
                password: String(fields.get('password') ?? ''),
                folder: String(fields.get('folder') ?? ''),
              })
              if (ok && !test) setPanel(null)
            }}
          >
            <label>
              服务器地址
              <input
                type="url"
                required
                autoComplete="off"
                placeholder="https://dav.example.com/dav/"
                value={address}
                onChange={(e) => setAddress(e.target.value)}
              />
            </label>
            <label>
              子文件夹
              <input name="folder" maxLength={64} defaultValue={state.folder || defaultFolder} />
            </label>
            <label>
              账号
              <input
                autoComplete="username"
                value={account}
                placeholder="WebDAV 账号"
                onChange={(e) => setAccount(e.target.value)}
              />
            </label>
            <label>
              密码
              <input
                name="password"
                type="password"
                autoComplete="current-password"
                placeholder={same ? '留空保留原密码' : '密码或应用专用密码'}
              />
            </label>
            <p>
              同一资料库中的浏览器共享连接。
              {address.startsWith('http:')
                ? '本机乐屿可连接可信局域网中的 HTTP WebDAV。'
                : '请填写服务器根目录，不要重复添加 records。'}
            </p>
            <p className="dav-status" role="status" data-error={state.problem}>
              {edited ? state.message : ''}
            </p>
            <div className="modal-actions">
              {state.configured && (
                <button
                  className="icon-button"
                  type="button"
                  aria-label="移除连接"
                  data-tooltip="移除连接"
                  onClick={() => setPanel('clear')}
                  disabled={state.busy}
                >
                  <Unplug size={17} />
                </button>
              )}
              <button className="button secondary" type="submit" value="test" disabled={state.busy}>
                测试连接
              </button>
              <button className="button primary" type="submit" value="save" disabled={state.busy}>
                保存
              </button>
            </div>
          </form>
        </Modal>
      )}
      {panel === 'clear' && (
        <Modal title="移除 WebDAV 连接？" onClose={close}>
          <p>移除整个资料库的 WebDAV 连接，同时关闭「同步我的记录」。已同步的资料和远程记录都会保留。</p>
          <div className="modal-actions">
            <button className="button secondary" onClick={close}>
              取消
            </button>
            <button
              className="button danger"
              disabled={state.busy}
              onClick={async () => {
                if (await davAction('clear')) setPanel(null)
              }}
            >
              移除连接
            </button>
          </div>
        </Modal>
      )}
    </section>
  )
}
