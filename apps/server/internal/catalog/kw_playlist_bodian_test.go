package catalog

import (
	"fmt"
	"net/http"
	"reflect"
	"strconv"
	"testing"
)

func TestKWBodianPlaylistPreservesRawOffsetsWhenSongsAreHidden(t *testing.T) {
	const id = "kw:playlist_bodian_4_82"
	var requestedPages []int
	private := false
	client := NewKW(doerFunc(func(r *http.Request) (*http.Response, error) {
		query := r.URL.Query()
		if r.URL.Host != kwBodianHost || r.Header.Get("Plat") != "h5" || len(query.Get("reqId")) != 32 ||
			query.Get("source") != "4" || r.Header.Get("Cookie") != "" {
			t.Fatalf("unexpected public request: %v", r.URL)
		}
		switch r.URL.Path {
		case "/api/service/playlist/info/82":
			privateValue := 0
			if private {
				privateValue = 1
			}
			return response(map[string]any{"code": 200, "data": map[string]any{
				"id": 82, "name": "波点歌单", "creatorName": "歌手", "musicCount": 601, "isPrivate": privateValue,
			}}), nil
		case "/api/service/playlist/82/musicList":
			page, err := strconv.Atoi(query.Get("pn"))
			if query.Get("rn") != "300" || err != nil || page < 1 || page > 3 {
				t.Fatal("unexpected pagination query", query)
			}
			requestedPages = append(requestedPages, page)
			rows := []map[string]any{}
			for n := (page-1)*300 + 1; n <= min(page*300, 601); n++ {
				if n == 301 {
					continue
				}
				rows = append(rows, map[string]any{"id": n, "name": fmt.Sprintf("歌曲 %d", n), "duration": 123})
			}
			return response(map[string]any{"code": 200, "data": map[string]any{
				"pageNum": page, "pageSize": 300, "total": 601, "list": rows,
			}}), nil
		default:
			t.Fatal("unexpected adapter route", r.URL)
			return nil, ErrUnavailable
		}
	}))
	for i, want := range []struct{ tracks, next int }{{300, 300}, {299, 600}, {1, 0}} {
		got, err := client.Playlist(t.Context(), id, i*300)
		if err != nil || got.ID != id || got.TrackCount != 601 || got.NextOffset != want.next || len(got.Tracks) != want.tracks {
			t.Errorf("page %d returned %q total %d next %d songs %d, %v", i+1, got.ID, got.TrackCount, got.NextOffset, len(got.Tracks), err)
		}
	}
	private = true
	if _, err := client.Playlist(t.Context(), id, 0); err == nil {
		t.Fatal("private source metadata accepted")
	}
	if !reflect.DeepEqual(requestedPages, []int{1, 2, 3}) {
		t.Fatal("unexpected requests", requestedPages)
	}
}
