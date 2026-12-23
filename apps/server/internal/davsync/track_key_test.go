package davsync

import (
	"encoding/json"
	"testing"
)

func TestFavoritesPreserveAndPublishSameNumberSongAndChapter(t *testing.T) {
	track := song(81)
	chapter := book(81, 4, 155)["song"].(Row)
	t.Run("Android writes the same wire key", func(t *testing.T) {
		files := newFiles()
		install(t, files, replica{device: phone, sequence: 1, edits: []*edit{change(phone, 1, "favorites", track)}})
		install(t, files, replica{device: tablet, sequence: 1, edits: []*edit{change(tablet, 1, "favorites", chapter)}})
		result := run(t, files, nil, nil)
		if result.Conflicts != 0 || len(result.Incoming["favorites"]) != 2 {
			t.Fatalf("同号收藏分支被合并或丢失: %+v", result)
		}
		replayed := run(t, files, result.Incoming, result.Baseline)
		if replayed.Changed || replayed.Conflicts != 0 || len(replayed.Incoming) != 0 {
			t.Fatalf("反复接收不应修改或重复导入: %+v", replayed)
		}
	})
	t.Run("Web assigns a different valid alias", func(t *testing.T) {
		files := newFiles()
		install(t, files, replica{device: phone, sequence: 1, edits: []*edit{change(phone, 1, "favorites", track)}})
		local := Rows{"favorites": {track, chapter}}
		result := run(t, files, local, nil)
		if !result.Changed || result.Conflicts != 0 || len(files.writes) != 1 {
			t.Fatalf("Web 不能发布同号章节: %+v", result)
		}
		entry := written(t, files)
		if entry.key.id != "kw_MUSIC_81" || !isChapter(entry.after) {
			t.Fatalf("章节原始键与已有歌曲碰撞: %+v", entry)
		}
		replayed := run(t, files, local, result.Baseline)
		if replayed.Changed || replayed.Conflicts != 0 || len(replayed.Incoming) != 0 {
			t.Fatalf("同型号别名二次同步异常: %+v", replayed)
		}
	})
}

func TestPlaylistAppendKeepsSameNumberSongAndChapterOnWire(t *testing.T) {
	files := newFiles()
	track := song(81)
	chapter := book(81, 4, 155)["song"].(Row)
	original := playlist(track)
	install(t, files, replica{device: phone, sequence: 1, edits: []*edit{change(phone, 1, "playlists", original)}})
	first := run(t, files, Rows{"playlists": {original}}, nil)
	// 两边都用裸号时，增量同步不能将歌曲和章节组合成安卓无法读取的重复键。
	local := playlist(put(track, "songmid", "MUSIC_81"), chapter)
	next := run(t, files, Rows{"playlists": {local}}, first.Baseline)
	if !next.Changed || next.Conflicts != 0 || len(files.writes) != 1 {
		t.Fatalf("发布增量歌单失败: %+v", next)
	}
	songs, _ := rowSongs(written(t, files).after)
	if len(songs) != 2 || Key("songs", songs[0]) != "kw_81" || Key("songs", songs[1]) != "kw_MUSIC_81" || !isChapter(songs[1]) {
		t.Fatalf("发布后同号歌单成员不完整: %+v", songs)
	}
	again := run(t, files, Rows{"playlists": {local}}, next.Baseline)
	if again.Changed || again.Conflicts != 0 || len(again.Incoming) != 0 {
		t.Fatalf("两种别名不应在下次同步再次写入: %+v", again)
	}
}

func TestV4ObservedChapterStaysClearedAfterIdentityUpgrade(t *testing.T) {
	files := newFiles()
	chapter := put(book(81, 4, 155)["song"].(Row), "playedAt", 155)
	name := install(t, files, replica{device: phone, sequence: 2, edits: []*edit{change(phone, 2, "recents", chapter)}})
	baseline, err := json.Marshal(checkout{
		Version: 1,
		Files:   map[string]string{phone: name},
		Rows: map[string]seenRow{
			(rowID{"recents", "book:kw:81"}).baselineKey(): {Stamp: phone + ":2"},
		},
	})
	if err != nil {
		t.Fatal(err)
	}
	next := run(t, files, nil, baseline)
	if next.Changed || next.Conflicts != 0 || len(next.Incoming) != 0 {
		t.Fatalf("升级身份后恢复了本机已清空的章节: %+v", next)
	}
	saved, err := loadBaseline(next.Baseline)
	if err != nil || saved.Rows[(rowID{"recents", "book:kw:81@456"}).baselineKey()].Stamp == "" {
		t.Fatalf("新章身份未保存观察标记: %+v %v", saved, err)
	}
}
