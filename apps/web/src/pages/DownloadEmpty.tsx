import { Link } from 'react-router'
import { ArrowRight, Check, Download, RotateCcw } from 'lucide-react'

const states = {
  active: ['暂时没有进行中的任务', '点击歌曲旁的下载按钮，选择音质后即可开始。', Download],
  completed: ['暂无已完成任务', '下载完成后，可以在这里查看文件的保存位置。', Check],
  failed: ['暂无失败任务', '下载失败或已取消的任务会显示在这里。', RotateCcw],
} as const

export function DownloadEmpty({ tab }: { tab: keyof typeof states }) {
  const [title, description, Icon] = states[tab]
  return (
    <div className="download-empty">
      <div className="download-art" aria-hidden="true">
        <svg viewBox="0 0 192 130" fill="none">
          <defs>
            <linearGradient id="dl-disc" x1="0" x2=".7" y1="0" y2="1">
              <stop stopColor="#5c6886" />
              <stop offset=".46" stopColor="#293454" />
              <stop offset="1" stopColor="#19233c" />
            </linearGradient>
            <linearGradient id="dl-sky" x1="0" x2=".42" y1="0" y2="1">
              <stop stopColor="#bedaff" />
              <stop offset=".73" stopColor="#7eacff" />
              <stop offset="1" stopColor="#5583ee" />
            </linearGradient>
            <clipPath id="dl-sleeve">
              <rect x="36" y="24" width="82" height="82" rx="12" />
            </clipPath>
          </defs>
          <g transform="rotate(-9 96 65)">
            <circle cx="116" cy="65" r="40" fill="url(#dl-disc)" />
            <g stroke="white" strokeOpacity=".13" strokeWidth=".8">
              <circle cx="116" cy="65" r="36" />
              <circle cx="116" cy="65" r="32" />
              <circle cx="116" cy="65" r="28" />
              <circle cx="116" cy="65" r="24" />
              <circle cx="116" cy="65" r="20" />
            </g>
            <path d="M116 65l19-35a40 40 0 0 1 15 15z" fill="white" opacity=".1" />
            <circle cx="116" cy="65" r="15" fill="#81a7ff" />
            <circle cx="116" cy="65" r="5" fill="#243457" />
            <g clipPath="url(#dl-sleeve)">
              <rect x="36" y="24" width="82" height="82" fill="url(#dl-sky)" />
              <circle cx="93" cy="47" r="11" fill="#fff5dd" />
              <path
                fill="#e9f4ff"
                opacity=".85"
                d="M32 83 61 51Q63 49 66 52L81 69 94 58Q97 55 99 58L125 84V109H32Z"
              />
              <path fill="#6d99f4" d="M33 62 53 84 64 72Q68 68 72 71L88 82 119 55V108H32Z" />
              <path fill="#416fdf" d="M34 84 53 73Q57 70 61 73L76 85 85 79Q89 76 93 79L124 104V111H34Z" />
              <path fill="#2c55b4" d="M30 103Q69 101 120 73V108H34Z" />
            </g>
          </g>
          <g fill="#94b1f2">
            <path d="M26 33q0 7 7 7-7 0-7 7 0-7-7-7 7 0 7-7M156 12q0 8 8 8-8 0-8 8 0-8-8-8 8 0 8-8" />
            <circle cx="172" cy="60" r="2.5" />
            <circle cx="18" cy="81" r="2" />
          </g>
        </svg>
        <span>
          <Icon size={22} strokeWidth={2.2} />
        </span>
      </div>
      <h2>{title}</h2>
      <p>{description}</p>
      <Link to="/discover">
        浏览音乐
        <ArrowRight aria-hidden="true" size={15} />
      </Link>
    </div>
  )
}
