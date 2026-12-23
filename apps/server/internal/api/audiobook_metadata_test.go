package api

import (
	"context"
	"encoding/json"
	"io"
	"net/http"
	"net/url"
	"path/filepath"
	"strings"
	"testing"

	"melora/internal/catalog"
	"melora/internal/lxruntime"
	"melora/internal/lxsource"
	"melora/internal/model"
	"melora/internal/provider"
)

type sparseChapterCatalog struct {
	details      int
	sameAlbumRow bool
	otherBook    bool
	ridFailure   bool
}

func (c *sparseChapterCatalog) Do(r *http.Request) (*http.Response, error) {
	var payload string
	switch {
	case r.URL.Path == "/api/www/album/albumInfo":
		payload = `{"code":200,"data":{"albumid":10250871,"album":"测试有声节目","artist":"测试播音员","total":1,"musicList":[{"rid":193883469,"name":"第001集"}]}}`
	case r.URL.Query().Get("show_series_listen") == "1":
		payload = `{"total":"1","albumlist":[{"albumid":"10250871","name":"测试有声节目"}]}`
	case r.URL.Query().Get("rid") == "MUSIC_193883469":
		c.details++
		if c.ridFailure {
			return &http.Response{StatusCode: 503, Body: http.NoBody, Header: http.Header{}, Request: r}, nil
		}
		payload = `{"total":"1","abslist":[{"MUSICRID":"MUSIC_193883469","SONGNAME":"第001集","ARTIST":"测试播音员","ALBUM":"测试有声节目","ALBUMID":"10250871","DURATION":"1500"}]}`
		if c.otherBook {
			payload = strings.ReplaceAll(payload, "10250871", "99999")
		}
		if c.sameAlbumRow {
			payload = `{"total":"1","abslist":[{"MUSICRID":"MUSIC_193883469","SONGNAME":"第001集","ARTIST":"测试播音员","ALBUMID":"10250871","DURATION":"1500"}]}`
		}
	case r.URL.Query().Get("ft") == "music" && r.URL.Query().Get("all") == "第001集":
		payload = `{"total":"1","abslist":[{"MUSICRID":"MUSIC_193883469","SONGNAME":"第001集"}]}`
		if c.sameAlbumRow {
			payload = `{"total":"1","abslist":[{"MUSICRID":"MUSIC_193883469","SONGNAME":"第001集","ALBUM":"测试有声节目","ALBUMID":"10250871"}]}`
		}
	default:
		return &http.Response{StatusCode: 502, Body: http.NoBody, Header: http.Header{}}, nil
	}
	return &http.Response{StatusCode: 200, Body: io.NopCloser(strings.NewReader(payload)), Header: http.Header{}, Request: r}, nil
}

type chapterInputSource struct {
	needFullInfo bool
	calls        int
}

func (*chapterInputSource) Inspect(context.Context, string, lxruntime.Options) (lxruntime.Descriptor, error) {
	return lxruntime.Descriptor{Status: true, Sources: map[string]lxruntime.Source{
		"kw": {Name: "KW", Type: "music", Actions: []string{"musicUrl"}, Qualitys: []string{"128k"}},
	}}, nil
}
func (r *chapterInputSource) Invoke(_ context.Context, _, _, _ string, args map[string]any, _ lxruntime.Options) (json.RawMessage, error) {
	r.calls++
	track := args["musicInfo"].(map[string]any)
	id, _ := track["albumId"].(string)
	if id != "10250871" || track["songmid"] != "193883469" ||
		r.needFullInfo && (track["singer"] != "测试播音员" || track["interval"] != "25:00") {
		return nil, lxruntime.ErrScript
	}
	return json.RawMessage(`"https://8.8.8.8/chapter.mp3"`), nil
}

