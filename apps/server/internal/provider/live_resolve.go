package provider

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"net/url"
	"path"
	"slices"
	"strings"
	"sync"
	"time"
	"unicode"

	"melora/internal/catalog"
	"melora/internal/lxruntime"
	"melora/internal/lxsource"
	"melora/internal/model"
	"melora/internal/netguard"
)

// ResolveOptions 只影响本次解析。PageScheme 必须由 API 从可信请求上下文派生，
// 不得直接接受查询参数；下载协议由独立 ValidateDownloadURL 公网策略约束。
type ResolveOptions struct {
	AutoSwitch     bool
	ExcludeSources []string
	PageScheme     string
	TierBudget     time.Duration
	ProbeAudio     func(context.Context, string) *model.AudioSpec
	AfterMaster    bool
}

var (
	ErrResolveOptions = errors.New("解析选项无效")
	ErrNoCandidate    = errors.New("没有可尝试的已导入音源，请检查音源或重新尝试")
	ErrMixedContent   = errors.New("该音源返回 HTTP 地址，未能确认可用HTTPS直连地址，请重试或切换音源")
	ErrHTTPMedia      = errors.New("当前媒体安全策略不支持 HTTP 地址，请切换音源")
	ErrMediaHeaders   = errors.New("该音源返回的媒体需要额外请求头，当前直连方式不支持，请切换音源")
)

const resolveAttemptLimit = 3
const resolveBudget = 14 * time.Second
const resolveAttemptBudget = 5 * time.Second
const chapterMetadataBudget = 2 * time.Second

// LX 源可能先获取解析地址再 HEAD 探测；实测完整链路 5.6–6.3s。
// 只给首轮 8s，后续仍 5s，所有步骤受本档预算和 14s 总时限约束。
const resolvePreferredBudget = 8 * time.Second

// ResolveError 的公开错误不包含脚本、响应、地址或凭据；API 可取 Attempts 显示失败源。
type ResolveError struct {
	Attempts []string
	cause    error
}

func (e *ResolveError) Error() string { return e.cause.Error() }
func (e *ResolveError) Unwrap() error { return e.cause }

func resolveFailure(attempts []string, cause error) error {
	// 不把任意实现的错误文本透传给 API。仅保留固定、安全错误类型。
	kinds := []error{context.Canceled, context.DeadlineExceeded, ErrQuality, ErrMediaURL, ErrMediaResult, ErrMixedContent, ErrHTTPMedia, ErrMediaHeaders, ErrNoCandidate, ErrResolveOptions,
		lxsource.ErrNoActive, lxsource.ErrMissing, lxsource.ErrUnsupported, lxsource.ErrStorage,
		catalog.ErrInput, catalog.ErrNotFound, catalog.ErrUnavailable, catalog.ErrUnsupported,
		lxruntime.ErrScript, lxruntime.ErrTimeout, lxruntime.ErrResource, lxruntime.ErrLimit, lxruntime.ErrProtocol, lxruntime.ErrUnsupported, lxruntime.ErrNetwork}
	kind := error(lxruntime.ErrScript)
	for _, candidate := range kinds {
		if errors.Is(cause, candidate) {
			kind = candidate
			break
		}
	}
	return &ResolveError{Attempts: append([]string(nil), attempts...), cause: kind}
}

