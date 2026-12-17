import { useEffect, useState } from 'react'
import {
  ArrowUpCircle,
  ArrowUpRight,
  CheckCircle2,
  ChevronDown,
  ChevronRight,
  CircleHelp,
  Code2,
  MessageCircle,
  FileText,
  LoaderCircle,
  ShieldCheck,
  WifiOff,
} from 'lucide-react'
import { AboutLandscape } from './AboutLandscape'
import { BrandMark } from '../components/BrandMark'
import { Modal } from '../components/UI'
import { APP_VERSION } from '../lib/version'
import { checkWebRelease, webReleasesURL } from '../lib/web-release'
import './AboutSettings.css'

const repo = 'https://github.com/Raving4934/Melora'
type Topic = '检查更新' | keyof typeof documents
const links = [
  ['项目主页', 'GitHub · Raving4934 / Melora', Code2, repo],
  ['反馈问题', '报告故障或提出建议', MessageCircle, repo + '/issues'],
] as const
const policies = [
  ['用户协议', '许可范围与使用条件', FileText],
  ['免责声明', '第三方内容与使用责任', ShieldCheck],
] as const

const faq = [
  [
    '如何获取官方版本？',
    '请从乐屿的 GitHub 发布页获取安装包。Web/NAS 和安卓各自发布，检查更新只比较 Web/NAS 的正式版本。',
  ],
  [
    '为什么能搜到歌曲却无法播放？',
    '搜索结果来自平台目录。请在「自定义源」里检查音源是否正常，并确认它支持歌曲所在平台。开启自动换源后，播放失败时会尝试其他可用音源。',
  ],
  [
    '为什么播放音质和设置不同？',
    '播放时会先尝试首选音质。无损包含 FLAC、APE 和 WAV，当前音源无法提供时会尝试其他可用格式，再逐级降低音质。',
  ],
  [
    '如何更新已导入的音源？',
    '在线链接导入的音源可以检查更新。小屏点音源右侧的「更多操作」，选择「检查更新」。旧音源没有记录来源时，可用原链接重新导入。带查询参数的链接仅在当前页面保留。',
  ],
  [
    '如何与安卓同步？',
    '在「同步与备份」中配置与安卓相同的 WebDAV 服务器和子文件夹，测试连接后保存并开启「同步我的记录」。网页在前台时会合并收藏、歌单、最近播放和听书断点。网页删除不会同步到其他设备。',
  ],
  [
    '遇到问题如何反馈？',
    '请在项目的 GitHub Issues 中附上版本、浏览器和复现步骤。提交前请遮住账号、音源链接、密码等私人信息。',
  ],
]
const documents = {
  用户协议: {
    path: 'LICENSE',
    link: '查看完整许可证',
    sections: [
      [
        '使用范围',
        '乐屿采用源码可用与非商业许可证。你可以出于个人学习、技术研究或非商业自用的目的，查看、编译、运行和修改软件。',
      ],
      ['非商业使用', '请勿出售、出租、捆绑收费，或在软件及衍生版本中加入商业广告、付费解锁和会员订阅。'],
      [
        '音源与分发',
        '在线音源由用户自行导入。修改或分发版本时，不得捆绑未获授权的音源，也不得以侵犯版权或绕过数字版权保护为卖点。',
      ],
      [
        '署名与商标',
        '分发副本时应保留版权声明和许可文本。未经书面许可，不得使用乐屿的名称或标识为修改版背书。',
      ],
      ['协议原文', '以上为项目许可证 1.0 的中文摘要，完整条款以许可证英文原文为准。'],
    ],
  },
  免责声明: {
    path: 'DISCLAIMER.md',
    link: '查看完整声明',
    sections: [
      [
        '第三方内容',
        '乐屿提供播放和管理工具。歌曲、封面、歌词及听书信息可能来自第三方平台或你导入的脚本。工具本身不授予访问或分发这些内容的权利。',
      ],
      ['使用与授权', '请确认你有权访问、缓存、下载或分享相关内容，并遵守来源平台的条款与访问限制。'],
      [
        '数据与网络',
        'Web/NAS 服务可在部署设备上保存设置、曲库、脚本和下载文件。请只导入可信脚本，妥善保管账号及备份。使用 HTTP 时，传输内容可能被他人读取。',
      ],
      [
        '服务可用性',
        '软件按现状提供。第三方服务、网络或设备环境变化都可能影响检索和播放，项目不保证内容始终可用、准确或兼容。',
      ],
    ],
  },
} as const

function ExternalLink({ href, label }: { href: string; label: string }) {
  return (
    <a className="about-external" href={href} target="_blank" rel="noopener noreferrer">
      {label}
      <ArrowUpRight size={16} aria-hidden />
    </a>
  )
}

