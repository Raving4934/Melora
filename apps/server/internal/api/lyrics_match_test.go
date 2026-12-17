package api

import (
	"bytes"
	"context"
	"encoding/json"
	"net/http"
	"os"
	"path/filepath"
	"testing"

	"melora/internal/catalog"
	"melora/internal/model"
	"melora/internal/provider"
)

type matchLyricsCatalogFixture struct {
	platformFixture
	track    model.Track
	lyrics   catalog.Lyrics
	searches int
}

func (f *matchLyricsCatalogFixture) Track(context.Context, string) (model.Track, error) {
	return f.track, nil
}

func (f *matchLyricsCatalogFixture) Search(context.Context, string, string, int) (catalog.SearchResult, error) {
	f.searches++
	return catalog.SearchResult{Tracks: []model.Track{f.track}}, nil
}

func (f *matchLyricsCatalogFixture) Lyrics(context.Context, string) (catalog.Lyrics, error) {
	return f.lyrics, nil
}

func TestLyricsQueryMatchesTimedWordsOnlyOnExplicitRequest(t *testing.T) {
	s, _, _ := liveSetup(t, "")
	own := &matchLyricsCatalogFixture{
		track:  model.Track{ID: "tx:song", ProviderID: "tx", Title: "测试歌", Artist: "歌手", Duration: 220},
		lyrics: catalog.Lyrics{Lines: []catalog.LyricLine{{Time: 1, Text: "原词"}}, Source: "扣扣"},
	}
	alternative := &matchLyricsCatalogFixture{
		track:  model.Track{ID: "wy:10", ProviderID: "wy", Title: own.track.Title, Artist: own.track.Artist, Duration: own.track.Duration},
		lyrics: catalog.Lyrics{Lines: []catalog.LyricLine{{Time: 1, Text: "字", Words: []catalog.LyricWord{{Time: 1, End: 2, Text: "字"}}}}, Source: "网抑云"},
	}
	s.live.Catalog = catalog.NewRegistry(map[string]catalog.Adapter{"tx": own, "wy": alternative})
	const path = "/api/v1/tracks/tx:song/lyrics"
	for _, tc := range []struct {
		query    string
		text     string
		words    int
		searches int
	}{
		{"", "原词", 0, 0},
		{"?match=words", "字", 1, 1},
		{"", "原词", 0, 1},
	} {
		res := request(s, "GET", path+tc.query, nil, nil)
		assertStatus(t, res, 200)
		var got catalog.Lyrics
		if err := json.Unmarshal(res.Body.Bytes(), &got); err != nil {
			t.Fatal(err)
		}
		if len(got.Lines) != 1 || got.Lines[0].Text != tc.text || len(got.Lines[0].Words) != tc.words ||
			alternative.searches != tc.searches {
			t.Fatalf("query %q yielded %+v, searches=%d", tc.query, got, alternative.searches)
		}
	}
}

func TestLocalLyricsMatchingIndependentOfMetadataAndReadOnly(t *testing.T) {
	fixture, db, dir := setup(t, "")
	cfg := fixture.cfg
	cfg.MusicRoot = dir
	path := filepath.Join(dir, "歌手 - 同步")
	audio := musicWave()
	lyrics := []byte("[00:00.01]<00:00.01>同<00:00.20>步<00:00.50>\n")
	for ext, data := range map[string][]byte{".wav": audio, ".lrc": lyrics} {
		if err := os.WriteFile(path+ext, data, 0600); err != nil {
			t.Fatal(err)
		}
	}
	s, err := New(cfg, db, fixture.demo, nil)
	if err != nil {
		t.Fatal(err)
	}
	defer s.Close()
	adapter := &matchLyricsCatalogFixture{track: model.Track{ID: "wy:101", ProviderID: "wy", Title: "同步", Artist: "歌手", Duration: 1}}
	s.live = &provider.Live{Catalog: catalog.NewRegistry(map[string]catalog.Adapter{"wy": adapter})}
	settings, library := s.musicSnapshot()
	tracks, err := library.List(t.Context(), false)
	if err != nil || len(tracks) != 1 || settings.AutoComplete {
		t.Fatalf("setup %v %v", tracks, err)
	}
	url := localMusicPath + "/" + tracks[0].ID
	got := musicRequest[catalog.Lyrics](t, s, url+"/lyrics", nil)
	if len(got.Lines) != 1 || len(got.Lines[0].Words) != 2 || got.Lines[0].Text != "同步" {
		t.Fatalf("lost timing %+v", got)
	}
	if meta := musicRequest[any](t, s, url+"/match", nil); meta != nil || adapter.searches != 0 {
		t.Fatalf("disabled metadata search %v", meta)
	}
	if found := musicRequest[model.Track](t, s, url+"/match?purpose=lyrics", nil); found.ID != adapter.track.ID || adapter.searches != 1 {
		t.Fatalf("unexpected match %+v", found)
	}
	for ext, data := range map[string][]byte{".wav": audio, ".lrc": lyrics} {
		if actual, err := os.ReadFile(path + ext); err != nil || !bytes.Equal(actual, data) {
			t.Fatalf("%s was modified: %v", ext, err)
		}
	}
	if err := os.Remove(path + ".wav"); err != nil {
		t.Fatal(err)
	}
	assertStatus(t, request(s, "GET", url+"/match?purpose=lyrics", nil, nil), http.StatusNotFound)
	if adapter.searches != 1 {
		t.Fatal("stale file must not be looked up")
	}
}
