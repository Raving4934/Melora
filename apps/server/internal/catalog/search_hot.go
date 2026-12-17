package catalog

import (
	"context"
	"encoding/json"
	"net/http"
	"net/url"
	"slices"
	"strconv"
	"strings"
	"time"
	"unicode"
	"unicode/utf8"

	"golang.org/x/text/unicode/norm"
)

const hotSearchCardLimit = 6
const hotSearchSourceLimit = 10

type HotWord struct {
	Term   string `json:"term"`
	Source string `json:"source"`
}

type hotSearchAdapter interface {
	hotTerms(context.Context) ([]string, error)
}

func newHotSearchCache(now func() time.Time) *sharedCache[string, []string] {
	return newSharedCache[string](now, 5*time.Minute, len(PlatformOrder), 48<<10, func(terms []string) int {
		size := 0
		for _, term := range terms {
			size += len(term)
		}
		return size
	})
}

func (r *Registry) HotSearchFor(ctx context.Context, source string, enabled []string) ([]HotWord, error) {
	words := []HotWord{}
	if source == "" {
		source = "all"
	}
	ids, err := r.selected(source)
	if err != nil {
		return words, err
	}
	if enabled != nil {
		ids = slices.DeleteFunc(ids, func(id string) bool { return !slices.Contains(enabled, id) })
	}
	if len(ids) == 0 {
		return words, nil
	}
	type terms struct {
		source string
		list   []string
	}
	groups, err := fanoutSources(ctx, r, ids, len(ids), func(ctx context.Context, id string, adapter Adapter) (terms, error) {
		upstream, ok := adapter.(hotSearchAdapter)
		if !ok {
			return terms{}, ErrUnsupported
		}
		list, err := r.hotSearch.load(ctx, id, func(ctx context.Context) ([]string, error) {
			ctx, cancel := context.WithTimeout(ctx, 3*time.Second)
			defer cancel()
			raw, err := upstream.hotTerms(ctx)
			if err != nil {
				return nil, err
			}
			return validateHotTerms(raw)
		})
		return terms{source: id, list: list}, err
	}, nil)
	seen := map[string]bool{}
	for position := 0; position < hotSearchSourceLimit; position++ {
		for _, group := range groups {
			if position >= len(group.list) {
				continue
			}
			term := group.list[position]
			key := hotTermKey(term)
			if key == "" || seen[key] {
				continue
			}
			seen[key] = true
			words = append(words, HotWord{Term: term, Source: group.source})
			if len(words) == hotSearchCardLimit {
				return words, err
			}
		}
	}
	return words, err
}

func validateHotTerms(raw []string) ([]string, error) {
	terms := make([]string, 0, min(hotSearchSourceLimit, len(raw)))
	for _, term := range raw {
		term = strings.TrimSpace(term)
		if term == "" || utf8.RuneCountInString(term) > 200 || strings.IndexFunc(term, unicode.IsControl) >= 0 {
			continue
		}
		terms = append(terms, term)
		if len(terms) == hotSearchSourceLimit {
			break
		}
	}
	if len(terms) == 0 {
		return nil, ErrUnavailable
	}
	return terms, nil
}

func hotTermKey(term string) string {
	return strings.Map(func(c rune) rune {
		if unicode.IsSpace(c) || unicode.IsPunct(c) {
			return -1
		}
		return unicode.ToLower(c)
	}, norm.NFKC.String(term))
}

func hotSearchJSON(ctx context.Context, client HTTPDoer, endpoint string, headers http.Header, payload any) error {
	// 热词验证成功后才进入 Registry 缓存，拒绝和空结果可以随下次请求恢复。
	headers.Set("Cache-Control", "no-store")
	raw, err := catalogRequest(ctx, client, http.MethodGet, endpoint, headers, nil)
	if err != nil {
		return err
	}
	if json.Unmarshal(raw, payload) != nil {
		return ErrUnavailable
	}
	return nil
}

func (c *WY) hotTerms(ctx context.Context) ([]string, error) {
	var body struct {
		Code   int
		Result struct{ Hots []struct{ First string } }
	}
	headers := http.Header{"Accept": {"application/json"}, "Referer": {"https://music.163.com/"}}
	err := hotSearchJSON(ctx, c.http, "https://music.163.com/api/search/hot?type=1111", headers, &body)
	if err != nil {
		return nil, err
	}
	if body.Code != 200 {
		return nil, ErrUnavailable
	}
	terms := make([]string, 0, len(body.Result.Hots))
	for _, row := range body.Result.Hots {
		terms = append(terms, row.First)
	}
	return terms, nil
}

