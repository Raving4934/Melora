package catalog

import (
	"context"
	"errors"
	"io"
	"net/http"
	"path/filepath"
	"slices"
	"strconv"
	"strings"
	"testing"
	"time"

	"melora/internal/store"
)

func kwBookSection(label string, items ...map[string]any) map[string]any {
	rows := make([]any, 0, len(items))
	for _, item := range items {
		rows = append(rows, item)
	}
	return map[string]any{"label": label, "list": rows}
}
func kwBookItemRow(id, digest, name string) map[string]any {
	return map[string]any{"id": id, "digest": digest, "name": name, "img": "http://img1.kuwo.cn/star/albumcover/180/" + id + ".jpg", "desc": "简介 " + name}
}
func kwBookTagList() map[string]any {
	return map[string]any{"code": 200, "data": map[string]any{"total": 6, "list": []any{
		map[string]any{"id": 13, "name": "热播榜", "isShow": 0, "tagList": []any{
			map[string]any{"id": 27, "name": "总榜", "isShow": 1},
		}},
		map[string]any{"id": 20, "name": "VIP会员榜", "isShow": 1, "tagList": []any{
			map[string]any{"id": 128, "name": "总榜", "isShow": 1},
			map[string]any{"id": 137, "name": "VIP新书榜", "isShow": 1},
		}},
		map[string]any{"id": 1, "name": "有声小说", "isShow": 1, "tagList": []any{
			map[string]any{"id": 30, "name": "总榜", "isShow": 1},
			map[string]any{"id": 44, "name": "悬疑热播榜", "isShow": 0},
			map[string]any{"id": 30, "name": "重复总榜", "isShow": 1},
		}},
		map[string]any{"id": 99, "name": "白名单外", "isShow": 1, "tagList": []any{
			map[string]any{"id": 5, "name": "总榜", "isShow": 1},
		}},
		map[string]any{"id": 14, "name": "口碑榜", "isShow": 0, "tagList": []any{
			map[string]any{"id": 28, "name": "总榜", "isShow": 1},
		}},
	}}}
}
func kwBookHomeResponder(t *testing.T) func(*http.Request) *http.Response {
	return func(r *http.Request) *http.Response {
		switch {
		case r.URL.Host == "mobileinterfaces.kuwo.cn" && r.URL.Path == "/er.s":
			q := r.URL.Query()
			if q.Get("type") != "get_pc_qz_data" || q.Get("f") != "web" || q.Get("prod") != "pc" || q.Get("ver") != "1" {
				t.Errorf("bad qz query %s", r.URL.RawQuery)
			}
			switch q.Get("id") {
			case "18":
				return kwTestResponse([]any{
					kwBookSection("热门推荐", kwBookItemRow("102904", "13", "话说泰山"), kwBookItemRow("508097", "5", "孕期胎教"), kwBookItemRow("102904", "13", "话说泰山")),
					kwBookSection("小编推荐", kwBookItemRow("103000", "13", "金庸武侠")),
				})
			}
			t.Errorf("unexpected channel %s", q.Get("id"))
			return kwTestResponse([]any{})
		case r.URL.Host == "wapi.kuwo.cn" && r.URL.Path == "/openapi/v1/album/bang/tagList":
			return kwTestResponse(kwBookTagList())
		}
		t.Errorf("unexpected book request %s", r.URL)
		return kwTestResponse(map[string]any{})
	}
}

func TestKWBookHomeMapsChannelsRanksAndSkipsDeadLinks(t *testing.T) {
	client := kwTestClient(t, kwBookHomeResponder(t))
	home, err := client.BookHome(t.Context())
	if err != nil {
		t.Fatal(err)
	}
	if len(home.Channels) != 1 || home.Channels[0].Title != "小说" {
		t.Fatalf("bad channels %+v", home.Channels)
	}
	novel := home.Channels[0]
	if len(novel.Sections) != 2 || novel.Sections[0].Title != "热门推荐" || novel.Sections[1].Title != "小编推荐" {
		t.Fatalf("bad sections %+v", novel.Sections)
	}
	if len(novel.Sections[0].Items) != 1 || novel.Sections[0].Items[0].ID != "kw:book_album_102904" || novel.Sections[0].Items[0].Category != "有声专辑" {
		t.Fatalf("digest 13 not mapped to album: %+v", novel.Sections[0].Items)
	}
	if novel.Sections[0].Items[0].CoverURL != "https://img1.kuwo.cn/star/albumcover/180/102904.jpg" {
		t.Fatalf("cover not normalized: %q", novel.Sections[0].Items[0].CoverURL)
	}
	if len(novel.Sections[1].Items) != 1 || novel.Sections[1].Items[0].ID != "kw:book_album_103000" {
		t.Fatalf("second section wrong: %+v", novel.Sections[1].Items)
	}
	if novel.Sections[0].Items[0].TrackCount != 0 || novel.Sections[0].Items[0].ProviderID != "kw" {
		t.Fatalf("book item invented catalog fields: %+v", novel.Sections[0].Items[0])
	}
	if len(home.Ranks) != 4 || home.Ranks[0].ID != "13" || home.Ranks[0].Name != "热播榜" || home.Ranks[0].Tags[0].ID != "27" {
		t.Fatalf("bad ranks %+v", home.Ranks)
	}
	if len(home.Ranks[1].Tags) != 2 || home.Ranks[1].Tags[1].Name != "VIP新书榜" || home.Ranks[3].Name != "口碑榜" {
		t.Fatalf("rank tags wrong %+v", home.Ranks)
	}
	if len(home.Ranks[2].Tags) != 1 || home.Ranks[2].Tags[0].ID != "30" {
		t.Fatalf("hidden or duplicate tags not skipped: %+v", home.Ranks[2].Tags)
	}
}

