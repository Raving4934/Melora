import { cleanup, createEvent, fireEvent, render, screen } from '@testing-library/react'
import { useRef } from 'react'
import { afterEach, expect, it, vi } from 'vitest'
import { useDrawerSwipe } from './useDrawerSwipe'

type Props = {
  enabled?: boolean
  open?: boolean
  onChange: (next: boolean) => void
  onTap: () => void
}

function Shell({ enabled = true, open = false, onChange, onTap }: Props) {
  const shell = useRef<HTMLDivElement>(null)
  useDrawerSwipe(shell, enabled, open, onChange)
  return (
    <div ref={shell} className="app-shell" data-drawer-open={open}>
      <div className="drawer-track">
        <header className="app-header">
          <button onClick={onTap}>侧栏选项</button>
        </header>
        <main className="main-content">
          <button onClick={onTap}>页面选项</button>
          <form>
            <button>表单操作</button>
          </form>
          <dialog open>
            <button>弹窗操作</button>
          </dialog>
          <div className="now-playing-page">
            <button>播放器操作</button>
          </div>
          <nav className="local-song-index">
            <button>本地歌曲索引</button>
          </nav>
          <div data-testid="scroll" style={{ overflowX: 'auto' }}>
            <button>横向列表选项</button>
          </div>
        </main>
        <button className="drawer-dismiss" onClick={onTap}>
          关闭侧栏
        </button>
      </div>
      <footer className="mini-player">
        <button>底栏播放</button>
      </footer>
    </div>
  )
}

function mount(options: { enabled?: boolean; open?: boolean; width?: number; offset?: number } = {}) {
  const onChange = vi.fn()
  const onTap = vi.fn()
  const props = { enabled: options.enabled, open: options.open, onChange, onTap }
  const view = render(<Shell {...props} />)
  const shell = view.container.querySelector<HTMLDivElement>('.app-shell')!
  const track = shell.querySelector<HTMLDivElement>('.drawer-track')!
  const header = shell.querySelector('.app-header')!
  const main = shell.querySelector('.main-content')!
  const width = options.width ?? 208
  const offset = options.offset ?? (options.open ? width : 0)
  vi.spyOn(shell, 'getBoundingClientRect').mockReturnValue(new DOMRect(12, 0, 390, 768))
  vi.spyOn(header, 'getBoundingClientRect').mockReturnValue(new DOMRect(12 - width + offset, 0, width, 700))
  const measure = vi
    .spyOn(track, 'getBoundingClientRect')
    .mockReturnValue(new DOMRect(12 + offset, 0, 390, 700))
  return {
    shell,
    track,
    measure,
    main,
    onChange,
    onTap,
    enable: (enabled: boolean) => view.rerender(<Shell {...props} enabled={enabled} />),
    setOpen: (open: boolean) => view.rerender(<Shell {...props} open={open} />),
  }
}

function pointer(
  kind: 'pointerDown' | 'pointerMove' | 'pointerUp' | 'pointerCancel' | 'lostPointerCapture',
  target: Element,
  x: number,
  time: number,
  init?: PointerEventInit,
) {
  const event = createEvent[kind](target, {
    button: 0,
    isPrimary: true,
    pointerId: 1,
    pointerType: 'touch',
    clientX: x,
    clientY: 60,
    ...init,
  })
  Object.defineProperty(event, 'timeStamp', { value: time })
  fireEvent(target, event)
}

function expectSettled(shell: HTMLDivElement) {
  expect(shell).not.toHaveAttribute('data-dragging')
  expect(shell.querySelector<HTMLElement>('.drawer-track')!.style.transform).toBe('')
}

afterEach(() => {
  cleanup()
  document.documentElement.removeAttribute('data-pointer-input')
  vi.unstubAllGlobals()
})

it('按抽屉实测宽度限制拖动并在松手超过 40% 时展开', () => {
  const { shell, track, main, onChange } = mount({ width: 200 })
  pointer('pointerDown', main, 70, 0)
  pointer('pointerMove', main, 310, 200)
  expect(shell).toHaveAttribute('data-dragging')
  expect(track).toHaveStyle('transform: translate3d(200px, 0, 0)')
  pointer('pointerMove', main, 309, 250)
  expect(track).toHaveStyle('transform: translate3d(199px, 0, 0)')
  pointer('pointerMove', main, 190, 400)
  expect(track).toHaveStyle('transform: translate3d(80px, 0, 0)')
  pointer('pointerUp', main, 190, 550)
  expectSettled(shell)
  expect(onChange).not.toHaveBeenCalled()

  pointer('pointerDown', main, 70, 600)
  pointer('pointerMove', main, 151, 800)
  pointer('pointerUp', main, 151, 950)
  expectSettled(shell)
  expect(onChange).toHaveBeenCalledExactlyOnceWith(true)
})

