package api

import (
	"encoding/json"
	"fmt"
	"io"
	"net/http"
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
