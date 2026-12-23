package store

import (
	"encoding/json"
	"errors"
	"fmt"
	"maps"
	"path/filepath"
	"reflect"
	"slices"
	"sync"
	"testing"

	"melora/internal/davsync"
	"melora/internal/model"
)

func davTestSong(source, mid, name string) davsync.Row {
	return davsync.Row{"source": source, "songmid": mid, "name": name, "interval": "02:15"}
}

func davBookTestRow(mid string, position, stamp int64) davsync.Row {
	song := davTestSong("kw", mid, "听书")
	song["albumId"], song["isBookChapter"] = "44", true
	return davsync.Row{"song": song, "positionMs": position, "durationMs": 135000, "completed": false, "updatedAt": stamp}
}

func TestDAVMergeNativeLibraryAndRoundTrip(t *testing.T) {
	ctx := t.Context()
	path := filepath.Join(t.TempDir(), "data.db")
	db, err := Open(path)
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()

	playlist, err := db.CreateUserPlaylist(ctx, "已经改名", "本地描述")
	if err != nil {
		t.Fatal(err)
	}
	local := model.Track{ID: "local:abc", ProviderID: "local", Title: "私有曲目", CoverURL: "file:/private/music.png"}
	native := model.Track{ID: "mg:60000099", ProviderID: "mg", Title: "本地保留标题", Album: "米咕", Duration: 135}
	for _, track := range []model.Track{local, native} {
		if _, err := db.AddUserPlaylistTracks(ctx, playlist.ID, []model.Track{track}); err != nil {
			t.Fatal(err)
		}
		if err := db.FavoriteTrack(ctx, track, true); err != nil {
			t.Fatal(err)
		}
	}
	migu := davTestSong("mg", "249938494", "安卓标题")
	migu["copyrightId"] = "60000099"
	if _, err := db.MergeDAVInput(ctx, nil, map[string]string{"phone-id": playlist.ID}, []davsync.Row{migu}, nil); err != nil {
		t.Fatal(err)
	}
	kw := davTestSong("kw", "MUSIC_123", "同步新曲")
	kw["img"] = "https://img1.kuwo.cn/star/a.jpg#fragment"
	kw["filePath"] = "/storage/emulated/0/music.flac"
	tx := davTestSong("tx", "002rxO4R3oJ5bx", "新歌单曲目")
	remote := davsync.Rows{
		"favorites": {migu, kw, davTestSong("local", "MUSIC_101", "不应导入"), davTestSong("kg", "invalid", "无编号")},
		"favoritePlaylists": {
			{"source": "kw", "id": "digest-8__42", "name": "收藏歌单", "total": 42},
			{"source": "kw", "id": "44", "name": "收藏听书", "kind": "book"},
			{"source": "kg", "id": "id_5", "name": "酷狗歌单", "img": "http://127.0.0.1/private.jpg"},
		},
		"playlists": {
			{"id": "phone-id", "name": "安卓原名", "songs": []davsync.Row{kw, migu, kw}},
			{"id": "other-id", "name": "另一张歌单", "songs": []any{tx}},
		},
	}
	first, err := db.MergeDAVRecords(ctx, remote)
	if err != nil || first == 0 {
		t.Fatalf("初次同步 %d: %v", first, err)
	}
	second, err := db.MergeDAVRecords(ctx, remote)
	if err != nil || second != 0 {
		t.Fatalf("重复同步 %d: %v", second, err)
	}

	got, err := db.UserPlaylist(ctx, playlist.ID)
	if err != nil {
		t.Fatal(err)
	}
	var tracks []string
	for _, track := range got.Tracks {
		tracks = append(tracks, track.ID)
	}
	if got.Title != playlist.Title || got.Description != playlist.Description || !slices.Equal(tracks, []string{local.ID, native.ID, "kw:123"}) {
		t.Fatalf("歌单内容被覆盖或重排 %+v", got)
	}
	favorites, err := db.FavoriteTracks(ctx)
	if err != nil || len(favorites) != 3 {
		t.Fatalf("favorites %+v %v", favorites, err)
	}
	for _, item := range favorites {
		switch item.ID {
		case native.ID:
			if item.Title != native.Title {
				t.Fatalf("已收藏项被覆盖 %+v", item)
			}
		case "kw:123":
			if item.CoverURL != "https://img1.kuwo.cn/star/a.jpg" || item.CanDownload || item.Duration != 135 {
				t.Fatalf("新收藏字段错误 %+v", item)
			}
		}
	}
	favoriteCollections, err := db.FavoritePlaylists(ctx)
	if err != nil || len(favoriteCollections) != 3 {
		t.Fatalf("collections %+v %v", favoriteCollections, err)
	}
	for _, item := range favoriteCollections {
		if item.ID == "kg:playlist_5" && item.CoverURL != "" {
			t.Fatalf("接受了远端私有 URL %+v", item)
		}
	}
	out, err := db.DAVSnapshot(ctx)
	if err != nil {
		t.Fatal(err)
	}
	if err := davsync.Validate(out); err != nil {
		t.Fatal(err)
	}
	if len(out["favorites"]) != 2 || len(out["favoritePlaylists"]) != 3 || len(out["playlists"]) != 2 {
		t.Fatalf("同步范围不符 %+v", out)
	}
	found := false
	for _, row := range out["playlists"] {
		if row["id"] != "phone-id" {
			continue
		}
		songs := davPlaylistSongs(row)
		if row["name"] != "已经改名" || len(row) != 3 || len(songs) != 2 ||
			songs[0]["songmid"] != "249938494" || songs[1]["songmid"] != "MUSIC_123" {
			t.Fatalf("自建歌单同步字段与安卓不一致 %+v", row)
		}
		found = true
	}
	if !found {
		t.Fatalf("未导出已有安卓 ID %+v", out["playlists"])
	}

	if err := db.Close(); err != nil {
		t.Fatal(err)
	}
	reopened, err := Open(path)
	if err != nil {
		t.Fatal(err)
	}
	defer reopened.Close()
	links, err := reopened.DAVPlaylistLinks(ctx)
	if err != nil || links["phone-id"] != playlist.ID || links["other-id"] == "" {
		t.Fatalf("映射未持久化 %+v %v", links, err)
	}
	after, err := reopened.DAVSnapshot(ctx)
	if err != nil || !reflect.DeepEqual(after, out) {
		t.Fatalf("重开前后资料不一致 %+v %v", after, err)
	}
}

