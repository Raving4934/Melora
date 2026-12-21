import { Check, Pause, SkipBack, SkipForward } from 'lucide-react'
import { useId, type ReactNode } from 'react'
import { SettingsChoice } from '../components/SettingsChoice'
import { QualityBadge } from '../components/QualityBadge'
import {
  coverStyles,
  playerThemes,
  setPreference,
  startupPages,
  usePreference,
  type Preferences,
} from '../lib/preferences'
import { notify } from '../stores/ui'

function change<K extends keyof Preferences>(key: K, next: Preferences[K]) {
  if (!setPreference(key, next)) notify('浏览器无法缓存设置，请检查本机存储权限。', 'error')
}

export function PreferenceSwitch({
  field,
  title,
  detail,
}: {
  field: 'showCovers' | 'autoPlay' | 'rememberProgress' | 'clearPlayed' | 'simulateWordLyrics'
  title: string
  detail?: string
}) {
  const checked = usePreference(field)
  const id = useId()
  return (
    <div className="settings-item local-preference">
      <div className="settings-item-control">
        <strong id={id}>{title}</strong>
        {detail && <p id={id + '-detail'}>{detail}</p>}
        <button
          type="button"
          className="switch"
          role="switch"
          aria-labelledby={id}
          aria-describedby={detail ? id + '-detail' : undefined}
          aria-checked={checked}
          onClick={() => change(field, !checked)}
        >
          <span />
        </button>
      </div>
    </div>
  )
}

const themes = { auto: '跟随系统', light: '浅色模式', dark: '深色模式' }
const badges = { compact: '短标', 'icon-label': '图标 + 文字', split: '双段规格' }

function Options<K extends 'theme' | 'playerTheme' | 'coverStyle' | 'badge'>({
  field,
  title,
  options,
  render,
}: {
  field: K
  title: string
  options: Record<Preferences[K], string>
  render: (value: Preferences[K]) => ReactNode
}) {
  const selected = usePreference(field)
  return (
    <fieldset className={'preference-choice choice-' + field}>
      <legend>{title}</legend>
      <div className="preference-options">
        {(Object.keys(options) as Preferences[K][]).map((value) => (
          <label key={value}>
            <input
              type="radio"
              name={field}
              checked={selected === value}
              onChange={() => change(field, value)}
            />
            <span className="preference-tile">
              {render(value)}
              <span>{options[value]}</span>
              <Check size={14} strokeWidth={3} aria-hidden />
            </span>
          </label>
        ))}
      </div>
    </fieldset>
  )
}

function ThemePreview({ mode, player = false }: { mode: Preferences['playerTheme']; player?: boolean }) {
  return (
    <span className="pref-screen" data-mode={mode} aria-hidden>
      {player ? (
        <>
          <i className="sample-album" />
          <span className="sample-player">
            <i />
            <span>
              <SkipBack />
              <Pause />
              <SkipForward />
            </span>
          </span>
        </>
      ) : (
        <>
          <span className="sample-rail">
            <b />
            <i />
            <i />
          </span>
          <span className="sample-songs">
            <b />
            <i />
            <i />
            <i />
          </span>
        </>
      )}
    </span>
  )
}

export function BasicSettings() {
  const startup = usePreference('startup')
  return (
    <section id="basic-settings" className="basic-panes" aria-label="基本设置" tabIndex={-1}>
      <div className="settings-section basic-pane">
        <h2>用户界面</h2>
        <Options
          field="theme"
          title="主题模式"
          options={themes}
          render={(mode) => <ThemePreview mode={mode} />}
        />
        <PreferenceSwitch field="showCovers" title="显示单曲封面" />
        <Options
          field="badge"
          title="音质徽标样式"
          options={badges}
          render={(mode) => <QualityBadge mode={mode} quality={{ label: 'HR', detail: 'Hi-Res · 24-bit' }} />}
        />
        <div className="startup-setting">
          <strong>首页</strong>
          <SettingsChoice
            id="startup-page"
            label="首页"
            value={startup}
            options={Object.entries(startupPages).map(([value, label]) => ({ value, label }))}
            onChange={(next) => change('startup', next as Preferences['startup'])}
          />
        </div>
      </div>
      <div className="settings-section basic-pane">
        <h2>播放界面</h2>
        <Options
          field="playerTheme"
          title="页面主题"
          options={{ ...playerThemes, light: themes.light, dark: themes.dark }}
          render={(mode) => <ThemePreview mode={mode} player />}
        />
        <Options
          field="coverStyle"
          title="封面样式"
          options={coverStyles}
          render={(style) => (
            <span className="sample-record" data-style={style} aria-hidden>
              <i className="sample-album" />
            </span>
          )}
        />
      </div>
    </section>
  )
}
