import { api } from './api'
import { normalizeCoverURL } from './cover'

export const localCoverAccept = 'image/jpeg,image/png,image/webp'

const inputLimit = 16 << 20
const tagLimit = 4 << 20
const resizedEdge = 1600

async function fetchCover(raw: string, signal: AbortSignal) {
  const normalized = normalizeCoverURL(raw.trim())
  const url = normalized.startsWith('//') ? 'https:' + normalized : normalized
  if (!/^https?:\/\//i.test(url) || url.length > 2048) throw new Error('该候选没有可用的封面地址。')
  return api('/covers?url=' + encodeURIComponent(url), {
    signal,
    timeoutMs: 8_000,
    readResponse: (response) => response.blob(),
  })
}

function readDataURL(blob: Blob, signal: AbortSignal) {
  return new Promise<string>((resolve, reject) => {
    signal.throwIfAborted()
    const reader = new FileReader()
    const cancel = () => reader.abort()
    signal.addEventListener('abort', cancel, { once: true })
    reader.onloadend = () => {
      signal.removeEventListener('abort', cancel)
      if (signal.aborted) reject(signal.reason)
      else if (typeof reader.result === 'string') resolve(reader.result)
      else reject(new Error('无法读取封面图片。'))
    }
    reader.readAsDataURL(blob)
  })
}

function pictureType(base64: string) {
  const header = atob(base64.slice(0, 16))
  if (header.startsWith('\xff\xd8\xff')) return 'image/jpeg'
  if (header.startsWith('\x89PNG\r\n\x1a\n')) return 'image/png'
  if (header.startsWith('RIFF') && header.slice(8) === 'WEBP') return 'image/webp'
  throw new Error('请选择有效的 JPG、PNG 或 WebP 图片。')
}

async function decodeCover(dataURL: string, signal: AbortSignal) {
  signal.throwIfAborted()
  const image = new Image()
  const cancel = () => image.removeAttribute('src')
  signal.addEventListener('abort', cancel, { once: true })
  try {
    image.src = dataURL
    await image.decode()
    signal.throwIfAborted()
  } catch {
    signal.throwIfAborted()
    throw new Error('无法解码这张封面。')
  } finally {
    signal.removeEventListener('abort', cancel)
  }
  return image
}

async function fitCover(image: HTMLImageElement, keepPNG: boolean, signal: AbortSignal) {
  const canvas = document.createElement('canvas')
  const scale = Math.min(1, resizedEdge / Math.max(image.naturalWidth, image.naturalHeight))
  canvas.width = Math.max(1, Math.round(image.naturalWidth * scale))
  canvas.height = Math.max(1, Math.round(image.naturalHeight * scale))
  const context = canvas.getContext('2d')
  if (!context) throw new Error('当前浏览器无法转换这张封面。')
  context.drawImage(image, 0, 0, canvas.width, canvas.height)
  try {
    if (keepPNG) {
      const png = await new Promise<Blob | null>((resolve) => canvas.toBlob(resolve, 'image/png'))
      signal.throwIfAborted()
      if (png?.size && png.size <= tagLimit) return readDataURL(png, signal)
    }
    // JPEG 不含透明通道，透明区域使用白底。
    context.globalCompositeOperation = 'destination-over'
    context.fillStyle = '#fff'
    context.fillRect(0, 0, canvas.width, canvas.height)
    const jpg = await new Promise<Blob | null>((resolve) => canvas.toBlob(resolve, 'image/jpeg', 0.9))
    signal.throwIfAborted()
    if (!jpg?.size || jpg.type !== 'image/jpeg' || jpg.size > tagLimit) {
      throw new Error('无法将封面调整到 4 MiB 以内。')
    }
    return readDataURL(jpg, signal)
  } finally {
    // 封面候选可以连续切换，及时释放绘图缓冲区。
    canvas.width = 0
    canvas.height = 0
  }
}

// 预览与写入使用同一份数据，确认保存时不再请求远程封面。
export async function prepareLocalCover(input: File | string, signal: AbortSignal): Promise<string> {
  signal.throwIfAborted()
  const file = typeof input === 'string' ? await fetchCover(input, signal) : input
  if (!file.size) throw new Error('这张封面没有图片内容。')
  if (file.size > inputLimit) throw new Error('图片超过 16 MiB，请换一张封面。')
  const loaded = await readDataURL(file, signal)
  const base64 = loaded.slice(loaded.indexOf(',') + 1)
  const mime = pictureType(base64)
  const dataURL = `data:${mime};base64,${base64}`
  // 静态页面 CSP 允许 data: 图片，在桌面和飞牛网关使用同一种解码方式。
  const image = await decodeCover(dataURL, signal)
  const { naturalWidth: width, naturalHeight: height } = image
  // 对齐服务端音频标签的尺寸上限。
  if (width < 1 || height < 1 || width > 8192 || height > 8192 || width * height > 32_000_000) {
    throw new Error('封面尺寸无效或过大，请换一张图片。')
  }
  if (mime !== 'image/webp' && file.size <= tagLimit) return dataURL
  return fitCover(image, mime === 'image/png', signal)
}