func sourceQualities(source lxsource.Source, platform string) []string {
	capability, ok := source.Platforms[platform]
	if !ok || source.Status != "ready" {
		return []string{}
	}
	musicURL := false
	for _, action := range capability.Actions {
		if action == "musicUrl" {
			musicURL = true
			break
		}
	}
	if !musicURL {
		return []string{}
	}
	out := []string{}
	seen := map[string]bool{}
	for _, q := range capability.Qualitys {
		if q == "" || len(q) > 32 {
			continue
		}
		valid := true
		for _, c := range q {
			if !((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_' || c == '-') {
				valid = false
				break
			}
		}
		if valid && !seen[q] {
			out = append(out, q)
			seen[q] = true
		}
	}
	return out
}

var highResolutionQualityAliases = map[string]struct{}{
	"flac24bit": {},
	"hires":     {},
	"flac32bit": {},
	"master":    {},
}

func isHighResolutionQuality(quality string) bool {
	_, ok := highResolutionQualityAliases[quality]
	return ok
}

// selectSourceQuality returns the quality name understood by the candidate
// source. The four high-resolution names are aliases for selection purposes,
// but the exact descriptor name wins and is always returned to the script.
// Lossless FLAC and lossy qualities are intentionally not aliases here: a
// requested high-resolution download must never silently become flac/320k.
func selectSourceQuality(qualities []string, requested string) (string, bool) {
	for _, q := range qualities {
		if q == requested {
			return q, true
		}
	}
	if !isHighResolutionQuality(requested) {
		return "", false
	}
	for _, q := range qualities {
		if isHighResolutionQuality(q) {
			return q, true
		}
	}
	return "", false
}

func containsQuality(qualities []string, quality string) bool {
	_, ok := selectSourceQuality(qualities, quality)
	return ok
}

type resolveCandidate struct {
	source  lxsource.Source
	quality string
}

func defaultSourceQuality(qualities []string) string {
	if quality, ok := selectSourceQuality(qualities, "128k"); ok {
		return quality
	}
	return qualities[0]
}
func sourceIDValid(id string) bool {
	if len(id) != 24 {
		return false
	}
	for _, c := range id {
		if !((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f')) {
			return false
		}
	}
	return true
}
func resolveCandidates(track model.Track, quality string, opts ResolveOptions, ordered []lxsource.Source) ([]resolveCandidate, string, error) {
	if opts.PageScheme != "" && opts.PageScheme != "http" && opts.PageScheme != "https" || len(opts.ExcludeSources) > 20 {
		return nil, "", ErrResolveOptions
	}
	excluded := map[string]bool{}
	for _, id := range opts.ExcludeSources {
		if !sourceIDValid(id) {
			return nil, "", ErrResolveOptions
		}
		excluded[id] = true
	}
	if len(ordered) == 0 {
		return nil, "", lxsource.ErrNoActive
	}
	defaultQualityRequested := quality == "" || quality == "standard"
	effectiveQuality := quality
	if defaultQualityRequested {
		for _, source := range ordered {
			qualities := sourceQualities(source, track.ProviderID)
			if len(qualities) == 0 {
				continue
			}
			effectiveQuality = defaultSourceQuality(qualities)
			break
		}
	}
	out := []resolveCandidate{}
	supportsPlatform := false
	for _, source := range ordered {
		if excluded[source.ID] {
			continue
		}
		qualities := sourceQualities(source, track.ProviderID)
		if len(qualities) == 0 {
			continue
		}
		supportsPlatform = true
		candidateQuality := effectiveQuality
		if defaultQualityRequested && candidateQuality == "" {
			candidateQuality = defaultSourceQuality(qualities)
			effectiveQuality = candidateQuality
		}
		actualQuality, ok := opts.candidateQuality(qualities, candidateQuality)
		if !ok {
			continue
		}
		out = append(out, resolveCandidate{source: source, quality: actualQuality})
	}
	if len(out) == 0 {
		if supportsPlatform {
			return nil, "", ErrQuality
		}
		ready := false
		for _, source := range ordered {
			if source.Status == "ready" {
				ready = true
				break
			}
		}
		if !ready {
			return nil, "", lxsource.ErrNoActive
		}
		if !opts.AutoSwitch && len(excluded) == 0 {
			return nil, "", lxsource.ErrUnsupported
		}
		return nil, "", ErrNoCandidate
	}
	return out, effectiveQuality, nil
}

type trustedMusicCache interface {
	CachedMusicInfo(string) (map[string]any, bool)
}
type trustedTrackCache interface {
	CachedTrack(string) (model.Track, bool)
}

func cloneMusicInfo(info map[string]any) (map[string]any, error) {
	encoded, err := json.Marshal(info)
	if err != nil || len(encoded) == 0 || len(encoded) > 128<<10 {
		return nil, lxruntime.ErrLimit
	}
	var copy map[string]any
	decoder := json.NewDecoder(bytes.NewReader(encoded))
	decoder.UseNumber()
	if decoder.Decode(&copy) != nil || len(copy) == 0 {
		return nil, catalog.ErrUnavailable
	}
	return copy, nil
}
func (l *Live) resolveMusicInfo(ctx context.Context, id string) (map[string]any, error) {
	if l.Catalog == nil {
		return nil, catalog.ErrUnavailable
	}
	info, err := l.Catalog.MusicInfo(ctx, id)
	if ctx.Err() != nil {
		return nil, ctx.Err()
	}
	if err != nil {
		// Registry 本身可缓存优先；这里只兼容主线显式可信缓存接口，绝不按标题搜索或用客户端字段补造。
		if cache, ok := any(l.Catalog).(trustedMusicCache); ok {
			if cached, found := cache.CachedMusicInfo(id); found {
				return cloneMusicInfo(cached)
			}
		}
		return nil, err
	}
	return cloneMusicInfo(info)
}
func validTrackIdentity(track model.Track) bool {
	source, local, ok := strings.Cut(track.ID, ":")
	if !ok || local == "" || len(track.ID) > 200 || source != track.ProviderID || catalog.PlatformNames[source] == "" || strings.ContainsAny(local, "/\\") {
		return false
	}
	for _, c := range track.ID {
		if unicode.IsControl(c) {
			return false
		}
	}
	return true
}

// ResolveWithOptions 用于服务端下载，使用独立公网 HTTP/HTTPS 校验，不受浏览器页面协议影响。
// 后续实际下载仍必须逐跳校验、固定 DNS；此处不连接或代理媒体。
func (l *Live) ResolveWithOptions(ctx context.Context, track model.Track, quality string, opts ResolveOptions) (model.PlayInfo, error) {
	if !opts.AutoSwitch {
		opts.ExcludeSources = nil
	}
	return l.resolveWithOptions(ctx, track, quality, opts, false)
}

// PlayInfoWithOptions 由 API 传入实际页面协议；缺省按 HTTPS 页面保守处理。
func (l *Live) PlayInfoWithOptions(ctx context.Context, track model.Track, quality string, opts ResolveOptions) (model.PlayInfo, error) {
	return l.resolveWithOptions(ctx, track, quality, opts, true)
}

// 同档先给首选脚本一个独占窗口。快速成功只调用一个脚本，明确失败立即继续。
const sourceHeadStart = 500 * time.Millisecond

type mediaAttempt struct {
	spec     *model.AudioSpec
	tier     string
	sourceID string
	result   sourceMediaResult
	err      error
}

func (l *Live) resolveMedia(ctx context.Context, actual model.Track, candidate resolveCandidate, info map[string]any, scheme string, playback bool) (sourceMediaResult, error) {
	raw, err := l.Sources.InvokeSource(ctx, candidate.source.ID, actual.ProviderID, "musicUrl", map[string]any{"type": candidate.quality, "musicInfo": info})
	if err != nil {
		return sourceMediaResult{}, err
	}
	result, err := parseSourceMediaResult(raw, candidate, actual, info)
	if err != nil {
		return sourceMediaResult{}, err
	}
	result.URL, err = l.prepareResolvedMedia(ctx, result.URL, scheme, playback)
	if err != nil {
		return sourceMediaResult{}, err
	}
	// 脚本返回另一首匹配曲目时，不能继承原曲的目录声明。
	if result.Track.ID != actual.ID || result.Track.ProviderID != actual.ProviderID {
		result.Track.CatalogQualities = nil
	}
	return result, ctx.Err()
}

func (l *Live) resolveWithOptions(ctx context.Context, track model.Track, quality string, opts ResolveOptions, playback bool) (model.PlayInfo, error) {
	out := model.PlayInfo{TrackID: track.ID, AttemptedSources: []string{}}
	if err := ctx.Err(); err != nil {
		return out, resolveFailure(nil, err)
	}
	if !validTrackIdentity(track) {
		return out, resolveFailure(nil, catalog.ErrNotFound)
	}
	if !playback || track.BookAlbumID != "" {
		opts.ProbeAudio, opts.TierBudget, opts.AfterMaster = nil, 0, false
	}
	ordered := l.orderedSources(opts.AutoSwitch)
	var candidates []resolveCandidate
	var plans []crossPlatformPlan
	var effective string
	var initialErr error
	for {
		candidates, effective, initialErr = resolveCandidates(track, quality, opts, ordered)
		if errors.Is(initialErr, ErrResolveOptions) || !opts.AutoSwitch && initialErr != nil {
			return out, resolveFailure(nil, initialErr)
		}
		if effective == "" {
			effective = quality
		}
		// 目前目录未提供可跨平台核验的有声书身份。章节仍可由其它脚本
		// 解析同平台 RID，但不能用音乐搜索挑选替代文件。
		if track.BookAlbumID == "" {
			plans, effective = l.crossPlans(track.ProviderID, effective, opts, ordered)
		}
		if initialErr == nil || len(plans) > 0 {
			break
		}
		if playback || len(opts.ExcludeSources) == 0 {
			return out, resolveFailure(nil, initialErr)
		}
		// 下载仍有本次重试预算。没有同档备用源时，再尝试刷新原链接。
		opts.ExcludeSources = nil
	}
	out.Quality = effective
	owner := ctx
	budget := resolveBudget
	if opts.TierBudget > 0 {
		budget = min(budget, opts.TierBudget)
	}
	ctx, cancel := context.WithTimeout(ctx, budget)
	defer cancel()
	last := initialErr
	if last == nil {
		last = ErrNoCandidate
	}

	race := playback && opts.AutoSwitch && track.BookAlbumID == "" && (len(candidates) > 1 || len(plans) > 0)
	// 验证高音质时最多尝试六个候选，同时在途不超过三个。没有可换平台时名额全部留给原平台。
	limit := resolveAttemptLimit
	var inspect func(string) *model.AudioSpec
	if opts.ProbeAudio != nil {
		inspect = sharedAudioProbe(ctx, opts.ProbeAudio)
		limit *= 2
	}
	results := make(chan mediaAttempt, limit)
	attempts, pending := 0, 0
	inFlight := map[string]int{}
	var best mediaAttempt
	finish := func(reply mediaAttempt) {
		result := reply.result
		if result.ReportedQuality {
			out.Quality = result.Quality
		}
		out.URL = result.URL
		out.MIMEType = mediaMIME(result.URL, out.Quality)
		out.Direct = true
		out.SourceID = reply.sourceID
		out.ResolvedSource = result.Platform
		out.ResourceID = result.ResourceID
		out.QualityReported = result.ReportedQuality
		out.AudioSpec = reply.spec
		out.VerifiedTier = reply.tier
		result.Track = enrichTrack(result.Track, qualitiesForSources(ordered, result.Track.ProviderID))
		out.ResolvedTrack = &result.Track
		for _, id := range out.AttemptedSources {
			if inFlight[id] > 0 && id != reply.sourceID {
				out.PendingSources = append(out.PendingSources, id)
			}
		}
	}
	accept := func(reply mediaAttempt) bool {
		pending--
		inFlight[reply.sourceID]--
		if reply.err != nil {
			last = reply.err
			return false
		}
		if ctx.Err() != nil {
			return false
		}
		if inspect != nil && tierRank(reply.tier) < tierRank(effective) {
			// 链接能用但低于目标，或探测暂不可用。保留最好的结果，继续等待同档脚本。
			if best.result.URL == "" || tierRank(reply.tier) > tierRank(best.tier) ||
				(reply.tier == best.tier && reply.spec != nil && best.spec != nil && reply.spec.BitrateKbps > best.spec.BitrateKbps) {
				best = reply
			}
			return false
		}
		finish(reply)
		return true
	}
	try := func(actual model.Track, candidate resolveCandidate, info map[string]any) bool {
		if attempts >= limit || ctx.Err() != nil {
			return false
		}
		for pending >= resolveAttemptLimit {
			select {
			case reply := <-results:
				if accept(reply) {
					return true
				}
			case <-ctx.Done():
				return false
			}
		}
		copy, err := cloneMusicInfo(info)
		if err != nil {
			last = err
			return false
		}
		attempts++
		pending++
		id := candidate.source.ID
		inFlight[id]++
		if !slices.Contains(out.AttemptedSources, id) {
			out.AttemptedSources = append(out.AttemptedSources, id)
		}
		attemptBudget := resolveAttemptBudget
		if attempts == 1 {
			attemptBudget = resolvePreferredBudget
		}
		invoke := func() mediaAttempt {
			attemptCtx, stop := context.WithTimeout(ctx, attemptBudget)
			defer stop()
			result, err := l.resolveMedia(attemptCtx, actual, candidate, copy, opts.PageScheme, playback)
			reply := mediaAttempt{sourceID: id, result: result, err: err}
			if err == nil && inspect != nil {
				reply.spec = inspect(result.URL)
				reply.tier = verifiedTier(effective, result, reply.spec)
			}
			return reply
		}
		if !race {
			return accept(invoke())
		}
		go func() { results <- invoke() }()
		select {
		case reply := <-results:
			return accept(reply)
		case <-time.After(sourceHeadStart):
			return false
		case <-ctx.Done():
			return false
		}
	}
	var originalInfo map[string]any
	var retryChapter resolveCandidate
	firstPass := min(len(candidates), limit)
	if len(plans) > 0 {
		// 先尝试原平台，给每个待核实的跨平台候选保留至少一次机会。
		reserved := 1
		if inspect != nil {
			reserved = len(plans)
		}
		firstPass = min(firstPass, limit-reserved)
	}
	if len(candidates) > 0 {
		metadataCtx := ctx
		stop := func() {}
		if opts.AutoSwitch {
			metadataCtx, stop = context.WithTimeout(ctx, 3*time.Second)
		}
		var err error
		originalInfo, err = l.resolveMusicInfo(metadataCtx, model.TrackKey(track))
		stop()
		if err != nil {
			last = err
		} else {
			checkedChapter := false
			for _, candidate := range candidates[:firstPass] {
				if try(track, candidate, originalInfo) {
					return out, nil
				}
				if ctx.Err() != nil {
					break
				}
				if !checkedChapter && track.BookAlbumID != "" && attempts < limit &&
					(errors.Is(last, lxruntime.ErrScript) || errors.Is(last, ErrMediaURL)) {
					checkedChapter = true
					detailCtx, stop := context.WithTimeout(ctx, chapterMetadataBudget)
					item, improved := l.Catalog.RefineChapter(detailCtx, track, originalInfo)
					stop()
					if improved {
						track, originalInfo = item.Track, item.MusicInfo
						retryChapter = candidate
					}
				}
			}
		}
	}

	if len(plans) > 0 && attempts < limit && ctx.Err() == nil {
		// 目录查询与仍在解析的原平台脚本重叠。即使搜索很慢，先到的有效地址也直接起播。
		type match struct {
			track model.Track
			info  map[string]any
			err   error
		}
		originalTrack := sync.OnceValues(func() (model.Track, bool) { return l.trustedMatchTrack(ctx, track.ID) })
		ready := make(chan match, len(plans))
		search := func(plan crossPlatformPlan) {
			go func() {
				original, ok := originalTrack()
				if !ok {
					ready <- match{}
					return
				}
				actual, ok := l.uniqueCrossMatch(ctx, original, plan.platform)
				if !ok {
					ready <- match{}
					return
				}
				metadataCtx, stop := context.WithTimeout(ctx, crossMetadataBudget)
				defer stop()
				info, err := l.resolveMusicInfo(metadataCtx, actual.ID)
				ready <- match{actual, info, err}
			}()
		}
		// 验证档位时最多同时查两个严格候选，慢平台不能挡住已就绪的同曲。
		if inspect != nil {
			for _, plan := range plans {
				search(plan)
			}
		}
	plansLoop:
		for i, plan := range plans {
			if attempts >= limit || ctx.Err() != nil {
				break
			}
			if inspect == nil {
				search(plan)
			}
			var found match
		waitMatch:
			for {
				select {
				case reply := <-results:
					if accept(reply) {
						return out, nil
					}
				case found = <-ready:
					break waitMatch
				case <-ctx.Done():
					break plansLoop
				}
			}
			if found.err != nil {
				last = found.err
				continue
			}
			if found.track.ID == "" {
				continue
			}
			crossCandidates, _, err := resolveCandidates(found.track, effective, opts, ordered)
			if err != nil {
				continue
			}
			free := limit - attempts
			if inspect != nil {
				free -= len(plans) - i - 1
			}
			for _, candidate := range crossCandidates[:min(free, len(crossCandidates))] {
				if try(found.track, candidate, found.info) {
					return out, nil
				}
				if attempts >= limit || ctx.Err() != nil {
					break
				}
			}
		}
	}
	// 没找到唯一同曲或目录失败时，用剩余预算尝试后续原平台脚本。
	if originalInfo != nil && attempts < limit && ctx.Err() == nil {
		for _, candidate := range candidates[firstPass:] {
			if try(track, candidate, originalInfo) {
				return out, nil
			}
			if attempts >= limit || ctx.Err() != nil {
				break
			}
		}
	}
	// 后续候选可直接使用补齐后的资料。有剩余尝试次数时，再重试原失败的脚本。
	if retryChapter.source.ID != "" && try(track, retryChapter, originalInfo) {
		return out, nil
	}
	for pending > 0 && ctx.Err() == nil {
		select {
		case reply := <-results:
			if accept(reply) {
				return out, nil
			}
		case <-ctx.Done():
		}
	}
	if owner.Err() != nil {
		last = owner.Err()
	} else if best.result.URL != "" {
		finish(best)
		return out, nil
	} else if ctx.Err() != nil {
		last = ctx.Err()
		if opts.TierBudget > 0 && attempts > 0 {
			last = ErrNoCandidate
		}
	}
	return out, resolveFailure(out.AttemptedSources, last)
}

func mediaMIME(raw, quality string) string {
	u, _ := url.Parse(raw)
	switch strings.ToLower(path.Ext(u.Path)) {
	case ".ogg", ".opus":
		return "audio/ogg"
	case ".flac":
		return "audio/flac"
	case ".m4a", ".mp4":
		return "audio/mp4"
	case ".wav":
		return "audio/wav"
	case ".aac":
		return "audio/aac"
	case ".ape":
		return "audio/ape"
	}
	if mime := basicLossyMIME(quality); mime != "" {
		return mime
	}
	switch quality {
	case "flac", "flac24bit", "hires", "flac32bit", "master":
		return "audio/flac"
	case "wav":
		return "audio/wav"
	case "ape":
		return "audio/ape"
	}
	return "audio/mpeg"
}

func validateResolvedMedia(ctx context.Context, raw, pageScheme string, playback bool) error {
	u, err := url.Parse(raw)
	if err != nil {
		return ErrMediaURL
	}
	if pageScheme == "" {
		pageScheme = "https"
	}
	if playback {
		if u.Scheme == "http" && pageScheme != "http" {
			return ErrMixedContent
		}
		err = netguard.ValidatePlaybackURL(ctx, raw, pageScheme)
	} else {
		err = netguard.ValidateDownloadURL(ctx, raw)
	}
	if err != nil {
		if ctx.Err() != nil {
			return ctx.Err()
		}
		return ErrMediaURL
	}
	return nil
}

func mediaValue(value any, depth int, chapter *model.Track) (string, map[string]any, error) {
	if depth > 6 {
		return "", nil, nil
	}
	switch v := value.(type) {
	case string:
		text := strings.TrimSpace(v)
		if len(text) > 256<<10 {
			return "", nil, nil
		}
		if len(text) <= 8192 {
			u, err := url.Parse(text)
			if err == nil && (u.Scheme == "https" || u.Scheme == "http") && u.Host != "" && u.Opaque == "" && u.User == nil && u.Fragment == "" {
				return text, nil, nil
			}
		}
		if len(text) > 0 && (text[0] == '{' || text[0] == '[' || text[0] == '"') {
			if child, err := decodeResultValue(json.RawMessage(text)); err == nil {
				return mediaValue(child, depth+1, chapter)
			}
		}
	case map[string]any:
		// 只接受与 URL 同一层的扩展信息。旧脚本的 data/result/JSON 字符串包装
		// 也必须校验实际的 type、曲目身份和所需请求头。
		if (depth == 0 || v["url"] != nil) && hasMediaResultExtension(v) {
			address, ok := v["url"].(string)
			if !ok || strings.TrimSpace(address) == "" {
				return "", nil, ErrMediaResult
			}
			if mediaResultHeaders(v) {
				return "", nil, ErrMediaHeaders
			}
			resolved, nested, err := mediaValue(address, depth+1, chapter)
			if nested != nil {
				return "", nil, ErrMediaResult
			}
			return resolved, v, err
		}
		for _, key := range []string{"url", "musicUrl", "playUrl", "play_url", "data", "result", "body"} {
			if child, ok := v[key]; ok {
				resolved, fields, err := mediaValue(child, depth+1, chapter)
				if err != nil {
					return "", nil, err
				}
				if resolved == "" {
					continue
				}
				if mediaResultHeaders(v) {
					return "", nil, ErrMediaHeaders
				}
				if chapter != nil && !matchesReturnedChapter(*chapter, v) {
					return "", nil, ErrMediaResult
				}
				return resolved, fields, nil
			}
		}
	case []any:
		// 多 URL 数组的音质/歌曲含义不明确，不随意取第一条冒充目标歌曲。
		if len(v) == 1 {
			return mediaValue(v[0], depth+1, chapter)
		}
	}
	return "", nil, nil
}
