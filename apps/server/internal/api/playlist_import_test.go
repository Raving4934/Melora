package api

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"slices"
	"strings"
	"testing"
	"time"

	"melora/internal/catalog"
	"melora/internal/model"
	"melora/internal/store"
)

func importTestTrack(n int) model.Track {
	return model.Track{ID: fmt.Sprintf("wy:%d", n), ProviderID: "wy", Title: fmt.Sprintf("歌曲%d", n), Artist: "歌手"}
}

func TestPlaylistImportCursorAndMerge(t *testing.T) {
	src := model.PlaylistSource{ID: "wy:999", Source: "wy", Value: "https://music.163.com/playlist?id=999"}
	local := model.Track{ID: "local:test", ProviderID: "local", Title: "本地"}
	old := model.UserPlaylist{ID: "my", Title: "自己改的标题", ImportSource: &src,
		Tracks:        []model.Track{importTestTrack(1), local, importTestTrack(2)},
		LastSyncedIDs: []string{"wy:1", "wy:2", "wy:3"}, ExcludedImportedIDs: []string{"wy:3"}, LocallyAddedIDs: []string{local.ID}}
	for _, scenario := range []string{"complete", "blocked", "duplicate", "unavailable", "wrong", "loop", "changed", "excerpt"} {
		t.Run(scenario, func(t *testing.T) {
			var offsets []int
			page := func(ctx context.Context, id string, offset int) (model.Collection, error) {
				offsets = append(offsets, offset)
				p := model.Collection{ID: id, ProviderID: "wy", Title: "来源", TrackCount: 5}
				switch offset {
				case 0:
					p.Tracks = []model.Track{importTestTrack(3), importTestTrack(4)}
					p.NextOffset = 2
				case 2:
					p.Tracks = []model.Track{importTestTrack(2), importTestTrack(5)}
					p.NextOffset = 4
					switch scenario {
					case "excerpt":
						p.Incomplete = true
					case "blocked":
						p.Tracks = p.Tracks[:1]
					case "duplicate":
						p.Tracks[1] = importTestTrack(2)
					case "unavailable":
						return model.Collection{}, catalog.ErrUnavailable
					case "wrong":
						p.ID = "wy:123"
					case "loop":
						p.NextOffset = 2
					case "changed":
						p.TrackCount = 8
					}
				case 4:
					p.Tracks = []model.Track{importTestTrack(6)}
				default:
					t.Fatal(offset)
				}
				return p, nil
			}
			r, partial, err := readImportPages(t.Context(), page, src)
			if scenario == "wrong" {
				if !errors.Is(err, errWrongPlaylist) {
					t.Fatal(err)
				}
				return
			}
			if err != nil || partial != (scenario != "complete") {
				t.Fatal(partial, err)
			}
			if (scenario == "complete" || scenario == "blocked" || scenario == "duplicate") && !slices.Equal(offsets, []int{0, 2, 4}) {
				t.Fatal(offsets)
			}
			merged, err := mergePlaylist(old, src, r, partial)
			if err != nil || merged.Title != old.Title {
				t.Fatal(merged, err)
			}
			var ids []string
			for _, tr := range merged.Tracks {
				ids = append(ids, tr.ID)
			}
			if !partial {
				if !slices.Equal(ids, []string{"wy:4", "wy:2", "wy:5", "wy:6", local.ID}) {
					t.Fatal(ids)
				}
			} else if !slices.Equal(ids[:3], []string{"wy:1", local.ID, "wy:2"}) || slices.Contains(ids, "wy:3") || !slices.Contains(merged.LastSyncedIDs, "wy:1") || merged.SyncWarning == "" {
				t.Fatal(merged)
			}
		})
	}
}

func readPreview(t *testing.T, s *Server, input map[string]string) importPreview {
	t.Helper()
	w := request(s, "POST", importPreviewPath, input, nil)
	assertStatus(t, w, 200)
	var p importPreview
	if err := json.Unmarshal(w.Body.Bytes(), &p); err != nil || p.Token == "" {
		t.Fatal(err, w.Body.String())
	}
	return p
}