func TestDAVSupplementalRecordsPreserveNewerCheckpointAndClearHistory(t *testing.T) {
	ctx, db := t.Context(), playlistStore(t)
	localTrack := model.Track{ID: "kw:901", ProviderID: "kw", Title: "本机歌曲", Album: "专辑", Duration: 200}
	if err := db.AddHistory(ctx, localTrack, model.HistoryKindPlaylist, "daily-recommendations", 0); err != nil {
		t.Fatal(err)
	}
	record := davTestSong("kw", "MUSIC_901", "旧曲目")
	record["playedAt"] = int64(1700000000011)
	album := davsync.Row{"source": "wy", "name": "专辑", "artist": "歌手", "albumId": "1234"}
	artist := davsync.Row{"source": "wy", "name": "歌手", "artistId": "1567", "trackCount": 23}
	chapter := davBookTestRow("103", 10100, 1700000100000)
	container := davsync.Row{
		"source": "kg", "id": "8", "kind": "board", "name": "热歌榜", "updatedAt": int64(1700000200000),
	}
	rows := davsync.Rows{
		"recents": {record}, "recentContainers": {container}, "favoriteAlbums": {album}, "favoriteArtists": {artist},
		"books": {chapter},
	}
	if n, err := db.MergeDAVInput(ctx, rows, nil, nil, nil); err != nil || n != 5 {
		t.Fatalf("浏览器迁移 %+v %v", n, err)
	}
	old := davBookTestRow("103", 100500, 1700000099000)
	if n, err := db.MergeDAVRecords(ctx, davsync.Rows{"books": {old}}); err != nil || n != 0 {
		t.Fatalf("较旧的进度被合并 %+v %v", n, err)
	}
	rewind := davBookTestRow("103", 3000, 1700000100001)
	if n, err := db.MergeDAVRecords(ctx, davsync.Rows{"books": {rewind}}); err != nil || n != 1 {
		t.Fatalf("较新的回退进度未合并 %+v %v", n, err)
	}
	extras, err := db.DAVExtras(ctx)
	if err != nil || len(extras["books"]) != 1 || davInt(extras["books"][0]["positionMs"]) != 3000 {
		t.Fatalf("进度错误 %+v %v", extras["books"], err)
	}
	if artists := extras["favoriteArtists"]; len(artists) != 1 || artists[0]["artistId"] != "1567" || davInt(artists[0]["trackCount"]) != 23 {
		t.Fatalf("歌手标识或作品数丢失 %+v", artists)
	}
	for _, field := range []string{"favorites", "favoritePlaylists", "playlists"} {
		if _, exists := extras[field]; exists {
			t.Fatalf("浏览器接口包含原生字段 %s", field)
		}
	}
	out, err := db.DAVSnapshot(ctx)
	if err != nil {
		t.Fatal(err)
	}
	if len(out["recents"]) != 1 || out["recents"][0]["name"] != localTrack.Title ||
		out["recents"][0]["songmid"] != "MUSIC_901" || len(out["recentContainers"]) != 2 {
		t.Fatalf("未按时间和平台编号合并收藏与历史 %+v", out)
	}
	if err := davsync.Validate(out); err != nil {
		t.Fatal(err)
	}
	if n, err := db.MergeDAVInput(ctx, nil, nil, nil, davsync.Rows{"favoriteAlbums": {album}}); err != nil || n != 1 {
		t.Fatalf("取消收藏 %+v %v", n, err)
	}
	if err := db.ClearHistory(ctx); err != nil {
		t.Fatal(err)
	}
	cleared, err := db.DAVSnapshot(ctx)
	if err != nil || len(cleared["recents"]) != 0 || len(cleared["recentContainers"]) != 0 || len(cleared["books"]) != 1 ||
		len(cleared["favoriteArtists"]) != 1 || len(cleared["favoriteAlbums"]) != 0 {
		t.Fatalf("清空历史作用范围错误 %+v %v", cleared, err)
	}
}