func TestKWBookHomeFiltersOnlyConfirmedUnavailableAlbums(t *testing.T) {
	const id = "kw:book_album_13492504"
	for _, tc := range []struct {
		name   string
		body   map[string]any
		status int
		want   error
	}{
		{"missing album", map[string]any{"code": -1, "msg": "没有此专辑"}, 200, ErrBookAlbumMissing},
		{"missing wrong album", map[string]any{
			"code": -1, "msg": "没有此专辑", "data": map[string]any{"albumid": "777"},
		}, 200, ErrUnavailable},
		{"restricted with chapters", map[string]any{
			"code": 2001, "msg": "应版权方要求，该资源仅限新版酷我APP内收听哦",
			"data": map[string]any{"albumid": 13492504, "musicList": []any{map[string]any{"rid": 1000, "name": "第001集"}}},
		}, 200, ErrBookAlbumRestricted},
		{"restriction for a different album", map[string]any{
			"code": 2001, "msg": "应版权方要求，该资源仅限新版酷我APP内收听哦",
			"data": map[string]any{"albumid": 1},
		}, 200, ErrUnavailable},
		{"generic failure", map[string]any{"code": -1, "msg": "系统繁忙"}, 200, ErrUnavailable},
		{"ambiguous restriction code", map[string]any{"code": 2001, "msg": "系统繁忙"}, 200, ErrUnavailable},
		{"http not found", map[string]any{"code": -1, "msg": "没有此专辑"}, 404, ErrUnavailable},
		{"wrong album id", kwBookAlbumInfo(1, "其它作品", 0, []any{}), 200, ErrNotFound},
		{"rate limited", map[string]any{}, 429, ErrUnavailable},
	} {
		t.Run(tc.name, func(t *testing.T) {
			clock := newFakeClock()
			var homeCalls, albumCalls int
			recovered := false
			client := kwTestClient(t, func(r *http.Request) *http.Response {
				switch r.URL.Path {
				case "/er.s":
					homeCalls++
					return kwTestResponse([]any{
						kwBookSection("小编推荐", kwBookItemRow("1", "13", "第一部"), kwBookItemRow("13492504", "13", "少年药王"), kwBookItemRow("2", "13", "第三部")),
					})
				case "/openapi/v1/album/bang/tagList":
					return kwTestResponse(kwBookTagList())
				case "/api/www/album/albumInfo":
					albumCalls++
					if recovered {
						return kwTestResponse(kwBookAlbumInfo(13492504, "少年药王", 0, []any{}))
					}
					resp := kwTestResponse(tc.body)
					resp.StatusCode = tc.status
					return resp
				default:
					t.Errorf("unexpected request %s", r.URL)
					return kwTestResponse(map[string]any{})
				}
			})
			client.bookPages = newKWBookPages(clock.now)
			assertHome := func(want ...string) {
				t.Helper()
				home, err := client.BookHome(t.Context())
				if err != nil || len(home.Channels) != 1 || len(home.Channels[0].Sections) != 1 {
					t.Fatalf("unexpected home: %+v, %v", home, err)
				}
				var ids []string
				for _, item := range home.Channels[0].Sections[0].Items {
					ids = append(ids, item.ID)
				}
				if !slices.Equal(ids, want) {
					t.Fatalf("book ids = %v, want %v", ids, want)
				}
			}
			before := []string{"kw:book_album_1", id, "kw:book_album_2"}
			assertHome(before...)
			if albumCalls != 0 {
				t.Fatalf("home probed %d albums", albumCalls)
			}
			for page := 1; page <= 2; page++ {
				if album, err := client.BookAlbum(t.Context(), id, page); !errors.Is(err, tc.want) || len(album.Tracks) != 0 {
					t.Fatalf("page %d returned %+v, %v, want %v", page, album, err, tc.want)
				}
			}
			confirmed := tc.want == ErrBookAlbumMissing || tc.want == ErrBookAlbumRestricted
			if confirmed {
				assertHome("kw:book_album_1", "kw:book_album_2")
				if albumCalls != 1 {
					t.Fatalf("negative cache made %d album requests", albumCalls)
				}
			} else {
				assertHome(before...)
				if albumCalls != 2 {
					t.Fatalf("retry made %d album requests", albumCalls)
				}
			}
			if homeCalls != 1 {
				t.Fatalf("gallery cache made %d requests", homeCalls)
			}
			recovered = true
			clock.advance(kwBookUnavailableTTL)
			assertHome(before...)
			if _, err := client.BookAlbum(t.Context(), id, 1); err != nil {
				t.Fatalf("recovered album still unavailable: %v", err)
			}
		})
	}
}

