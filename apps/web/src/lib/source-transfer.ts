import { api, idPath } from './api'
import type { LXSource } from './source-types'

const SCRIPT_BYTES = 512 * 1024
const BUNDLE_BYTES = 4 * 1024 * 1024
const MAX_SOURCES = 20
type Script = { name: string; code: string }

function cleanScriptName(raw: string, used = new Set<string>()) {
  const stem =
    (raw.split(/[\\/]/).pop() || '').replace(/\.js$/i, '').replace(/[^A-Za-z0-9_.\u4e00-\u9fa5-]/g, '_') ||
    'source'
  for (let index = 1; ; index++) {
    const suffix = index === 1 ? '.js' : '-' + index + '.js'
    // Android 会将音源文件名裁到 60 字符，去重也要按相同边界。
    const name = stem.slice(0, 60 - suffix.length) + suffix
    if (!used.has(name)) {
      used.add(name)
      return name
    }
  }
}

function scriptCode(value: unknown, name: string) {
  if (typeof value !== 'string' || !value.trim() || value.includes('\0'))
    throw new Error(name + ' 缺少有效的脚本内容')
  if (new Blob([value]).size > SCRIPT_BYTES) throw new Error(name + ' 超过 512 KiB')
  return value
}

export function parseSourceBundle(text: string): Script[] {
  if (new Blob([text]).size > BUNDLE_BYTES) throw new Error('音源合集最大 4 MiB')
  let document: { scripts?: unknown }
  try {
    document = JSON.parse(text.replace(/^\uFEFF/, ''))
  } catch {
    throw new Error('音源合集 JSON 格式无效')
  }
  if (!Array.isArray(document?.scripts) || !document.scripts.length) throw new Error('所选文件不包含音源脚本')
  if (document.scripts.length > MAX_SOURCES) throw new Error('一次最多导入 20 个音源')
  const used = new Set<string>()
  return document.scripts.map((item, index) => {
    const originalName = item?.name ?? item?.fileName
    if (originalName != null && typeof originalName !== 'string') throw new Error('音源合集中的文件名无效')
    const name = cleanScriptName(originalName || 'source-' + (index + 1), used)
    return { name, code: scriptCode(item?.code, name) }
  })
}

export function createSourceBundle(scripts: Script[]) {
  if (!scripts.length || scripts.length > MAX_SOURCES) throw new Error('请选择 1 到 20 个音源')
  const used = new Set<string>()
  // 与 Android 的 sourceBundleExport 使用同一份文件格式。
  const content = JSON.stringify(
    {
      app: 'melora',
      type: 'lx-sources',
      scripts: scripts.map(({ name, code }) => ({ name: cleanScriptName(name, used), code })),
    },
    null,
    2,
  )
  const blob = new Blob([content], { type: 'application/json;charset=utf-8' })
  if (blob.size > BUNDLE_BYTES) throw new Error('合集超过 4 MiB，请减少所选音源后再导出')
  return blob
}

export async function prepareSourceFiles(files: File[]) {
  if (files.length === 0 || files.length > MAX_SOURCES) throw new Error('请选择 1 到 20 个音源文件')
  const bundle = files.find((file) => /\.json$/i.test(file.name))
  if (!bundle) {
    if (files.some((file) => !/\.js$/i.test(file.name) || !file.size || file.size > SCRIPT_BYTES))
      throw new Error('请选择不超过 512 KiB 的非空 .js 文件')
    return files
  }
  if (files.length !== 1) throw new Error('请单独选择一个音源合集，或同时选择多个 .js 文件')
  if (bundle.size > BUNDLE_BYTES) throw new Error('音源合集最大 4 MiB')
  const text = await new Promise<string>((resolve, reject) => {
    const reader = new FileReader()
    reader.onload = () => resolve(String(reader.result ?? ''))
    reader.onerror = () => reject(new Error('无法读取所选音源合集'))
    reader.readAsText(bundle)
  })
  return parseSourceBundle(text).map(({ name, code }) => new File([code], name, { type: 'text/javascript' }))
}

export function importSourceFile(file: File, owner: AbortSignal) {
  const body = new FormData()
  body.append('file', file)
  return api<LXSource>('/sources/import', { method: 'POST', body, signal: owner, timeoutMs: 20_000 })
}

export async function readSourceExport(id: string, owner: AbortSignal): Promise<Script> {
  const result = await api<{ filename: string; content: string }>('/sources/' + idPath(id) + '/export', {
    signal: owner,
  })
  if (typeof result?.filename !== 'string') throw new Error('导出内容无效，请重新尝试')
  const name = result.filename.replace(/[\/\\\u0000-\u001f\u007f]/g, '_') || 'melora-source.js'
  return { name, code: scriptCode(result.content, name) }
}

export function saveSourceDownload(name: string, blob: Blob) {
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = name
  document.body.append(link)
  try {
    link.click()
  } finally {
    link.remove()
    setTimeout(() => URL.revokeObjectURL(url), 1000)
  }
}