func TestDAVRejectedInputAndConflictingLinksDoNotPartiallyWrite(t *testing.T) {
	ctx, db := t.Context(), playlistStore(t)
	p1 := createPlaylist(t, db)
	p2, err := db.CreateUserPlaylist(ctx, "第二张歌单", "")
	if err != nil {
		t.Fatal(err)
	}
	if _, err := db.MergeDAVInput(ctx, nil, map[string]string{"remote": p1.ID}, nil, nil); err != nil {
		t.Fatal(err)
	}
	input := davsync.Rows{"favoriteAlbums": {{"source": "kw", "name": "专辑", "artist": ""}}}
	if _, err := db.MergeDAVInput(ctx, input, map[string]string{"remote": p2.ID}, nil, nil); !errors.Is(err, ErrDAVPlaylistLink) {
		t.Fatalf("不同歌单的映射冲突未拦截: %v", err)
	}
	if _, err := db.MergeDAVInput(ctx, input, map[string]string{"new-remote": p1.ID}, nil, nil); !errors.Is(err, ErrDAVPlaylistLink) {
		t.Fatalf("已有歌单映射被替换: %v", err)
	}
	if _, err := db.MergeDAVInput(ctx, input, nil, nil, davsync.Rows{"recents": {davTestSong("kw", "123", "测试")}}); !errors.Is(err, ErrDAVInputField) {
		t.Fatalf("处理了不支持的删除字段: %v", err)
	}
	if _, err := db.MergeDAVInput(ctx, davsync.Rows{"favorites": {davTestSong("kw", "123", "测试")}}, nil, nil, nil); !errors.Is(err, ErrDAVInputField) {
		t.Fatalf("处理了非补充字段: %v", err)
	}
	out, err := db.DAVExtras(ctx)
	if err != nil || len(out["favoriteAlbums"]) != 0 {
		t.Fatalf("失败后残留部分写入 %+v %v", out, err)
	}
	links, err := db.DAVPlaylistLinks(ctx)
	if err != nil || !reflect.DeepEqual(links, map[string]string{"remote": p1.ID}) {
		t.Fatalf("映射被覆盖 %+v %v", links, err)
	}

	// 有效的旧页面映射可以指向已删歌单，不阻止其它补充记录上传。
	if err := db.DeleteUserPlaylist(ctx, p1.ID); err != nil {
		t.Fatal(err)
	}
	if _, err := db.MergeDAVInput(ctx, input, map[string]string{"remote": p1.ID}, nil, nil); err != nil {
		t.Fatal(err)
	}
	links, err = db.DAVPlaylistLinks(ctx)
	if err != nil || len(links) != 0 {
		t.Fatalf("残留无效歌单映射 %+v %v", links, err)
	}
}