func TestKWBookAlbumBeyondLastPageDoesNotMarkAlbumUnavailable(t *testing.T) {
	const id = "kw:book_album_30572450"
	client := kwTestClient(t, func(r *http.Request) *http.Response {
		switch r.URL.Path {
		case "/er.s":
			return kwTestResponse([]any{kwBookSection("小编推荐", kwBookItemRow("30572450", "13", "少年药王"))})
		case "/openapi/v1/album/bang/tagList":
			return kwTestResponse(kwBookTagList())
		case "/api/www/album/albumInfo":
			if r.URL.Query().Get("pn") != "1" {
				return kwTestResponse(map[string]any{"code": -1, "msg": "没有此专辑"})
			}
			rows := []any{map[string]any{"rid": 1000, "name": "第001集", "albumid": 30572450}}
			return kwTestResponse(kwBookAlbumInfo(30572450, "少年药王", 1, rows))
		default:
			t.Errorf("unexpected request %s", r.URL)
			return kwTestResponse(map[string]any{})
		}
	})
	if _, err := client.BookAlbum(t.Context(), id, 2); !errors.Is(err, ErrNotFound) || errors.Is(err, ErrBookAlbumMissing) {
		t.Fatalf("out-of-range page returned wrong error: %v", err)
	}
	home, err := client.BookHome(t.Context())
	if err != nil || len(home.Channels) != 1 || len(home.Channels[0].Sections) != 1 || len(home.Channels[0].Sections[0].Items) != 1 {
		t.Fatalf("missing page suppressed the book: %+v, %v", home, err)
	}
	if album, err := client.BookAlbum(t.Context(), id, 1); err != nil || len(album.Tracks) != 1 {
		t.Fatalf("missing page blocked a valid page: %+v, %v", album, err)
	}
}

func TestKWBookHomePartialAndTotalFailure(t *testing.T) {
	client := kwTestClient(t, func(r *http.Request) *http.Response {
		if r.URL.Host == "wapi.kuwo.cn" {
			return kwTestResponse(kwBookTagList())
		}
		return &http.Response{StatusCode: 500, Body: io.NopCloser(strings.NewReader("bad")), Header: http.Header{}}
	})
	home, err := client.BookHome(t.Context())
	if err != nil {
		t.Fatalf("partial failure should not fail the page: %v", err)
	}
	if len(home.Channels) != 0 || len(home.Ranks) != 4 {
		t.Fatalf("partial home wrong: %+v", home)
	}
	withChannels := kwBookHomeResponder(t)
	client = kwTestClient(t, func(r *http.Request) *http.Response {
		if r.URL.Host == "wapi.kuwo.cn" {
			return &http.Response{StatusCode: 500, Body: io.NopCloser(strings.NewReader("bad")), Header: http.Header{}}
		}
		return withChannels(r)
	})
	home, err = client.BookHome(t.Context())
	if err != nil || len(home.Channels) == 0 || home.Ranks == nil || len(home.Ranks) != 0 {
		t.Fatalf("missing ranks must be an empty list: %+v, %v", home, err)
	}

	allFail := kwTestClient(t, func(r *http.Request) *http.Response {
		return &http.Response{StatusCode: 500, Body: io.NopCloser(strings.NewReader("bad")), Header: http.Header{}}
	})
	if _, err := allFail.BookHome(t.Context()); !errors.Is(err, ErrUnavailable) {
		t.Fatalf("all-failure should be unavailable, got %v", err)
	}
}

func kwBookAlbumInfo(albumID int, title string, total int, rows []any) map[string]any {
	return map[string]any{"code": 200, "data": map[string]any{
		"albumid": albumID, "album": title, "artist": "一路听天下&周建龙",
		"pic": "http://img1.kuwo.cn/star/albumcover/300/cover.jpg", "total": strconv.Itoa(total), "playCnt": "86932989",
		"albuminfo": "播音：周建龙\n作者：南派三叔",
		"musicList": rows,
	}}
}
func kwBookVerifyList(ids ...string) map[string]any {
	rows := make([]any, 0, len(ids))
	for _, id := range ids {
		rows = append(rows, map[string]any{"albumid": id, "name": "检索结果"})
	}
	return map[string]any{"total": strconv.Itoa(len(rows)), "albumlist": rows}
}
func kwBookAlbumResponder(t *testing.T) func(*http.Request) *http.Response {
	return func(r *http.Request) *http.Response {
		switch {
		case r.URL.Host == "wapi.kuwo.cn" && r.URL.Path == "/api/www/album/albumInfo":
			q := r.URL.Query()
			if q.Get("albumId") != "10250871" || q.Get("rn") != "100" || q.Get("httpsStatus") != "1" {
				t.Errorf("bad album query %s", r.URL.RawQuery)
			}
			rows := []any{
				map[string]any{"rid": 193883468, "name": "【极速30s】盗墓笔记", "artist": "一路听天下", "album": "盗墓笔记", "albumid": 10250871, "duration": "30", "albumpic": "http://img1.kuwo.cn/star/albumcover/chapter.jpg"},
				map[string]any{"musicrid": "MUSIC_193883469", "name": "第001集", "artist": "一路听天下", "album": "盗墓笔记", "albumid": 10250871, "duration": "1500"},
			}
			page, _ := strconv.Atoi(q.Get("pn"))
			total := len(rows)
			if page > 1 {
				total = (page-1)*kwBookAlbumPageSize + len(rows)
			}
			return kwTestResponse(kwBookAlbumInfo(10250871, "盗墓笔记|周建龙演播", total, rows))
		case r.URL.Host == "search.kuwo.cn" && r.URL.Path == "/r.s":
			q := r.URL.Query()
			if q.Get("show_series_listen") != "1" || q.Get("all") != "盗墓笔记|周建龙演播" || q.Get("rn") != "50" {
				t.Errorf("bad verification query %s", r.URL.RawQuery)
			}
			return kwTestResponse(kwBookVerifyList("10250871", "999"))
		}
		t.Errorf("unexpected album request %s", r.URL)
		return kwTestResponse(map[string]any{})
	}
}

