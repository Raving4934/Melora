package localmusic

import (
	"context"
	"errors"
	"os"
	"path/filepath"
	"testing"
	"time"

	"melora/internal/audiotags"
	"melora/internal/model"
)

func TestUnavailableRecordingDoesNotHidePlayableDuplicate(t *testing.T) {
	root := t.TempDir()
	data, _ := mp3WithCover(t)
	for _, name := range []string{"original.mp3", "copy.mp3"} {
		writeMusicFixture(t, filepath.Join(root, name), data)
	}
	opened, err := os.OpenRoot(root)
	if err != nil {
		t.Fatal(err)
	}
	l := New(opened, model.LocalMusicSettings{}, nil)
	t.Cleanup(func() { l.Close() })
	tracks, err := l.List(t.Context(), false)
	if err != nil || len(tracks) != 2 {
		t.Fatalf("seed recordings: %v %v", tracks, err)
	}
	hit, ok := l.MatchSong(tracks[0].Track)
	if !ok {
		t.Fatal("expected a local match")
	}
	// A refresh may already have read the old recording when it disappears from the mount.
	buffered := l.complete.entries[hit.ID]
	scanning := &scanIndex{
		generation: "refresh", entries: map[string]entry{},
		changed: make(chan struct{}), done: make(chan struct{}),
	}
	l.latest = scanning
	if err := os.Remove(filepath.Join(root, hit.FileName)); err != nil {
		t.Fatal(err)
	}
	if _, _, _, err := l.Open(t.Context(), hit.ID); !errors.Is(err, ErrNotFound) {
		t.Fatalf("missing recording returned %v", err)
	}
	if replacement, ok := l.MatchSong(tracks[0].Track); !ok || replacement.ID == hit.ID {
		t.Fatalf("stale match hid the playable duplicate: %s", replacement.ID)
	}
	l.publish(scanning, []entry{buffered}, 1)
	if _, ok := scanning.entries[hit.ID]; ok {
		t.Fatal("refresh republished an unavailable recording")
	}
}

func TestEditPublishesNewRecordingBeforeRefreshFinishes(t *testing.T) {
	root := t.TempDir()
	data, _ := mp3WithCover(t)
	writeMusicFixture(t, filepath.Join(root, "song.mp3"), data)
	opened, err := os.OpenRoot(root)
	if err != nil {
		t.Fatal(err)
	}
	l := New(opened, model.LocalMusicSettings{}, nil)
	t.Cleanup(func() { l.Close() })
	tracks, err := l.List(t.Context(), false)
	if err != nil || len(tracks) != 1 {
		t.Fatalf("seed recording: %v %v", tracks, err)
	}
	original := tracks[0]
	meta, err := l.Metadata(t.Context(), original.ID)
	if err != nil {
		t.Fatal(err)
	}
	buffered := l.complete.entries[original.ID]
	scanning := &scanIndex{
		generation: "refresh", entries: map[string]entry{},
		changed: make(chan struct{}), done: make(chan struct{}),
	}
	l.latest = scanning

	ctx, cancel := context.WithTimeout(t.Context(), 500*time.Millisecond)
	defer cancel()
	title := "新曲名"
	updated, err := l.Edit(ctx, original.ID, meta.Revision, audiotags.Changes{Title: &title},
		func(_ context.Context, _ string, _ model.Track, install func() error) error { return install() })
	if err != nil || updated.ID != original.ID {
		t.Fatalf("edit did not finish while refresh was pending: %v", err)
	}
	l.publish(scanning, []entry{buffered}, 1)
	if got := scanning.entries[original.ID].track.Title; got != title || len(scanning.order) != 1 {
		t.Fatalf("refresh published outdated metadata or duplicate rows: %q %+v", got, scanning.order)
	}
	if hit, ok := l.MatchSong(updated.Track); !ok || hit.ID != updated.ID {
		t.Fatalf("edit did not retain a valid match: %s", hit.ID)
	}
	if err := l.Delete(t.Context(), updated.ID); err != nil {
		t.Fatal(err)
	}
	l.publish(scanning, []entry{buffered}, 1)
	if _, ok := scanning.entries[updated.ID]; ok {
		t.Fatal("refresh republished an earlier version of a deleted recording")
	}
}

