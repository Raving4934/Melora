import { useState } from 'react'
import { AlignCenter, AlignLeft, Bold, Blend, Captions, Grip, Music2, RotateCcw } from 'lucide-react'
import { lyricFontOptions, resetLyricFont, setLyricFont, useLyricFontPreference } from '../lib/lyric-font'
import { usePreference, setPreference } from '../lib/preferences'
import { IconButton } from './UI'

export function LyricTools({ onSource, canLift }: { onSource: () => void; canLift: boolean }) {
  const [open, setOpen] = useState(false)
  const centered = usePreference('lyricsCentered')
  const bold = usePreference('lyricsBold')
  const blur = usePreference('lyricsBlur')
  const lift = usePreference('lyricsLift')
  const words = usePreference('wordLyrics')
  const { size, persisted } = useLyricFontPreference()
  const i = lyricFontOptions.findIndex((item) => item.value === size)
  return (
    <div role="group" aria-label="歌词工具" className="lyric-tools">
      <button
        type="button"
        className="lyrics-chip"
        aria-label={open ? '收起歌词设置' : '展开歌词设置'}
        aria-expanded={open}
        onClick={() => setOpen(!open)}
      >
        <span>词</span>
      </button>
      {open && (
        <div className="lyric-tool-strip">
          <IconButton
            label="逐字歌词"
            aria-pressed={words}
            onClick={() => setPreference('wordLyrics', !words)}
          >
            <Captions />
          </IconButton>
          <IconButton label="歌词来源" onClick={onSource}>
            <Music2 />
          </IconButton>
          <i />
          <IconButton label="重置字号" disabled={size === 'standard'} onClick={resetLyricFont}>
            <RotateCcw />
          </IconButton>
          <IconButton
            label="减小字号"
            disabled={i === 0}
            onClick={() => setLyricFont(lyricFontOptions[i - 1].value)}
          >
            <span className="lyric-font-mark">ᴛT</span>
          </IconButton>
          <IconButton
            label="增大字号"
            disabled={i === lyricFontOptions.length - 1}
            onClick={() => setLyricFont(lyricFontOptions[i + 1].value)}
          >
            <span className="lyric-font-mark large">ᴛT</span>
          </IconButton>
          <i />
          <IconButton
            label="居中对齐"
            aria-pressed={centered}
            onClick={() => setPreference('lyricsCentered', !centered)}
          >
            {centered ? <AlignCenter /> : <AlignLeft />}
          </IconButton>
          <IconButton label="加粗歌词" aria-pressed={bold} onClick={() => setPreference('lyricsBold', !bold)}>
            <Bold />
          </IconButton>
          <i />
          <IconButton
            label="虚化非当前歌词"
            aria-pressed={blur}
            onClick={() => setPreference('lyricsBlur', !blur)}
          >
            <Grip />
          </IconButton>
          <IconButton
            label="逐字微浮起"
            disabled={!canLift}
            aria-pressed={canLift && lift}
            aria-description={canLift ? undefined : '需要原始逐字时间'}
            data-tooltip={canLift ? '逐字微浮起' : '需要原始逐字时间'}
            onClick={() => setPreference('lyricsLift', !lift)}
          >
            <Blend />
          </IconButton>
          <span className="sr-only" role="status">
            {lyricFontOptions[i].label}
            {!persisted && '，仅本次有效'}
          </span>
        </div>
      )}
    </div>
  )
}