it.each([
  { open: false, offset: 14, target: '页面选项', x: 45, moved: 75, rendered: '44px' },
  { open: true, offset: 175, target: '关闭侧栏', x: 280, moved: 247, rendered: '142px' },
])('从当前画面位移接手并按甩动方向吸附（open=$open）', ({ open, offset, target, x, moved, rendered }) => {
  const { shell, track, onChange } = mount({ open, offset })
  const button = screen.getByRole('button', { name: target })
  pointer('pointerDown', button, x, 0)
  pointer('pointerMove', button, moved, 30)
  expect(track).toHaveStyle(`transform: translate3d(${rendered}, 0, 0)`)
  pointer('pointerUp', button, moved, 40)
  expectSettled(shell)
  expect(onChange).toHaveBeenCalledExactlyOnceWith(!open)
})

it.each([
  { open: false, from: 65, to: 185, target: 'open' },
  { open: true, from: 185, to: 45, target: 'closed' },
])('等待历史更新时维持松手终点（$target）', ({ open, from, to, target }) => {
  const { shell, main, onChange, setOpen } = mount({ open })
  onChange.mockImplementation(() => {
    expect(shell).toHaveAttribute('data-drawer-target', target)
    expectSettled(shell)
  })
  pointer('pointerDown', main, from, 0)
  pointer('pointerMove', main, to, 200)
  pointer('pointerUp', main, to, 300)
  expect(shell).toHaveAttribute('data-drawer-open', String(open))
  expect(shell).toHaveAttribute('data-drawer-target', target)
  pointer('pointerDown', main, from, 310)
  pointer('pointerMove', main, to, 350)
  pointer('pointerUp', main, to, 400)
  expect(onChange).toHaveBeenCalledExactlyOnceWith(!open)

  setOpen(!open)
  expect(shell).toHaveAttribute('data-drawer-open', String(!open))
  expect(shell).not.toHaveAttribute('data-drawer-target')
  expectSettled(shell)
})

it.each([false, true])('已到边界时继续向外滑不会启动抽屉过渡（open=%s）', (open) => {
  const { shell, main, onChange } = mount({ open })
  pointer('pointerDown', main, 160, 0)
  pointer('pointerMove', main, open ? 275 : 45, 30)
  expectSettled(shell)
  pointer('pointerUp', main, open ? 275 : 45, 45)
  expect(shell).not.toHaveAttribute('data-drawer-target')
  expect(onChange).not.toHaveBeenCalled()
})

it('只阻止抽屉横拖的原生滑动，右滑后第一次触摸即可导航', () => {
  const { main, setOpen, onTap } = mount()
  const move = () => fireEvent.touchMove(main, { cancelable: true, touches: [{}] })
  pointer('pointerDown', main, 70, 0)
  pointer('pointerMove', main, 72, 10, { clientY: 90 })
  expect(move()).toBe(true)
  pointer('pointerUp', main, 72, 40)

  pointer('pointerDown', main, 70, 100)
  pointer('pointerMove', main, 74, 105)
  expect(move()).toBe(true)
  pointer('pointerMove', main, 200, 150)
  expect(move()).toBe(false)
  pointer('pointerUp', main, 224, 165)
  setOpen(true)
  const link = screen.getByRole('button', { name: '侧栏选项' })
  pointer('pointerDown', link, 100, 245)
  expect(fireEvent.touchMove(link, { cancelable: true, touches: [{}] })).toBe(true)
  pointer('pointerUp', link, 100, 300)
  fireEvent.click(link, { detail: 1 })
  expect(onTap).toHaveBeenCalledTimes(1)
})

it('侧栏滑动后的触摸点击被抑制，键盘访问和下一次点按仍可用', () => {
  const { shell, onChange, onTap, setOpen } = mount({ open: true })
  const link = screen.getByRole('button', { name: '侧栏选项' })
  pointer('pointerDown', link, 150, 0)
  pointer('pointerMove', link, 40, 30)
  pointer('pointerUp', link, 40, 40)
  expect(onChange).toHaveBeenCalledExactlyOnceWith(false)
  setOpen(false)
  expectSettled(shell)

  fireEvent.click(link, { detail: 0 })
  expect(onTap).toHaveBeenCalledTimes(1)
  fireEvent.click(link, { detail: 1 })
  expect(onTap).toHaveBeenCalledTimes(1)

  pointer('pointerDown', link, 43, 180)
  pointer('pointerUp', link, 43, 200)
  fireEvent.click(link, { detail: 1 })
  expect(onTap).toHaveBeenCalledTimes(2)
})

