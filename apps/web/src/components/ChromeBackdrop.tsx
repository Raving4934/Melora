// 各层仅参与背景合成，不改变工具栏的排版和点击区域。
export function ChromeBackdrop() {
  return (
    <div className="chrome-backdrop" aria-hidden="true">
      <span />
      <span />
      <span />
    </div>
  )
}
