import { APP_VERSION } from './version'

const project = 'Raving4934/Melora'
const releaseApi = 'https://api.github.com/repos/' + project + '/releases'
export const webReleasesURL = 'https://github.com/' + project + '/releases'

const versionPattern = /^(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)$/
const invalidResponse = 'GitHub 返回的发布信息无法读取，请稍后重试。'
type Version = readonly [number, number, number]

function versionParts(value: string): Version | null {
  const match = versionPattern.exec(value)
  if (!match) return null
  const parts = [Number(match[1]), Number(match[2]), Number(match[3])] as const
  return parts.every(Number.isSafeInteger) ? parts : null
}

function compareVersions(a: Version, b: Version) {
  return a[0] - b[0] || a[1] - b[1] || a[2] - b[2]
}

function releaseVersion(value: unknown): Version | null {
  if (typeof value !== 'object' || !value) throw new Error(invalidResponse)
  const { tag_name: tag, draft, prerelease } = value as Record<string, unknown>
  if (typeof tag !== 'string' || typeof draft !== 'boolean' || typeof prerelease !== 'boolean')
    throw new Error(invalidResponse)
  // 发布工作流约定 Web / NAS 使用 vX.Y.Z，Android 使用 android-vX.Y.Z。
  return !draft && !prerelease && tag.startsWith('v') ? versionParts(tag.slice(1)) : null
}

async function readReleasePage(page: number, signal: AbortSignal) {
  let response: Response
  try {
    response = await fetch(releaseApi + '?per_page=100&page=' + page, {
      headers: { Accept: 'application/vnd.github+json' },
      credentials: 'omit',
      referrerPolicy: 'no-referrer',
      redirect: 'error',
      cache: 'no-cache',
      signal,
    })
  } catch {
    signal.throwIfAborted()
    throw new Error('暂时无法连接 GitHub，请稍后重试。')
  }
  if (
    response.status === 429 ||
    (response.status === 403 &&
      (response.headers.get('X-RateLimit-Remaining') === '0' || response.headers.has('Retry-After')))
  )
    throw new Error('GitHub 查询频率受限，请稍后重试。')
  if (!response.ok) throw new Error('暂时无法读取 GitHub 发布记录，请稍后重试。')

  const entries: unknown = await response.json().catch(() => {
    throw new Error(invalidResponse)
  })
  signal.throwIfAborted()
  if (!Array.isArray(entries)) throw new Error(invalidResponse)
  return { entries: entries as unknown[], hasNext: /;\s*rel="next"/.test(response.headers.get('Link') || '') }
}

export async function checkWebRelease(
  owner: AbortSignal,
): Promise<{ version: string; url: string; newer: boolean }> {
  owner.throwIfAborted()
  const installed = versionParts(APP_VERSION)
  if (!installed) throw new Error('无法识别当前版本，请前往发布页查看。')

  const request = new AbortController()
  const cancel = () => request.abort(owner.reason)
  owner.addEventListener('abort', cancel, { once: true })
  const timeout = setTimeout(() => request.abort(), 10_000)
  try {
    let latest: Version | null = null
    for (let page = 1; ; page++) {
      const { entries, hasNext } = await readReleasePage(page, request.signal)
      for (const entry of entries) {
        const version = releaseVersion(entry)
        if (version && (!latest || compareVersions(version, latest) > 0)) latest = version
      }
      if (!hasNext) break
    }
    if (!latest) throw new Error('暂未找到 Web / NAS 的正式发布。')
    const version = latest.join('.')
    return {
      version,
      url: webReleasesURL + '/tag/v' + version,
      newer: compareVersions(latest, installed) > 0,
    }
  } catch (error) {
    owner.throwIfAborted()
    if (request.signal.aborted) throw new Error('检查更新超时，请稍后重试。')
    throw error
  } finally {
    clearTimeout(timeout)
    owner.removeEventListener('abort', cancel)
  }
}