func TestKuwoChapterRefinesSparseMetadataOnlyWhenResolutionNeedsIt(t *testing.T) {
	for _, tc := range []struct {
		name                           string
		full, otherBook, detailFailure bool
		status, detailCalls, invokes   int
	}{
		{"source needs metadata", true, false, false, 200, 1, 2},
		{"RID-only source plays immediately", false, false, false, 200, 0, 1},
		{"exact RID belongs to a different book", true, true, false, 502, 1, 1},
		{"detail lookup fails", true, false, true, 502, 1, 1},
	} {
		t.Run(tc.name, func(t *testing.T) {
			s, db, _ := setup(t, "")
			fixture := &sparseChapterCatalog{otherBook: tc.otherBook, ridFailure: tc.detailFailure}
			source := &chapterInputSource{needFullInfo: tc.full}
			sources, err := lxsource.New(filepath.Join(t.TempDir(), "sources"), source)
			if err != nil {
				t.Fatal(err)
			}
			defer sources.Close()
			if _, _, err = sources.Import(t.Context(), "chapter.js", []byte("// use verified chapter details"), nil); err != nil {
				t.Fatal(err)
			}
			useCatalog := func() {
				live := &provider.Live{Sources: sources, Catalog: catalog.NewRegistry(map[string]catalog.Adapter{"kw": catalog.NewKW(fixture)})}
				s.UseLiveSources(sources, live)
			}
			useCatalog()
			assertStatus(t, request(s, "GET", "/api/v1/audiobooks/albums/kw:book_album_10250871?page=1", nil, nil), 200)
			const play = "/api/v1/tracks/kw:193883469/play-info?quality=128k"
			assertStatus(t, request(s, "GET", play, nil, nil), tc.status)
			if fixture.details != tc.detailCalls || source.calls != tc.invokes {
				t.Fatalf("details=%d, script attempts=%d", fixture.details, source.calls)
			}
			if tc.status == 200 && tc.full {
				useCatalog()
				assertStatus(t, request(s, "GET", play, nil, nil), 200)
				if fixture.details != 1 || source.calls != 3 {
					t.Fatalf("reopening reused stale details; details=%d, script attempts=%d", fixture.details, source.calls)
				}
			}
			if tc.status == 200 {
				var info model.PlayInfo
				const key = "kw:193883469@10250871"
				w := request(s, "GET", "/api/v1/tracks/"+url.PathEscape(key)+"/play-info?quality=128k", nil, nil)
				assertStatus(t, w, 200)
				if err := json.Unmarshal(w.Body.Bytes(), &info); err != nil || info.TrackID != key {
					t.Fatalf("chapter response %+v %v", info, err)
				}
			}
			saved, err := db.CatalogMetadata(t.Context(), "kw:193883469")
			if err != nil || saved.Track.BookAlbumID != "10250871" || saved.MusicInfo["albumId"] != "10250871" ||
				tc.status != 200 && (saved.Track.Duration != 0 || saved.Track.Artist != "") {
				t.Fatalf("unexpected stored chapter: %+v %v", saved, err)
			}
		})
	}
}

