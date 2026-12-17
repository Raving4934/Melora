export function startInputModality() {
  const root = document.documentElement
  const onPointer = () => root.toggleAttribute('data-pointer-input', true)
  const onKey = (event: KeyboardEvent) => {
    if (event.isComposing || ['Alt', 'Control', 'Meta', 'Shift'].includes(event.key)) return
    root.removeAttribute('data-pointer-input')
  }
  // 在控件处理点击前记录输入方式，覆盖抽屉和弹窗随后转移的焦点。
  document.addEventListener('pointerdown', onPointer, { capture: true, passive: true })
  document.addEventListener('keydown', onKey, true)
  return () => {
    document.removeEventListener('pointerdown', onPointer, true)
    document.removeEventListener('keydown', onKey, true)
    root.removeAttribute('data-pointer-input')
  }
}
