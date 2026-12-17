package catalog

import (
	"encoding/json"
	"errors"
	"net/http"
	"slices"
	"testing"
)

func TestWYPlaylistPagesUseRawPositionsAndRestoreTrackOrder(t *testing.T) {
	const count = 307
	refs := make([]any, count)
	embedded := make([]any, wyPlaylistBatch)
	for index := range refs {
		refs[index] = map[string]any{"id": index + 1}
		if index < len(embedded) {
			embedded[index] = modernSong(index + 1)
		}
	}
	refs[100] = map[string]any{"id": 100}
	refs[101] = map[string]any{"id": "invalid"}
	refs[199] = map[string]any{"id": 300}
	refs[201] = map[string]any{"id": "202"}
	var detailCalls int
	var batches [][]int
	client := NewWY(doerFunc(func(r *http.Request) (*http.Response, error) {
		switch r.URL.Path {
		case "/api/v6/playlist/detail":
			detailCalls++
			return response(map[string]any{"code": 200, "playlist": map[string]any{
				"id": 99, "name": "大歌单", "description": "来自上游", "trackCount": count, "tracks": embedded, "trackIds": refs,
			}}), nil
		case "/api/song/detail":
			var requested []int
			if err := json.Unmarshal([]byte(r.URL.Query().Get("ids")), &requested); err != nil {
				t.Fatal(err)
			}
			batches = append(batches, requested)
			songs := []any{modernSong(9999)}
			// 上游不返回 103，且返回顺序与歌单相反。
			for i := len(requested) - 1; i >= 0; i-- {
				n := requested[i]
				if n != 103 {
					songs = append(songs, modernSong(n))
				}
			}
			return response(map[string]any{"code": 200, "songs": songs}), nil
		default:
			t.Fatal(r.URL)
			return nil, nil
		}
	}))

	expected := []int{}
	for n := 1; n <= count; n++ {
		switch n {
		case 101, 102, 103:
			continue
		case 200:
			expected = append(expected, 300)
		case 300:
			continue
		default:
			expected = append(expected, n)
		}
	}
	actual := []string{}
	for page, next := range []int{100, 200, 300, 0} {
		got, err := client.Playlist(t.Context(), "wy:99", page*wyPlaylistBatch)
		if err != nil || got.TrackCount != count || got.NextOffset != next || got.Description != "来自上游" {
			t.Fatalf("page %d: tracks=%d total=%d next=%d description=%q err=%v",
				page+1, len(got.Tracks), got.TrackCount, got.NextOffset, got.Description, err)
		}
		for _, track := range got.Tracks {
			actual = append(actual, track.ID)
		}
	}
	if detailCalls != 1 || len(batches) != 3 || len(batches[0]) != 98 || len(batches[1]) != 99 || len(batches[2]) != 7 {
		t.Fatalf("unexpected detail fetches: list=%d, songs=%v", detailCalls, batches)
	}
	want := make([]string, 0, len(expected))
	for _, n := range expected {
		want = append(want, id(int64(n)))
	}
	if !slices.Equal(actual, want) {
		t.Fatalf("want list order %v, got %v", want, actual)
	}
	if _, unknown := client.tracks["wy:9999"]; unknown {
		t.Fatal("unrequested song polluted metadata")
	}
	if info, err := client.MusicInfo(t.Context(), "wy:307"); err != nil || info["albumName"] != "V6 album" {
		t.Fatalf("last batch did not retain metadata: %v %v", info, err)
	}
	for _, invalid := range []int{-1, count, count + 100} {
		if _, err := client.Playlist(t.Context(), "wy:99", invalid); !errors.Is(err, ErrInput) {
			t.Fatalf("offset %d: got %v, want ErrInput", invalid, err)
		}
	}
	if detailCalls != 1 || len(batches) != 3 {
		t.Fatal("invalid offsets fetched extra data")
	}
}

func TestWYPlaylistFirstPageFillsInGapsInInlineTracks(t *testing.T) {
	var detailIDs []int
	client := NewWY(doerFunc(func(r *http.Request) (*http.Response, error) {
		if r.URL.Path == "/api/v6/playlist/detail" {
			return response(map[string]any{"code": 200, "result": map[string]any{
				"id": 99, "name": "歌单", "trackCount": 4,
				"trackIds": []any{map[string]int{"id": 4}, map[string]int{"id": 3}, map[string]int{"id": 2}, map[string]int{"id": 1}},
				"tracks":   []any{modernSong(3), modernSong(1), modernSong(9999)},
			}}), nil
		}
		if r.URL.Path != "/api/song/detail" {
			t.Fatal(r.URL)
		}
		if err := json.Unmarshal([]byte(r.URL.Query().Get("ids")), &detailIDs); err != nil {
			t.Fatal(err)
		}
		return response(map[string]any{"code": 200, "songs": []any{modernSong(2), modernSong(4)}}), nil
	}))
	got, err := client.Playlist(t.Context(), "wy:99", 0)
	if err != nil || got.TrackCount != 4 || got.NextOffset != 0 || len(got.Tracks) != 4 {
		t.Fatalf("incomplete playlist: %+v %v", got, err)
	}
	if !slices.Equal(detailIDs, []int{4, 2}) {
		t.Fatalf("should only fetch missing embedded metadata: %v", detailIDs)
	}
	for i, track := range got.Tracks {
		if want := id(int64(4 - i)); track.ID != want {
			t.Fatalf("row %d: got %s, want %s", i, track.ID, want)
		}
	}
}

func TestWYPlaylistCanContinueAfterAnUnavailablePage(t *testing.T) {
	refs := make([]map[string]int, 201)
	embedded := make([]any, 100)
	for i := range refs {
		refs[i] = map[string]int{"id": i + 1}
		if i < len(embedded) {
			embedded[i] = modernSong(i + 1)
		}
	}
	fail := true
	client := NewWY(doerFunc(func(r *http.Request) (*http.Response, error) {
		if r.URL.Path == "/api/v6/playlist/detail" {
			return response(map[string]any{"code": 200, "playlist": map[string]any{
				"id": 99, "name": "歌单", "trackCount": len(refs), "trackIds": refs, "tracks": embedded,
			}}), nil
		}
		if r.URL.Query().Get("ids") == "[201]" {
			return response(map[string]any{"code": 200, "songs": []any{modernSong(201)}}), nil
		}
		if fail {
			fail = false
			return response(map[string]any{"code": 503}), nil
		}
		return response(map[string]any{"code": 200, "songs": []any{}}), nil
	}))
	first, err := client.Playlist(t.Context(), "wy:99", 0)
	if err != nil || len(first.Tracks) != 100 || first.NextOffset != 100 {
		t.Fatalf("first page failed: %d %d %v", len(first.Tracks), first.NextOffset, err)
	}
	if _, err := client.Playlist(t.Context(), "wy:99", first.NextOffset); !errors.Is(err, ErrUnavailable) {
		t.Fatalf("upstream failure became terminal page: %v", err)
	}
	middle, err := client.Playlist(t.Context(), "wy:99", first.NextOffset)
	if err != nil || len(middle.Tracks) != 0 || middle.NextOffset != 200 {
		t.Fatalf("unavailable tracks stopped pagination: %d %d %v", len(middle.Tracks), middle.NextOffset, err)
	}
	last, err := client.Playlist(t.Context(), "wy:99", middle.NextOffset)
	if err != nil || len(last.Tracks) != 1 || last.Tracks[0].ID != "wy:201" || last.NextOffset != 0 {
		t.Fatalf("last track lost: %+v %v", last, err)
	}
}
