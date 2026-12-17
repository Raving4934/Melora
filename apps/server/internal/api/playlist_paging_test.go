package api

import (
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"strconv"
	"strings"
	"testing"

	"melora/internal/catalog"
	"melora/internal/model"
)

type playlistPageFixture func(*http.Request) (*http.Response, error)

func (f playlistPageFixture) Do(r *http.Request) (*http.Response, error) { return f(r) }

func TestPlaylistPageUsesDirectoryCursorAfterRowFiltering(t *testing.T) {
	s, _, _ := liveSetup(t, "")
	client := catalog.NewWY(playlistPageFixture(func(r *http.Request) (*http.Response, error) {
		var rows []map[string]any
		offset := r.URL.Query().Get("offset")
		switch offset {
		case "0":
			for i := range 24 {
				rows = append(rows, map[string]any{"id": i + 1, "name": "歌单"})
			}
			rows[10]["name"] = ""
		case "24":
			for i := range 24 {
				rows = append(rows, map[string]any{"id": i + 25, "name": "歌单"})
			}
		case "48":
			// 网易云越过分类总数时会重新返回首页，并恢复 more=true。
			for i := range 24 {
				rows = append(rows, map[string]any{"id": i + 1, "name": "重复首页歌单"})
			}
		default:
			t.Errorf("unexpected cursor: %s", r.URL)
		}
		response := map[string]any{"code": 200, "total": 48, "playlists": rows}
		if offset == "48" {
			response["more"] = true
		}
		body, _ := json.Marshal(response)
		return &http.Response{StatusCode: http.StatusOK, Body: io.NopCloser(strings.NewReader(string(body)))}, nil
	}))
	s.live.Catalog = catalog.NewRegistry(map[string]catalog.Adapter{"wy": client})
	for _, fixture := range []struct {
		page, count int
		more        string
	}{
		{1, 23, "true"},
		{2, 24, "false"},
		{3, 0, "false"},
	} {
		t.Run(fmt.Sprint(fixture.page), func(t *testing.T) {
			w := request(s, http.MethodGet, fmt.Sprintf("/api/v1/playlists?source=wy&page=%d", fixture.page), nil, nil)
			assertStatus(t, w, http.StatusOK)
			got := []model.Collection{}
			if err := json.Unmarshal(w.Body.Bytes(), &got); err != nil || got == nil || len(got) != fixture.count {
				t.Fatalf("page=%d rows=%d expected=%d err=%v", fixture.page, len(got), fixture.count, err)
			}
			if got := w.Header().Get("X-Melora-Has-More"); got != fixture.more {
				t.Fatalf("page=%d hasMore=%q want %q", fixture.page, got, fixture.more)
			}
		})
	}
}

func TestAggregatedPlaylistPageSkipsCompletedRecommendationCatalog(t *testing.T) {
	s, _, _ := liveSetup(t, "")
	mg := catalog.NewMG(playlistPageFixture(func(r *http.Request) (*http.Response, error) {
		t.Error("Migu recommendations have no second page:", r.URL)
		return nil, catalog.ErrUnavailable
	}))
	s.live.Catalog = catalog.NewRegistry(map[string]catalog.Adapter{
		"wy": catalog.NewWY(&catalogFixture{}), "mg": mg,
	})
	w := request(s, http.MethodGet, "/api/v1/playlists?source=all&page=2", nil, nil)
	assertStatus(t, w, http.StatusOK)
	if got := w.Header().Get("X-Melora-Unavailable-Sources"); got != "" {
		t.Fatalf("completed non-paged catalog counted as outage: %s", got)
	}
}

func TestPlaylistSortingUsesKuwoOrderAndPage(t *testing.T) {
	s, _, _ := liveSetup(t, "")
	var orders []string
	kw := catalog.NewKW(playlistPageFixture(func(r *http.Request) (*http.Response, error) {
		query := r.URL.Query()
		order := query.Get("order")
		orders = append(orders, order)
		page, err := strconv.Atoi(query.Get("pn"))
		if r.URL.Scheme != "https" || r.URL.Host != "wapi.kuwo.cn" ||
			r.URL.Path != "/api/pc/classify/playlist/getRcmPlayList" || err != nil || query.Get("rn") != "24" {
			t.Errorf("unexpected playlist catalog request %s", r.URL)
			return nil, catalog.ErrUnavailable
		}
		total, rows := 25, []any{}
		switch page {
		case 1:
			id := 18
			if order == "new" {
				id = 42
			}
			rows = []any{
				map[string]any{"id": id, "name": "歌单", "uname": "歌单作者", "listencnt": "25"},
				map[string]any{"id": strconv.Itoa(id), "name": "重复"},
				map[string]any{"id": 99, "name": ""},
			}
		case 2:
			rows = []any{map[string]any{"id": 51, "name": "第二页"}}
		case 50:
			total = 4000
			rows = []any{map[string]any{"id": 128, "name": "可读范围最后一页"}}
		}
		body, _ := json.Marshal(map[string]any{"code": 200, "data": map[string]any{
			"pn": page, "rn": 24, "total": total, "data": rows,
		}})
		return &http.Response{StatusCode: http.StatusOK, Body: io.NopCloser(strings.NewReader(string(body)))}, nil
	}))
	s.live.Catalog = catalog.NewRegistry(map[string]catalog.Adapter{"kw": kw})
	for _, tc := range []struct {
		query string
		id    string
		more  string
	}{
		{"", "kw:playlist_18", "true"},
		{"&sort=hot", "kw:playlist_18", "true"},
		{"&sort=new", "kw:playlist_42", "true"},
		{"&sort=new&page=2", "kw:playlist_51", "false"},
		{"&sort=new&page=3", "", "false"},
		{"&sort=new&page=50", "kw:playlist_128", "false"},
	} {
		w := request(s, http.MethodGet, "/api/v1/playlists?source=kw"+tc.query, nil, nil)
		assertStatus(t, w, http.StatusOK)
		var rows []model.Collection
		if err := json.Unmarshal(w.Body.Bytes(), &rows); err != nil || rows == nil ||
			tc.id == "" && len(rows) != 0 || tc.id != "" && (len(rows) != 1 || rows[0].ID != tc.id) ||
			w.Header().Get("X-Melora-Has-More") != tc.more {
			t.Fatalf("%s returned %+v %s err=%v", tc.query, rows, w.Header().Get("X-Melora-Has-More"), err)
		}
		if tc.id == "kw:playlist_42" && (rows[0].PlayCount == nil || *rows[0].PlayCount != 25 || rows[0].Artist != "歌单作者") {
			t.Fatalf("playlist count and creator were lost %+v", rows[0])
		}
	}
	for _, tc := range []struct {
		query string
		code  int
	}{
		{"source=kw&sort=new&page=51", http.StatusBadRequest},
		{"source=kw&sort=invalid", http.StatusBadRequest},
		{"source=kw&category=kw:category_42&sort=new", http.StatusUnprocessableEntity},
		{"source=kg&sort=new", http.StatusUnprocessableEntity},
	} {
		assertStatus(t, request(s, http.MethodGet, "/api/v1/playlists?"+tc.query, nil, nil), tc.code)
	}
	if got := strings.Join(orders, ","); got != "hot,hot,new,new,new,new" {
		t.Fatalf("sorting was lost before the upstream request: %s", got)
	}
}