func TestDAVOversizedPlaylistRollsBackNativeFavorites(t *testing.T) {
	db := playlistStore(t)
	songs := make([]davsync.Row, 0, MaxUserPlaylistTracks+1)
	for n := 0; n <= MaxUserPlaylistTracks; n++ {
		songs = append(songs, davTestSong("kw", fmt.Sprint(n+1), "曲目"))
	}
	rows := davsync.Rows{
		"favorites": {songs[0]},
		"playlists": {{"id": "large", "name": "超出本地上限的歌单", "songs": songs}},
	}
	if _, err := db.MergeDAVRecords(t.Context(), rows); !errors.Is(err, ErrUserPlaylistTrackLimit) {
		t.Fatal(err)
	}
	out, err := db.DAVSnapshot(t.Context())
	if err != nil || len(out["favorites"]) != 0 || len(out["playlists"]) != 0 {
		t.Fatalf("回滚留下部分记录 %+v %v", out, err)
	}
}

func TestDAVConcurrentMergesKeepSameTitlePlaylistsSeparate(t *testing.T) {
	ctx, db := t.Context(), playlistStore(t)
	original, err := db.CreateUserPlaylist(ctx, "同名", "")
	if err != nil {
		t.Fatal(err)
	}
	rows := davsync.Rows{"playlists": {
		{"id": "remote-1", "name": original.Title, "songs": []davsync.Row{davTestSong("kw", "19", "甲")}},
		{"id": "remote-2", "name": original.Title, "songs": []davsync.Row{davTestSong("kw", "20", "乙")}},
	}}
	var wg sync.WaitGroup
	for range 2 {
		wg.Go(func() {
			if _, err := db.MergeDAVRecords(ctx, rows); err != nil {
				t.Errorf("重复写入: %v", err)
			}
		})
	}
	wg.Wait()
	links, err := db.DAVPlaylistLinks(ctx)
	if err != nil || len(links) != 2 || links["remote-1"] == links["remote-2"] ||
		links["remote-1"] == original.ID || links["remote-2"] == original.ID {
		t.Fatalf("两个不同 ID 的同名歌单被合并 %+v %v", links, err)
	}
	out, err := db.DAVSnapshot(ctx)
	if err != nil || len(out["playlists"]) != 3 {
		t.Fatalf("重复同步产生歌单 %+v %v", out["playlists"], err)
	}
	want := map[string]string{"remote-1": "19", "remote-2": "20"}
	for _, row := range out["playlists"] {
		if expected := want[davID(row["id"])]; expected != "" {
			songs := davPlaylistSongs(row)
			if len(songs) != 1 || songs[0]["songmid"] != expected {
				t.Fatalf("歌曲跨歌单 %+v", row)
			}
		}
	}
}

func TestDAVSnapshotKeepsSameNumberSongAndChapterTypes(t *testing.T) {
	ctx, db := t.Context(), playlistStore(t)
	song := model.Track{ID: "kw:81", ProviderID: "kw", Title: "普通歌曲"}
	other := model.Track{ID: "kw:82", ProviderID: "kw", Title: "另一首歌曲"}
	music, err := db.SavePlaylistImport(ctx, model.UserPlaylist{
		Title:         "在线歌单",
		ImportSource:  &model.PlaylistSource{Source: "kw", Value: "https://www.kuwo.cn/playlist_detail/42", ID: "kw:playlist_42"},
		Tracks:        []model.Track{song, other},
		LastSyncedIDs: []string{song.ID, other.ID},
	})
	if err != nil {
		t.Fatal(err)
	}
	if err := db.FavoriteTrack(ctx, song, true); err != nil {
		t.Fatal(err)
	}
	chapter := davTestSong("kw", "MUSIC_81", "同号听书章节")
	chapter["albumId"], chapter["isBookChapter"] = "99", true
	recent := maps.Clone(chapter)
	recent["playedAt"] = int64(1720000000000)
	const bookListID = "phone-chapters"
	if _, err := db.MergeDAVRecords(ctx, davsync.Rows{
		"recents":   {recent},
		"playlists": {{"id": bookListID, "name": "章节歌单", "songs": []davsync.Row{chapter}}},
	}); err != nil {
		t.Fatal(err)
	}
	rows, err := db.DAVSnapshot(ctx)
	if err != nil {
		t.Fatal(err)
	}
	playlists := make(map[string]davsync.Row)
	for _, row := range rows["playlists"] {
		playlists[davID(row["id"])] = row
	}
	tracks := davPlaylistSongs(playlists[music.ID])
	baseline, _ := playlists[music.ID]["lastSyncedUids"].([]string)
	if len(tracks) != 2 || tracks[0]["name"] != song.Title || tracks[1]["name"] != other.Title ||
		!slices.Equal(baseline, []string{"kw_81", "kw_82"}) {
		t.Fatalf("在线歌单曲序或基线变化: %v", playlists[music.ID])
	}
	if len(rows["favorites"]) != 1 {
		t.Fatalf("收藏数量变化: %v", rows["favorites"])
	}
	for field, row := range map[string]davsync.Row{"playlists": tracks[0], "favorites": rows["favorites"][0]} {
		if row["name"] != song.Title || row["isBookChapter"] != nil || row["albumId"] != nil {
			t.Errorf("%s 中的普通歌曲被改成听书章节: %v", field, row)
		}
	}
	for field, exported := range map[string][]davsync.Row{"playlists": davPlaylistSongs(playlists[bookListID]), "recents": rows["recents"]} {
		if len(exported) != 1 || exported[0]["songmid"] != "MUSIC_81" || exported[0]["albumId"] != "99" || exported[0]["isBookChapter"] != true {
			t.Errorf("%s 中的章节类型、专辑或原始编号变化: %v", field, exported)
		}
	}
}

