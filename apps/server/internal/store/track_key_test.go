package store

import (
	"encoding/json"
	"path/filepath"
	"slices"
	"testing"

	"melora/internal/davsync"
	"melora/internal/model"
)

func sameNumberTracks() (model.Track, model.Track) {
	song := model.Track{ID: "kw:81", ProviderID: "kw", Title: "普通歌曲", Duration: 100}
	chapter := model.Track{ID: "kw:81", ProviderID: "kw", Title: "听书章节", BookAlbumID: "99", Duration: 300}
	return song, chapter
}

func TestNativeHistoryKeepsSameNumberSongAndChapter(t *testing.T) {
	ctx, db := t.Context(), playlistStore(t)
	song, chapter := sameNumberTracks()
	if err := db.AddHistory(ctx, song, model.HistoryKindTrack, "", 0); err != nil {
		t.Fatal(err)
	}
	// 与旧客户端一样只传播放上下文，不要求原曲目 payload 带章节专辑。
	playable := chapter
	playable.BookAlbumID = ""
	if err := db.AddHistory(ctx, playable, model.HistoryKindAudiobook, "kw:book_album_99", 0); err != nil {
		t.Fatal(err)
	}
	for range 2 {
		if err := db.RecordHistoryOutcome(ctx, model.TrackKey(chapter), "chapter-end", 0, 280_000, true); err != nil {
			t.Fatal(err)
		}
	}
	if err := db.RecordHistoryOutcome(ctx, model.TrackKey(song), "song-end", 0, 1000, false); err != nil {
		t.Fatal(err)
	}
	music, err := db.History(ctx, model.HistoryKindTrack)
	if err != nil || len(music) != 1 || model.TrackKey(music[0].Track) != song.ID || music[0].Track.Title != song.Title {
		t.Fatalf("同号歌曲丢失或内容错配: %+v %v", music, err)
	}
	books, err := db.History(ctx, model.HistoryKindAudiobook)
	if err != nil || len(books) != 1 || books[0].Track.ID != song.ID || books[0].Track.BookAlbumID != "99" {
		t.Fatalf("章节保留原编号和父书: %+v %v", books, err)
	}
	if music[0].PlayCount != 1 || music[0].SkipCount != 1 || music[0].ListenedMs != 1000 ||
		books[0].PlayCount != 1 || books[0].CompletedCount != 1 || books[0].ListenedMs != 280_000 {
		t.Fatalf("媒体间播放结局串写: %+v %+v", music, books)
	}
	out, err := db.DAVSnapshot(ctx)
	if err != nil || len(out["recents"]) != 2 {
		t.Fatalf("同号历史不能同时导出: %+v %v", out, err)
	}
	if _, err := db.MergeDAVRecords(ctx, davsync.Rows{"recents": out["recents"]}); err != nil {
		t.Fatal(err)
	}
	out, err = db.DAVSnapshot(ctx)
	if err != nil || len(out["recents"]) != 2 {
		t.Fatalf("同步补充历史与原生历史重复: %+v %v", out, err)
	}
}

func TestTrackFavoritesKeepSameNumberSongAndChapter(t *testing.T) {
	ctx, db := t.Context(), playlistStore(t)
	song, chapter := sameNumberTracks()
	for _, track := range []model.Track{song, chapter} {
		if err := db.FavoriteTrack(ctx, track, true); err != nil {
			t.Fatal(err)
		}
	}
	out, err := db.DAVSnapshot(ctx)
	if err != nil || len(out["favorites"]) != 2 {
		t.Fatalf("同号收藏不能同时导出: %+v %v", out, err)
	}
	peer := playlistStore(t)
	if added, err := peer.MergeDAVRecords(ctx, out); err != nil || added != 2 {
		t.Fatalf("同号收藏不能同时导入: %d %v", added, err)
	}
	if err := peer.FavoriteTrack(ctx, model.Track{ID: model.TrackKey(chapter)}, false); err != nil {
		t.Fatal(err)
	}
	tracks, err := peer.FavoriteTracks(ctx)
	if err != nil || len(tracks) != 1 || model.TrackKey(tracks[0]) != song.ID || tracks[0].Title != song.Title {
		t.Fatalf("取消收藏章节影响同号歌曲: %+v %v", tracks, err)
	}
}