func TestPlaylistImportAPI(t *testing.T) {
	s, _, _ := liveSetup(t, "")
	ctx := t.Context()
	for _, body := range []map[string]string{{}, {"source": "https://example.org/playlist/999"}, {"source": "wy:999", "playlistId": "local:1"}, {"source": "wy:999", "title": "伪造"}} {
		assertStatus(t, request(s, "POST", importPreviewPath, body, nil), 400)
	}
	source := map[string]string{"source": "分享歌单 https://music.163.com/#/playlist?id=999&userid=12。"}
	exp := readPreview(t, s, source)
	s.imports.mu.Lock()
	s.imports.previews[0].expires = time.Now().Add(-time.Second)
	s.imports.mu.Unlock()
	playlistErrorCode(t, request(s, "POST", importBase+"/commit", map[string]string{"token": exp.Token}, nil), 409, "preview_expired")
	preview := readPreview(t, s, source)
	if preview.Total != 1 || preview.AddedCount != 1 || preview.Partial || preview.Source.ID != "wy:999" || strings.Contains(preview.Source.Value, "userid") {
		t.Fatal(preview)
	}
	if lists, err := s.store.UserPlaylists(ctx); err != nil || len(lists) != 0 {
		t.Fatal(lists, err)
	}
	commit := importBase + "/commit"
	body := map[string]any{"token": preview.Token}
	playlistErrorCode(t, request(s, "POST", commit, body, &http.Cookie{Name: sessionCookie, Value: "other"}), 409, "preview_expired")
	saved := playlistResponse(t, request(s, "POST", commit, body, nil), 200)
	if saved.ImportSource == nil || saved.Tracks[0].ID != "wy:123" || saved.LastSyncedAt == "" {
		t.Fatal(saved)
	}
	playlistErrorCode(t, request(s, "POST", commit, body, nil), 409, "preview_expired")
	again := readPreview(t, s, map[string]string{"source": "wy:999"})
	if len(again.Duplicates) != 1 || again.Duplicates[0].ID != saved.ID {
		t.Fatal(again)
	}
	body = map[string]any{"token": again.Token}
	playlistErrorCode(t, request(s, "POST", commit, body, nil), 409, "duplicate_source")
	body["copy"] = true
	if copied := playlistResponse(t, request(s, "POST", commit, body, nil), 200); copied.ID == saved.ID {
		t.Fatal("not a copy")
	}
	update := readPreview(t, s, map[string]string{"playlistId": saved.ID})
	if update.Changed || update.AddedCount != 0 || update.RemovedCount != 0 {
		t.Fatal(update)
	}
	if _, err := s.store.UpdateUserPlaylist(ctx, saved.ID, "我修改的歌单", ""); err != nil {
		t.Fatal(err)
	}
	playlistErrorCode(t, request(s, "POST", commit, map[string]string{"token": update.Token}, nil), 409, "playlist_changed")
	if got, _ := s.store.UserPlaylist(ctx, saved.ID); got.Title != "我修改的歌单" {
		t.Fatal(got)
	}
}

func TestPlaylistImportAutoUpdate(t *testing.T) {
	s, _, _ := liveSetup(t, "")
	ctx := t.Context()
	get := func() model.UserPlaylist {
		lists, err := s.store.UserPlaylists(ctx)
		if err != nil || len(lists) != 1 {
			t.Fatal(err, lists)
		}
		p, err := s.store.UserPlaylist(ctx, lists[0].ID)
		if err != nil {
			t.Fatal(err)
		}
		return p
	}
	if enabled, err := s.store.PlaylistAutoUpdate(ctx); err != nil || enabled {
		t.Fatal(enabled, err)
	}
	src := model.PlaylistSource{ID: "wy:999", Source: "wy", Value: "https://music.163.com/playlist?id=999"}
	p, err := s.store.SavePlaylistImport(ctx, model.UserPlaylist{Title: "旧歌单", ImportSource: &src, Tracks: []model.Track{importTestTrack(2)}, LastSyncedIDs: []string{"wy:2"}})
	if err != nil {
		t.Fatal(err)
	}
	path := importBase + "/settings"
	assertStatus(t, request(s, "PATCH", path, map[string]bool{"enabled": true}, nil), 200)
	deadline := time.Now().Add(4 * time.Second)
	for get().LastAttemptAt == "" && time.Now().Before(deadline) {
		time.Sleep(10 * time.Millisecond)
	}
	current := get()
	if current.ID != p.ID || current.LastSyncedAt == "" || len(current.Tracks) != 1 || current.Tracks[0].ID != "wy:123" || playlistDue(current, time.Now().Add(23*time.Hour)) || !playlistDue(current, time.Now().Add(25*time.Hour)) {
		t.Fatal(current)
	}
	assertStatus(t, request(s, "PATCH", path, map[string]bool{"enabled": false}, nil), 200)
	if enabled, err := s.store.PlaylistAutoUpdate(ctx); err != nil || enabled || s.imports.cancel != nil {
		t.Fatal(enabled, err)
	}
	current.LastAttemptAt = ""
	current.ImportSource = &model.PlaylistSource{ID: "wy:1234", Value: "https://music.163.com/playlist?id=1234", Source: "wy"}
	if _, err := s.store.SavePlaylistImport(ctx, current); err != nil {
		t.Fatal(err)
	}
	s.updatePlaylist(ctx, current.ID)
	failed := get()
	if failed.SyncWarning == "" || failed.LastAttemptAt == "" || failed.LastSyncedAt != current.LastSyncedAt || failed.TrackCount != 1 {
		t.Fatal(failed)
	}
}