func (q *TX) hotTerms(ctx context.Context) ([]string, error) {
	const request = `{"comm":{"ct":"19","cv":"1803","guid":"0","patch":"118","tmeAppID":"qqmusic","uin":"0","wid":"0"},"hotkey":{"method":"GetHotkeyForQQMusicPC","module":"tencent_musicsoso_hotkey.HotkeyService","param":{"search_id":"","uin":0}}}`
	endpoint := txRPCURL + "?" + url.Values{"data": {request}}.Encode()
	headers := http.Header{"Accept": {"application/json"}, "Referer": {"https://y.qq.com/portal/player.html"}}
	var body struct {
		Code   *int
		Hotkey struct {
			Code *int
			Data struct {
				Keys []struct{ Query string } `json:"vec_hotkey"`
			}
		}
	}
	if err := hotSearchJSON(ctx, q.client, endpoint, headers, &body); err != nil {
		return nil, err
	}
	if body.Code == nil || *body.Code != 0 || body.Hotkey.Code == nil || *body.Hotkey.Code != 0 {
		return nil, ErrUnavailable
	}
	terms := make([]string, 0, len(body.Hotkey.Data.Keys))
	for _, row := range body.Hotkey.Data.Keys {
		terms = append(terms, row.Query)
	}
	return terms, nil
}

func (k *KW) hotTerms(ctx context.Context) ([]string, error) {
	const endpoint = "https://hotword.kuwo.cn/hotword.s?prod=kwplayer_ar_9.3.0.1&corp=kuwo&newver=2&vipver=9.3.0.1&source=kwplayer_ar_9.3.0.1_40.apk&p2p=1&notrace=0&uid=0&plat=kwplayer_ar&rformat=json&encoding=utf8&tabid=1"
	headers := http.Header{"Accept": {"application/json"}, "User-Agent": {"Dalvik/2.1.0 (Linux; U; Android 9;)"}}
	var body struct {
		Status   string
		TagValue []struct{ Key string }
	}
	if err := hotSearchJSON(ctx, k.http, endpoint, headers, &body); err != nil {
		return nil, err
	}
	if body.Status != "ok" {
		return nil, ErrUnavailable
	}
	terms := make([]string, 0, len(body.TagValue))
	for _, row := range body.TagValue {
		terms = append(terms, row.Key)
	}
	return terms, nil
}

func (k *KG) hotTerms(ctx context.Context) ([]string, error) {
	const endpoint = "https://gateway.kugou.com/api/v3/search/hot_tab?signature=ee44edb9d7155821412d220bcaf509dd&appid=1005&clientver=10026&plat=0"
	headers := http.Header{
		"Accept":     {"application/json"},
		"Dfid":       {"0"},
		"Mid":        {"0"},
		"Clienttime": {strconv.FormatInt(time.Now().Unix(), 10)},
		"X-Router":   {"msearch.kugou.com"},
		"Kg-Rc":      {"1"},
		"User-Agent": {"Android9-AndroidPhone-10020-130-0-searchrecommendprotocol-wifi"},
	}
	var body struct {
		ErrCode *int
		Data    struct {
			List []struct {
				Keywords []struct{ Keyword string }
			}
		}
	}
	if err := hotSearchJSON(ctx, k.http, endpoint, headers, &body); err != nil {
		return nil, err
	}
	if body.ErrCode == nil || *body.ErrCode != 0 || len(body.Data.List) == 0 {
		return nil, ErrUnavailable
	}
	terms := make([]string, 0, len(body.Data.List[0].Keywords))
	for _, row := range body.Data.List[0].Keywords {
		terms = append(terms, row.Keyword)
	}
	return terms, nil
}

func (m *MG) hotTerms(ctx context.Context) ([]string, error) {
	var body struct {
		Code string
		Data struct {
			Hotwords []struct {
				HotwordList []struct{ ResourceType, Word, URL string }
			}
		}
	}
	headers := http.Header{"Accept": {"application/json"}}
	err := hotSearchJSON(ctx, m.http, "https://jadeite.migu.cn/music_search/v3/search/hotword", headers, &body)
	if err != nil {
		return nil, err
	}
	if body.Code != "000000" || len(body.Data.Hotwords) == 0 {
		return nil, ErrUnavailable
	}
	terms := make([]string, 0, len(body.Data.Hotwords[0].HotwordList))
	for _, row := range body.Data.Hotwords[0].HotwordList {
		if row.ResourceType == "song" && (row.URL == "" || strings.HasPrefix(row.URL, "mgmusic://")) {
			terms = append(terms, row.Word)
		}
	}
	return terms, nil
}
