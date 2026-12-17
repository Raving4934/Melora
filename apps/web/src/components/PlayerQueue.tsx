import { useLayoutEffect, useRef, useState } from 'react'
import { ChevronDown, Minus, Repeat, Repeat1, Shuffle } from 'lucide-react'
import { player, usePlayer } from '../stores/player'
import { Cover, Modal } from './UI'
import { TrackTitle } from './TrackList'
import './PlayerQueue.css'

const modes = {
  list: { label: '列表循环模式', Icon: Repeat },
  single: { label: '单曲循环模式', Icon: Repeat1 },
  shuffle: { label: '随机播放模式', Icon: Shuffle },
}
const scrollKeys = new Set(['ArrowUp', 'ArrowDown', 'PageUp', 'PageDown', 'Home', 'End'])

export function PlayerQueue({
  onClose,
  besideTransport = false,
}: {
  onClose: () => void
  besideTransport?: boolean
}) {
  const track = usePlayer((state) => state.track)
  const queue = usePlayer((state) => state.queue)
  const playing = usePlayer((state) => state.playing)
  const loading = usePlayer((state) => state.loading)
  const bookQueue = usePlayer((state) => state.bookQueue)
  const { label, Icon } = usePlayer((state) => modes[state.mode])
  const [confirm, setConfirm] = useState(false)
  const list = useRef<HTMLUListElement>(null)
  const close = useRef<HTMLButtonElement>(null)
  const cancel = useRef<HTMLButtonElement>(null)
  const followCurrent = useRef(true)
  const index = queue.findIndex((item) => item.id === track?.id)
  const canClear = queue.length > (index >= 0 ? 1 : 0) || (index >= 0 && bookQueue === 'window')

  useLayoutEffect(() => close.current?.focus({ preventScroll: true }), [])
  useLayoutEffect(() => {
    const scroll = list.current
    const current = scroll?.querySelector<HTMLElement>('[aria-current="true"]')
    if (followCurrent.current && scroll && current && scroll.scrollHeight > scroll.clientHeight) {
      scroll.scrollTop += current.getBoundingClientRect().top - scroll.getBoundingClientRect().top
    }
  }, [track?.id])

  return (
    <section className="player-queue-page" aria-label="播放队列" data-beside-transport={besideTransport}>
      <header className="queue-heading">
        <button
          className="player-queue-back"
          type="button"
          aria-label="收起播放队列"
          ref={close}
          onClick={onClose}
        >
          <ChevronDown size={22} aria-hidden="true" />
          <span>收起播放队列</span>
        </button>

        {track && (
          <div className="queue-playing" role="group" aria-label="当前播放">
            <Cover className="queue-playing-cover" src={track.coverUrl} loading="eager" />
            <div className="queue-playing-copy">
              <strong title={track.title}>{track.title}</strong>
              <span>{[track.artist, track.album].filter(Boolean).join(' · ')}</span>
            </div>
          </div>
        )}

        <span className="queue-position" aria-live="polite">
          {bookQueue === 'window' && <span className="sr-only">已加载剧集 </span>}
          {index + 1} / {queue.length}
        </span>
        <h2>播放队列</h2>
        <button
          className="queue-clear"
          type="button"
          aria-label="清空待播"
          disabled={!canClear}
          onClick={() => setConfirm(true)}
        >
          清除
        </button>
      </header>

      {queue.length ? (
        <ul
          aria-label="待播列表"
          className="queue-list"
          ref={list}
          onWheel={() => {
            followCurrent.current = false
          }}
          onTouchMove={() => {
            followCurrent.current = false
          }}
          onKeyDown={(event) => {
            if (scrollKeys.has(event.key)) followCurrent.current = false
          }}
        >
          {queue.map((item) => {
            const current = item.id === track?.id
            return (
              <li
                className="player-queue-row"
                data-current={current || undefined}
                data-playing={current && playing}
                key={item.id}
              >
                <button
                  className="queue-track"
                  type="button"
                  aria-current={current || undefined}
                  aria-label={[item.title, item.artist, current ? '当前' : ''].filter(Boolean).join(' · ')}
                  onClick={() => {
                    followCurrent.current = true
                    if (current) player.toggle()
                    else void player.play(item, undefined, { preserveCollection: true })
                  }}
                >
                  <TrackTitle title={item.title} playing={current} loading={current && loading} />
                  {item.artist && <small>{item.artist}</small>}
                </button>
                <button
                  className="queue-remove"
                  type="button"
                  aria-label={`移出队列 ${item.title}`}
                  disabled={current}
                  onClick={() => player.remove(item.id)}
                >
                  <Minus size={20} aria-hidden="true" />
                </button>
              </li>
            )
          })}
        </ul>
      ) : (
        <div className="queue-empty" role="status">
          <strong>播放队列为空</strong>
          <span>播放歌曲或将歌曲加入队列。</span>
        </div>
      )}

      <footer className="queue-footer">
        <button className="queue-mode" type="button" onClick={player.cycleMode}>
          <Icon size={18} aria-hidden="true" />
          {label}
        </button>
      </footer>

      {confirm && (
        <Modal
          className="queue-clear-dialog"
          title="清空播放队列"
          onClose={() => setConfirm(false)}
          initialFocus={cancel}
        >
          <p className="queue-clear-description">
            {!track
              ? '移除队列中的所有曲目。'
              : bookQueue === 'window'
                ? '移除待播剧集并停止加载后续剧集，保留当前剧集。'
                : '移除队列中的其他曲目，保留当前曲目。'}
          </p>
          <div className="queue-clear-actions">
            <button type="button" ref={cancel} onClick={() => setConfirm(false)}>
              取消
            </button>
            <button
              type="button"
              aria-label="确认清空待播"
              onClick={() => {
                player.clearQueue()
                setConfirm(false)
              }}
            >
              确定
            </button>
          </div>
        </Modal>
      )}
    </section>
  )
}