func TestPlaylistBatchValidationAndCapacity(t *testing.T) {
	s, db, _ := setupUserPlaylists(t, "")
	p := createAPIPlaylist(t, s)
	songs := s.demo.Tracks()
	path := userPlaylistsPath + "/" + p.ID + "/tracks"
	w := request(s, "POST", path, map[string]any{"trackIds": []string{songs[0].ID, "demo:unknown"}}, nil)
	assertStatus(t, w, 404)
	if got, _ := db.UserPlaylist(t.Context(), p.ID); got.TrackCount != 0 {
		t.Fatal(got)
	}
	got := playlistResponse(t, request(s, "POST", path, map[string]any{"trackIds": []string{songs[1].ID, songs[0].ID, songs[1].ID}}, nil), 200)
	if got.TrackCount != 2 || got.Tracks[0].ID != songs[1].ID {
		t.Fatal(got)
	}
	ids := make([]string, store.MaxUserPlaylistTracks)
	for i := range ids {
		ids[i] = songs[i%2].ID
	}
	assertStatus(t, request(s, "POST", path, map[string]any{"trackIds": ids}, nil), 200)
}

func TestPlaylistImportRestoreAndExclusions(t *testing.T) {
	s, _, _ := liveSetup(t, "")
	row := map[string]any{
		"id": "android-import", "name": "旧歌单", "description": "保留说明",
		"importSource":   map[string]string{"source": "wy", "value": "https://music.163.com/playlist?id=999"},
		"songs":          []map[string]any{{"source": "wy", "songmid": "456", "name": "手动添加", "singer": "歌手", "interval": "03:20"}},
		"lastSyncedUids": []string{"wy_123"}, "excludedImportedUids": []string{"wy_123"}, "locallyAddedUids": []string{"wy_456"},
	}
	p := playlistResponse(t, request(s, "POST", importBase+"/restore", row, nil), 200)
	if p.TrackCount != 1 || p.Description != "保留说明" || p.ImportSource.ID != "wy:999" || p.Tracks[0].ID != "wy:456" || !slices.Equal(p.ExcludedImportedIDs, []string{"wy:123"}) {
		t.Fatal(p)
	}
	again := playlistResponse(t, request(s, "POST", importBase+"/restore", row, nil), 200)
	if again.ID != p.ID || again.TrackCount != 1 {
		t.Fatal(again)
	}
	preview := readPreview(t, s, map[string]string{"playlistId": p.ID})
	if preview.AddedCount != 0 || preview.RemovedCount != 0 || preview.Total != 1 || preview.Tracks[0].ID != "wy:456" {
		t.Fatal(preview)
	}
	row["id"] = "android-legacy"
	delete(row, "excludedImportedUids")
	delete(row, "locallyAddedUids")
	legacy := playlistResponse(t, request(s, "POST", importBase+"/restore", row, nil), 200)
	if !slices.Equal(legacy.ExcludedImportedIDs, []string{"wy:123"}) || !slices.Equal(legacy.LocallyAddedIDs, []string{"wy:456"}) {
		t.Fatal(legacy)
	}
	if next := readPreview(t, s, map[string]string{"playlistId": legacy.ID}); next.Total != 1 || next.Tracks[0].ID != "wy:456" {
		t.Fatal(next)
	}
	row["id"] = "android-explicit-empty"
	row["excludedImportedUids"] = []string{}
	row["locallyAddedUids"] = []string{}
	explicit := playlistResponse(t, request(s, "POST", importBase+"/restore", row, nil), 200)
	if len(explicit.ExcludedImportedIDs) != 0 || len(explicit.LocallyAddedIDs) != 0 {
		t.Fatal(explicit)
	}
	row["importSource"] = map[string]string{"source": "wy", "value": "https://example.org/playlist?id=999"}
	playlistErrorCode(t, request(s, "POST", importBase+"/restore", row, nil), 400, "invalid_playlist_source")
}