it.each(['表单操作', '弹窗操作', '播放器操作', '底栏播放', '横向列表选项', '本地歌曲索引'])(
  '保留 %s 的原生手势',
  (name) => {
    const { shell, onChange } = mount()
    const target = screen.getByRole('button', { name })
    Object.defineProperties(screen.getByTestId('scroll'), {
      clientWidth: { value: 120 },
      scrollWidth: { value: 180 },
    })
    pointer('pointerDown', target, 50, 0)
    pointer('pointerMove', target, 195, 30)
    expectSettled(shell)
    pointer('pointerUp', target, 195, 45)
    expect(onChange).not.toHaveBeenCalled()
  },
)

it('横向容器没有实际溢出时仍可打开侧栏', () => {
  const { track, onChange } = mount()
  const target = screen.getByRole('button', { name: '横向列表选项' })
  Object.defineProperties(screen.getByTestId('scroll'), {
    clientWidth: { value: 180 },
    scrollWidth: { value: 180 },
  })
  pointer('pointerDown', target, 50, 0)
  pointer('pointerMove', target, 195, 30)
  expect(track).toHaveStyle('transform: translate3d(145px, 0, 0)')
  pointer('pointerUp', target, 195, 45)
  expect(onChange).toHaveBeenCalledExactlyOnceWith(true)
})

it.each([
  { x: 19, init: {} },
  { x: 80, init: { pointerType: 'mouse' } },
  { x: 80, init: { isPrimary: false } },
])('忽略系统返回边缘、鼠标与非主触点（$x，$init）', ({ x, init }) => {
  const { shell, main, onChange } = mount()
  pointer('pointerDown', main, x, 0, init)
  pointer('pointerMove', main, 250, 30, init)
  expectSettled(shell)
  pointer('pointerUp', main, 250, 45, init)
  expect(onChange).not.toHaveBeenCalled()
})

it('优先保留纵向滚动，并在第二个手指按下时撤销横拖', () => {
  const { shell, main, onChange } = mount()
  pointer('pointerDown', main, 60, 0)
  pointer('pointerMove', main, 64, 30, { clientY: 115 })
  pointer('pointerMove', main, 220, 45, { clientY: 140 })
  expectSettled(shell)
  pointer('pointerUp', main, 220, 60, { clientY: 140 })
  expect(onChange).not.toHaveBeenCalled()

  pointer('pointerDown', main, 60, 100)
  pointer('pointerMove', main, 220, 130)
  expect(shell).toHaveAttribute('data-dragging')
  pointer('pointerDown', document.body, 160, 145, { pointerId: 2, isPrimary: false })
  expectSettled(shell)
  pointer('pointerUp', main, 220, 160)
  expect(onChange).not.toHaveBeenCalled()
})

it.each(['pointerCancel', 'lostPointerCapture'] as const)('在 %s 时清除拖动态并保留原开关状态', (kind) => {
  const { shell, main, onChange } = mount({ open: true })
  pointer('pointerDown', main, 280, 0)
  pointer('pointerMove', main, 150, 30)
  expect(shell).toHaveAttribute('data-dragging')
  pointer(kind, shell, 150, 45)
  expectSettled(shell)
  pointer('pointerUp', main, 150, 60)
  expect(onChange).not.toHaveBeenCalled()
})

it('切回宽屏时撤销拖动并停用侧栏手势', () => {
  const { shell, main, onChange, enable } = mount()
  pointer('pointerDown', main, 60, 0)
  pointer('pointerMove', main, 220, 30)
  expect(shell).toHaveAttribute('data-dragging')
  enable(false)
  expectSettled(shell)
  pointer('pointerUp', main, 220, 45)
  pointer('pointerDown', main, 60, 120)
  pointer('pointerMove', main, 220, 150)
  expectSettled(shell)
  pointer('pointerUp', main, 220, 165)
  expect(onChange).not.toHaveBeenCalled()
})

function recordAnimation(track: HTMLElement) {
  const cancel = vi.fn()
  const animate = vi.fn((_frames: { transform: string[] }, _duration: number) => ({
    finished: new Promise<void>(() => {}),
    cancel,
  }))
  Object.defineProperty(track, 'animate', { value: animate })
  return { animate, cancel }
}

it('松手速度控制同一段距离的弹簧曲线，历史提交不重启动画', () => {
  const release = (time: number) => {
    const { track, main, setOpen } = mount()
    const { animate } = recordAnimation(track)
    pointer('pointerDown', main, 50, 0)
    pointer('pointerMove', main, 145, time - 10)
    pointer('pointerUp', main, 150, time)
    setOpen(true)
    expect(animate).toHaveBeenCalledTimes(1)
    const [{ transform }, duration] = animate.mock.calls[0]
    const positions = transform.map((v) => Number.parseFloat(v.slice('translate3d('.length)))
    expect(positions[0]).toBe(100)
    expect(positions.at(-1)).toBe(208)
    expect(positions.every((v, i) => !i || v > positions[i - 1])).toBe(true)
    cleanup()
    return { positions, duration }
  }
  const slow = release(100)
  const fast = release(15)
  expect(fast.positions[1]).toBeGreaterThan(slow.positions[1])
  expect(fast.duration).toBeLessThan(slow.duration)
})

