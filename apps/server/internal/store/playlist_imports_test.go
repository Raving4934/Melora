package store

import (
	"errors"
	"fmt"
	"path/filepath"
	"reflect"
	"slices"
	"strings"
	"testing"
	"time"

	"melora/internal/davsync"
	"melora/internal/model"
)

func TestImportedPlaylistStorageAndManualChanges(t *testing.T) {
	ctx := t.Context()
	path := filepath.Join(t.TempDir(), "import.db")
	db, err := Open(path)
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	if enabled, err := db.PlaylistAutoUpdate(ctx); err != nil || enabled {
		t.Fatalf("默认设置 %v %v", enabled, err)
	}
	if err := db.SetPlaylistAutoUpdate(ctx, true); err != nil {
		t.Fatal(err)
	}
	first, second, manual := playlistTrack("wy:1"), playlistTrack("wy:2"), playlistTrack("local:33")
	first.ProviderID, second.ProviderID, manual.ProviderID = "wy", "wy", "local"
	now := time.Now().UTC()
	p, err := db.SavePlaylistImport(ctx, model.UserPlaylist{
		Title: "在线导入", Tracks: []model.Track{first, second},
		ImportSource:  &model.PlaylistSource{Source: "wy", Value: "https://music.163.com/playlist?id=42", ID: "wy:42"},
		LastSyncedIDs: []string{first.ID, second.ID}, LastSyncedAt: now.Format(time.RFC3339Nano),
		LastAttemptAt: now.Format(time.RFC3339Nano),
	})
	if err != nil {
		t.Fatal(err)
	}
	preview := p
	p, err = db.AddUserPlaylistTracks(ctx, p.ID, []model.Track{second, manual, manual})
	if err != nil || len(p.Tracks) != 3 || !slices.Equal(p.LocallyAddedIDs, []string{manual.ID}) {
		t.Fatalf("批量追加 %v %v", p.Tracks, err)
	}
	if _, err := db.SavePlaylistImport(ctx, preview); !errors.Is(err, ErrPlaylistConflict) {
		t.Fatal("旧预览覆盖了手动追加", err)
	}
	if err := db.RecordPlaylistAttempt(ctx, p.ID, preview.UpdatedAt, now.Format(time.RFC3339Nano), "旧回执"); !errors.Is(err, ErrPlaylistConflict) {
		t.Fatal(err)
	}
	p, err = db.RemoveUserPlaylistTrack(ctx, p.ID, first.ID)
	if err != nil || !slices.Equal(p.ExcludedImportedIDs, []string{first.ID}) {
		t.Fatal(p.ExcludedImportedIDs, err)
	}
	p, err = db.AddUserPlaylistTracks(ctx, p.ID, []model.Track{first})
	if err != nil || len(p.ExcludedImportedIDs) != 0 || !slices.Equal(p.LocallyAddedIDs, []string{manual.ID}) {
		t.Fatal(p.ExcludedImportedIDs, p.LocallyAddedIDs, err)
	}
	version := p.UpdatedAt
	if err := db.RecordPlaylistAttempt(ctx, p.ID, version, now.Add(time.Second).Format(time.RFC3339Nano), "暂时未读全"); err != nil {
		t.Fatal(err)
	}
	summaries, err := db.UserPlaylists(ctx)
	if err != nil || len(summaries) != 1 || summaries[0].SyncWarning != "暂时未读全" ||
		summaries[0].UpdatedAt != version || summaries[0].Tracks != nil || summaries[0].LastSyncedIDs != nil || summaries[0].ImportSource == nil {
		t.Fatal(summaries, err)
	}
	p.LastAttemptAt = now.Add(2 * time.Second).Format(time.RFC3339Nano)
	p.LastSyncedAt = p.LastAttemptAt
	p, err = db.SavePlaylistImport(ctx, p)
	if err != nil || p.UpdatedAt != version || p.SyncWarning != "" || p.LastAttemptAt != p.LastSyncedAt {
		t.Fatal(p.UpdatedAt, p.LastAttemptAt, p.LastSyncedAt, p.SyncWarning, err)
	}
	db.Close()
	db, err = Open(path)
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	assertPlaylistUnchanged(t, db, p)
	if enabled, err := db.PlaylistAutoUpdate(ctx); err != nil || !enabled {
		t.Fatal(enabled, err)
	}
	if err := db.DeleteUserPlaylist(ctx, p.ID); err != nil {
		t.Fatal(err)
	}
	var orphaned int
	if err := db.db.QueryRowContext(ctx, "SELECT COUNT(*) FROM user_playlist_imports").Scan(&orphaned); err != nil || orphaned != 0 {
		t.Fatal(orphaned, err)
	}
}

