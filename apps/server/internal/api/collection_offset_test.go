package api

import (
	"context"
	"encoding/json"
	"net/http"
	"testing"

	"melora/internal/catalog"
	"melora/internal/model"
)

type collectionPages struct{ platformFixture }

func (p *collectionPages) Playlist(ctx context.Context, id string, offset int) (model.Collection, error) {
	return p.Chart(ctx, id, offset)
}

func (p *collectionPages) Chart(_ context.Context, id string, offset int) (model.Collection, error) {
	c := model.Collection{ID: id, ProviderID: p.id, Title: "分页", TrackCount: 300}
	switch offset {
	case 0:
		c.NextOffset = 100
		c.Tracks = []model.Track{{ID: "kg:first", Title: "首曲", ProviderID: p.id}}
	case 100: // 本批全被过滤，也要按平台返回的原始位置继续
		c.NextOffset = 200
	case 200:
		c.Tracks = []model.Track{{ID: "kg:last", Title: "末曲", ProviderID: p.id}}
	default:
		return model.Collection{}, catalog.ErrInput
	}
	return c, nil
}

func TestCollectionDetailOffsets(t *testing.T) {
	s, _, _ := liveSetup(t, "")
	s.live.Catalog = catalog.NewRegistry(map[string]catalog.Adapter{"kg": &collectionPages{platformFixture{id: "kg"}}})
	for _, path := range []string{"/api/v1/playlists/kg:playlist_1", "/api/v1/charts/kg:chart_1"} {
		for _, test := range []struct {
			query string
			next  int
			track string
		}{
			{"", 100, "kg:first"}, {"?offset=0", 100, "kg:first"}, {"?offset=100", 200, ""}, {"?offset=200", 0, "kg:last"},
		} {
			w := request(s, http.MethodGet, path+test.query, nil, nil)
			assertStatus(t, w, http.StatusOK)
			var got model.Collection
			if err := json.Unmarshal(w.Body.Bytes(), &got); err != nil || got.TrackCount != 300 || got.NextOffset != test.next ||
				test.track == "" && len(got.Tracks) != 0 || test.track != "" && (len(got.Tracks) != 1 || got.Tracks[0].ID != test.track) {
				t.Fatalf("%s%s: %+v, %v", path, test.query, got, err)
			}
		}
		for _, value := range []string{"", "-1", "1.5", "100&offset=0", "2147483648", "51"} {
			assertStatus(t, request(s, http.MethodGet, path+"?offset="+value, nil, nil), http.StatusBadRequest)
		}
	}
}

func TestCollectionPreviewsDoNotPersistPageOffsets(t *testing.T) {
	s, _, _ := liveSetup(t, "")
	s.live.Catalog = catalog.NewRegistry(map[string]catalog.Adapter{"kg": &collectionPages{platformFixture{id: "kg"}}})
	const path = "/api/v1/library/favorites/playlists"
	assertStatus(t, request(s, http.MethodPost, path+"/kg:playlist_1", nil, nil), http.StatusOK)
	favorites := request(s, http.MethodGet, path, nil, nil)
	assertStatus(t, favorites, http.StatusOK)
	var items []model.Collection
	if err := json.Unmarshal(favorites.Body.Bytes(), &items); err != nil || len(items) != 1 || items[0].TrackCount != 300 || items[0].NextOffset != 0 || len(items[0].Tracks) != 0 {
		t.Fatalf("favorites: %+v, %v", items, err)
	}
	preview := request(s, http.MethodGet, "/api/v1/charts/featured?source=kg", nil, nil)
	assertStatus(t, preview, http.StatusOK)
	var result chartShowcaseResponse
	if err := json.Unmarshal(preview.Body.Bytes(), &result); err != nil || len(result.Items) != 1 || result.Items[0].NextOffset != 0 || len(result.Items[0].Tracks) != 1 {
		t.Fatalf("preview: %+v, %v", result, err)
	}
	const chart = "/api/v1/charts/kg:chart_1"
	preview = request(s, http.MethodGet, chart+"?preview=1", nil, nil)
	assertStatus(t, preview, http.StatusOK)
	var single model.Collection
	if err := json.Unmarshal(preview.Body.Bytes(), &single); err != nil || single.TrackCount != 300 || single.NextOffset != 0 ||
		len(single.Tracks) != 1 || single.Tracks[0].ID != "kg:first" {
		t.Fatalf("single preview: %+v, %v", single, err)
	}
	for _, query := range []string{"?preview=", "?preview=1&offset=100", "?preview=1&preview=1"} {
		assertStatus(t, request(s, http.MethodGet, chart+query, nil, nil), http.StatusBadRequest)
	}
}