it.each([-3, 3])('展开动画中首次点按导航，横移 %i 像素仍触发一次点击', (dx) => {
  const { track, shell, measure, onChange, onTap, setOpen } = mount()
  document.documentElement.setAttribute('data-pointer-input', '')
  recordAnimation(track)
  setOpen(true)
  measure.mockReturnValue(new DOMRect(12 + 195, 0, 390, 700))
  const link = screen.getByRole('button', { name: '侧栏选项' })
  pointer('pointerDown', link, 105, 0)
  pointer('pointerMove', link, 105 + dx, 15)
  pointer('pointerUp', link, 105 + dx, 45)
  fireEvent.click(link, { detail: 1 })
  expect(onTap).toHaveBeenCalledTimes(1)
  expect(onChange).not.toHaveBeenCalled()
  expectSettled(shell)
})

it('键盘打开时直接聚焦，键盘关闭时停止未完成的指针动画', () => {
  const { track, shell, setOpen } = mount()
  const { animate, cancel } = recordAnimation(track)
  setOpen(true)
  expect(animate).not.toHaveBeenCalled()
  document.documentElement.setAttribute('data-pointer-input', '')
  setOpen(false)
  expect(animate).toHaveBeenCalledOnce()
  document.documentElement.removeAttribute('data-pointer-input')
  setOpen(true)
  expect(cancel).toHaveBeenCalledOnce()
  expect(animate).toHaveBeenCalledOnce()
  expect(shell).not.toHaveAttribute('data-settling')
  expectSettled(shell)
})

it('动画中按下停在屏幕当前位置，反向拖动后从该位置收起', () => {
  document.documentElement.setAttribute('data-pointer-input', '')
  const { track, shell, measure, onChange, setOpen } = mount()
  const { animate, cancel } = recordAnimation(track)
  setOpen(true)
  expect(shell).toHaveAttribute('data-settling')
  measure.mockReturnValue(new DOMRect(12 + 103, 0, 390, 700))
  const dismiss = screen.getByRole('button', { name: '关闭侧栏' })
  pointer('pointerDown', dismiss, 240, 0)
  expect(cancel).toHaveBeenCalledOnce()
  expect(track).toHaveStyle('transform: translate3d(103px, 0, 0)')
  pointer('pointerMove', dismiss, 238, 5)
  expect(track).toHaveStyle('transform: translate3d(103px, 0, 0)')
  expect(shell).not.toHaveAttribute('data-dragging')
  pointer('pointerMove', dismiss, 232, 15)
  expect(track).toHaveStyle('transform: translate3d(95px, 0, 0)')
  expect(shell).toHaveAttribute('data-dragging')
  pointer('pointerMove', dismiss, 190, 30)
  pointer('pointerUp', dismiss, 190, 35)
  expect(onChange).toHaveBeenCalledExactlyOnceWith(false)
  setOpen(false)
  expect(animate).toHaveBeenCalledTimes(2)
  expect(animate.mock.calls[1][0].transform[0]).toBe('translate3d(53px, 0, 0)')
  expect(animate.mock.calls[1][0].transform.at(-1)).toBe('translate3d(0px, 0, 0)')
})

it('切换为宽屏时移除吸附动画', () => {
  document.documentElement.setAttribute('data-pointer-input', '')
  const { shell, track, setOpen, enable } = mount()
  const { cancel } = recordAnimation(track)
  setOpen(true)
  enable(false)
  expect(cancel).toHaveBeenCalledOnce()
  expect(shell).not.toHaveAttribute('data-settling')
  expectSettled(shell)
})

it('减少动态效果时保留拖动跟手，松手后直接落位', () => {
  vi.stubGlobal('matchMedia', (media: string) => ({ matches: media.includes('prefers-reduced-motion') }))
  const { track, main, shell, setOpen, onChange } = mount()
  const { animate } = recordAnimation(track)
  pointer('pointerDown', main, 50, 0)
  pointer('pointerMove', main, 150, 35)
  expect(track).toHaveStyle('transform: translate3d(100px, 0, 0)')
  pointer('pointerUp', main, 150, 45)
  expect(onChange).toHaveBeenCalledExactlyOnceWith(true)
  setOpen(true)
  setOpen(false)
  expect(animate).not.toHaveBeenCalled()
  expectSettled(shell)
})