func matchFixture(id, title, artist, album string, duration int, spec *model.AudioSpec) Track {
	return Track{Track: model.Track{ID: id, Title: title, Artist: artist, Album: album, Duration: duration}, AudioSpec: spec}
}

func TestMatchSongIdentityAndQuality(t *testing.T) {
	mp3 := &model.AudioSpec{Codec: "mp3", BitrateKbps: 320}
	flac16 := &model.AudioSpec{Codec: "flac", BitDepth: 16, SampleRate: 96000}
	flac24 := &model.AudioSpec{Codec: "flac", BitDepth: 24, SampleRate: 48000}
	studio := matchFixture("studio", "夜曲 Moon", "周杰伦", "原声专辑", 180, mp3)
	long := matchFixture("long", "夜曲 Moon", "周杰伦", "原声专辑", 186, flac24)
	best := matchFixture("24bit", "夜曲・Ｍｏｏｎ", "周 杰伦", "合辑", 185, flac24)
	live := matchFixture("live", "夜曲 Moon（Ｌｉｖｅ版）", "周杰伦", "北京演唱会", 180, flac24)
	cover := matchFixture("cover", "夜曲 Moon", "周杰伦", "翻唱专辑", 180, flac24)
	backing := matchFixture("backing", "夜曲 Moon（和声版）", "周杰伦", "原声专辑", 180, flac24)
	otherArtist := matchFixture("otherArtist", "夜曲 Moon", "另一位歌手", "原声专辑", 180, flac24)
	missingArtist := matchFixture("missingArtist", "夜曲 Moon", "未知歌手", "原声专辑", 180, mp3)
	noTime := matchFixture("noTime", "夜曲 Moon", "周杰伦", "原声专辑", 0, flac24)
	for _, tt := range []struct {
		name  string
		want  model.Track
		files []Track
		id    string
	}{
		{"规格优先，允许五秒尾差且不误用长版本", studio.Track, []Track{studio, long, best,
			matchFixture("16bit", "夜曲 Moon", "周杰伦", "原声专辑", 180, flac16)}, best.ID},
		{"原曲不会匹配现场、翻唱、和声或同名异人", studio.Track, []Track{live, cover, backing, otherArtist, long}, ""},
		{"中英文现场版本标记可匹配", model.Track{Title: " 夜曲 moon [现场版] ", Artist: "周杰伦", Duration: 180}, []Track{studio, live}, live.ID},
		{"具体现场名称保留", model.Track{Title: "夜曲 Moon (Live in Taipei)", Artist: "周杰伦", Duration: 180}, []Track{live}, ""},
		{"专辑中声明的不同现场有歧义", model.Track{Title: "夜曲 Moon (Live)", Artist: "周杰伦", Duration: 180},
			[]Track{live, matchFixture("anotherLive", "夜曲 Moon (Live)", "周杰伦", "上海演唱会", 180, mp3)}, ""},
		{"缺歌手时可用唯一的同专辑同时长", studio.Track, []Track{missingArtist}, missingArtist.ID},
		{"缺歌手且专辑冲突时不匹配", model.Track{Title: studio.Title, Artist: studio.Artist, Album: "其他专辑", Duration: 180}, []Track{missingArtist}, ""},
		{"缺歌手且多个候选时不猜", model.Track{Title: studio.Title, Album: studio.Album, Duration: 180}, []Track{studio, otherArtist}, ""},
		{"确定歌手的候选优先", studio.Track, []Track{missingArtist, studio}, studio.ID},
		{"本地缺时长时需相同已知专辑", studio.Track, []Track{noTime}, noTime.ID},
		{"缺时长且没有共同专辑证据时不匹配", model.Track{Title: studio.Title, Artist: studio.Artist, Duration: 180}, []Track{noTime}, ""},
		{"仅同名且都缺歌手与专辑时不匹配", model.Track{Title: studio.Title, Duration: 180},
			[]Track{matchFixture("unknown", studio.Title, "", "", 180, mp3)}, ""},
	} {
		t.Run(tt.name, func(t *testing.T) {
			index := &scanIndex{entries: make(map[string]entry)}
			for _, file := range tt.files {
				index.putEntry(entry{track: file, song: identifySong(file.Track)})
			}
			l := &Library{ctx: t.Context(), complete: index, latest: index}
			got, ok := l.MatchSong(tt.want)
			if got.ID != tt.id || ok != (tt.id != "") {
				t.Fatalf("matched %q (%t), want %q", got.ID, ok, tt.id)
			}
		})
	}
}

