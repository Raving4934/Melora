import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { api } from './api'
import { prepareLocalCover } from './local-cover'

vi.mock('./api', () => ({ api: vi.fn() }))

const png = 'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAACklEQVR4nGNgAAAAAgABSK+kcQAAAABJRU5ErkJggg=='
const jpegHeader = '/9j/4AAQSkZJRgABAQAAAQABAAD/'
const webpHeader = 'UklGRiIAAABXRUJQVlA4TA=='
const signal = () => new AbortController().signal
const bytes = (value: string) => Uint8Array.from(atob(value), (character) => character.charCodeAt(0))
const jpeg = () => new Blob([bytes(jpegHeader)], { type: 'image/jpeg' })

let dimensions: [width: number, height: number]
const decode = vi.fn()
let removed: string[]

beforeEach(() => {
  dimensions = [1, 1]
  removed = []
  vi.mocked(api).mockReset()
  decode.mockReset().mockResolvedValue(undefined)
  vi.stubGlobal(
    'Image',
    class {
      src = ''
      naturalWidth = dimensions[0]
      naturalHeight = dimensions[1]
      decode = () => decode(this.src)
      removeAttribute = (attribute: string) => removed.push(attribute)
    },
  )
})

afterEach(() => vi.unstubAllGlobals())

it('从可信代理取得真实数据并处理旧封面地址和 image/jpg 响应', async () => {
  vi.mocked(api).mockResolvedValue(new Blob([bytes(jpegHeader)], { type: 'image/jpg' }))
  const owner = signal()
  const result = await prepareLocalCover(' //img2.kwcdn.kuwo.cn/example.jpg?size=500 ', owner)
  expect(api).toHaveBeenCalledWith('/covers?url=https%3A%2F%2Fimg2.kuwo.cn%2Fexample.jpg%3Fsize%3D500', {
    signal: owner,
    timeoutMs: 8_000,
    readResponse: expect.any(Function),
  })
  expect(result).toBe('data:image/jpeg;base64,' + jpegHeader)
  expect(decode).toHaveBeenCalledWith(result)
})

it('可以直接写入的 PNG 原样保留，不依赖文件名和声明的 MIME', async () => {
  const file = new File([bytes(png)], '没有后缀的图片')
  expect(await prepareLocalCover(file, signal())).toBe('data:image/png;base64,' + png)
  expect(api).not.toHaveBeenCalled()
})

it('远程 WebP 转成可写入的 JPEG，同时维持长宽比', async () => {
  dimensions = [2200, 1100]
  vi.mocked(api).mockResolvedValue(new Blob([bytes(webpHeader)], { type: 'image/webp' }))
  const drawImage = vi.fn()
  const fillRect = vi.fn()
  vi.spyOn(HTMLCanvasElement.prototype, 'getContext').mockReturnValue({
    drawImage,
    fillRect,
  } as unknown as CanvasRenderingContext2D)
  const encode = vi
    .spyOn(HTMLCanvasElement.prototype, 'toBlob')
    .mockImplementation((callback) => callback(jpeg()))
  expect(await prepareLocalCover('https://imge.kugou.com/practical.webp', signal())).toBe(
    'data:image/jpeg;base64,' + jpegHeader,
  )
  expect(encode).toHaveBeenCalledWith(expect.any(Function), 'image/jpeg', 0.9)
  expect(drawImage).toHaveBeenCalledWith(expect.anything(), 0, 0, 1600, 800)
  expect(fillRect).toHaveBeenCalledWith(0, 0, 1600, 800)
})

it('大 PNG 缩小后能保留为 PNG，编码后仍过大时转为 JPEG', async () => {
  dimensions = [3800, 2200]
  const large = new File([bytes(png), new Uint8Array(4 << 20)], '测试.png', { type: 'image/png' })
  const smallPNG = new Blob([bytes(png)], { type: 'image/png' })
  vi.spyOn(HTMLCanvasElement.prototype, 'getContext').mockReturnValue({
    drawImage: vi.fn(),
    fillRect: vi.fn(),
  } as unknown as CanvasRenderingContext2D)
  const encode = vi
    .spyOn(HTMLCanvasElement.prototype, 'toBlob')
    .mockImplementationOnce((callback) => callback(smallPNG))
    .mockImplementationOnce((callback) => callback(large))
    .mockImplementationOnce((callback) => callback(jpeg()))
  expect(await prepareLocalCover(large, signal())).toBe('data:image/png;base64,' + png)
  expect(await prepareLocalCover(large, signal())).toBe('data:image/jpeg;base64,' + jpegHeader)
  expect(encode.mock.calls.map(([, type]) => type)).toEqual(['image/png', 'image/png', 'image/jpeg'])
})

it('伪装成图片的响应与无法解码的图片都能在选图时发现', async () => {
  vi.mocked(api).mockResolvedValueOnce(new Blob(['<html>坏响应</html>'], { type: 'image/png' }))
  await expect(prepareLocalCover('https://img1.kuwo.cn/test.png', signal())).rejects.toThrow('有效的 JPG')
  expect(decode).not.toHaveBeenCalled()
  decode.mockRejectedValueOnce(new Error('invalid image data'))
  const damaged = new File([bytes(jpegHeader)], '错误.jpg', { type: 'image/jpeg' })
  await expect(prepareLocalCover(damaged, signal())).rejects.toThrow('无法解码')
})

it('拒绝空文件、超出尺寸限制的图片和非远程候选', async () => {
  await expect(prepareLocalCover(new File([], '空.jpg'), signal())).rejects.toThrow('没有图片内容')
  await expect(prepareLocalCover('data:text/plain;base64,QQ==', signal())).rejects.toThrow(
    '没有可用的封面地址',
  )
  expect(api).not.toHaveBeenCalled()
  dimensions = [7500, 5000]
  const huge = new File([bytes(jpegHeader)], '过大.jpg', { type: 'image/jpeg' })
  await expect(prepareLocalCover(huge, signal())).rejects.toThrow('封面尺寸无效或过大')
})

it('退出选图时取消解码，新结果可照常读取', async () => {
  const owner = new AbortController()
  const old = new File([bytes(png)], '已关闭的选图.png', { type: 'image/png' })
  decode.mockImplementationOnce(async () => {
    owner.abort()
    throw new Error('image request cancelled')
  })
  await expect(prepareLocalCover(old, owner.signal)).rejects.toMatchObject({ name: 'AbortError' })
  expect(removed).toEqual(['src'])
  expect(await prepareLocalCover(old, signal())).toBe('data:image/png;base64,' + png)
})
