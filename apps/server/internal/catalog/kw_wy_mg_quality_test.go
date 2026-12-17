package catalog

import (
	"encoding/json"
	"net/http"
	"slices"
	"testing"

	"melora/internal/model"
)

func checkTrackCatalogQualities(t *testing.T, tracks []model.Track, want [][]string) {
	t.Helper()
	if len(tracks) != len(want) {
		t.Fatalf("track count = %d, want %d", len(tracks), len(want))
	}
	for i, track := range tracks {
		if !slices.Equal(track.CatalogQualities, want[i]) || len(track.Qualities) != 0 || track.CanDownload {
			t.Errorf("%s catalog=%v, want %v; capabilities=%v, download=%v", track.ID, track.CatalogQualities, want[i], track.Qualities, track.CanDownload)
		}
	}
}

func TestKWChartLosslessFlagDoesNotImplyCodec(t *testing.T) {
	for _, test := range []struct {
		row  string
		want []string
	}{
		{`{"hasLossless":true}`, []string{"lossless"}},
		{`{"hasLossless":true,"formats":"HIRFLAC"}`, []string{"flac24bit"}},
		{`{"hasLossless":false}`, nil},
		{`{}`, nil},
	} {
		var row kwObject
		if err := json.Unmarshal([]byte(test.row), &row); err != nil {
			t.Fatal(err)
		}
		if got := kwCatalogQualities(row); !slices.Equal(got, test.want) {
			t.Fatalf("%s: got %v want %v", test.row, got, test.want)
		}
	}
}

func TestKWCatalogQualitiesAcrossSongLists(t *testing.T) {
	standard := kwTestSong("1")
	standard["N_MINFO"] = "level:mp3,bitrate:128,format:mp3,size:3.0m;level:hr,bitrate:4000,format:flac,size:0.0m"
	lossless := kwTestSong("2")
	lossless["n_minfo"] = "level:flac,bitrate:2000,format:flac,size:18.2m;level:flac,bitrate:2000,format:flac,size:18.2M"
	unknown := kwTestSong("3")
	delete(unknown, "formats")
	unknown["N_MINFO"] = map[string]any{"unexpected": "value"}
	formats := kwTestSong("4")
	formats["N_MINFO"] = 0
	formats["formats"] = "ALFLAC|HIRFLAC|unknown|HIRFLAC"
	rows := []any{standard, lossless, unknown, formats}
	want := [][]string{{"128k"}, {"flac"}, nil, {"flac", "flac24bit"}}
	var calls int
	client := kwTestClient(t, func(r *http.Request) *http.Response {
		calls++
		switch r.URL.Path {
		case "/r.s":
			return kwTestResponse(map[string]any{"total": 4, "pn": 0, "abslist": rows})
		case "/api/pc/bang/list":
			return kwTestResponse(map[string]any{"name": "排行榜", "child": []any{}})
		case "/api/www/bang/bang/musicList":
			return kwTestResponse(map[string]any{"code": 200, "data": map[string]any{"num": 4, "musicList": rows}})
		case "/pl.svc":
			return kwTestResponse(map[string]any{"result": "ok", "id": 123, "title": "歌单", "total": 4, "musiclist": rows})
		default:
			t.Fatalf("unexpected request: %s", r.URL.Path)
			return nil
		}
	})
	search, err := client.Search(t.Context(), "歌曲", "track", 1)
	if err != nil {
		t.Fatal(err)
	}
	checkTrackCatalogQualities(t, search.Tracks, want)
	chart, err := client.Chart(t.Context(), "kw:chart_93", 0)
	if err != nil {
		t.Fatal(err)
	}
	checkTrackCatalogQualities(t, chart.Tracks, want)
	playlist, err := client.Playlist(t.Context(), "kw:playlist_123", 0)
	if err != nil {
		t.Fatal(err)
	}
	checkTrackCatalogQualities(t, playlist.Tracks, want)
	if calls != 4 {
		t.Fatalf("request count = %d, want 4", calls)
	}
}

func TestWYCatalogQualitiesMatchSongIDAcrossLists(t *testing.T) {
	standard := sampleSong()
	standard["lMusic"] = map[string]any{"size": "3100000", "bitrate": 128000}
	standard["hr"] = map[string]any{"size": "0"}
	lossless := sampleSong()
	lossless["id"] = 124
	lossless["sq"] = map[string]any{"size": 24000000}
	lossless["privilege"] = map[string]any{"maxBrLevel": "hires", "maxbr": "999000"}
	unknown := sampleSong()
	unknown["id"] = 125
	unknown["h"] = "invalid"
	unknown["privilege"] = map[string]any{"id": 123, "maxbr": 320000}
	rows := []any{standard, lossless, unknown}
	want := [][]string{{"128k"}, {"flac", "flac24bit"}, nil}
	var calls int
	client := NewWY(doerFunc(func(r *http.Request) (*http.Response, error) {
		calls++
		switch r.URL.Path {
		case "/api/search/get/web":
			return response(map[string]any{"code": 200, "result": map[string]any{"songs": rows, "songCount": 3}}), nil
		case "/api/v6/playlist/detail":
			return response(map[string]any{
				"code":     200,
				"playlist": map[string]any{"id": 99, "name": "歌单", "trackCount": 3, "tracks": rows},
				"privileges": []any{
					map[string]any{"id": "124", "maxbr": "999000", "maxBrLevel": "hires"},
					"invalid",
					map[string]any{"id": 987, "maxbr": 320000},
					map[string]any{"id": 123, "maxbr": "128000"},
				},
			}), nil
		default:
			t.Fatalf("unexpected request: %s", r.URL.Path)
			return nil, ErrUnavailable
		}
	}))
	search, err := client.Search(t.Context(), "歌曲", "track", 1)
	if err != nil {
		t.Fatal(err)
	}
	checkTrackCatalogQualities(t, search.Tracks, want)
	playlist, err := client.Playlist(t.Context(), "wy:99", 0)
	if err != nil {
		t.Fatal(err)
	}
	checkTrackCatalogQualities(t, playlist.Tracks, want)
	chart, err := client.Chart(t.Context(), "wy:99", 0)
	if err != nil {
		t.Fatal(err)
	}
	checkTrackCatalogQualities(t, chart.Tracks, want)
	// 列表响应的徽标数据不会影响缓存过的曲目。
	chart.Tracks[1].CatalogQualities[0] = "master"
	track, err := client.Track(t.Context(), "wy:124")
	if err != nil || !slices.Equal(track.CatalogQualities, want[1]) || calls != 2 {
		t.Fatalf("cached track = %+v; requests = %d; error = %v", track, calls, err)
	}
}

