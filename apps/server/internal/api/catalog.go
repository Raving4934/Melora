package api

import (
	"context"
	"errors"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"time"
	"unicode/utf8"

	"melora/internal/catalog"
	"melora/internal/lxsource"
	"melora/internal/model"
	"melora/internal/provider"
)

func (s *Server) providers(w http.ResponseWriter, r *http.Request) {
	if s.live != nil {
		settings, err := s.store.Settings(r.Context())
		if err != nil {
			s.dbError(w, err)
			return
		}
		writeJSON(w, 200, s.live.Infos(true, settings.AutoSwitchSource))
		return
	}
	enabled, ok := s.enabled(w, r)
	if !ok {
		return
	}
	writeJSON(w, 200, []provider.Info{s.demo.Info(enabled, true)})
}
func (s *Server) updateProvider(w http.ResponseWriter, r *http.Request) {
	if s.live != nil {
		fail(w, 405, "managed_by_lx_source", "请通过LX音源管理选择解析源")
		return
	}
	if r.PathValue("id") != "demo" {
		missing(w)
		return
	}
	var body struct {
		Enabled *bool `json:"enabled"`
	}
	if !decode(w, r, &body) {
		return
	}
	if body.Enabled == nil {
		fail(w, 400, "invalid_provider", "enabled 为必填布尔值")
		return
	}
	if err := s.store.SetProviderEnabled(r.Context(), *body.Enabled); err != nil {
		s.dbError(w, err)
		return
	}
	writeJSON(w, 200, s.demo.Info(*body.Enabled, true))
}
func (s *Server) providerHealth(w http.ResponseWriter, r *http.Request) {
	if s.live != nil {
		platform := r.PathValue("id")
		adapter, err := s.live.Catalog.Adapter(platform)
		if err != nil {
			missing(w)
			return
		}
		_, err = adapter.Charts(r.Context())
		if err != nil {
			s.liveError(w, err)
			return
		}
		writeJSON(w, 200, map[string]string{"status": "ok", "message": "平台目录可访问；播放由当前LX源提供"})
		return
	}
	if r.PathValue("id") != "demo" {
		missing(w)
		return
	}
	if !s.activeProvider(w, r) {
		return
	}
	writeJSON(w, 200, map[string]string{"status": "ok", "message": "演示目录已加载（2 首公有领域录音）；此检查不探测远端音频 CDN。"})
}
func (s *Server) charts(w http.ResponseWriter, r *http.Request) {
	if s.live != nil {
		s.liveCharts(w, r)
		return
	}
	if !s.source(w, r) {
		return
	}
	enabled, ok := s.enabled(w, r)
	if !ok {
		return
	}
	charts := []model.Collection{}
	if enabled {
		charts = s.demo.Charts()
	}
	writeJSON(w, 200, charts)
}
func (s *Server) chartTracks(w http.ResponseWriter, r *http.Request) {
	if s.live != nil {
		s.liveChartTracks(w, r)
		return
	}
	p, exists := s.demo.Chart(r.PathValue("id"))
	if !exists {
		missing(w)
		return
	}
	if !s.activeProvider(w, r) {
		return
	}
	writeJSON(w, 200, p.Tracks)
}
func (s *Server) daily(w http.ResponseWriter, r *http.Request) {
	if s.live != nil {
		s.liveDaily(w, r)
		return
	}
	enabled, ok := s.enabled(w, r)
	if !ok {
		return
	}
	result := provider.Recommendations{Tracks: []model.Track{}, Playlists: []model.Collection{}}
	if enabled {
		result = s.demo.Daily()
	}
	writeJSON(w, 200, discoveryFeed{
		Tracks: result.Tracks, NewTracks: result.Tracks, Playlists: result.Playlists, Reason: "公开音乐推荐",
	})
}
func (s *Server) playlists(w http.ResponseWriter, r *http.Request) {
	if s.live != nil {
		s.livePlaylists(w, r)
		return
	}
	if !s.source(w, r) {
		return
	}
	enabled, ok := s.enabled(w, r)
	if !ok {
		return
	}
	playlists := []model.Collection{}
	if enabled {
		playlists = s.demo.Playlists(r.URL.Query().Get("category"))
	}
	writeJSON(w, 200, playlists)
}
func (s *Server) playlist(w http.ResponseWriter, r *http.Request) {
	if s.live != nil {
		s.liveCollection(w, r, s.live.Catalog.Playlist)
		return
	}
	p, exists := s.demo.Playlist(r.PathValue("id"))
	if !exists {
		missing(w)
		return
	}
	if !s.activeProvider(w, r) {
		return
	}
	writeJSON(w, 200, p)
}
func (s *Server) search(w http.ResponseWriter, r *http.Request) {
	if s.live != nil {
		s.liveSearch(w, r)
		return
	}
	if !s.source(w, r) {
		return
	}
	query := strings.TrimSpace(r.URL.Query().Get("q"))
	if !utf8.ValidString(query) || utf8.RuneCountInString(query) > 200 {
		fail(w, 400, "invalid_query", "搜索词最长 200 个字符，必须是有效 UTF-8")
		return
	}
	kind := r.URL.Query().Get("type")
	if kind == "" {
		kind = "track"
	}
	if kind != "track" && kind != "playlist" && kind != "artist" && kind != "album" {
		fail(w, 400, "invalid_search_type", "type 必须为 track、playlist、artist 或 album")
		return
	}
	enabled, ok := s.enabled(w, r)
	if !ok {
		return
	}
	result := provider.EmptySearch()
	if enabled {
		result = s.demo.Search(query, kind)
	}
	writeJSON(w, 200, result)
}
func (s *Server) knownTrack(w http.ResponseWriter, id string, contexts ...context.Context) (model.Track, bool) {
	if s.live != nil {
		ctx := context.Background()
		if len(contexts) > 0 {
			ctx = contexts[0]
		}
		track, err := s.live.Track(ctx, id)
		if err != nil {
			s.liveError(w, err)
			return model.Track{}, false
		}
		return track, true
	}
	track, exists := s.demo.Track(id)
	if !exists {
		missing(w)
		return model.Track{}, false
	}
	return track, true
}
func (s *Server) track(w http.ResponseWriter, r *http.Request) {
	track, ok := s.knownTrack(w, r.PathValue("id"), r.Context())
	if ok {
		writeJSON(w, 200, track)
	}
}
func (s *Server) playInfo(w http.ResponseWriter, r *http.Request) {
	started := time.Now()
	// 只在此 handler 提供诊断；目录失败之前不能虚构设置值或解析尝试。
	if s.live != nil {
		w.Header().Set("X-Melora-Resolve-Stage", "catalog")
		w.Header().Set("X-Melora-Resolve-Attempts", "0")
		w.Header().Del("X-Melora-Auto-Switch")
	}
	query := r.URL.Query()
	tierBudget, valid := playbackTierBudget(query["tierMs"])
	if !valid {
		fail(w, 400, "invalid_resolve_options", "音质尝试时间必须为 1 到 14000 毫秒")
		return
	}
	var tierDeadline time.Time
	if tierBudget > 0 {
		tierDeadline = started.Add(tierBudget)
	}
	var settings model.Settings
	var err error
	if s.live != nil {
		// 播放必须先经过本地 LX 源门禁；没有源时不能先请求目录详情。
		settings, err = s.store.Settings(r.Context())
		if err != nil {
			s.dbError(w, err)
			return
		}
		if err = s.live.RequireSourceForTrack(r.PathValue("id"), settings.AutoSwitchSource, true); err != nil {
			if errors.Is(err, lxsource.ErrNoActive) || errors.Is(err, lxsource.ErrUnsupported) {
				w.Header().Set("X-Melora-Resolve-Stage", "resolve")
				w.Header().Set("X-Melora-Auto-Switch", strconv.FormatBool(settings.AutoSwitchSource))
			}
			s.liveError(w, err)
			return
		}
	}
	track, ok := s.knownTrack(w, r.PathValue("id"), r.Context())
	if !ok || !s.activeProvider(w, r) {
		return
	}
	quality := query.Get("quality")
	if s.live == nil {
		settings, err = s.store.Settings(r.Context())
		if err != nil {
			s.dbError(w, err)
			return
		}
	}
	if quality == "" {
		quality = settings.DefaultQuality
	}
	if s.live != nil {
		w.Header().Set("X-Melora-Auto-Switch", strconv.FormatBool(settings.AutoSwitchSource))
		w.Header().Set("X-Melora-Resolve-Stage", "resolve")
		excluded := []string{}
		if value := query.Get("excludeSources"); value != "" {
			if len(value) > 1024 {
				fail(w, 400, "invalid_resolve_options", "已尝试音源列表过长")
				return
			}
			excluded = strings.Split(value, ",")
		}
		opts := provider.ResolveOptions{
			AutoSwitch: settings.AutoSwitchSource, ExcludeSources: excluded, PageScheme: s.playbackPageScheme(r),
		}
		configurePlaybackTier(&opts, track, quality, query.Get("afterMaster") == "1", tierDeadline)
		info, err := s.live.PlayInfoWithOptions(r.Context(), track, quality, opts)
		// 记录实际尝试过的去重音源数，不是同一脚本跨平台的总调用次数。
		w.Header().Set("X-Melora-Resolve-Attempts", strconv.Itoa(len(info.AttemptedSources)))
		if len(info.AttemptedSources) == 0 && (errors.Is(err, catalog.ErrUnavailable) || errors.Is(err, catalog.ErrNotFound) || errors.Is(err, catalog.ErrInput) || errors.Is(err, catalog.ErrUnsupported)) {
			w.Header().Set("X-Melora-Resolve-Stage", "catalog")
		}
		if err != nil {
			s.liveError(w, err)
			return
		}
		// 临时音频引用与请求使用同一成员键，音源仍然只接收裸 RID。
		if key := model.TrackKey(track); key == r.PathValue("id") && info.TrackID == track.ID {
			info.TrackID = key
		}
		response := s.audioRefs.playbackResponse(info)
		if query.Get("stream") == "1" {
			response.StreamID = s.playbackStreams.issue(info)
		}
		writeJSON(w, 200, response)
		return
	}
	info, err := s.demo.PlayInfo(track.ID, quality)
	if err != nil {
		fail(w, 400, "unsupported_quality", "演示音源仅提供 standard（原始 Ogg Vorbis），不提供无损转码")
		return
	}
	writeJSON(w, 200, info)
}