func TestPlaylistImportPrivacyAndLiveOnly(t *testing.T) {
	s, _, _ := liveSetup(t, strings.Repeat("a", 32))
	for _, route := range []string{"/restore", "/preview", "/commit", "/settings"} {
		method := "POST"
		if route == "/settings" {
			method = "PATCH"
		}
		assertStatus(t, request(s, method, importBase+route, map[string]string{"source": "wy:999"}, nil), 401)
	}
	demo, _, _ := setup(t, "")
	assertStatus(t, request(demo, "POST", importPreviewPath, map[string]string{"source": "wy:999"}, nil), 422)
}

func TestPlaylistImportKeepsChapterAndRemoteSongWithSameRID(t *testing.T) {
	src := model.PlaylistSource{Source: "kw", ID: "kw:playlist_12", Value: "https://www.kuwo.cn/playlist_detail/12"}
	chapter := model.Track{ID: "kw:1", ProviderID: "kw", Title: "章节", BookAlbumID: "88"}
	old := model.UserPlaylist{ID: "my", Tracks: []model.Track{chapter, importTestTrack(7)}, LastSyncedIDs: []string{"kw:1", "wy:7"}}
	song := chapter
	song.BookAlbumID = ""
	song.Title = "歌曲"
	p, err := mergePlaylist(old, src, model.Collection{Tracks: []model.Track{song}}, false)
	if err != nil || len(p.Tracks) != 2 || p.Tracks[0].Title != "歌曲" || p.Tracks[1].BookAlbumID != "88" || p.SyncWarning != "" || len(p.LocallyAddedIDs) != 1 || p.LocallyAddedIDs[0] != "kw:1@88" {
		t.Fatal(err, p)
	}
}

func TestPlaylistImportPageLimit(t *testing.T) {
	src := model.PlaylistSource{ID: "wy:999", Source: "wy"}
	for _, total := range []int{10000, 10001} {
		read := func(_ context.Context, id string, offset int) (model.Collection, error) {
			c := model.Collection{ID: id, ProviderID: src.Source, TrackCount: total}
			end := min(total, offset+100)
			for i := offset; i < end; i++ {
				c.Tracks = append(c.Tracks, importTestTrack(i+1))
			}
			if end < total {
				c.NextOffset = end
			}
			return c, nil
		}
		result, partial, err := readImportPages(t.Context(), read, src)
		if err != nil || partial != (total > 10000) || len(result.Tracks) != 10000 || result.Tracks[9999].ID != "wy:10000" {
			t.Fatal(total, len(result.Tracks), partial, err)
		}
	}
}

func TestPlaylistImportFirstShortLinkUpdateRetainsMembers(t *testing.T) {
	ref := model.PlaylistSource{Source: "wy", Value: "https://163cn.tv/example"}
	old := model.UserPlaylist{ID: "my", ImportSource: &ref, Tracks: []model.Track{importTestTrack(1)}, LastSyncedIDs: []string{"wy:1"}}
	resolved := ref
	resolved.ID = "wy:999"
	p, err := mergePlaylist(old, resolved, model.Collection{Tracks: []model.Track{importTestTrack(2)}}, false)
	if err != nil || p.SyncWarning == "" || len(p.Tracks) != 2 || p.Tracks[0].ID != "wy:1" || p.ImportSource.ID != "wy:999" {
		t.Fatal(p, err)
	}
}

func TestPlaylistImportIgnoresKuwoCoverHostRotation(t *testing.T) {
	src := model.PlaylistSource{ID: "kw:playlist_2", Source: "kw", Value: "https://www.kuwo.cn/playlist_detail/2"}
	track := model.Track{ID: "kw:2", ProviderID: "kw", Title: "测试", CoverURL: "https://img2.kuwo.cn/star/albumcover/120/test.jpg"}
	old := model.UserPlaylist{ID: "my", ImportSource: &src, Tracks: []model.Track{track}, LastSyncedIDs: []string{track.ID}}
	for _, partial := range []bool{false, true} {
		for _, cover := range []string{"https://img4.kuwo.cn/star/albumcover/120/test.jpg", "https://img4.kuwo.cn/star/albumcover/120/new.jpg"} {
			next := track
			next.CoverURL = cover
			p, err := mergePlaylist(old, src, model.Collection{Tracks: []model.Track{next}}, partial)
			if err != nil || playlistChanged(old, p) != strings.HasSuffix(cover, "new.jpg") {
				t.Fatal(err, p)
			}
		}
	}
}