func TestImportedPlaylistDAVRoundTripAtLimit(t *testing.T) {
	ctx, db := t.Context(), playlistStore(t)
	p := model.UserPlaylist{
		Title: "万首歌单", ImportSource: &model.PlaylistSource{Source: "kw", Value: "https://www.kuwo.cn/playlist_detail/42"},
		Tracks: make([]model.Track, MaxUserPlaylistTracks), LastSyncedIDs: make([]string, MaxUserPlaylistTracks),
		ExcludedImportedIDs: []string{"kw:10001"}, LocallyAddedIDs: []string{"kw:3"},
	}
	for i := range p.Tracks {
		id := fmt.Sprintf("kw:%d", i+1)
		p.Tracks[i] = model.Track{ID: id, ProviderID: "kw", Title: fmt.Sprintf("歌曲 %d", i+1)}
		p.LastSyncedIDs[i] = id
	}
	if _, err := db.SavePlaylistImport(ctx, p); err != nil {
		t.Fatal(err)
	}
	rows, err := db.DAVSnapshot(ctx)
	if err != nil || len(rows["playlists"]) != 1 {
		t.Fatal(err)
	}
	row := rows["playlists"][0]
	row["description"] = "离线备份描述"
	receiver := playlistStore(t)
	got, err := receiver.RestoreImportedPlaylist(ctx, row)
	if err != nil || got.TrackCount != MaxUserPlaylistTracks || got.Tracks[MaxUserPlaylistTracks-1].ID != "kw:10000" ||
		got.Description != "离线备份描述" || got.ImportSource == nil || got.ImportSource.ID != "kw:playlist_42" ||
		!reflect.DeepEqual(membershipOf(p), membershipOf(got)) {
		t.Fatalf("恢复 %d 首，来源 %v，错误 %v", got.TrackCount, got.ImportSource, err)
	}
	again, err := receiver.RestoreImportedPlaylist(ctx, row)
	if err != nil || again.ID != got.ID || again.UpdatedAt != got.UpdatedAt {
		t.Fatal(again.ID, again.UpdatedAt, err)
	}
	row["id"] = "separate-backup"
	row["songs"] = []davsync.Row{}
	row["lastSyncedUids"] = []string{strings.Repeat("a", 1025)}
	if _, err := receiver.RestoreImportedPlaylist(ctx, row); !errors.Is(err, ErrInvalidPlaylistImport) {
		t.Fatal(err)
	}
	row["lastSyncedUids"] = []string{}
	row["importSource"] = davsync.Row{"source": "kw", "value": "https://unrelated.example/playlist_detail/42"}
	if _, err := receiver.RestoreImportedPlaylist(ctx, row); !errors.Is(err, ErrInvalidPlaylistImport) {
		t.Fatal(err)
	}
	row["importSource"] = davsync.Row{"source": "kw", "value": "https://www.kuwo.cn/playlist_detail/43"}
	copy, err := receiver.RestoreImportedPlaylist(ctx, row)
	if err != nil || copy.ID == got.ID || copy.Title != got.Title || copy.ImportSource.ID != "kw:playlist_43" {
		t.Fatal("同名备份覆盖了原歌单", copy.ID, copy.ImportSource, err)
	}
	row["id"] = got.ID
	if _, err := receiver.RestoreImportedPlaylist(ctx, row); !errors.Is(err, ErrPlaylistConflict) {
		t.Fatal("相同 ID 的备份更改了来源绑定", err)
	}
	assertPlaylistUnchanged(t, receiver, got)
}

func TestDAVImportedPlaylistUpdateProtectsUnpublishedEdits(t *testing.T) {
	ctx, db := t.Context(), playlistStore(t)
	before := davsync.Row{"id": "android-v1", "name": "同步歌单",
		"importSource":   davsync.Row{"source": "kw", "value": "https://www.kuwo.cn/playlist_detail/42"},
		"lastSyncedUids": []string{"kw_81", "kw_82"},
		"songs":          []davsync.Row{davTestSong("kw", "81", "第一首"), davTestSong("kw", "82", "第二首")},
	}
	p, err := db.RestoreImportedPlaylist(ctx, before)
	if err != nil {
		t.Fatal(err)
	}
	local := playlistTrack("local:123")
	local.ProviderID = "local"
	p, err = db.AddUserPlaylistTracks(ctx, p.ID, []model.Track{local})
	if err != nil {
		t.Fatal(err)
	}
	out, err := db.DAVSnapshot(ctx)
	if err != nil {
		t.Fatal(err)
	}
	expected := davsync.ImportedPlaylistSignature(out["playlists"][0])
	next := davsync.Row{"id": before["id"], "name": "安卓标题不覆盖网页",
		"importSource":   before["importSource"],
		"lastSyncedUids": []string{"kw_82", "kw_83"},
		"songs":          []davsync.Row{davTestSong("kw", "82", "第二首"), davTestSong("kw", "83", "第三首")},
	}
	update := davsync.ImportedPlaylistUpdate{Expected: expected, Next: next}
	if _, err := db.MergeDAVRecords(ctx, nil, update); err != nil {
		t.Fatal(err)
	}
	got, err := db.UserPlaylist(ctx, p.ID)
	if err != nil || got.TrackCount != 3 || got.Title != p.Title || got.Tracks[0].ID != "kw:82" ||
		!slices.ContainsFunc(got.Tracks, func(track model.Track) bool { return track.ID == local.ID }) ||
		!slices.Equal(got.LastSyncedIDs, []string{"kw:82", "kw:83"}) {
		t.Fatal(got, err)
	}
	if _, err := db.MergeDAVRecords(ctx, nil, update); !errors.Is(err, ErrPlaylistConflict) {
		t.Fatal("迟到的同步回执覆盖新基线", err)
	}
	assertPlaylistUnchanged(t, db, got)
}
