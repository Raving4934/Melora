package catalog

import (
	"net/http"
	"slices"
	"testing"

	"melora/internal/model"
)

func TestTXCatalogQualitiesAcrossSongLists(t *testing.T) {
	lossless := txTestSong(txTestMID, 3)
	lossless["file"] = map[string]any{
		"media_mid": txTestMediaMID, "size_128mp3": 1200, "size_flac": "8200", "size_hires": "0",
	}
	hires := txTestSong("00000000000002", 2)
	hires["file"] = map[string]any{
		"media_mid": txTestMediaMID, "size_320mp3": "3100", "size_flac": -1, "size_hires": 17000,
	}
	unknown := txTestSong("00000000000001", 1)
	unknown["file"] = map[string]any{
		"media_mid": txTestMediaMID, "size_128mp3": true, "size_320mp3": "?", "size_flac": 0, "size_hires": nil,
	}
	rows := []any{lossless, hires, unknown}
	calls := 0
	q := txTestClient(t, func(r txTestRPCRequest) any {
		calls++
		switch r.Req.Method {
		case "GetDetail":
			return map[string]any{"data": map[string]any{"topId": 26, "title": "热歌榜", "totalNum": len(rows)}, "songInfoList": rows}
		case "uniform_get_Dissinfo":
			return map[string]any{"dirinfo": map[string]any{"id": "123", "title": "公开歌单"}, "songlist": rows, "total_song_num": len(rows), "hasmore": 0}
		default:
			t.Fatalf("unexpected request for catalog badge: %s", r.Req.Method)
			return nil
		}
	})
	rpc := q.client
	q.client = txTestDoer(func(r *http.Request) (*http.Response, error) {
		if r.URL.Path != "/soso/fcgi-bin/client_search_cp" {
			return rpc.Do(r)
		}
		txCheckGuestSearch(t, r)
		calls++
		first := txGuestSong(txTestMID, 3)
		second := txGuestSong("00000000000002", 2)
		third := txGuestSong("00000000000001", 1)
		second["size128"], second["size320"], second["sizeflac"], second["size_hires"] = 0, "3100", 0, 17000
		third["size128"], third["sizeflac"] = true, 0
		return txGuestSearchResponse(1, 3, first, second, third), nil
	})
	check := func(entry string, got []model.Track, err error) {
		t.Helper()
		if err != nil || len(got) != len(rows) {
			t.Fatalf("%s: tracks=%v, error=%v", entry, got, err)
		}
		want := [][]string{{"128k", "flac"}, {"320k", "flac24bit"}, nil}
		for i, track := range got {
			if !slices.Equal(track.CatalogQualities, want[i]) || len(track.Qualities) != 0 || track.CanDownload {
				t.Errorf("%s row %d: catalog=%v, want %v; capabilities=%v / download=%v", entry, i, track.CatalogQualities, want[i], track.Qualities, track.CanDownload)
			}
		}
	}
	search, err := q.Search(t.Context(), "测试", "track", 1)
	check("search", search.Tracks, err)
	chart, err := q.Chart(t.Context(), "tx:chart_26", 0)
	check("chart", chart.Tracks, err)
	playlist, err := q.Playlist(t.Context(), "tx:playlist_123", 0)
	check("playlist", playlist.Tracks, err)
	if calls != 3 {
		t.Fatalf("expected one request per list, got %d", calls)
	}
}
