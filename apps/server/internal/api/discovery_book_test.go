package api

import (
	"context"
	"net/http"
	"testing"

	"melora/internal/catalog"
	"melora/internal/model"
	"melora/internal/provider"
)

type chapterRecommendationCatalog struct {
	*scopedRecommendationFixture
	catalog.BookAdapter
}

func TestDiscoverySeparatesFavoriteAndSinglePlayChaptersFromMusic(t *testing.T) {
	for _, from := range []string{"favorite", "single_play"} {
		t.Run(from, func(t *testing.T) {
			s, fixtures := scopedRecommendations(t)
			adapters := make(map[string]catalog.Adapter, len(fixtures))
			for id, fixture := range fixtures {
				adapters[id] = fixture
			}
			adapters["kw"] = chapterRecommendationCatalog{
				scopedRecommendationFixture: fixtures["kw"],
				BookAdapter:                 catalog.NewKW(&verifiedChapterCatalog{}),
			}
			s.UseLiveSources(s.live.Sources, &provider.Live{Catalog: catalog.NewRegistry(adapters), Sources: s.live.Sources})
			assertStatus(t, request(s, http.MethodGet, "/api/v1/audiobooks/albums/kw:book_album_10250871", nil, nil), http.StatusOK)
			const chapterID = "kw:193883469"
			switch from {
			case "favorite":
				assertStatus(t, request(s, http.MethodPost, "/api/v1/library/favorites/tracks/"+chapterID, nil, nil), http.StatusOK)
			case "single_play":
				assertStatus(t, request(s, http.MethodPost, "/api/v1/library/history", map[string]string{"trackId": chapterID}, nil), http.StatusOK)
			}
			feed := discoveryTestFeed(t, s)
			if feed.Personalized {
				t.Fatal("audiobook narrator became a music preference seed:", feed.Tracks)
			}
		})
	}
}

func TestDiscoveryFiltersVerifiedChaptersFromPreviewAndPublicFill(t *testing.T) {
	s, fixtures := scopedRecommendations(t)
	chapter := model.Track{ID: "kw:123", ProviderID: "kw", Title: "第一集", Artist: "演播者", BookAlbumID: "991"}
	music := model.Track{ID: "wy:music", ProviderID: "wy", Title: "独立音乐", Artist: "音乐人"}
	fixtures["wy"].fresh = func(context.Context) ([]model.Track, error) {
		return []model.Track{chapter, music}, nil
	}
	fixtures["wy"].detail = func(context.Context) (model.Collection, error) {
		return model.Collection{ID: "wy:playlist_1", Tracks: []model.Track{chapter}}, nil
	}
	feed := discoveryTestFeed(t, s)
	if len(feed.NewTracks) != 1 || feed.NewTracks[0].ID != music.ID || len(feed.Tracks) != 1 || feed.Tracks[0].ID != music.ID {
		t.Fatalf("unexpected music candidates: featured=%v new=%v", feed.Tracks, feed.NewTracks)
	}
}
