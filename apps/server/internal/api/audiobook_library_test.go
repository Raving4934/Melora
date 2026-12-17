package api

import (
	"bytes"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"reflect"
	"strconv"
	"strings"
	"testing"

	"melora/internal/catalog"
)

const audiobookLibraryPath = "/api/v1/audiobooks/library"

func audiobookLibraryFixtureResponse(t *testing.T, data any) *http.Response {
	t.Helper()
	body, err := json.Marshal(map[string]any{"code": 200, "data": data})
	if err != nil {
		t.Fatal(err)
	}
	return &http.Response{StatusCode: http.StatusOK, Body: io.NopCloser(bytes.NewReader(body))}
}

func TestAudiobookLibraryProductionRoutes(t *testing.T) {
	const token = "test-only-strong-authentication-token-1234567890"
	s, _, _ := liveSetup(t, token)
	calls := 0
	client := catalog.NewKW(playlistPageFixture(func(r *http.Request) (*http.Response, error) {
		calls++
		q := r.URL.Query()
		if r.URL.Scheme != "https" || r.URL.Host != "tingshu.kuwo.cn" ||
			q.Get("categoryId") != "2" || q.Get("loginUid") != "0" || q.Get("loginSid") != "0" ||
			q.Get("appType") != "1" || r.Header.Get("Cookie") != "" || r.Header.Get("Authorization") != "" {
			t.Errorf("unexpected upstream request %s", r.URL)
		}
		switch r.URL.Path {
		case "/v2/api/search/filter/kw/classify":
			return audiobookLibraryFixtureResponse(t, []map[string]any{
				{"id": "1550", "name": " 悬疑推理 "}, {"id": 1550, "name": "重复分类"},
			}), nil
		case "/v2/api/search/filter/kw/list":
			if q.Get("classifyId") != "1550" {
				t.Errorf("unexpected category query: %s", q)
			}
			return audiobookLibraryFixtureResponse(t, map[string]any{"sortFilter": []map[string]any{
				{"tag": "tsScore", "name": "综合排序"}, {"tag": "pubDate", "name": "最新上架"},
				{"tag": "pubDate", "name": "重复排序"},
			}}), nil
		case "/v2/api/search/filter/kw/albums":
			page, err := strconv.Atoi(q.Get("pn"))
			if q.Get("classifyId") != "1550" || q.Get("sortType") != "pubDate" ||
				q.Get("rn") != "20" || !q.Has("filterType") || err != nil || page < 1 || page > 4 {
				t.Errorf("unexpected cursor query: %s", q)
				return nil, catalog.ErrUnavailable
			}
			const total = 43
			rows := []any{}
			for i := (page-1)*20 + 1; i <= min(page*20, total); i++ {
				row := map[string]any{
					"albumId": i, "albumName": "书目", "artistName": "作者&amp;演播",
					"title": "广播剧<br />连载中", "songTotal": 88, "playCnt": "12000",
					"coverImg": "http://img4.kwcdn.kuwo.cn/star/albumcover/500/cover.jpg",
					"isBlock":  0, "online": 1,
				}
				switch i {
				case 2:
					row["albumId"] = "1"
				case 3:
					row["isBlock"] = 1
				case 4:
					row["online"] = 0
				case 5:
					rows = append(rows, "invalid row")
					continue
				}
				rows = append(rows, row)
			}
			return audiobookLibraryFixtureResponse(t, map[string]any{"total": total, "data": rows}), nil
		}
		t.Errorf("unexpected request %s", r.URL)
		return nil, catalog.ErrUnavailable
	}))
	s.live.Catalog = catalog.NewRegistry(map[string]catalog.Adapter{"kw": client})
	assertStatus(t, request(s, http.MethodGet, audiobookLibraryPath, nil, nil), http.StatusUnauthorized)
	login := request(s, http.MethodPost, "/api/v1/auth/session", map[string]string{"token": token}, nil)
	assertStatus(t, login, http.StatusOK)
	auth := login.Result().Cookies()[0]

	for _, tc := range []struct {
		path string
		want []catalog.BookRankTag
	}{
		{"/categories", []catalog.BookRankTag{{ID: "0", Name: "全部"}, {ID: "1550", Name: "悬疑推理"}}},
		{"/sorts?classifyId=1550", []catalog.BookRankTag{{ID: "tsScore", Name: "综合排序"}, {ID: "pubDate", Name: "最新上架"}}},
	} {
		for range 2 {
			w := request(s, http.MethodGet, audiobookLibraryPath+tc.path, nil, auth)
			assertStatus(t, w, http.StatusOK)
			var options struct {
				Items []catalog.BookRankTag
			}
			if err := json.Unmarshal(w.Body.Bytes(), &options); err != nil || !reflect.DeepEqual(options.Items, tc.want) {
				t.Fatalf("%s options=%+v err=%v", tc.path, options.Items, err)
			}
		}
	}
	for _, tc := range []struct {
		page, count int
		first       string
		more        bool
	}{
		{1, 16, "kw:book_album_1", true},
		{2, 20, "kw:book_album_21", true},
		{3, 3, "kw:book_album_41", false},
		{4, 0, "", false},
	} {
		path := fmt.Sprintf("%s?classifyId=1550&sortId=pubDate&page=%d", audiobookLibraryPath, tc.page)
		w := request(s, http.MethodGet, path, nil, auth)
		assertStatus(t, w, http.StatusOK)
		var got catalog.BookLibraryPage
		if err := json.Unmarshal(w.Body.Bytes(), &got); err != nil || got.Items == nil ||
			got.Page != tc.page || got.PageSize != 20 || got.Total != 43 || got.HasMore != tc.more || len(got.Items) != tc.count {
			t.Fatalf("page %d fields %+v, err=%v", tc.page, got, err)
		}
		if len(got.Items) > 0 {
			first := got.Items[0]
			if first.ID != tc.first || first.Artist != "作者&演播" || first.Description != "广播剧\n连载中" ||
				first.Category != "有声专辑" || first.CoverURL != "https://img4.kuwo.cn/star/albumcover/500/cover.jpg" ||
				first.TrackCount != 88 || first.PlayCount == nil || *first.PlayCount != 12000 {
				t.Fatalf("album fields %+v", first)
			}
		}
	}
	if calls != 6 {
		t.Fatalf("directory calls %d, want 6 including both cached option lists", calls)
	}
}