func TestIncompleteKuwoListsPreserveChapterPlaybackMetadata(t *testing.T) {
	for _, tc := range []struct {
		name         string
		needFullInfo bool
		legacySparse bool
		sameAlbumRow bool
	}{
		{name: "warm and persisted detail are kept", needFullInfo: true},
		{name: "RID-only playback works without existing detail"},
		{name: "RID-only playback recovers a former sparse record marked complete", legacySparse: true},
		{name: "same-album partial rows combine the verified artist, duration and album name", needFullInfo: true, sameAlbumRow: true},
	} {
		t.Run(tc.name, func(t *testing.T) {
			s, db, _ := setup(t, "")
			fixture := &sparseChapterCatalog{sameAlbumRow: tc.sameAlbumRow}
			sources, err := lxsource.New(filepath.Join(t.TempDir(), "sources"), &chapterInputSource{needFullInfo: tc.needFullInfo})
			if err != nil {
				t.Fatal(err)
			}
			defer sources.Close()
			if _, _, err = sources.Import(t.Context(), "chapter.js", []byte("// use chapter RID and album collection"), nil); err != nil {
				t.Fatal(err)
			}
			useCatalog := func() {
				live := &provider.Live{Sources: sources, Catalog: catalog.NewRegistry(map[string]catalog.Adapter{"kw": catalog.NewKW(fixture)})}
				live.Catalog.SetMetadataStore(db)
				s.UseLiveSources(sources, live)
			}
			useCatalog()
			const play = "/api/v1/tracks/kw:193883469/play-info?quality=128k"
			const album = "/api/v1/audiobooks/albums/kw:book_album_10250871?page=1"
			search := func() {
				w := request(s, "GET", "/api/v1/search?source=kw&type=track&q="+url.QueryEscape("第001集")+"&page=1", nil, nil)
				assertStatus(t, w, 200)
				if !strings.Contains(w.Body.String(), "kw:193883469") {
					t.Fatal("the chapter RID was missing from the sparse music search")
				}
			}
			expectedDetails := 0
			if tc.legacySparse {
				old := model.CatalogMetadata{
					Track:     model.Track{ID: "kw:193883469", ProviderID: "kw", Title: "第001集"},
					MusicInfo: map[string]any{"source": "kw", "songmid": "193883469", "albumId": ""},
				}
				if err := db.SaveCatalogMetadata(t.Context(), []model.CatalogMetadata{old}); err != nil {
					t.Fatal(err)
				}
				assertStatus(t, request(s, "GET", "/api/v1/tracks/kw:193883469", nil, nil), 200)
			}
			if tc.needFullInfo {
				assertStatus(t, request(s, "GET", play, nil, nil), 200)
				expectedDetails++
			}
			assertStatus(t, request(s, "GET", album, nil, nil), 200)
			search()
			assertStatus(t, request(s, "GET", play, nil, nil), 200)
			if tc.sameAlbumRow {
				item, err := db.CatalogMetadata(t.Context(), "kw:193883469")
				if err != nil || item.Partial || item.Track.Album != "测试有声节目" ||
					item.Track.Duration != 1500 || item.Track.Artist != "测试播音员" {
					t.Fatalf("missing merged playback fields: %+v, %v", item, err)
				}
			}
			useCatalog()
			search()
			assertStatus(t, request(s, "GET", play, nil, nil), 200)
			assertStatus(t, request(s, "GET", album, nil, nil), 200)
			assertStatus(t, request(s, "GET", play, nil, nil), 200)
			if fixture.details != expectedDetails {
				t.Fatalf("detail calls=%d, expected %d", fixture.details, expectedDetails)
			}
		})
	}
}

type verifiedChapterCatalog struct{ sparseChapterCatalog }

func (c *verifiedChapterCatalog) Do(r *http.Request) (*http.Response, error) {
	const row = `{"rid":193883469,"name":"第001集","artist":"测试播音员","album":"测试有声节目","albumid":10250871,"duration":1500}`
	var payload string
	switch {
	case r.URL.Path == "/api/www/album/albumInfo":
		payload = `{"code":200,"data":{"albumid":10250871,"album":"测试有声节目","total":1,"musicList":[` + row + `]}}`
	case r.URL.Query().Get("ft") == "music" && r.URL.Query().Get("all") == "第001集":
		payload = `{"total":1,"abslist":[` + row + `]}`
	default:
		return c.sparseChapterCatalog.Do(r)
	}
	return &http.Response{StatusCode: 200, Body: io.NopCloser(strings.NewReader(payload)), Header: http.Header{}, Request: r}, nil
}

type unrelatedChapterCatalog struct {
	catalog.Adapter
	searches int
}

func (*unrelatedChapterCatalog) Track(context.Context, string) (model.Track, error) {
	return model.Track{ID: "tx:other", ProviderID: "tx", Title: "第001集", Artist: "测试播音员", Duration: 1500, Album: "不同的节目"}, nil
}

func (*unrelatedChapterCatalog) MusicInfo(context.Context, string) (map[string]any, error) {
	return map[string]any{"source": "tx", "songmid": "other", "albumName": "不同的节目"}, nil
}

func (c *unrelatedChapterCatalog) Search(ctx context.Context, _, _ string, _ int) (catalog.SearchResult, error) {
	c.searches++
	track, err := c.Track(ctx, "")
	return catalog.SearchResult{Tracks: []model.Track{track}, Total: 1}, err
}

type unrelatedChapterSource struct{}

func (unrelatedChapterSource) Inspect(context.Context, string, lxruntime.Options) (lxruntime.Descriptor, error) {
	return lxruntime.Descriptor{Status: true, Sources: map[string]lxruntime.Source{
		"tx": {Name: "TX", Type: "music", Actions: []string{"musicUrl"}, Qualitys: []string{"128k"}},
	}}, nil
}

func (unrelatedChapterSource) Invoke(context.Context, string, string, string, map[string]any, lxruntime.Options) (json.RawMessage, error) {
	return json.RawMessage(`"https://8.8.8.8/other-program.mp3"`), nil
}