func TestMatchSongIndexUpdatesAfterEditAndDelete(t *testing.T) {
	root := t.TempDir()
	data, _ := mp3WithCover(t)
	writeMusicFixture(t, filepath.Join(root, "test.mp3"), data)
	opened, err := os.OpenRoot(root)
	if err != nil {
		t.Fatal(err)
	}
	l := New(opened, model.LocalMusicSettings{}, nil)
	t.Cleanup(func() { l.Close() })
	if ready, scanning := l.MatchIndexStatus(); ready || !scanning {
		t.Fatal("cold scan must not block for the index")
	}
	tracks, err := l.List(t.Context(), false)
	if ready, scanning := l.MatchIndexStatus(); err != nil || len(tracks) != 1 || !ready || scanning {
		t.Fatalf("index not ready: %+v, %v", tracks, err)
	}
	old := tracks[0].Track
	if _, ok := l.MatchSong(old); !ok {
		t.Fatal("scanned track was not matched")
	}
	meta, err := l.Metadata(t.Context(), old.ID)
	if err != nil {
		t.Fatal(err)
	}
	newTitle := "另一个标题"
	_, err = l.Edit(t.Context(), old.ID, meta.Revision, audiotags.Changes{Title: &newTitle},
		func(_ context.Context, _ string, _ model.Track, install func() error) error { return install() })
	if err != nil {
		t.Fatal(err)
	}
	if _, ok := l.MatchSong(old); ok {
		t.Fatal("old title remained indexed after edit")
	}
	updated := old
	updated.Title = newTitle
	if got, ok := l.MatchSong(updated); !ok || got.ID != old.ID {
		t.Fatalf("edit did not publish its new title and stable ID: %v", got)
	}
	if err := l.Delete(t.Context(), old.ID); err != nil {
		t.Fatal(err)
	}
	if _, ok := l.MatchSong(updated); ok {
		t.Fatal("deleted track remained indexed")
	}
}

func TestMatchIndexWaitsForCompleteScanAndDoesNotRetryFailure(t *testing.T) {
	scanning := &scanIndex{entries: make(map[string]entry), changed: make(chan struct{}), done: make(chan struct{})}
	l := &Library{ctx: t.Context(), latest: scanning}
	file := matchFixture("partial", "歌曲", "歌手", "专辑", 180, nil)
	l.publish(scanning, []entry{{track: file, song: identifySong(file.Track)}}, 1)
	if ready, scanning := l.MatchIndexStatus(); ready || !scanning {
		t.Fatal("partial index reported ready")
	}
	if _, ok := l.MatchSong(file.Track); ok {
		t.Fatal("partial index matched a song before other versions were scanned")
	}
	close(scanning.changed)
	scanning.changed, scanning.err = nil, os.ErrPermission
	close(scanning.done)
	if ready, pending := l.MatchIndexStatus(); ready || pending || l.latest != scanning {
		t.Fatal("matching must not restart a failed scan")
	}
}