func TestDAVRecentKeysUpgradePreservesMusicAndChapterHistory(t *testing.T) {
	ctx, path := t.Context(), filepath.Join(t.TempDir(), "data.db")
	db, err := Open(path)
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()

	chapter := davTestSong("kw", "MUSIC_81", "旧版章节")
	chapter["albumId"], chapter["isBookChapter"], chapter["playedAt"] = "99", true, 200
	track := davTestSong("kw", "82", "旧版普通歌曲")
	track["playedAt"] = 220
	for _, row := range []davsync.Row{chapter, track} {
		raw, err := json.Marshal(row)
		if err != nil {
			t.Fatal(err)
		}
		key, _ := model.SplitTrackKey(davsync.CanonicalKey("songs", row)) // v4 历史还使用裸编号。
		if _, err := db.db.ExecContext(ctx, "INSERT INTO dav_extra_records VALUES('recents',?,?,?)", key, row["playedAt"], string(raw)); err != nil {
			t.Fatal(err)
		}
	}
	latestChapter := maps.Clone(chapter)
	latestChapter["playedAt"], latestChapter["name"] = 250, "最新章节"
	if changed, err := db.MergeDAVRecords(ctx, davsync.Rows{"recents": {latestChapter}}); err != nil || changed != 1 {
		t.Fatalf("写入较新的章节 %d %v", changed, err)
	}
	if _, err := db.db.ExecContext(ctx, "PRAGMA user_version=4"); err != nil {
		t.Fatal(err)
	}
	if err := db.Close(); err != nil {
		t.Fatal(err)
	}
	reopened, err := Open(path)
	if err != nil {
		t.Fatal(err)
	}
	defer reopened.Close()

	sameNumber := davTestSong("kw", "81", "同号普通歌曲")
	sameNumber["playedAt"] = 230
	sameNumberAlias := maps.Clone(sameNumber)
	sameNumberAlias["songmid"] = "MUSIC_81"
	for _, input := range []struct {
		rows    []davsync.Row
		changed int
	}{
		{[]davsync.Row{sameNumber}, 1},
		{[]davsync.Row{sameNumberAlias, latestChapter, track}, 0},
	} {
		if changed, err := reopened.MergeDAVRecords(ctx, davsync.Rows{"recents": input.rows}); err != nil || changed != input.changed {
			t.Fatalf("重开后重复导入 %d，预期 %d: %v", changed, input.changed, err)
		}
	}
	extras, err := reopened.DAVExtras(ctx)
	if err != nil {
		t.Fatal(err)
	}
	snapshot, err := reopened.DAVSnapshot(ctx)
	if err != nil {
		t.Fatal(err)
	}
	want := []string{"最新章节", "同号普通歌曲", "旧版普通歌曲"}
	for _, rows := range []davsync.Rows{extras, snapshot} {
		var names []string
		for _, row := range rows["recents"] {
			names = append(names, davString(row["name"]))
		}
		if !slices.Equal(names, want) {
			t.Fatalf("旧库迁移后同号记录丢失、覆盖或重排: %v", rows["recents"])
		}
	}
	var oldKeys int
	if err := reopened.db.QueryRowContext(ctx, "SELECT count(*) FROM dav_extra_records WHERE field='recents' AND item_key GLOB 'kw:*'").Scan(&oldKeys); err != nil || oldKeys != 0 {
		t.Fatalf("迁移后旧键未清理 %d %v", oldKeys, err)
	}
}