func TestPlaylistRestoreAndEditsKeepSameNumberMembers(t *testing.T) {
	ctx, db := t.Context(), playlistStore(t)
	song := davTestSong("kw", "81", "普通歌曲")
	chapter := davTestSong("kw", "MUSIC_81", "听书章节")
	chapter["isBookChapter"], chapter["albumId"] = true, "99"
	backup := davsync.Row{
		"id": "music-and-chapters", "name": "我的歌单",
		"songs":            []davsync.Row{song, chapter},
		"importSource":     davsync.Row{"source": "kw", "value": "https://www.kuwo.cn/playlist_detail/42"},
		"lastSyncedUids":   []string{"kw_81"},
		"locallyAddedUids": []string{"kw_MUSIC_81"},
	}
	restored, err := db.RestoreImportedPlaylist(ctx, backup)
	if err != nil || len(restored.Tracks) != 2 || !slices.Equal(restored.LastSyncedIDs, []string{"kw:81"}) ||
		!slices.Equal(restored.LocallyAddedIDs, []string{"kw:81@99"}) {
		t.Fatalf("恢复同号成员及来源状态失败: %+v %v", restored, err)
	}
	out, err := db.DAVSnapshot(ctx)
	if err != nil || len(out["playlists"]) != 1 {
		t.Fatalf("备份恢复后不能导出: %+v %v", out, err)
	}
	remote := out["playlists"][0]
	if davsync.ImportedPlaylistSignature(remote) != davsync.ImportedPlaylistSignature(backup) {
		t.Fatalf("线格式往返改变了成员来源状态: %+v", remote)
	}
	remote["songs"] = []davsync.Row{chapter, song}
	if _, err := db.MergeDAVRecords(ctx, nil, davsync.ImportedPlaylistUpdate{
		Expected: davsync.ImportedPlaylistSignature(backup),
		Next:     remote,
	}); err != nil {
		t.Fatal(err)
	}
	updated, err := db.UserPlaylist(ctx, restored.ID)
	if err != nil || len(updated.Tracks) != 2 || model.TrackKey(updated.Tracks[0]) != "kw:81@99" {
		t.Fatalf("远端重排同号成员失败: %+v %v", updated, err)
	}
	updated, err = db.ReorderUserPlaylistTracks(ctx, restored.ID, []string{"kw:81", "kw:81@99"}, "")
	if err != nil || model.TrackKey(updated.Tracks[0]) != "kw:81" {
		t.Fatalf("本地重排同号成员失败: %+v %v", updated, err)
	}
	updated, err = db.RemoveUserPlaylistTrack(ctx, restored.ID, "kw:81@99")
	if err != nil || len(updated.Tracks) != 1 || model.TrackKey(updated.Tracks[0]) != "kw:81" || len(updated.LocallyAddedIDs) != 0 {
		t.Fatalf("删除章节误删同号歌曲或留下来源记录: %+v %v", updated, err)
	}
	for _, track := range restored.Tracks {
		if model.TrackKey(track) == "kw:81@99" {
			updated, err = db.AddUserPlaylistTracks(ctx, restored.ID, []model.Track{track})
			if err != nil || len(updated.Tracks) != 2 || !slices.Equal(updated.LocallyAddedIDs, []string{"kw:81@99"}) {
				t.Fatalf("新加入同号章节的来源状态异常: %+v %v", updated, err)
			}
		}
	}
}