func TestKuwoChapterDoesNotFallbackToUnrelatedMusicAfterSearchOrRestart(t *testing.T) {
	s, db, _ := setup(t, "")
	sources, err := lxsource.New(filepath.Join(t.TempDir(), "sources"), unrelatedChapterSource{})
	if err != nil {
		t.Fatal(err)
	}
	defer sources.Close()
	if _, _, err = sources.Import(t.Context(), "other.js", []byte("// TX source"), nil); err != nil {
		t.Fatal(err)
	}
	kw := &verifiedChapterCatalog{}
	tx := &unrelatedChapterCatalog{}
	useCatalog := func() {
		live := &provider.Live{Catalog: catalog.NewRegistry(map[string]catalog.Adapter{"kw": catalog.NewKW(kw), "tx": tx}), Sources: sources}
		s.UseLiveSources(sources, live)
	}
	useCatalog()
	assertStatus(t, request(s, "PATCH", "/api/v1/settings", map[string]bool{"autoSwitchSource": true}, nil), 200)
	assertStatus(t, request(s, "GET", "/api/v1/audiobooks/albums/kw:book_album_10250871?page=1", nil, nil), 200)
	for range 2 {
		// 音乐搜索返回相同 RID 的完整字段。它无法取消已核实的章节身份。
		assertStatus(t, request(s, "GET", "/api/v1/search?source=kw&type=track&q="+url.QueryEscape("第001集")+"&page=1", nil, nil), 200)
		result := request(s, "GET", "/api/v1/tracks/kw:193883469/play-info?quality=128k", nil, nil)
		assertStatus(t, result, 502)
		m, err := db.CatalogMetadata(t.Context(), "kw:193883469")
		if err != nil || m.Track.BookAlbumID != "10250871" || tx.searches != 0 {
			t.Fatalf("chapter=%+v, cross-platform searches=%d, err=%v", m.Track, tx.searches, err)
		}
		useCatalog()
	}
}

type chapterLyricsCatalog struct{ verifiedChapterCatalog }

func (c *chapterLyricsCatalog) Do(r *http.Request) (*http.Response, error) {
	if r.URL.Path != "/newh5/singles/songinfoandlrc" {
		return c.verifiedChapterCatalog.Do(r)
	}
	payload := `{"status":200,"data":{"songinfo":{"musicrId":"MUSIC_193883469"},"lrclist":[]}}`
	return &http.Response{StatusCode: 200, Body: io.NopCloser(strings.NewReader(payload)), Header: http.Header{}, Request: r}, nil
}

type unrelatedChapterLyrics struct{ unrelatedChapterCatalog }

func (*unrelatedChapterLyrics) Lyrics(context.Context, string) (catalog.Lyrics, error) {
	return catalog.Lyrics{Lines: []catalog.LyricLine{{Time: 1, Text: "同名音乐的歌词"}}, Source: "扣扣"}, nil
}

func TestVerifiedChapterNoLongerUsesPreviouslyCachedMusicLyrics(t *testing.T) {
	s, _, _ := setup(t, "")
	tx := &unrelatedChapterLyrics{}
	registry := catalog.NewRegistry(map[string]catalog.Adapter{"kw": catalog.NewKW(&chapterLyricsCatalog{}), "tx": tx})
	s.UseLiveSources(nil, &provider.Live{Catalog: registry})
	const lyrics = "/api/v1/tracks/kw:193883469/lyrics"
	// 只查原 RID 时，它尚未被识别为章节。普通曲目仍可使用跨平台歌词。
	first := request(s, "GET", lyrics, nil, nil)
	assertStatus(t, first, 200)
	if tx.searches != 1 || !strings.Contains(first.Body.String(), "同名音乐的歌词") {
		t.Fatalf("missing music fallback control, searches=%d body=%s", tx.searches, first.Body.String())
	}
	assertStatus(t, request(s, "GET", "/api/v1/audiobooks/albums/kw:book_album_10250871?page=1", nil, nil), 200)
	assertStatus(t, request(s, "GET", lyrics, nil, nil), 404)
	if tx.searches != 1 {
		t.Fatalf("verified chapter triggered music fallback: %d searches", tx.searches)
	}
}

