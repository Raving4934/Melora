import { api } from './api'

export async function readAttachment(response: Response) {
  const disposition = response.headers.get('Content-Disposition') || ''
  const utf8 = /;\s*filename\*=utf-8''([^;]+)/i.exec(disposition)
  const plain = /;\s*filename=(?:"([^"]+)"|([^;]+))/i.exec(disposition)
  const name = utf8 ? decodeURIComponent(utf8[1]) : (plain?.[1] ?? plain?.[2])
  const mime = response.headers.get('Content-Type') || ''
  if (
    !/^attachment;/i.test(disposition) ||
    !name ||
    /[\\/\r\n]/.test(name) ||
    !/^(audio\/|application\/(zip|ogg)\b)/i.test(mime)
  )
    throw new Error('服务未返回有效的下载文件。')
  const file = await response.blob().catch(() => {
    throw new Error('文件传输中断，请检查网络后重试。')
  })
  if (!file.size) throw new Error('收到的下载文件为空。')
  return { file, name }
}

export function fetchAttachment(trackIds: string[], quality: string, signal: AbortSignal) {
  return api('/browser-download', {
    method: 'POST',
    signal,
    timeoutMs: 30 * 60_000,
    body: JSON.stringify({ trackIds, quality }),
    readResponse: readAttachment,
  })
}

export function saveAttachment({ file, name }: { file: Blob; name: string }) {
  const link = document.createElement('a')
  link.href = URL.createObjectURL(file)
  link.download = name
  document.body.append(link)
  try {
    link.click()
  } finally {
    link.remove()
    // 交给浏览器下载后再释放，避免异步开始的保存失去 Blob。
    window.setTimeout(() => URL.revokeObjectURL(link.href), 60_000)
  }
}
