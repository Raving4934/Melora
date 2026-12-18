package catalog

import (
	"context"
	"encoding/json"
	"fmt"
	"html"
	"net/http"
	"net/url"
	"regexp"
	"strconv"
	"strings"
	"time"

	"melora/internal/netguard"
	"melora/internal/playlistsource"
)

var (
	errPlaylistLink            = fmt.Errorf("%w: 未找到支持的公开歌单链接，请检查分享内容", ErrInput)
	errPlaylistLinkAmbiguous   = fmt.Errorf("%w: 分享内容中只能包含一个歌单链接", ErrInput)
	errPlaylistLinkUnavailable = fmt.Errorf("%w: 无法读取分享链接，请确认原歌单公开可访问", ErrUnavailable)
	playlistShareURL           = regexp.MustCompile(`(?i)https?://[^\s\p{Z}<>"'“”‘’、，。；！？）》】]+`)
	playlistKugouEmbedded      = regexp.MustCompile(`(?:^|[>\s;])(?:var\s+|window\.)?(?:specialInfo|phpParam)\s*=\s*`)
)

// ResolvePlaylistSource 支持应用内歌单 ID、公开分享链接和包含链接的分享文字。
func ResolvePlaylistSource(ctx context.Context, text string) (id, canonicalURL string, err error) {
	return resolvePlaylistSource(ctx, text, netguard.FetchPublicWithURLPolicy)
}

type playlistLinkFetcher func(context.Context, string, func(*url.URL) (bool, error)) (netguard.PublicFetchResult, error)

func resolvePlaylistSource(ctx context.Context, text string, fetch playlistLinkFetcher) (string, string, error) {
	if len(text) > playlistsource.MaxLinkLength {
		return "", "", errPlaylistLink
	}
	text = strings.TrimSpace(text)
	if src := playlistsource.FromID(text); src.ID != "" {
		return src.ID, src.URL, nil
	}

	var raw string
	var src playlistsource.Source
	for _, candidate := range playlistShareURL.FindAllString(html.UnescapeString(text), -1) {
		candidate = trimPlaylistShareURL(candidate)
		parsed := playlistsource.Parse(candidate)
		if parsed.Platform == "" || candidate == raw || (parsed.ID != "" && parsed.ID == src.ID) {
			continue
		}
		if raw != "" {
			return "", "", errPlaylistLinkAmbiguous
		}
		raw, src = candidate, parsed
	}
	if raw == "" {
		return "", "", errPlaylistLink
	}
	if src.ID != "" {
		return src.ID, src.URL, nil
	}

	// 链接跳转只在当前平台的已知歌单路由间进行。拿到歌单 ID 就停止访问页面。
	u, _ := url.Parse(raw)
	u.Fragment, u.RawFragment = "", ""
	resp, err := fetch(ctx, u.String(), func(next *url.URL) (bool, error) {
		dest := playlistsource.Parse(next.String())
		if dest.Platform != src.Platform {
			return false, netguard.ErrPolicy
		}
		return dest.ID == "", nil
	})
	if err != nil {
		if ctx.Err() != nil {
			return "", "", ctx.Err()
		}
		return "", "", errPlaylistLinkUnavailable
	}
	if wait, limited := retryAfterDelay(resp.StatusCode, resp.Headers["retry-after"], time.Now()); limited {
		return "", "", &RateLimitError{RetryAfter: wait, Upstream: true}
	}
	target := playlistsource.Parse(resp.FinalURL)
	if target.Platform == src.Platform && resp.StatusCode >= http.StatusOK && resp.StatusCode < http.StatusBadRequest {
		if target.ID != "" {
			return target.ID, target.URL, nil
		}
		if src.Platform == "kg" && resp.StatusCode == http.StatusOK {
			if u, err := url.Parse(resp.FinalURL); err == nil && (strings.Contains(u.Path, "/special/single/") || strings.HasPrefix(u.Path, "/songlist/")) {
				if embedded := kugouEmbeddedPlaylistSource(string(resp.Body)); embedded.ID != "" {
					return embedded.ID, embedded.URL, nil
				}
			}
		}
	}
	return "", "", errPlaylistLinkUnavailable
}

func trimPlaylistShareURL(raw string) string {
	raw = strings.TrimRight(raw, ".,;:!?…")
	for _, pair := range []string{"()", "[]", "{}"} {
		for strings.HasSuffix(raw, pair[1:]) && strings.Count(raw, pair[1:]) > strings.Count(raw, pair[:1]) {
			raw = strings.TrimRight(strings.TrimSuffix(raw, pair[1:]), ".,;:!?…")
		}
	}
	return raw
}

func kugouEmbeddedPlaylistSource(body string) playlistsource.Source {
	info := kugouEmbeddedPlaylistInfo(body)
	if global := kgString(info, "global_collection_id"); global != "" {
		if playlistsource.ValidKugouGlobalID(global) {
			return playlistsource.KugouGlobal(global)
		}
		return playlistsource.Source{}
	}
	return playlistsource.FromID("kg:playlist_" + strconv.FormatInt(kgNumber(info, "id", "specialid"), 10))
}

func kugouEmbeddedPlaylistInfo(body string) kgObject {
	for _, match := range playlistKugouEmbedded.FindAllStringIndex(body, 8) {
		var info kgObject
		if json.NewDecoder(strings.NewReader(body[match[1]:])).Decode(&info) == nil && len(info) > 0 {
			return info
		}
	}
	return nil
}
