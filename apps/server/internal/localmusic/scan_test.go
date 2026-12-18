package localmusic

import (
	"context"
	"errors"
	"io"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"melora/internal/model"
)

func TestLocalMusicQueuedLookupCanBeCanceled(t *testing.T) {
	opened, err := os.OpenRoot(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	library := New(opened, model.LocalMusicSettings{}, nil)
	defer library.Close()
	library.latest = &scanIndex{
		generation: "test", entries: map[string]entry{},
		changed: make(chan struct{}), done: make(chan struct{}),
	}
	ctx, cancel := context.WithTimeout(t.Context(), 10*time.Millisecond)
	defer cancel()
	_, err = library.find(ctx, "local:"+strings.Repeat("a", 64))
	if !errors.Is(err, context.DeadlineExceeded) {
		t.Fatalf("pending lookup did not stop on deadline: %v", err)
	}
}

func TestLocalMusicPublishedTracksPlayableWhileScanning(t *testing.T) {
	root := t.TempDir()
	audio, _ := mp3WithCover(t)
	relative := "正在扫描.mp3"
	writeMusicFixture(t, filepath.Join(root, relative), audio)
	opened, err := os.OpenRoot(root)
	if err != nil {
		t.Fatal(err)
	}
	library := New(opened, model.LocalMusicSettings{}, nil)
	defer library.Close()
	item, ok := library.readTrack(opened, relative, ".mp3", "audio/mpeg", nil)
	if !ok {
		t.Fatal("could not read fixture metadata")
	}

	// 暂停在首批发布，验证播放不依赖扫描结束。
	scanning := &scanIndex{
		generation: "test", entries: map[string]entry{},
		changed: make(chan struct{}), done: make(chan struct{}),
	}
	library.latest = scanning
	library.publish(scanning, []entry{item}, 1)
	page, err := library.Page(t.Context(), "", false)
	if err != nil || !page.Pending || !page.Scanning || len(page.Tracks) != 1 {
		t.Fatalf("expected one pending track: %+v %v", page, err)
	}
	ctx, cancel := context.WithTimeout(t.Context(), 500*time.Millisecond)
	defer cancel()
	track, _, file, err := library.Open(ctx, page.Tracks[0].ID)
	if err != nil || track.ID != item.track.ID {
		t.Fatal("published track is not playable", err)
	}
	defer file.Close()
	if err := library.Close(); err != nil {
		t.Fatal(err)
	}
	if _, _, _, err := library.Open(t.Context(), track.ID); !errors.Is(err, ErrNotFound) {
		t.Fatalf("closed library returned %v", err)
	}
	if data, err := io.ReadAll(file); err != nil || len(data) != len(audio) {
		t.Fatalf("already open file was interrupted by library shutdown: %v", err)
	}
}

func TestLocalMusicDeletionWhileScanPublishes(t *testing.T) {
	root := t.TempDir()
	data, _ := mp3WithCover(t)
	writeMusicFixture(t, filepath.Join(root, "song.mp3"), data)
	opened, err := os.OpenRoot(root)
	if err != nil {
		t.Fatal(err)
	}
	library := New(opened, model.LocalMusicSettings{}, nil)
	defer library.Close()
	tracks, err := library.List(t.Context(), false)
	if err != nil || len(tracks) != 1 {
		t.Fatalf("seed fixture: %v %v", tracks, err)
	}
	buffered := library.complete.entries[tracks[0].ID]
	scanning := &scanIndex{
		generation: "refresh", entries: map[string]entry{},
		changed: make(chan struct{}), done: make(chan struct{}),
	}
	library.latest = scanning
	if ready, pending := library.MatchIndexStatus(); !ready || pending {
		t.Fatal("previous snapshot must remain available during refresh")
	}
	if _, ok := library.MatchSong(tracks[0].Track); !ok {
		t.Fatal("cannot match from the previous snapshot during refresh")
	}
	if err := library.Delete(t.Context(), tracks[0].ID); err != nil {
		t.Fatal(err)
	}
	library.publish(scanning, []entry{buffered}, 1)
	if _, ok := library.MatchSong(tracks[0].Track); ok {
		t.Fatal("deletion did not remove match from previous snapshot")
	}
	page, err := library.Page(t.Context(), scanning.generation+":0", false)
	if err != nil || len(page.Tracks) != 0 || page.Indexed != 0 || page.Scanned != 1 {
		t.Fatalf("deleted track was published: %+v %v", page, err)
	}
}
