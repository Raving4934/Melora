import { afterEach, expect, it, vi } from 'vitest'
import { fetchAttachment } from './browser-download'
import { downloadLocalMusic } from './local-music'
import { activateDataIdentity } from './data-identity'

afterEach(() => vi.unstubAllGlobals())
it('本地压缩包传输期间更换资料库，迟到的文件不能继续触发浏览器下载', async () => {
  const response = new Response('zip', {
    headers: { 'Content-Type': 'application/zip', 'Content-Disposition': 'attachment; filename=test.zip' },
  })
  const save = vi.fn()
  vi.stubGlobal(
    'URL',
    class extends URL {
      static createObjectURL = save
    },
  )
  vi.spyOn(response, 'blob').mockImplementation(async () => {
    activateDataIdentity({ generation: 'f'.repeat(32), resetLegacy: true })
    return new Blob(['zip'])
  })
  vi.stubGlobal('fetch', vi.fn().mockResolvedValue(response))
  await expect(downloadLocalMusic(['a', 'b'].map((c) => 'local:' + c.repeat(64)))).rejects.toMatchObject({
    name: 'AbortError',
  })
  expect(save).not.toHaveBeenCalled()
})
function receive(type: string, disposition: string, body = 'data') {
  const response = new Response(body, {
    headers: { 'Content-Type': type, 'Content-Disposition': disposition },
  })
  vi.stubGlobal('fetch', vi.fn().mockResolvedValue(response))
  return fetchAttachment(['wy:1'], '320k', new AbortController().signal)
}
it.each([
  ['audio/flac', "attachment; filename*=utf-8''%E4%B9%90%20test.flac", '乐 test.flac'],
  ['application/zip', 'attachment; filename="Melora.zip"', 'Melora.zip'],
  ['audio/mpeg', 'attachment; filename=Melora.mp3', 'Melora.mp3'],
])('读取 %s 附件名和正文', async (type, disposition, name) => {
  const result = await receive(type, disposition)
  expect(result.name).toBe(name)
  expect(result.file.size).toBe(4)
})
it.each([
  ['text/html', 'attachment; filename=not.mp3', '<html>'],
  ['audio/mpeg', 'inline; filename=a.mp3', 'data'],
  ['audio/mpeg', "attachment; filename*=utf-8''..%2Fbad.mp3", 'data'],
  ['audio/mpeg', 'attachment; filename=a.mp3', ''],
])('忽略无效附件 %s %s', async (type, disposition, body) => {
  await expect(receive(type, disposition, body)).rejects.toThrow()
})