func playbackTierBudget(values []string) (time.Duration, bool) {
	if len(values) == 0 {
		return 0, true
	}
	if len(values) != 1 || strings.ContainsFunc(values[0], func(r rune) bool { return r < '0' || r > '9' }) {
		return 0, false
	}
	ms, err := strconv.Atoi(values[0])
	if err != nil || ms < 1 || ms > 14000 {
		return 0, false
	}
	return time.Duration(ms) * time.Millisecond, true
}

func configurePlaybackTier(opts *provider.ResolveOptions, track model.Track, quality string, afterMaster bool, deadline time.Time) {
	if track.BookAlbumID != "" {
		return
	}
	opts.AfterMaster = afterMaster && quality == "flac24bit"
	if deadline.IsZero() {
		return
	}
	switch quality {
	case "master", "flac24bit", "flac", "wav", "ape", "320k":
		opts.TierBudget = max(time.Millisecond, time.Until(deadline))
		opts.ProbeAudio = probeAudio
	}
}

func (s *Server) lyrics(w http.ResponseWriter, r *http.Request) {
	track, ok := s.knownTrack(w, r.PathValue("id"), r.Context())
	if !ok {
		return
	}
	if !s.activeProvider(w, r) {
		return
	}
	matchWords := r.URL.Query().Get("match") == "words"
	if s.live != nil {
		var lines catalog.Lyrics
		var err error
		if matchWords {
			lines, err = s.live.Catalog.MatchWordLyrics(r.Context(), track)
		} else {
			lines, err = s.live.Catalog.LyricsWithFallback(r.Context(), track)
		}
		if err != nil {
			s.liveError(w, err)
			return
		}
		writeJSON(w, 200, lines)
		return
	}
	if matchWords {
		writeJSON(w, 200, catalog.Lyrics{Lines: []catalog.LyricLine{}})
		return
	}
	writeJSON(w, 200, s.demo.Lyrics())
}

// 页面协议提示只限制响应中的媒体地址，不用于鉴权或发起代理请求。
// TLS 和可信代理确认的 HTTPS 优先。网关缺少页面提示时按 HTTPS 处理。
func (s *Server) playbackPageScheme(r *http.Request) string {
	if s.effectiveScheme(r) == "https" {
		return "https"
	}
	if len(r.Header.Values(clientOriginHeader)) == 1 {
		if origin, ok := s.csrfClientOrigin(r); ok {
			u, _ := url.Parse(origin)
			return u.Scheme
		}
	}
	if s.gatewayMode() {
		return "https"
	}
	return "http"
}
