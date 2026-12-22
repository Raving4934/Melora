import { build } from 'esbuild'
import path from 'node:path'
import { fileURLToPath } from 'node:url'
import fs from 'node:fs'

const root = path.dirname(fileURLToPath(import.meta.url))
const outfile = path.resolve(root, '../../app/src/main/assets/sdk/music-sdk.js')
const licenseManifestFile = path.resolve(root, '../../app/src/main/assets/licenses/manifest.json')
const checkOnly = process.argv.includes('--check')

const aliasPlugin = {
  name: 'melora-alias',
  setup(builder) {
    builder.onResolve({ filter: /^@\/utils\/request$/ }, () => ({ path: path.join(root, 'src/request.js') }))
    builder.onResolve({ filter: /^@\/utils\/nativeModules\/crypto$/ }, () => ({ path: path.join(root, 'compat/native-crypto.js') }))
  },
}

const result = await build({
  absWorkingDir: root,
  entryPoints: [path.join(root, 'entry.js')],
  bundle: true,
  format: 'iife',
  target: 'es2020',
  platform: 'browser',
  outfile,
  write: false,
  charset: 'utf8',
  // The APK ships the full license/notice manifest separately; bundle comments are not the source of truth.
  legalComments: 'none',
  minify: true,
  alias: {
    'react-native-quick-md5': path.join(root, 'compat/quick-md5.js'),
    'react-native-quick-base64': path.join(root, 'compat/quick-base64.js'),
  },
  plugins: [aliasPlugin],
  metafile: true,
})

const packageNameFromInput = input => {
  const segments = `/${input.replaceAll('\\', '/')}`.split('/node_modules/')
  if (segments.length === 1) return null
  const [scopeOrName, name] = segments.at(-1).split('/')
  return scopeOrName.startsWith('@') ? `${scopeOrName}/${name}` : scopeOrName
}

const validateLicenseManifest = (manifest, inputs) => {
  const entries = Array.isArray(manifest.entries) ? manifest.entries : []
  const licenseTexts = manifest.licenseTexts && typeof manifest.licenseTexts === 'object'
    ? manifest.licenseTexts
    : {}
  if (!entries.length) throw new Error('licenses/manifest.json 没有许可条目')
  for (const entry of entries) {
    if (!entry.id || !entry.name || !entry.description) throw new Error(`许可条目字段不完整: ${entry.id || '<unknown>'}`)
    if (!Array.isArray(entry.licenseIds) || !entry.licenseIds.length) throw new Error(`许可条目没有 licenseIds: ${entry.id}`)
    for (const licenseId of entry.licenseIds) {
      if (!licenseTexts[licenseId]?.text) throw new Error(`许可原文缺失: ${entry.id} -> ${licenseId}`)
    }
  }

  // 只核对实际贡献到成品的输入。构建工具许可不能充当产物许可。
  const bundledPackages = new Set(Object.entries(inputs)
    .filter(([, input]) => input.bytesInOutput > 0)
    .map(([input]) => packageNameFromInput(input))
    .filter(Boolean))
  const declaredPackages = new Set(entries.filter(entry => entry.scope === 'packaged-js')
    .flatMap(entry => entry.packages ?? []))
  const missingPackages = [...bundledPackages].filter(packageName => !declaredPackages.has(packageName))
  if (missingPackages.length) {
    throw new Error(`JS bundle 有未归档的依赖: ${missingPackages.sort().join(', ')}`)
  }
  const unbundledPackages = [...declaredPackages].filter(packageName => !bundledPackages.has(packageName))
  if (unbundledPackages.length) {
    throw new Error(`许可清单中的依赖未进入 JS bundle: ${unbundledPackages.sort().join(', ')}`)
  }

  const musicSdkEntry = entries.find(entry => entry.id === 'music-sdk')
  if (!musicSdkEntry?.assetPaths?.includes('sdk/music-sdk.js')) {
    throw new Error('music-sdk 条目未覆盖 sdk/music-sdk.js')
  }
}

const [bundle] = result.outputFiles
const [output] = Object.values(result.metafile.outputs)
if (result.outputFiles.length !== 1 || bundle.path !== outfile) {
  throw new Error('SDK 必须生成单一的 music-sdk.js 产物')
}
const manifest = JSON.parse(fs.readFileSync(licenseManifestFile, 'utf8'))
validateLicenseManifest(manifest, output.inputs)

const resolveMetafileInput = input => path.resolve(root, input)

const sourceFiles = []
const collectSourceFiles = directory => {
  for (const entry of fs.readdirSync(directory, { withFileTypes: true })) {
    const target = path.join(directory, entry.name)
    if (entry.isDirectory()) collectSourceFiles(target)
    else if (entry.name.endsWith('.js') || entry.name.endsWith('.ts')) sourceFiles.push(path.resolve(target))
  }
}
collectSourceFiles(path.join(root, 'src'))
const bundledInputs = new Set(Object.keys(result.metafile.inputs).map(resolveMetafileInput))
const unreachable = sourceFiles.filter(file => !bundledInputs.has(file)).map(file => path.relative(root, file)).sort()
if (unreachable.length) {
  throw new Error(`SDK 源码存在未进入生产 bundle 的旧链路:
${unreachable.join('\n')}`)
}

const size = (bundle.contents.byteLength / 1024).toFixed(1)
if (checkOnly) {
  const matches = fs.existsSync(outfile) && fs.readFileSync(outfile).equals(bundle.contents)
  if (!matches) throw new Error('music-sdk.js 与源码构建结果不一致，请运行 npm run build')
  console.log(`music-sdk bundle is reproducible (${size} KiB)`)
} else {
  fs.mkdirSync(path.dirname(outfile), { recursive: true })
  fs.writeFileSync(outfile, bundle.contents)
  console.log(`music-sdk bundle: ${outfile} (${size} KiB)`)
}
