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
		{"source=kw&sort=hot_collect", http.StatusUnprocessableEntity},
		{"source=kw&category=kw:category_42&sort=new", http.StatusUnprocessableEntity},
		{"source=kg&sort=new", http.StatusUnprocessableEntity},
	} {
		assertStatus(t, request(s, http.MethodGet, "/api/v1/playlists?"+tc.query, nil, nil), tc.code)
	}
	if got := strings.Join(orders, ","); got != "hot,hot,new,new,new,new" {
		t.Fatalf("sorting was lost before the upstream request: %s", got)
	}
}

func TestKugouPlaylistCategoriesSortAndCursor(t *testing.T) {
	s, _, _ := liveSetup(t, "")
	var cursors []string
	client := catalog.NewKG(playlistPageFixture(func(r *http.Request) (*http.Response, error) {
		q := r.URL.Query()
		if r.URL.Host != "www2.kugou.kugou.com" || r.URL.Path != "/yueku/v9/special/getSpecial" || r.Method != "GET" {
			t.Errorf("unexpected catalog request: %s", r.URL)
			return nil, catalog.ErrUnavailable
		}
		var payload string
		switch {
		case q.Get("is_smarty") == "1":
			payload = fmt.Sprintf(`{"status":1,"data":{
				"hotTag":{"status":1,"data":{"10":{"special_name":"粤语","special_id":"19"},"2":{"special_name":"经典","special_id":"12"}}},
				"tagids":{"主题":{"data":[{"id":12,"name":"经典"},{"id":12,"name":"重复"},{"id":0,"name":"无效"}]}},
				"params":{"c":%q,"t":%q,"pagesize":3,"total":7}}}`, q.Get("c"), q.Get("t"))
		case q.Get("is_ajax") == "1" && q.Get("cdn") == "cdn":
			p := q.Get("p")
			cursors = append(cursors, q.Get("c")+":"+q.Get("t")+":"+p)
			rows := `{"specialid":` + p + `,"specialname":"歌曲合辑","nickname":"编辑","img":"http://c1.kgimg.com/custom/240/test.jpg","song_count":32,"play_count":0,"total_play_count":"1724.9万"}`
			if p != "3" {
				rows += `,{"specialid":` + p + `,"specialname":"重复"},{"specialid":7,"specialname":""}`
			}
			payload = `{"status":1,"special_db":[` + rows + `]}`
		default:
			t.Errorf("unexpected parameters %q", q)
			return nil, catalog.ErrUnavailable
		}
		return &http.Response{StatusCode: 200, Body: io.NopCloser(strings.NewReader(payload))}, nil
	}))
	s.live.Catalog = catalog.NewRegistry(map[string]catalog.Adapter{"kg": client})
	w := request(s, "GET", "/api/v1/playlist-categories?source=kg", nil, nil)
	assertStatus(t, w, 200)
	var menu struct{ Categories []catalog.PlaylistCategory }
	if err := json.Unmarshal(w.Body.Bytes(), &menu); err != nil {
		t.Fatal(err)
	}
	tags := menu.Categories
	if len(tags) != 3 || tags[0].Group != "热门" || tags[0].ID != "kg:category_12" || tags[1].Name != "粤语" || tags[2].ID != tags[0].ID || tags[2].Group != "主题" {
		t.Fatal(tags)
	}
	for _, tc := range []struct {
		category, order string
		page            int
		more            bool
	}{
		{"kg:category_12", "recommend", 1, true},
		{"kg:category_12", "recommend", 2, true},
		{"kg:category_12", "recommend", 3, false},
		{"kg:category_12", "recommend", 4, false},
		{"kg:category_12", "hot", 1, true},
		{"kg:category_12", "new", 1, true},
		{"kg:category_12", "hot_collect", 1, true},
		{"all", "new", 1, true},
	} {
		w := request(s, "GET", fmt.Sprintf("/api/v1/playlists?source=kg&category=%s&sort=%s&page=%d", tc.category, tc.order, tc.page), nil, nil)
		assertStatus(t, w, 200)
		var items []model.Collection
		if err := json.Unmarshal(w.Body.Bytes(), &items); err != nil || w.Header().Get("X-Melora-Has-More") != strconv.FormatBool(tc.more) {
			t.Fatal(tc, w.Body.String(), err)
		}
		if tc.page == 4 {
			if len(items) != 0 {
				t.Fatal(items)
			}
			continue
		}
		if len(items) != 1 || items[0].ID != "kg:playlist_"+strconv.Itoa(tc.page) ||
			items[0].Artist != "编辑" || items[0].TrackCount != 32 || items[0].CoverURL != "https://c1.kgimg.com/custom/240/test.jpg" ||
			items[0].PlayCount != nil || items[0].PlayCountLabel != "1724.9万" {
			t.Fatal(tc, items)
		}
	}
	for _, q := range []string{"category=kg:category_777", "category=kw:category_12", "sort=invalid", "sort=new&page=51"} {
		assertStatus(t, request(s, "GET", "/api/v1/playlists?source=kg&"+q, nil, nil), 400)
	}
	if got := strings.Join(cursors, ","); got != "12:5:1,12:5:2,12:5:3,12:6:1,12:7:1,12:3:1,:7:1" {
		t.Fatal(got)
	}
}
