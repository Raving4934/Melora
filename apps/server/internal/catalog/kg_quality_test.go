package catalog

import (
	"net/http"
	"slices"
	"strings"
	"testing"

	"melora/internal/model"
)

func TestKGCatalogQualitiesAcrossSongLists(t *testing.T) {
	rows := []any{
		map[string]any{
			"FileHash": kgTestHash(1), "SongName": "第一首", "Audioid": 1001,
			"FileSize": "3000", "HQFileHash": kgTestHash(101), "HQFileSize": 5000,
			"SQFileHash": kgTestHash(201), "SQFileSize": "0",
			"ResFileHash": kgTestHash(301),
		},
		map[string]any{
			"hash": kgTestHash(2), "songname": "第二首", "audio_id": 1002,
			"filesize": 8000, "sqhash": kgTestHash(202), "sqfilesize": "9200",
			"hash_high": strings.Repeat("0", 32), "filesize_high": 15000,
		},
		map[string]any{
			"hash": kgTestHash(3), "songname": "第三首", "audio_id": 1003,
			"filesize": -1, "filesize_high": 30000,
		},
		map[string]any{
			"hash": kgTestHash(4), "songname": "第四首", "audio_id": 1004,
			"filesize": 8000, "hash_high": kgTestHash(304), "filesize_high": "16000",
		},
	}
	calls := 0
	k := NewKG(kgTestDoer(func(r *http.Request) (*http.Response, error) {
		calls++
		switch r.URL.Path {
		case "/song_search_v2":
			return kgTestResponse(kgTestAPI(map[string]any{"total": len(rows), "lists": rows})), nil
		case "/rank/list":
			charts := []any{map[string]any{"rankid": 22, "rankname": "热歌榜"}}
			return kgTestResponse(map[string]any{"rank": map[string]any{"list": charts}}), nil
		case "/api/v3/special/info":
			return kgTestResponse(kgTestAPI(kgTestPlaylist(23))), nil
		case "/api/v3/special/song", "/api/v3/rank/song":
			return kgTestResponse(kgTestAPI(map[string]any{"total": len(rows), "info": rows})), nil
		default:
			t.Fatalf("unexpected request for catalog badge: %s", r.URL.Path)
			return nil, nil
		}
	}))
	check := func(entry string, got []model.Track, err error) {
		t.Helper()
		if err != nil || len(got) != len(rows) {
			t.Fatalf("%s: tracks=%v, error=%v", entry, got, err)
		}
		want := [][]string{{"128k", "320k"}, {"128k", "flac"}, nil, {"128k", "flac24bit"}}
		for i, track := range got {
			if !slices.Equal(track.CatalogQualities, want[i]) || len(track.Qualities) != 0 || track.CanDownload {
				t.Errorf("%s row %d: catalog=%v, want %v; capabilities=%v / download=%v", entry, i, track.CatalogQualities, want[i], track.Qualities, track.CanDownload)
			}
		}
	}
	search, err := k.Search(t.Context(), "测试", "track", 1)
	check("search", search.Tracks, err)
	chart, err := k.Chart(t.Context(), "kg:chart_22", 0)
	check("chart", chart.Tracks, err)
	playlist, err := k.Playlist(t.Context(), "kg:playlist_23", 0)
	check("playlist", playlist.Tracks, err)
	if calls != 5 {
		t.Fatalf("expected only the existing list requests, got %d", calls)
	}
}