func TestKWBookAlbumMapsChaptersAndPaging(t *testing.T) {
	client := kwTestClient(t, func(r *http.Request) *http.Response {
		if r.URL.Host == "wapi.kuwo.cn" && r.URL.Query().Get("albumId") == "10250871" && r.URL.Query().Get("pn") != "3" {
			t.Errorf("page not forwarded: %s", r.URL.RawQuery)
		}
		return kwBookAlbumResponder(t)(r)
	})
	album, err := client.BookAlbum(t.Context(), "kw:book_album_10250871", 3)
	if err != nil {
		t.Fatal(err)
	}
	if album.ID != "kw:book_album_10250871" || album.ProviderID != "kw" || album.Title != "盗墓笔记|周建龙演播" || album.Artist != "一路听天下&周建龙" {
		t.Fatalf("bad album identity %+v", album.Collection)
	}
	if album.Total != 202 || album.TrackCount != 202 || album.Page != 3 || album.PageSize != 100 {
		t.Fatalf("bad album paging %+v", album)
	}
	if album.PlayCount == nil || *album.PlayCount != 86932989 {
		t.Fatalf("play count lost: %+v", album.PlayCount)
	}
	if album.Description != "播音：周建龙\n作者：南派三叔" {
		t.Fatalf("description not cleaned: %q", album.Description)
	}
	if album.CoverURL != "https://img1.kuwo.cn/star/albumcover/300/cover.jpg" {
		t.Fatalf("cover not normalized: %q", album.CoverURL)
	}
	if len(album.Tracks) != 2 || album.Tracks[0].ID != "kw:193883468" || album.Tracks[0].Title != "【极速30s】盗墓笔记" || album.Tracks[0].Duration != 30 {
		t.Fatalf("bad chapters %+v", album.Tracks)
	}
	if album.Tracks[1].ID != "kw:193883469" || album.Tracks[1].Duration != 1500 {
		t.Fatalf("musicrid chapter not mapped: %+v", album.Tracks[1])
	}
	kwRequireNoAuthorization(t, album.Tracks[0])
}

