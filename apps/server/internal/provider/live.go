package provider

import (
	"context"
	"errors"
	"slices"
	"strings"
	"sync/atomic"

	"melora/internal/catalog"
	"melora/internal/lxsource"
	"melora/internal/model"
)

var ErrQuality = errors.New("当前音源不支持所选音质，请重新选择音质或切换音源")
var ErrMediaURL = errors.New("音源未返回有效的公网媒体地址")
var ErrMediaResult = errors.New("音源返回的媒体结果身份无效")

type Live struct {
	Catalog *catalog.Registry
	Sources *lxsource.Manager
	// 包内测试可替换；零值使用netguard严格HTTPS HEAD，不能由API/脚本配置。
	verifyPlaybackHTTPS func(context.Context, string) (string, error)
	// 零值即开启，兼容构造器与已有结构体字面量，并与 Settings 默认值一致。
	autoSwitchDisabled atomic.Bool
}

func NewLive(sources *lxsource.Manager, client *catalog.WY) *Live {
	return &Live{Sources: sources, Catalog: catalog.NewAllRegistry(client)}
}

// SetAutoSwitch 更新能力展示与旧便捷解析方法的默认行为；WithOptions 使用 API 的请求快照。
func (l *Live) SetAutoSwitch(enabled bool) { l.autoSwitchDisabled.Store(!enabled) }
func (l *Live) AutoSwitchEnabled() bool    { return !l.autoSwitchDisabled.Load() }
func (l *Live) Qualities(platform string) []string {
	return qualitiesForSources(l.orderedSources(l.AutoSwitchEnabled()), platform)
}

func (l *Live) orderedSources(autoSwitch bool) []lxsource.Source {
	if l.Sources == nil {
		return nil
	}
	return orderedSources(l.Sources.List(), autoSwitch)
}

func qualitiesForSources(ordered []lxsource.Source, platform string) []string {
	out := []string{}
	seen := map[string]bool{}
	for _, source := range ordered {
		for _, quality := range sourceQualities(source, platform) {
			if !seen[quality] {
				out = append(out, quality)
				seen[quality] = true
			}
		}
	}
	return out
}

// RequireSourceForTrack 只读取曲目 ID 与已导入源状态，不访问目录或媒体网络。
// 播放可以交给跨平台同曲解析；下载入队仍须验证原平台能力。
func (l *Live) RequireSourceForTrack(id string, autoSwitch, playback bool) error {
	platform, local, ok := strings.Cut(id, ":")
	if !ok || local == "" || catalog.PlatformNames[platform] == "" {
		return catalog.ErrNotFound
	}
	ordered := l.orderedSources(autoSwitch)
	ready := false
	for _, source := range ordered {
		if source.Status == "ready" {
			ready = true
		}
		if len(sourceQualities(source, platform)) > 0 {
			return nil
		}
	}
	if !ready {
		return lxsource.ErrNoActive
	}
	if autoSwitch {
		if playback {
			plans, _ := l.crossPlans(platform, "", ResolveOptions{AutoSwitch: true}, ordered)
			if len(plans) > 0 {
				return nil
			}
		}
		return ErrNoCandidate
	}
	return lxsource.ErrUnsupported
}

func (l *Live) Enrich(track model.Track) model.Track {
	qualities := []string{}
	if track.ProviderID != "demo" {
		qualities = l.Qualities(track.ProviderID)
	}
	return enrichTrack(track, qualities)
}

func enrichTrack(track model.Track, qualities []string) model.Track {
	track.CoverURL = catalog.NormalizeCoverURL(track.CoverURL)
	track.CatalogQualities = slices.Clone(track.CatalogQualities)
	track.Qualities = qualities
	track.CanDownload = len(qualities) > 0
	return track
}

func (l *Live) EnrichTracks(tracks []model.Track) []model.Track {
	out := make([]model.Track, len(tracks))
	var sources []lxsource.Source
	qualities := make(map[string][]string)
	for i, track := range tracks {
		if track.ProviderID == "local" {
			out[i] = track
			continue
		}
		if track.ProviderID == "demo" {
			out[i] = enrichTrack(track, []string{})
			continue
		}
		options, ok := qualities[track.ProviderID]
		if !ok {
			if len(qualities) == 0 {
				sources = l.orderedSources(l.AutoSwitchEnabled())
			}
			options = qualitiesForSources(sources, track.ProviderID)
			qualities[track.ProviderID] = options
		}
		out[i] = enrichTrack(track, slices.Clone(options))
	}
	return out
}
func (l *Live) EnrichCollection(p model.Collection) model.Collection {
	p.CoverURL = catalog.NormalizeCoverURL(p.CoverURL)
	if p.Tracks != nil {
		p.Tracks = l.EnrichTracks(p.Tracks)
	}
	return p
}
func (l *Live) Infos(downloads, autoSwitch bool) []Info {
	ordered := l.orderedSources(autoSwitch)
	// 没有原平台能力时，只要存在任一替代平台，即可交给解析器查找严格同曲。
	fallback, _ := l.crossPlans("", "", ResolveOptions{AutoSwitch: autoSwitch}, ordered)
	out := []Info{}
	for _, platform := range l.Catalog.IDs() {
		direct := len(qualitiesForSources(ordered, platform)) > 0
		out = append(out, Info{
			ID: platform, Name: catalog.PlatformNames[platform], Description: "平台真实音乐目录；播放地址由当前LX音源解析",
			Enabled: true, Status: "catalog",
			Capabilities: Capabilities{
				Search: true, Charts: true, Playlists: true, Recommendations: platform == "wy",
				Play: direct || len(fallback) > 0, Download: direct && downloads,
			},
		})
	}
	return out
}
func (l *Live) Track(ctx context.Context, id string) (model.Track, error) {
	if l.Catalog == nil {
		return model.Track{}, catalog.ErrUnavailable
	}
	t, e := l.Catalog.Track(ctx, id)
	if ctx.Err() != nil {
		return model.Track{}, ctx.Err()
	}
	if e != nil {
		if cache, ok := any(l.Catalog).(trustedTrackCache); ok {
			if cached, found := cache.CachedTrack(id); found && cached.ID == id {
				return l.Enrich(cached), nil
			}
		}
		return t, e
	}
	return l.Enrich(t), nil
}
func (l *Live) ValidateQuality(track model.Track, quality string) (string, error) {
	qualities := l.Qualities(track.ProviderID)
	if len(qualities) == 0 {
		if l.Sources == nil {
			return "", lxsource.ErrNoActive
		}
		if _, ok := l.Sources.Active(); !ok {
			return "", lxsource.ErrNoActive
		}
		return "", lxsource.ErrUnsupported
	}
	if quality == "" || quality == "standard" {
		return defaultSourceQuality(qualities), nil
	}
	if actual, ok := selectSourceQuality(qualities, quality); ok {
		return actual, nil
	}
	return "", ErrQuality
}

func (l *Live) PlayInfo(ctx context.Context, track model.Track, quality string) (model.PlayInfo, error) {
	return l.PlayInfoWithOptions(ctx, track, quality, ResolveOptions{AutoSwitch: l.AutoSwitchEnabled()})
}