func TestWYSearchCoverLookupPreservesCatalogQualities(t *testing.T) {
	searchSong := sampleSong()
	searchSong["album"] = map[string]any{"id": 3, "name": "Album"}
	searchSong["h"] = map[string]any{"size": "8000000", "br": "320000"}
	client := NewWY(doerFunc(func(r *http.Request) (*http.Response, error) {
		switch r.URL.Path {
		case "/api/search/get/web":
			return response(map[string]any{"code": 200, "result": map[string]any{"songs": []any{searchSong}, "songCount": 1}}), nil
		case "/api/song/detail":
			return response(map[string]any{"code": 200, "songs": []any{sampleSong()}}), nil
		default:
			t.Fatalf("unexpected request: %s", r.URL.Path)
			return nil, ErrUnavailable
		}
	}))
	search, err := client.Search(t.Context(), "歌曲", "track", 1)
	if err != nil {
		t.Fatal(err)
	}
	checkTrackCatalogQualities(t, search.Tracks, [][]string{{"320k"}})
	if search.Tracks[0].CoverURL == "" {
		t.Fatal("search cover fallback did not run")
	}
}

func TestMGCatalogQualitiesAcrossSongLists(t *testing.T) {
	standard := mgSongFixture("60054701923")
	delete(standard, "newRateFormats")
	standard["audioFormats"] = []any{
		map[string]any{"formatType": "PQ", "asize": 3000000},
		map[string]any{"formatType": "SQ", "asize": "0", "isize": 0},
		"invalid",
	}
	hires := mgSongFixture("60054701924")
	hires["newRateFormats"] = []any{
		map[string]any{"formatType": "HQ"},
		map[string]any{"formatType": "ZQ24", "androidSize": "60000000"},
		map[string]any{"formatType": "ZQ", "size": 60000000},
	}
	unknown := mgSongFixture("60054701925")
	unknown["newRateFormats"] = []any{map[string]any{"formatType": "unknown", "size": 32}}
	rows := []any{standard, hires, unknown}
	want := [][]string{{"128k"}, {"320k", "flac24bit"}, nil}
	var calls int
	client := NewMG(mgDoerFunc(func(r *http.Request) (*http.Response, error) {
		calls++
		switch r.URL.Path {
		case "/MIGUM2.0/v1.0/content/search_all.do":
			var groups []any
			for _, row := range rows {
				groups = append(groups, []any{row})
			}
			return mgJSONResponse(map[string]any{"code": "000000", "songResultData": map[string]any{"totalCount": 3, "resultList": groups}}), nil
		case "/MIGUM2.0/v1.0/content/querycontentbyId.do":
			var contents []any
			for _, row := range rows {
				contents = append(contents, map[string]any{"objectInfo": row})
			}
			return mgJSONResponse(map[string]any{"code": "000000", "columnInfo": map[string]any{"columnId": "12", "columnTitle": "榜单", "contentsCount": 3, "contents": contents}}), nil
		case "/MIGUM3.0/resource/playlist/v2.0":
			return mgJSONResponse(map[string]any{"code": "000000", "data": map[string]any{"musicListId": "123", "title": "歌单", "musicNum": 3}}), nil
		case "/MIGUM3.0/resource/playlist/song/v2.0":
			return mgJSONResponse(map[string]any{"code": "000000", "data": map[string]any{"totalCount": 3, "songList": rows}}), nil
		default:
			t.Fatalf("unexpected request: %s", r.URL.Path)
			return nil, ErrUnavailable
		}
	}))
	search, err := client.Search(t.Context(), "歌曲", "track", 1)
	if err != nil {
		t.Fatal(err)
	}
	checkTrackCatalogQualities(t, search.Tracks, want)
	chart, err := client.Chart(t.Context(), "mg:chart:12", 0)
	if err != nil {
		t.Fatal(err)
	}
	checkTrackCatalogQualities(t, chart.Tracks, want)
	playlist, err := client.Playlist(t.Context(), "mg:playlist:123", 0)
	if err != nil {
		t.Fatal(err)
	}
	checkTrackCatalogQualities(t, playlist.Tracks, want)
	if calls != 4 {
		t.Fatalf("request count = %d, want 4", calls)
	}
}
