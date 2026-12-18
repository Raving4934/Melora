package api

import (
	"context"
	"encoding/json"
	"fmt"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"melora/internal/localmusic"
)

type progressiveMusicResponse struct {
	Configured bool
	localmusic.Page
}

func TestLocalMusicProgressivePagesAndRefresh(t *testing.T) {
	fixture, db, music := setup(t, "")
	cfg := fixture.cfg
	cfg.MusicRoot = music
	s, err := New(cfg, db, fixture.demo, nil)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(s.Close)
	const songs = 641
	wave := musicWave()
	for i := range songs {
		if err := os.WriteFile(filepath.Join(music, fmt.Sprintf("曲目-%03d.wav", i)), wave, 0600); err != nil {
			t.Fatal(err)
		}
	}
	if err := os.WriteFile(filepath.Join(music, "损坏.wav"), []byte("invalid wave"), 0600); err != nil {
		t.Fatal(err)
	}
	if err := os.Symlink("曲目-000.wav", filepath.Join(music, "跳转.wav")); err != nil {
		t.Fatal(err)
	}
	const path = localMusicPath + "?progressive=1"
	get := func(cursor string) progressiveMusicResponse {
		t.Helper()
		uri := path
		if cursor != "" {
			uri += "&cursor=" + url.QueryEscape(cursor)
		}
		w := request(s, http.MethodGet, uri, nil, nil)
		assertStatus(t, w, http.StatusOK)
		var page progressiveMusicResponse
		if err := json.Unmarshal(w.Body.Bytes(), &page); err != nil {
			t.Fatal(err)
		}
		return page
	}

	started := time.Now()
	page := get("")
	firstResponse := time.Since(started)
	seen := map[string]bool{}
	var firstTrack time.Duration
	for {
		if !page.Configured || page.Reset || page.Cursor == "" || page.Tracks == nil || len(page.Tracks) > 200 {
			t.Fatalf("invalid progress page: %+v", page)
		}
		if len(page.Tracks) != 0 && len(seen) == 0 {
			firstTrack = time.Since(started)
			audio := request(s, http.MethodHead, localMusicPath+"/"+page.Tracks[0].ID+"/audio", nil, nil)
			assertStatus(t, audio, http.StatusOK)
		}
		for _, track := range page.Tracks {
			if seen[track.ID] || !localmusic.ValidID(track.ID) || track.ProviderID != "local" {
				t.Fatal("duplicate or invalid track", track)
			}
			seen[track.ID] = true
		}
		if !page.Pending {
			break
		}
		if time.Since(started) > 10*time.Second {
			t.Fatal("scan timed out after receiving", len(seen), "tracks")
		}
		if len(page.Tracks) == 0 {
			time.Sleep(2 * time.Millisecond)
		}
		page = get(page.Cursor)
	}
	if len(seen) != songs || page.Indexed != songs || page.Scanned != songs+1 {
		t.Fatalf("received %d, indexed %d, scanned %d", len(seen), page.Indexed, page.Scanned)
	}
	t.Logf("%d songs, first response %s, first track %s, complete %s", songs, firstResponse, firstTrack, time.Since(started))

	first := get("")
	generation, _, _ := strings.Cut(page.Cursor, ":")
	if len(first.Tracks) != 200 || !first.Pending || first.Scanning || first.Cursor != generation+":200" {
		t.Fatal("复用完整索引读取第一页不应触发扫描")
	}
	deleted := first.Tracks[0].ID
	w := request(s, http.MethodPost, localMusicPath+"/delete", map[string][]string{"ids": {deleted}}, nil)
	assertStatus(t, w, http.StatusOK)
	next := get(first.Cursor)
	third := get(next.Cursor)
	last := get(third.Cursor)
	if next.Scanning || third.Scanning || last.Scanning || len(next.Tracks) != 200 || len(third.Tracks) != 200 || len(last.Tracks) != songs-600 || last.Pending || last.Indexed != songs-1 {
		t.Fatalf("cursor moved after deletion: second=%d last=%d pending=%t", len(next.Tracks), len(last.Tracks), last.Pending)
	}
	oldCursor := last.Cursor
	if err := os.WriteFile(filepath.Join(music, "新增.wav"), wave, 0600); err != nil {
		t.Fatal(err)
	}
	_, library := s.musicSnapshot()
	tracks, err := library.List(t.Context(), true)
	if err != nil || len(tracks) != songs {
		t.Fatalf("complete refresh got %d tracks, %v", len(tracks), err)
	}
	if restarted := get(oldCursor); !restarted.Reset || restarted.Cursor == oldCursor || len(restarted.Tracks) != 200 {
		t.Fatal("stale cursor did not reset after refresh")
	}
	assertStatus(t, request(s, http.MethodPatch, musicSettingsPath, map[string]bool{"enabled": false}, nil), http.StatusOK)
	if disabled := get(oldCursor); disabled.Configured || disabled.Scanning || disabled.Pending || len(disabled.Tracks) != 0 || disabled.Tracks == nil {
		t.Fatalf("disabled library returned %+v", disabled)
	}
}

func TestLocalMusicProgressiveReadErrorAndRetry(t *testing.T) {
	fixture, db, music := setup(t, "")
	cfg := fixture.cfg
	cfg.MusicRoot = music
	s, err := New(cfg, db, fixture.demo, nil)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(s.Close)
	if err := os.Chmod(music, 0000); err != nil {
		t.Fatal(err)
	}
	defer os.Chmod(music, 0700)
	if info, err := os.ReadDir(music); err == nil {
		t.Skipf("test process can read mode-000 directories (%d entries)", len(info))
	}
	path := localMusicPath + "?progressive=1"
	ctx, cancel := context.WithTimeout(t.Context(), 5*time.Second)
	defer cancel()
	for ctx.Err() == nil {
		w := request(s, http.MethodGet, path, nil, nil)
		if w.Code != http.StatusOK {
			assertStatus(t, w, http.StatusInternalServerError)
			break
		}
		var pending progressiveMusicResponse
		if err := json.Unmarshal(w.Body.Bytes(), &pending); err != nil || !pending.Pending {
			t.Fatalf("expected pending scan before read error: %s", w.Body.String())
		}
		if path == localMusicPath+"?progressive=1" {
			path += "&cursor=" + url.QueryEscape(pending.Cursor)
		}
		time.Sleep(time.Millisecond)
	}
	if err := ctx.Err(); err != nil {
		t.Fatal(err)
	}
	if err := os.Chmod(music, 0700); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(music, "可重试.wav"), musicWave(), 0600); err != nil {
		t.Fatal(err)
	}
	w := request(s, http.MethodGet, localMusicPath+"?refresh=1", nil, nil)
	assertStatus(t, w, http.StatusOK)
	var response struct {
		Tracks []localmusic.Track
	}
	if err := json.Unmarshal(w.Body.Bytes(), &response); err != nil || len(response.Tracks) != 1 {
		t.Fatalf("retry did not reindex accessible file: %s", w.Body.String())
	}
}