func TestTrackKeyMigrationKeepsLegacyMediaAndOutcomes(t *testing.T) {
	ctx, path := t.Context(), filepath.Join(t.TempDir(), "v4.db")
	db, err := Open(path)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() {
		if db != nil {
			db.Close()
		}
	})
	song, chapter := sameNumberTracks()
	oldHistory := chapter
	oldHistory.BookAlbumID = ""
	playlist, err := db.CreateUserPlaylist(ctx, "旧歌单", "")
	if err != nil {
		t.Fatal(err)
	}
	chapterJSON, _ := json.Marshal(chapter)
	historyJSON, _ := json.Marshal(oldHistory)
	for _, legacy := range []struct {
		query string
		args  []any
	}{
		{"INSERT INTO favorite_tracks VALUES(?,?,?)", []any{chapter.ID, string(chapterJSON), 321}},
		{"INSERT INTO play_history(id,payload,played_at,kind,context_id,play_count,completed_count,listened_ms) VALUES(?,?,?,?,?,?,?,?)",
			[]any{chapter.ID, string(historyJSON), 654, model.HistoryKindAudiobook, "kw:book_album_99", 2, 1, 1000}},
		{"INSERT INTO play_outcome_events VALUES(?,?,?,?,?)", []any{"v4-outcome", chapter.ID, 1000, true, 1}},
		{"INSERT INTO user_playlist_tracks VALUES(?,?,?,?)", []any{playlist.ID, chapter.ID, string(chapterJSON), 0}},
		{"INSERT INTO user_playlist_imports VALUES(?,?,?,?,?,?,?,?)", []any{playlist.ID, "kw", "https://www.kuwo.cn/playlist_detail/42", "kw:playlist_42",
			`{"lastSyncedIDs":["kw:81", "kw:90"],"excludedImportedIDs":["kw:90"],"locallyAddedIDs":["kw:81"]}`, "", "", ""}},
		{"INSERT INTO dav_song_aliases VALUES(?,?,?)", []any{chapter.ID, "MUSIC_81", "99"}},
		{"PRAGMA user_version=4", nil},
	} {
		if _, err := db.db.ExecContext(ctx, legacy.query, legacy.args...); err != nil {
			t.Fatal(err)
		}
	}
	if err := db.Close(); err != nil {
		t.Fatal(err)
	}
	db, err = Open(path)
	if err != nil {
		t.Fatal(err)
	}
	key := model.TrackKey(chapter)
	if err := db.RecordHistoryOutcome(ctx, key, "v4-outcome", 0, 1000, true); err != nil {
		t.Fatalf("旧结局事件失去幂等身份: %v", err)
	}
	if err := db.AddHistory(ctx, song, model.HistoryKindTrack, "", 0); err != nil {
		t.Fatal(err)
	}
	if err := db.FavoriteTrack(ctx, song, true); err != nil {
		t.Fatal(err)
	}
	if _, err := db.AddUserPlaylistTracks(ctx, playlist.ID, []model.Track{song}); err != nil {
		t.Fatal(err)
	}
	if err := db.Close(); err != nil {
		t.Fatal(err)
	}
	db, err = Open(path)
	if err != nil {
		t.Fatal(err)
	}
	history, err := db.History(ctx, model.HistoryKindAudiobook)
	if err != nil || len(history) != 1 || model.TrackKey(history[0].Track) != key || history[0].Track.BookAlbumID != "99" ||
		history[0].PlayCount != 2 || history[0].CompletedCount != 1 || history[0].ListenedMs != 1000 {
		t.Fatalf("迁移后旧章历史或计数改变: %+v %v", history, err)
	}
	got, err := db.UserPlaylist(ctx, playlist.ID)
	if err != nil || len(got.Tracks) != 2 || model.TrackKey(got.Tracks[0]) != key ||
		!slices.Equal(got.LastSyncedIDs, []string{key, "kw:90"}) ||
		!slices.Equal(got.ExcludedImportedIDs, []string{"kw:90"}) || !slices.Equal(got.LocallyAddedIDs, []string{key, song.ID}) {
		t.Fatalf("旧歌单成员及基线迁移错误: %+v %v", got, err)
	}
	out, err := db.DAVSnapshot(ctx)
	if err != nil || len(out["favorites"]) != 2 || len(out["recents"]) != 2 {
		t.Fatalf("旧库升级后同号内容未能分别导出: %+v %v", out, err)
	}
	for _, row := range out["favorites"] {
		if (row["isBookChapter"] == true) != (row["songmid"] == "MUSIC_81") {
			t.Fatalf("旧章节别名被错误沿用到普通歌曲: %+v", row)
		}
	}
}

func TestPlaylistExclusionReservesSongAliasBeforeSameNumberChapter(t *testing.T) {
	ctx, db := t.Context(), playlistStore(t)
	song, chapter := sameNumberTracks()
	remote := davSong(chapter, "81")
	remote["playedAt"] = 1234
	if _, err := db.MergeDAVRecords(ctx, davsync.Rows{"recents": {remote}}); err != nil {
		t.Fatal(err)
	}
	if _, err := db.SavePlaylistImport(ctx, model.UserPlaylist{
		Title: "排除来源单曲",
		ImportSource: &model.PlaylistSource{
			ID: "kw:playlist_42", Source: "kw", Value: "https://www.kuwo.cn/playlist_detail/42",
		},
		Tracks:              []model.Track{chapter},
		LastSyncedIDs:       []string{song.ID},
		ExcludedImportedIDs: []string{song.ID},
		LocallyAddedIDs:     []string{model.TrackKey(chapter)},
	}); err != nil {
		t.Fatal(err)
	}
	out, err := db.DAVSnapshot(ctx)
	if err != nil || len(out["playlists"]) != 1 {
		t.Fatalf("同号排除记录不能导出: %+v %v", out, err)
	}
	row := out["playlists"][0]
	tracks := davPlaylistSongs(row)
	baseline, _ := row["lastSyncedUids"].([]string)
	excluded, _ := row["excludedImportedUids"].([]string)
	added, _ := row["locallyAddedUids"].([]string)
	if len(tracks) != 1 || tracks[0]["songmid"] != "MUSIC_81" ||
		!slices.Equal(baseline, []string{"kw_81"}) || !slices.Equal(excluded, baseline) ||
		!slices.Equal(added, []string{"kw_MUSIC_81"}) {
		t.Fatalf("章节占用了原歌曲的来源排除编号: %+v", row)
	}
	peer := playlistStore(t)
	restored, err := peer.RestoreImportedPlaylist(ctx, row)
	if err != nil || len(restored.Tracks) != 1 || model.TrackKey(restored.Tracks[0]) != model.TrackKey(chapter) ||
		!slices.Equal(restored.ExcludedImportedIDs, []string{song.ID}) {
		t.Fatalf("来源排除状态不能回还: %+v %v", restored, err)
	}
}