func TestAudiobookLibraryRejectsInvalidRequestsAndKeepsErrors(t *testing.T) {
	s, _, _ := liveSetup(t, "")
	calls := 0
	client := catalog.NewKW(playlistPageFixture(func(r *http.Request) (*http.Response, error) {
		calls++
		if calls == 1 {
			return &http.Response{StatusCode: http.StatusServiceUnavailable, Header: http.Header{"Retry-After": {"17"}}, Body: http.NoBody}, nil
		}
		return audiobookLibraryFixtureResponse(t, map[string]any{"total": 200, "data": []any{}}), nil
	}))
	s.live.Catalog = catalog.NewRegistry(map[string]catalog.Adapter{"kw": client})
	for _, suffix := range []string{"?page=51", "?classifyId=01550", "?sortId=bad%2Fid", "/sorts?classifyId=-1"} {
		assertStatus(t, request(s, http.MethodGet, audiobookLibraryPath+suffix, nil, nil), http.StatusBadRequest)
	}
	w := request(s, http.MethodPost, audiobookLibraryPath, nil, nil)
	assertStatus(t, w, http.StatusMethodNotAllowed)
	if w.Header().Get("Allow") != "GET" || calls != 0 {
		t.Fatalf("invalid requests reached provider: %d", calls)
	}
	w = request(s, http.MethodGet, audiobookLibraryPath, nil, nil)
	assertStatus(t, w, http.StatusTooManyRequests)
	if w.Header().Get("Retry-After") != "17" || !strings.Contains(w.Body.String(), "catalog_rate_limited") {
		t.Fatalf("missing rate limit details %v %s", w.Header(), w.Body.String())
	}
	w = request(s, http.MethodGet, audiobookLibraryPath, nil, nil)
	assertStatus(t, w, http.StatusBadGateway)
	if !strings.Contains(w.Body.String(), "catalog_unavailable") || calls != 2 {
		t.Fatalf("partial page did not stay an error: %d %s", calls, w.Body.String())
	}
}
