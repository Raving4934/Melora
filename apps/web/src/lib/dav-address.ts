export type DavConfig = { server: string; folder: string; account: string; password: string }
export const defaultFolder = 'Melora'
export const recordName =
  /^melora-records-v2-([a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12})-([1-9]\d{0,18})-([a-f0-9]{64})\.json$/
export const oldRecord = 'melora-records-v1.json'
export function normalizeDav(config: DavConfig): DavConfig {
  const server = config.server.trim()
  const account = config.account.trim()
  const password = config.password
  const folder = config.folder.trim() || defaultFolder
  let url: URL
  try {
    url = new URL(server)
  } catch {
    throw new Error('请输入完整的 WebDAV 地址')
  }
  if (
    server.length > 2048 ||
    !['https:', 'http:'].includes(url.protocol) ||
    url.username ||
    url.password ||
    /[?#]/.test(server)
  )
    throw new Error('请填写 WebDAV 根地址，账号和密码请单独填写')
  if (
    url.protocol === 'http:' &&
    !/^(localhost|127\.0\.0\.1|\[::1\]|10\.\d+\.\d+\.\d+|192\.168\.\d+\.\d+|172\.(?:1[6-9]|2\d|3[01])\.\d+\.\d+)$/.test(
      url.hostname,
    )
  )
    throw new Error('公网 WebDAV 请使用 HTTPS 地址')
  if (
    (!account && password) ||
    account.includes(':') ||
    account.length > 256 ||
    password.length > 4096 ||
    /[\u0000-\u001f\u007f]/.test(account + password)
  )
    throw new Error('请检查账号或密码格式')
  if (folder.length > 64 || folder === '.' || folder === '..' || /[\\/\u0000-\u001f\u007f]/.test(folder))
    throw new Error('子文件夹只能填写一级目录名')
  url.pathname = url.pathname.replace(/\/+$/, '') + '/'
  return { server: url.href, folder, account, password }
}
export function davRoot(config: DavConfig) {
  return config.server + encodeURIComponent(config.folder) + '/'
}
export type DavRequest = {
  config: DavConfig
  location: 'base' | 'folder' | 'records'
  method: 'PROPFIND' | 'GET' | 'PUT' | 'MKCOL'
  name?: string
  body?: string
  depth?: 0 | 1
}
