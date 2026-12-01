import { mkdtemp, mkdir, readFile, rm, writeFile } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join, resolve } from 'node:path'
import { pathToFileURL } from 'node:url'
import { expect, it } from 'vitest'

const { preparePWA } = await import(
  pathToFileURL(resolve(process.cwd(), '../../scripts/compress-web.mjs')).href
)

it('预缓存构建中的全部懒加载资产，内容变化区分版本，重复打包结果稳定', async () => {
  const directory = await mkdtemp(join(tmpdir(), 'melora-pwa-build-'))
  try {
    await mkdir(join(directory, 'assets'))
    await writeFile(
      join(directory, 'index.html'),
      '<html><head>\n<script src="./assets/main.js"></script>\n</head></html>',
    )
    await writeFile(join(directory, 'assets/main.js'), "import('./lazy-a.js')")
    await writeFile(join(directory, 'assets/lazy-a.js'), 'export default 1')
    await writeFile(join(directory, 'assets/main.js.gz'), 'old compressed output')
    const first = await preparePWA(directory)
    expect(first.assets).toEqual(['assets/lazy-a.js', 'assets/main.js'])
    expect(await readFile(join(directory, 'sw.js'), 'utf8')).toContain(`const BUILD_ID = '${first.build}'`)
    expect(await readFile(join(directory, 'sw.js'), 'utf8')).toContain('assets/lazy-a.js')
    expect(await readFile(join(directory, 'index.html'), 'utf8')).toContain(
      `name="melora-build" content="${first.build}"`,
    )
    expect(await preparePWA(directory)).toEqual(first)
    await writeFile(join(directory, 'assets/lazy-a.js'), 'export default 2')
    const second = await preparePWA(directory)
    expect(second.build).not.toBe(first.build)
    expect(
      (await readFile(join(directory, 'index.html'), 'utf8')).match(/name="melora-build"/g),
    ).toHaveLength(1)
  } finally {
    await rm(directory, { recursive: true, force: true })
  }
})