func TestSameRIDMusicAndChapterStaySeparateAcrossCatalogAndLibrary(t *testing.T) {
	for _, reverse := range []bool{false, true} {
		s, db, _ := setup(t, "")
		reopen := func() {
			registry := catalog.NewRegistry(map[string]catalog.Adapter{"kw": catalog.NewKW(&verifiedChapterCatalog{})})
			s.UseLiveSources(nil, &provider.Live{Catalog: registry})
		}
		reopen()
		const rid = "kw:193883469"
		const key = rid + "@10250871"
		const album = "/api/v1/audiobooks/albums/kw:book_album_10250871?page=1"
		song := model.CatalogMetadata{Track: model.Track{ID: rid, ProviderID: "kw", Title: "同号歌曲", Album: "歌曲专辑", Artist: "歌手", Duration: 202}, MusicInfo: map[string]any{"source": "kw", "songmid": "193883469", "albumId": "876"}}
		if reverse {
			assertStatus(t, request(s, "GET", album, nil, nil), 200)
		}
		if err := db.SaveCatalogMetadata(t.Context(), []model.CatalogMetadata{song}); err != nil {
			t.Fatal(err)
		}
		if !reverse {
			assertStatus(t, request(s, "GET", album, nil, nil), 200)
		}
		for range 2 {
			for id, want := range map[string]string{rid: "同号歌曲", key: "第001集"} {
				w := request(s, "GET", "/api/v1/tracks/"+url.PathEscape(id), nil, nil)
				assertStatus(t, w, 200)
				var tr model.Track
				if json.Unmarshal(w.Body.Bytes(), &tr) != nil || tr.Title != want || tr.ID != rid || model.TrackKey(tr) != id {
					t.Fatalf("id=%s reverse=%v got %+v", id, reverse, tr)
				}
				info, err := s.live.Catalog.MusicInfo(t.Context(), id)
				if err != nil || (info["albumId"] == "10250871") != (id == key) {
					t.Fatalf("music info %s %+v %v", id, info, err)
				}
			}
			reopen()
		}
		assertStatus(t, request(s, "POST", "/api/v1/library/history", map[string]string{"trackId": key, "kind": "audiobook", "contextId": "kw:book_album_9"}, nil), 400)
		const fav = "/api/v1/library/favorites/tracks/"
		for _, id := range []string{rid, key} {
			assertStatus(t, request(s, "POST", fav+url.PathEscape(id), nil, nil), 200)
			assertStatus(t, request(s, "POST", "/api/v1/library/history", map[string]string{"trackId": id}, nil), 200)
		}
		if tracks, err := db.FavoriteTracks(t.Context()); err != nil || len(tracks) != 2 {
			t.Fatalf("favorites %+v %v", tracks, err)
		}
		assertStatus(t, request(s, "DELETE", fav+url.PathEscape(key), nil, nil), 200)
		if tracks, err := db.FavoriteTracks(t.Context()); err != nil || len(tracks) != 1 || tracks[0].Title != "同号歌曲" {
			t.Fatalf("favorites %+v %v", tracks, err)
		}
		assertStatus(t, request(s, "POST", "/api/v1/library/history", map[string]string{"trackId": rid, "kind": "audiobook", "contextId": "kw:book_album_10250871"}, nil), 200)
		if entries, err := db.History(t.Context(), ""); err != nil || len(entries) != 2 || entries[0].Track.Title != "第001集" || entries[0].PlayCount != 2 || entries[1].PlayCount != 1 {
			t.Fatalf("history %+v %v", entries, err)
		}
	}
}

func TestChapterLookupRequiresMatchingParentOnColdStart(t *testing.T) {
	s, _, _ := setup(t, "")
	source := &sparseChapterCatalog{otherBook: true}
	registry := catalog.NewRegistry(map[string]catalog.Adapter{"kw": catalog.NewKW(source)})
	s.UseLiveSources(nil, &provider.Live{Catalog: registry})
	const path = "/api/v1/tracks/kw:193883469@10250871"
	assertStatus(t, request(s, "GET", path, nil, nil), 404)
	source.otherBook = false
	w := request(s, "GET", path, nil, nil)
	assertStatus(t, w, 200)
	var tr model.Track
	if json.Unmarshal(w.Body.Bytes(), &tr) != nil || tr.BookAlbumID != "10250871" || tr.ID != "kw:193883469" {
		t.Fatalf("unexpected chapter: %+v", tr)
	}
}
