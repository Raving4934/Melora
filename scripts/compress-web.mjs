import { brotliCompress, constants, gzip } from 'node:zlib'
import { createHash } from 'node:crypto'
import { promisify } from 'node:util'
import { readdir, readFile, rm, writeFile } from 'node:fs/promises'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const gzipAsync = promisify(gzip)
const brotliAsync = promisify(brotliCompress)
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../apps/web/dist')
const compressible = new Set(['.js', '.css', '.svg', '.json', '.webmanifest'])
const minimumBytes = 1024
const shellExtensions = new Set([
  '.js',
  '.css',
  '.svg',
  '.png',
  '.jpg',
  '.jpeg',
  '.webp',
  '.avif',
  '.ico',
  '.woff',
  '.woff2',
  '.ttf',
  '.webmanifest',
])

async function filesIn(directory) {
  const entries = await readdir(directory, { withFileTypes: true })
  const nested = await Promise.all(
    entries.map((entry) => {
      const file = path.join(directory, entry.name)
      return entry.isDirectory() ? filesIn(file) : entry.isFile() ? [file] : []
    }),
  )
  return nested.flat()
}

// 只在最终构建中写入，不修改 public 模板；同版本重新构建也有独立的缓存身份。
export async function preparePWA(directory) {
  const template = await readFile(path.resolve(root, '../public/sw.js'), 'utf8')
  const index = path.join(directory, 'index.html')
  const html = (await readFile(index, 'utf8')).replace(
    /<meta name="melora-build" content="[a-f0-9]{16}"\s*\/>/g,
    '',
  )
  const assets = (await filesIn(directory))
    .filter(
      (file) =>
        file !== path.join(directory, 'sw.js') && shellExtensions.has(path.extname(file).toLowerCase()),
    )
    .sort()
  const digest = createHash('sha256').update(template).update(html)
  const paths = []
  for (const file of assets) {
    const name = path.relative(directory, file).split(path.sep).join('/')
    paths.push(name)
    digest
      .update(name)
      .update('\0')
      .update(await readFile(file))
  }
  const build = digest.digest('hex').slice(0, 16)
  const worker = template
    .replace("const BUILD_ID = 'development'", `const BUILD_ID = '${build}'`)
    .replace('const PRECACHE_ASSETS = []', `const PRECACHE_ASSETS = ${JSON.stringify(paths)}`)
  await writeFile(path.join(directory, 'sw.js'), worker)
  await writeFile(index, html.replace('</head>', `<meta name="melora-build" content="${build}" /></head>`))
  return { build, assets: paths }
}

async function compressWeb() {
  await preparePWA(root)
  const files = await filesIn(root)
  await Promise.all(
    files
      .filter((file) => file.endsWith('.gz') || file.endsWith('.br'))
      .map((file) => rm(file, { force: true })),
  )
  await Promise.all(
    files
      .filter(
        (file) =>
          !file.endsWith('.gz') &&
          !file.endsWith('.br') &&
          compressible.has(path.extname(file).toLowerCase()),
      )
      .map(async (file) => {
        const input = await readFile(file)
        if (input.byteLength < minimumBytes) return
        const [gzipped, brotli] = await Promise.all([
          gzipAsync(input, { level: 9 }),
          brotliAsync(input, {
            params: {
              [constants.BROTLI_PARAM_MODE]: constants.BROTLI_MODE_TEXT,
              [constants.BROTLI_PARAM_QUALITY]: 9,
            },
          }),
        ])
        if (gzipped.byteLength < input.byteLength) await writeFile(`${file}.gz`, gzipped)
        if (brotli.byteLength < input.byteLength) await writeFile(`${file}.br`, brotli)
      }),
  )
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) await compressWeb()