func TestKWBookAlbumCachesPlayableChaptersFromEveryPage(t *testing.T) {
	const albumID = "kw:book_album_10250871"
	const title = "盗墓笔记|周建龙演播"
	const total = 2*kwBookAlbumPageSize + 3
	pages := []string{}
	checks := 0
	details := 0
	client := kwTestClient(t, func(r *http.Request) *http.Response {
		if r.URL.Path != "/api/www/album/albumInfo" {
			if r.URL.Query().Get("show_series_listen") == "1" {
				checks++
				return kwBookAlbumResponder(t)(r)
			}
			details++
			return &http.Response{StatusCode: 502, Body: http.NoBody, Header: http.Header{}}
		}
		q := r.URL.Query()
		page, err := strconv.Atoi(q.Get("pn"))
		if err != nil || page < 1 || page > 3 || q.Get("rn") != "100" || q.Get("albumId") != "10250871" || q.Get("httpsStatus") != "1" {
			t.Fatalf("unexpected chapters request: %s", r.URL)
		}
		pages = append(pages, q.Get("pn"))
		start := (page - 1) * kwBookAlbumPageSize
		rows := make([]any, 0, kwBookAlbumPageSize)
		for i := start; i < min(start+kwBookAlbumPageSize, total); i++ {
			rows = append(rows, map[string]any{
				"musicrid": "MUSIC_" + strconv.Itoa(193883469+i), "name": "第" + strconv.Itoa(i+1) + "集",
				"artist": "一路听天下", "album": title, "albumid": 10250871, "duration": "1500",
			})
		}
		if page == 3 {
			rows[1] = map[string]any{"rid": 193883669, "name": "重复条目", "duration": "30"}
			rows[2] = map[string]any{"rid": 193883671, "musicrid": "MUSIC_999", "name": "不一致条目"}
		}
		return kwTestResponse(kwBookAlbumInfo(10250871, title, total, rows))
	})
	db, err := store.Open(filepath.Join(t.TempDir(), "metadata.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	registry := NewRegistry(map[string]Adapter{"kw": client})
	registry.SetMetadataStore(db)
	// 新实例只读取同步落盘的章节参数。如果回头再查详情，替身返回 502。
	cold := NewRegistry(map[string]Adapter{"kw": kwTestClient(t, func(*http.Request) *http.Response {
		details++
		return &http.Response{StatusCode: 502, Body: http.NoBody, Header: http.Header{}}
	})})
	cold.SetMetadataStore(db)
	for i, wantCount := range []int{kwBookAlbumPageSize, kwBookAlbumPageSize, 1} {
		page := i + 1
		album, err := registry.BookAlbum(t.Context(), albumID, page)
		if err != nil || album.Page != page || album.Total != total || len(album.Tracks) != wantCount {
			t.Fatalf("unexpected page %d: got %d tracks with total %d, err=%v", page, len(album.Tracks), album.Total, err)
		}
		chapter := album.Tracks[0]
		kwRequireNoAuthorization(t, chapter)
		wantRID := strconv.Itoa(193883469 + i*kwBookAlbumPageSize)
		if chapter.ID != "kw:"+wantRID || chapter.Duration != 1500 {
			t.Fatalf("incorrect chapter mapping: %+v", chapter)
		}
		for _, lookup := range []*Registry{registry, cold} {
			info, err := lookup.MusicInfo(t.Context(), chapter.ID)
			if err != nil || info["songmid"] != wantRID || info["albumId"] != "10250871" || info["name"] != chapter.Title {
				t.Fatalf("chapter metadata mismatch on page %d: %+v %v", page, info, err)
			}
		}
	}
	if strings.Join(pages, ",") != "1,2,3" || details != 0 {
		t.Fatalf("unexpected request sequence: pages=%v, detail calls=%d", pages, details)
	}
	if _, found := client.metadata.get("kw:193883671"); found {
		t.Fatal("ambiguous RID was cached")
	}
	if checks != 1 {
		t.Fatalf("classification requests for three pages: %d", checks)
	}
}

func TestKWBookAlbumRejectsOrdinaryAndMalformedAlbums(t *testing.T) {
	ordinary := kwBookAlbumInfo(14365066, "Mojito", 1, []any{
		map[string]any{"rid": 97773, "name": "Mojito", "artist": "周杰伦", "album": "Mojito", "albumid": 14365066, "duration": "185"},
	})
	tooMany := []any{}
	for i := 0; i < kwBookAlbumPageSize+1; i++ {
		tooMany = append(tooMany, map[string]any{"rid": 1000 + i, "name": "第" + strconv.Itoa(i) + "集", "albumid": 10250871, "duration": "600"})
	}
	onePage := []any{map[string]any{"rid": 1000, "name": "第1集", "albumid": 10250871, "duration": "600"}}
	for _, tc := range []struct {
		name    string
		raw     string
		page    int
		respond func(*http.Request) *http.Response
		want    error
	}{
		{"wrong platform", "wy:book_album_1", 1, kwBookAlbumResponder(t), ErrNotFound},
		{"bad id", "kw:book_album_x", 1, kwBookAlbumResponder(t), ErrNotFound},
		{"ordinary album namespace", "kw:album_10250871", 1, kwBookAlbumResponder(t), ErrNotFound},
		{"page zero", "kw:book_album_10250871", 0, kwBookAlbumResponder(t), ErrInput},
		{"page too large", "kw:book_album_10250871", 51, kwBookAlbumResponder(t), ErrInput},
		{"upstream missing album", "kw:book_album_10250871", 1, func(*http.Request) *http.Response {
			return kwTestResponse(map[string]any{"code": -1, "msg": "没有此专辑"})
		}, ErrNotFound},
		{"upstream generic failure", "kw:book_album_10250871", 1, func(*http.Request) *http.Response {
			return kwTestResponse(map[string]any{"code": -1, "msg": "系统繁忙"})
		}, ErrUnavailable},
		{"album id mismatch", "kw:book_album_10250871", 1, func(*http.Request) *http.Response {
			return kwTestResponse(kwBookAlbumInfo(999, "伪造", 1, []any{}))
		}, ErrNotFound},
		{"missing total", "kw:book_album_10250871", 1, func(*http.Request) *http.Response {
			return kwTestResponse(map[string]any{"code": 200, "data": map[string]any{"albumid": 10250871, "album": "缺失总数", "musicList": []any{}}})
		}, ErrUnavailable},
		{"ordinary album fails long-audio verification", "kw:book_album_14365066", 1, func(r *http.Request) *http.Response {
			if r.URL.Host == "wapi.kuwo.cn" {
				return kwTestResponse(ordinary)
			}
			return kwTestResponse(kwBookVerifyList("28424771", "14693800"))
		}, ErrNotFound},
		{"verification search failure is unavailable", "kw:book_album_10250871", 1, func(r *http.Request) *http.Response {
			if r.URL.Host == "search.kuwo.cn" {
				return &http.Response{StatusCode: 500, Body: io.NopCloser(strings.NewReader("bad")), Header: http.Header{}}
			}
			return kwBookAlbumResponder(t)(r)
		}, ErrUnavailable},
		{"wrong chapter page number", "kw:book_album_10250871", 1, func(r *http.Request) *http.Response {
			if r.URL.Host == "wapi.kuwo.cn" {
				response := kwBookAlbumInfo(10250871, "盗墓笔记|周建龙演播", len(onePage), onePage)
				response["data"].(map[string]any)["pn"] = 2
				return kwTestResponse(response)
			}
			return kwBookAlbumResponder(t)(r)
		}, ErrUnavailable},
		{"chapters exceed page contract", "kw:book_album_10250871", 1, func(r *http.Request) *http.Response {
			if r.URL.Host == "wapi.kuwo.cn" {
				return kwTestResponse(kwBookAlbumInfo(10250871, "盗墓笔记", len(tooMany), tooMany))
			}
			return kwBookAlbumResponder(t)(r)
		}, ErrUnavailable},
		{"total below offset with rows", "kw:book_album_10250871", 2, func(r *http.Request) *http.Response {
			if r.URL.Host == "wapi.kuwo.cn" {
				return kwTestResponse(kwBookAlbumInfo(10250871, "盗墓笔记", 50, onePage))
			}
			return kwBookAlbumResponder(t)(r)
		}, ErrUnavailable},
		{"rows exceed total", "kw:book_album_10250871", 1, func(r *http.Request) *http.Response {
			if r.URL.Host == "wapi.kuwo.cn" {
				return kwTestResponse(kwBookAlbumInfo(10250871, "盗墓笔记", 1, append(append([]any{}, onePage...), map[string]any{"rid": 1001, "name": "第2集", "albumid": 10250871, "duration": "600"})))
			}
			return kwBookAlbumResponder(t)(r)
		}, ErrUnavailable},
		{"truncated non-final page", "kw:book_album_10250871", 1, func(r *http.Request) *http.Response {
			if r.URL.Host == "wapi.kuwo.cn" {
				return kwTestResponse(kwBookAlbumInfo(10250871, "盗墓笔记", 101, onePage))
			}
			return kwBookAlbumResponder(t)(r)
		}, ErrUnavailable},
	} {
		t.Run(tc.name, func(t *testing.T) {
			client := kwTestClient(t, func(r *http.Request) *http.Response { return tc.respond(r) })
			if _, err := client.BookAlbum(t.Context(), tc.raw, tc.page); !errors.Is(err, tc.want) {
				t.Fatalf("want %v, got %v", tc.want, err)
			}
		})
	}
}

func TestKWBookAlbumClassificationReadsLaterVerifiedPages(t *testing.T) {
	const target = "10250871"
	const pageSize = 50
	for _, tc := range []struct {
		name  string
		total int
		last  string
		page  int
		want  error
		calls int
	}{
		{"target at end of first page", pageSize, target, 0, nil, 1},
		{"target on last page", pageSize + 1, target, 1, nil, 2},
		{"ordinary album missing from complete results", pageSize + 1, "999", 1, ErrNotFound, 2},
		{"empty result", 0, "", 0, ErrNotFound, 1},
		{"repeated page", pageSize + 1, target, 0, ErrUnavailable, 2},
		{"truncated last page", pageSize + 1, "", 1, ErrUnavailable, 2},
		{"duplicate album from previous page", pageSize + 1, "1", 1, ErrUnavailable, 2},
	} {
		t.Run(tc.name, func(t *testing.T) {
			var calls int
			client := kwTestClient(t, func(r *http.Request) *http.Response {
				if r.URL.Path == "/api/www/album/albumInfo" {
					return kwBookAlbumResponder(t)(r)
				}
				q := r.URL.Query()
				if q.Get("pn") != strconv.Itoa(calls) || q.Get("rn") != strconv.Itoa(pageSize) ||
					q.Get("ft") != "album" || q.Get("show_series_listen") != "1" {
					t.Fatalf("unexpected classification request: %s", r.URL.RawQuery)
				}
				page := calls
				calls++
				result := kwBookVerifyList()
				if page == 0 && tc.total > 0 {
					ids := make([]string, pageSize)
					for i := range ids {
						ids[i] = strconv.Itoa(i + 1)
					}
					if tc.total == pageSize {
						ids[pageSize-1] = tc.last
					}
					result = kwBookVerifyList(ids...)
				}
				if page > 0 && tc.last != "" {
					result = kwBookVerifyList(tc.last)
				}
				result["total"] = tc.total
				if page > 0 {
					page = tc.page
				}
				result["pn"] = page
				return kwTestResponse(result)
			})
			if album, err := client.BookAlbum(t.Context(), "kw:book_album_"+target, 1); !errors.Is(err, tc.want) ||
				calls != tc.calls || err == nil && len(album.Tracks) == 0 {
				t.Fatalf("verification returned err=%v, requests=%d, tracks=%d; want err=%v requests=%d",
					err, calls, len(album.Tracks), tc.want, tc.calls)
			}
		})
	}
}

func TestKWBookAlbumClassificationKeepsValidMatchesBesideMalformedRows(t *testing.T) {
	const target = "kw:book_album_10250871"
	for _, tc := range []struct {
		id   string
		want error
	}{
		{"10250871", nil},
		{"999", ErrUnavailable},
	} {
		t.Run(tc.id, func(t *testing.T) {
			client := kwTestClient(t, func(r *http.Request) *http.Response {
				if r.URL.Path == "/api/www/album/albumInfo" {
					return kwBookAlbumResponder(t)(r)
				}
				return kwTestResponse(map[string]any{"total": 2, "pn": 0, "albumlist": []any{
					map[string]any{"name": "下架的条目"},
					map[string]any{"albumid": tc.id, "name": "检索结果"},
				}})
			})
			result, err := client.Search(t.Context(), "盗墓笔记", "book", 1)
			if err != nil || len(result.Albums) != 1 || result.Albums[0].ID != "kw:book_album_"+tc.id {
				t.Fatalf("search did not keep the valid book: %+v %v", result, err)
			}
			album, err := client.BookAlbum(t.Context(), target, 1)
			if !errors.Is(err, tc.want) || err == nil && (album.ID != target || len(album.Tracks) == 0) {
				t.Fatalf("album=%+v err=%v want=%v", album, err, tc.want)
			}
		})
	}
}

func kwBookRankDataList(page, total int, rows []any) map[string]any {
	return map[string]any{"code": 200, "data": map[string]any{"total": strconv.Itoa(total), "pn": page, "rn": 50, "list": rows}}
}
func kwBookRankRows() []any {
	return []any{
		map[string]any{"id": 50927272, "name": "从赘婿到女帝宠臣", "artist": "玥明珠_萌鹿剧场", "pic": "http://img1.kuwo.cn/star/albumcover/300/a.png", "desc": "穿越架空世界", "musicnum": "1592", "listencnt": "15420978"},
		map[string]any{"id": 101176, "name": "单田芳：白眉大侠(320回)", "musicnum": "320"},
		map[string]any{"id": 50927272, "name": "重复条目", "musicnum": "1"},
	}
}
func kwBookRankResponder(t *testing.T, wantTab, wantTag string) func(*http.Request) *http.Response {
	return func(r *http.Request) *http.Response {
		switch r.URL.Path {
		case "/openapi/v1/album/bang/tagList":
			return kwTestResponse(kwBookTagList())
		case "/openapi/v1/album/bang/dataList":
			q := r.URL.Query()
			if q.Get("tabId") != wantTab || q.Get("tagId") != wantTag || q.Get("rn") != "50" {
				t.Errorf("bad rank query %s want tab=%s tag=%s", r.URL.RawQuery, wantTab, wantTag)
			}
			page, _ := strconv.Atoi(q.Get("pn"))
			rows := kwBookRankRows()
			return kwTestResponse(kwBookRankDataList(page, (page-1)*kwBookRankPageSize+len(rows), rows))
		}
		t.Errorf("unexpected rank request %s", r.URL)
		return kwTestResponse(map[string]any{})
	}
}

func TestKWBookRankDefaultsToFirstTagAndMapsAlbums(t *testing.T) {
	client := kwTestClient(t, kwBookRankResponder(t, "1", "30"))
	rank, err := client.BookRank(t.Context(), "1", "", 1)
	if err != nil {
		t.Fatal(err)
	}
	if rank.Tab.ID != "1" || rank.Tab.Name != "有声小说" || rank.TagID != "30" || rank.Page != 1 || rank.PageSize != 50 || rank.Total != 3 {
		t.Fatalf("bad rank meta %+v", rank)
	}
	if len(rank.Items) != 2 {
		t.Fatalf("duplicate or rejected items not filtered: %+v", rank.Items)
	}
	first := rank.Items[0]
	if first.ID != "kw:book_album_50927272" || first.ProviderID != "kw" || first.Title != "从赘婿到女帝宠臣" || first.Artist != "玥明珠_萌鹿剧场" {
		t.Fatalf("bad album item %+v", first)
	}
	if first.TrackCount != 1592 || first.PlayCount == nil || *first.PlayCount != 15420978 || first.Category != "有声专辑" {
		t.Fatalf("bad album counters %+v", first)
	}
	if first.CoverURL != "https://img1.kuwo.cn/star/albumcover/300/a.png" || first.Description != "穿越架空世界" {
		t.Fatalf("bad album cover/desc %+v", first)
	}
	if rank.Items[1].ID != "kw:book_album_101176" || rank.Items[1].TrackCount != 320 || rank.Items[1].PlayCount != nil {
		t.Fatalf("second item wrong %+v", rank.Items[1])
	}
}

func TestKWBookRankExplicitTagAndErrors(t *testing.T) {
	client := kwTestClient(t, func(r *http.Request) *http.Response {
		switch r.URL.Path {
		case "/openapi/v1/album/bang/tagList":
			return kwTestResponse(kwBookTagList())
		case "/openapi/v1/album/bang/dataList":
			if r.URL.Query().Get("pn") != "2" {
				t.Errorf("page not forwarded: %s", r.URL.RawQuery)
			}
			return kwTestResponse(map[string]any{"code": 200, "data": map[string]any{"total": "53", "pn": 2, "rn": 50, "list": kwBookRankRows()}})
		}
		t.Errorf("unexpected rank request %s", r.URL)
		return kwTestResponse(map[string]any{})
	})
	rank, err := client.BookRank(t.Context(), "20", "137", 2)
	if err != nil {
		t.Fatal(err)
	}
	if rank.TagID != "137" || rank.Page != 2 || rank.Tab.Name != "VIP会员榜" {
		t.Fatalf("bad explicit tag result %+v", rank)
	}

	tooMany := []any{}
	for i := 0; i < kwBookRankPageSize+1; i++ {
		tooMany = append(tooMany, map[string]any{"id": 1000 + i, "name": "书" + strconv.Itoa(i)})
	}
	for _, tc := range []struct {
		name    string
		tab     string
		tag     string
		page    int
		respond func(*http.Request) *http.Response
		want    error
	}{
		{"bad tab id", "x", "", 1, kwBookRankResponder(t, "1", "30"), ErrNotFound},
		{"tab outside whitelist", "99", "", 1, kwBookRankResponder(t, "1", "30"), ErrNotFound},
		{"unknown tag", "1", "999", 1, kwBookRankResponder(t, "1", "30"), ErrNotFound},
		{"bad tag id", "1", "x", 1, kwBookRankResponder(t, "1", "30"), ErrNotFound},
		{"hidden tag", "1", "44", 1, kwBookRankResponder(t, "1", "44"), ErrNotFound},
		{"page zero", "1", "", 0, kwBookRankResponder(t, "1", "30"), ErrInput},
		{"page too large", "1", "", 51, kwBookRankResponder(t, "1", "30"), ErrInput},
		{"upstream failure", "1", "", 1, func(*http.Request) *http.Response {
			return kwTestResponse(map[string]any{"code": -1, "msg": "系统繁忙"})
		}, ErrUnavailable},
		{"missing total", "1", "", 1, func(*http.Request) *http.Response {
			return kwTestResponse(map[string]any{"code": 200, "data": map[string]any{"list": []any{map[string]any{"id": 1, "name": "书"}}}})
		}, ErrUnavailable},
		{"no mappable items", "1", "", 1, func(*http.Request) *http.Response {
			return kwTestResponse(map[string]any{"code": 200, "data": map[string]any{"total": "1", "pn": 1, "list": []any{map[string]any{"name": "没有ID"}}}})
		}, ErrUnavailable},
		{"items exceed page contract", "1", "", 1, func(*http.Request) *http.Response {
			return kwTestResponse(kwBookRankDataList(1, len(tooMany), tooMany))
		}, ErrUnavailable},
		{"response page mismatch", "1", "", 1, func(*http.Request) *http.Response {
			return kwTestResponse(kwBookRankDataList(2, len(kwBookRankRows()), kwBookRankRows()))
		}, ErrUnavailable},
		{"total below offset with rows", "1", "", 2, func(*http.Request) *http.Response {
			return kwTestResponse(map[string]any{"code": 200, "data": map[string]any{"total": "50", "pn": 2, "list": []any{map[string]any{"id": 1, "name": "书"}}}})
		}, ErrUnavailable},
		{"truncated non-final page", "1", "", 1, func(*http.Request) *http.Response {
			return kwTestResponse(kwBookRankDataList(1, 51, []any{map[string]any{"id": 1, "name": "书"}}))
		}, ErrUnavailable},
	} {
		t.Run(tc.name, func(t *testing.T) {
			respond := tc.respond
			c := kwTestClient(t, func(r *http.Request) *http.Response {
				if r.URL.Path == "/openapi/v1/album/bang/dataList" {
					return respond(r)
				}
				return kwBookHomeResponder(t)(r)
			})
			if _, err := c.BookRank(t.Context(), tc.tab, tc.tag, tc.page); !errors.Is(err, tc.want) {
				t.Fatalf("want %v, got %v", tc.want, err)
			}
		})
	}
}

func TestKWBookHomeAndRankReuseVerifiedIdentity(t *testing.T) {
	tags := 0
	lookups := 0
	client := kwTestClient(t, func(r *http.Request) *http.Response {
		switch r.URL.Path {
		case "/er.s":
			return kwTestResponse([]any{kwBookSection("推荐", map[string]any{"id": 10250871, "name": "公开书目", "digest": "13", "img": "http://img1.kwcdn.kuwo.cn:81/star/albumcover/180/main.jpg", "artist": "演播者", "musicnum": "202", "listencnt": "818"}, kwBookItemRow("321", "5", "非听书"))})
		case "/openapi/v1/album/bang/tagList":
			tags++
			return kwTestResponse(kwBookTagList())
		case "/openapi/v1/album/bang/dataList":
			return kwBookRankResponder(t, "13", "27")(r)
		case "/api/www/album/albumInfo":
			id, _ := strconv.Atoi(r.URL.Query().Get("albumId"))
			return kwTestResponse(kwBookAlbumInfo(id, "标题可以不同", 0, []any{}))
		case "/r.s":
			lookups++
			return kwTestResponse(kwBookVerifyList("1234"))
		}
		t.Errorf("unexpected request %v", r.URL)
		return kwTestResponse(map[string]any{})
	})
	home, err := client.BookHome(t.Context())
	if err != nil || len(home.Channels) == 0 || len(home.Ranks) == 0 {
		t.Fatal(err)
	}
	item := home.Channels[0].Sections[0].Items[0]
	if item.Artist != "演播者" || item.TrackCount != 202 || item.PlayCount == nil || *item.PlayCount != 818 || item.CoverURL != "https://img1.kuwo.cn/star/albumcover/180/main.jpg" {
		t.Fatal(item)
	}
	home.Ranks[0].Tags[0].ID = "modified"
	rank, err := client.BookRank(t.Context(), "13", "27", 1)
	if err != nil || len(rank.Items) == 0 || tags != 1 {
		t.Fatal("tab metadata not reused", err, tags)
	}
	for _, id := range []string{item.ID, rank.Items[0].ID} {
		if _, err := client.BookAlbum(t.Context(), id, 1); err != nil || lookups != 0 {
			t.Fatal("repeated classification", id, err, lookups)
		}
	}
	if _, err := client.BookAlbum(t.Context(), "kw:book_album_321", 1); !errors.Is(err, ErrNotFound) || lookups != 1 {
		t.Fatal("unverified album accepted", err)
	}
}

func TestKWBookPageFallbackOnlyForSameLimitedPage(t *testing.T) {
	now := time.Unix(10, 0)
	cache := newKWBookPages(func() time.Time { return now })
	calls := 0
	var failure error
	fetch := func(context.Context) ([]string, error) { calls++; return []string{"chapter"}, failure }
	read := func(key string) ([]string, error) {
		return cachedBookPage(t.Context(), cache, key, 15*time.Minute, fetch)
	}
	first, err := read("album/1/1")
	if err != nil {
		t.Fatal(err)
	}
	first[0] = "edited"
	failure = &RateLimitError{RetryAfter: time.Minute, Upstream: true}
	if next, err := read("album/1/1"); err != nil || next[0] != "chapter" || calls != 1 {
		t.Fatal("fresh", next, calls, err)
	}
	now = now.Add(16 * time.Minute)
	if next, err := read("album/1/1"); err != nil || next[0] != "chapter" || calls != 2 {
		t.Fatal("limited", next, calls, err)
	}
	for _, key := range []string{"album/1/2", "album/2/1", "rank/13/27/1"} {
		if _, err = read(key); err != failure {
			t.Fatal("other page reused", key)
		}
	}
	failure = ErrNotFound
	if _, err = read("album/1/1"); err != failure {
		t.Fatal("removed chapter returned")
	}
	now = now.Add(24 * time.Hour)
	failure = &RateLimitError{RetryAfter: time.Minute, Upstream: true}
	if _, err = read("album/1/1"); err != failure {
		t.Fatal("expired chapter returned")
	}
}