function ReleaseCheck() {
  const [attempt, setAttempt] = useState(0)
  const [result, setResult] = useState<Awaited<ReturnType<typeof checkWebRelease>>>()
  const [error, setError] = useState('')
  useEffect(() => {
    const request = new AbortController()
    // 开发模式挂载重放时先跳过已关闭的请求。
    queueMicrotask(() => {
      if (!request.signal.aborted)
        void checkWebRelease(request.signal).then(
          (release) => {
            if (!request.signal.aborted) setResult(release)
          },
          (reason) => {
            if (!request.signal.aborted)
              setError(reason instanceof Error ? reason.message : '未能获取发布信息，请稍后重试。')
          },
        )
    })
    return () => request.abort()
  }, [attempt])
  const Icon = error ? WifiOff : result ? (result.newer ? ArrowUpCircle : CheckCircle2) : LoaderCircle
  return (
    <div className="about-release">
      <div className="about-release-status" role="status">
        <Icon size={32} strokeWidth={1.8} aria-hidden className={error || result ? '' : 'spin'} />
        <strong>
          {error
            ? '暂时无法检查更新'
            : !result
              ? '正在检查更新…'
              : result.newer
                ? '发现新版本 v' + result.version
                : result.version === APP_VERSION
                  ? '当前已是最新版本'
                  : '当前版本高于正式版 v' + result.version}
        </strong>
        <p>{error || '当前版本 v' + APP_VERSION + ' · Web / NAS'}</p>
      </div>
      <div className="about-release-actions">
        <ExternalLink
          href={result?.url || webReleasesURL}
          label={result?.newer ? '查看新版发布说明' : '查看发布页'}
        />
        {error && (
          <button
            className="button primary"
            type="button"
            onClick={() => {
              setError('')
              setAttempt(attempt + 1)
            }}
          >
            重试
          </button>
        )}
      </div>
    </div>
  )
}

function AboutContent({ topic }: { topic: Topic }) {
  if (topic === '检查更新') return <ReleaseCheck />
  const document = documents[topic]
  return (
    <>
      {document.sections.map(([title, text]) => (
        <section key={title}>
          <h3>{title}</h3>
          <p>{text}</p>
        </section>
      ))}
      <ExternalLink href={repo + '/blob/main/' + document.path} label={document.link} />
    </>
  )
}

export function AboutSettings() {
  const [topic, setTopic] = useState<Topic | null>(null)
  return (
    <section id="about-settings" aria-label="关于乐屿" className="about-settings">
      <header className="about-identity">
        <AboutLandscape />
        <div className="about-brand">
          <BrandMark size={58} />
          <div>
            <h2>
              乐屿 <span>Melora</span>
            </h2>
            <p>Web / NAS · v{APP_VERSION}</p>
          </div>
        </div>
        <div className="about-actions">
          <button type="button" aria-haspopup="dialog" onClick={() => setTopic('检查更新')}>
            <ArrowUpCircle size={17} aria-hidden />
            检查更新
          </button>
          <ExternalLink label="版本记录" href={webReleasesURL} />
        </div>
      </header>
      <div className="about-panels">
        <section className="about-faq" aria-label="常见问题">
          <h3>
            <CircleHelp size={18} aria-hidden />
            常见问题
          </h3>
          {faq.map(([title, text]) => (
            <details key={title} name="about-faq">
              <summary>
                {title}
                <ChevronDown size={16} aria-hidden />
              </summary>
              <p>{text}</p>
            </details>
          ))}
        </section>
        <div className="about-resources">
          <section>
            <h3>项目与反馈</h3>
            {links.map(([label, detail, Icon, href]) => (
              <a
                className="about-row"
                key={label}
                aria-label={label}
                href={href}
                target="_blank"
                rel="noopener noreferrer"
              >
                <Icon size={20} aria-hidden />
                <span>
                  {label}
                  <small>{detail}</small>
                </span>
                <ArrowUpRight size={16} aria-hidden />
              </a>
            ))}
          </section>
          <section>
            <h3>协议与声明</h3>
            {policies.map(([label, detail, Icon]) => (
              <button
                key={label}
                type="button"
                className="about-row"
                aria-label={label}
                aria-haspopup="dialog"
                onClick={() => setTopic(label)}
              >
                <Icon size={20} aria-hidden />
                <span>
                  {label}
                  <small>{detail}</small>
                </span>
                <ChevronRight size={16} aria-hidden />
              </button>
            ))}
          </section>
        </div>
      </div>
      {topic && (
        <Modal title={topic} className="about-dialog" onClose={() => setTopic(null)}>
          <AboutContent topic={topic} />
        </Modal>
      )}
    </section>
  )
}
