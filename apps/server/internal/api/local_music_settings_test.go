package api

import (
	"encoding/binary"
	"encoding/json"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"testing"

	"melora/internal/localmusic"
	"melora/internal/model"
)

const musicSettingsPath = localMusicPath + "/settings"
const musicDirectoriesPath = localMusicPath + "/directories"

type musicResponse struct {
	model.LocalMusicSettings
	Configured bool
	FNOS       bool
}

func musicRequest[T any](t *testing.T, s *Server, endpoint string, patch map[string]any) T {
	t.Helper()
	method := http.MethodGet
	var body any
	if patch != nil {
		method = http.MethodPatch
		body = patch
	}
	w := request(s, method, endpoint, body, nil)
	assertStatus(t, w, http.StatusOK)
	var value T
	if err := json.Unmarshal(w.Body.Bytes(), &value); err != nil {
		t.Fatal(err)
	}
	return value
}

func TestLocalMusicSettingsStartDisabled(t *testing.T) {
	s, _, _ := setup(t, "")
	cfg := musicRequest[musicResponse](t, s, musicSettingsPath, nil)
	if cfg.Enabled || cfg.Configured || cfg.Root != "" || !cfg.PreferLocal || !cfg.ExcludeShort || !cfg.ExcludeSmall || cfg.FNOS {
		t.Fatal(cfg)
	}
	listing := musicRequest[directoryListing](t, s, musicDirectoriesPath, nil)
	if listing.Directories == nil || len(listing.Directories) != 0 {
		t.Fatal(listing)
	}
	for _, bad := range []map[string]any{{}, {"fnos": true}, {"excludeSmall": nil}, {"preferLocal": nil}, {"preferLocal": "false"}, {"root": false}, {"enabled": "true"}, {"root": s.cfg.DownloadRoot}, {"root": s.cfg.DataDir}} {
		assertStatus(t, request(s, http.MethodPatch, musicSettingsPath, bad, nil), http.StatusBadRequest)
	}
	next := musicRequest[musicResponse](t, s, musicSettingsPath, map[string]any{"enabled": true})
	if !next.Enabled || next.Configured || next.Root != "" {
		t.Fatal(next)
	}
	if session := musicRequest[map[string]any](t, s, "/api/v1/auth/session", nil); session["localPlaybackEnabled"] != false {
		t.Fatal("local playback preference requires a configured directory")
	}
}

func TestMusicSettingsRequireAuthentication(t *testing.T) {
	s, _, _ := setup(t, "local-music-integration-test-only-secret")
	for _, path := range []string{musicSettingsPath, musicDirectoriesPath} {
		assertStatus(t, request(s, http.MethodGet, path, nil, nil), http.StatusUnauthorized)
	}
	assertStatus(t, request(s, http.MethodPatch, musicSettingsPath, map[string]bool{"enabled": true}, nil), http.StatusUnauthorized)
}

func TestMusicSettingsFNOSReadOnly(t *testing.T) {
	s := gatewayServer(t)
	allowed := t.TempDir()
	if err := os.Chmod(allowed, 0555); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = os.Chmod(allowed, 0700) })
	s.cfg.DownloadRoots = []string{allowed}
	for _, endpoint := range []string{musicSettingsPath, musicDirectoriesPath} {
		assertStatus(t, gatewayRequest(s, "GET", s.cfg.BasePath+endpoint, "false", "", true), 403)
	}
	w := gatewayRequest(s, "GET", s.cfg.BasePath+musicDirectoriesPath, "true", "", true)
	assertStatus(t, w, 200)
	var list directoryListing
	if err := json.Unmarshal(w.Body.Bytes(), &list); err != nil || len(list.Directories) != 1 || list.Directories[0].Path != allowed {
		t.Fatal(w.Body.String())
	}
	w = gatewayRequest(s, "GET", s.cfg.BasePath+musicSettingsPath, "true", "", true)
	var initial musicResponse
	if err := json.Unmarshal(w.Body.Bytes(), &initial); err != nil || !initial.FNOS || initial.Enabled || initial.Root != "" {
		t.Fatal(w.Body.String())
	}
}

func TestLocalMusicSettingsSwitchFilterAndPersist(t *testing.T) {
	fixture, db, music := setup(t, "")
	cfg := fixture.cfg
	cfg.MusicRoot = music
	cfg.DownloadRoot = ""
	open := func() *Server {
		s, err := New(cfg, db, fixture.demo, nil)
		if err != nil {
			t.Fatal(err)
		}
		t.Cleanup(s.Close)
		return s
	}
	s := open()
	album := filepath.Join(music, "中文 专辑")
	if err := os.Mkdir(album, 0700); err != nil {
		t.Fatal(err)
	}
	if err := os.Symlink(fixture.cfg.DataDir, filepath.Join(music, "跳转")); err != nil {
		t.Fatal(err)
	}
	write := func(path string, size, rate int) {
		wave := append(musicWave()[:44], make([]byte, size-44)...)
		for offset, n := range map[int]int{4: size - 8, 24: rate, 28: rate * 2, 40: size - 44} {
			binary.LittleEndian.PutUint32(wave[offset:], uint32(n))
		}
		if err := os.WriteFile(path, wave, 0600); err != nil {
			t.Fatal(err)
		}
	}
	write(filepath.Join(music, "根目录.wav"), 8044, 8000)
	write(filepath.Join(album, "短.wav"), 44+59*32000, 16000)
	write(filepath.Join(album, "小.wav"), 44+60*16000, 8000)
	write(filepath.Join(album, "足一分钟.wav"), 44+60*32000, 16000)
	write(filepath.Join(album, "正好1MiB.wav"), 1<<20, 8000)
	list := func(n int) []localmusic.Track {
		t.Helper()
		result := musicRequest[struct {
			Configured bool
			Tracks     []localmusic.Track
		}](t, s, localMusicPath, nil)
		if len(result.Tracks) != n || result.Configured != (n != 0) {
			t.Fatalf("want %d, got %+v", n, result)
		}
		return result.Tracks
	}
	change := func(patch map[string]any) musicResponse {
		return musicRequest[musicResponse](t, s, musicSettingsPath, patch)
	}
	initial := change(nil)
	if !initial.Enabled || !initial.Configured || initial.Root != music || initial.ExcludeShort || initial.ExcludeSmall {
		t.Fatal(initial)
	}
	list(5)
	change(map[string]any{"excludeShort": true})
	list(3) // 500 毫秒与 59 秒的录音都应排除。
	change(map[string]any{"excludeShort": false})
	listing := musicRequest[directoryListing](t, s, musicDirectoriesPath+"?path="+url.QueryEscape(music), nil)
	if len(listing.Directories) != 1 || listing.Directories[0].Path != album || listing.Parent != "" || listing.Root != music {
		t.Fatal(listing)
	}
	listing = musicRequest[directoryListing](t, s, musicDirectoriesPath+"?path="+url.QueryEscape(album), nil)
	if listing.Parent != music || listing.Path != album {
		t.Fatal(listing)
	}
	if next := change(map[string]any{"root": album}); next.Root != album || !next.Configured {
		t.Fatal(next)
	}
	list(4)
	change(map[string]any{"excludeShort": true})
	list(3)
	change(map[string]any{"excludeSmall": true})
	tracks := list(2)
	for _, track := range tracks {
		if track.Size < 1<<20 || track.Duration < 60 {
			t.Fatal(track)
		}
	}
	for _, bad := range []string{filepath.Join(music, "跳转"), filepath.Dir(music), cfg.WebDir} {
		assertStatus(t, request(s, "PATCH", musicSettingsPath, map[string]any{"root": bad}, nil), 400)
		assertStatus(t, request(s, "GET", musicDirectoriesPath+"?path="+url.QueryEscape(bad), nil, nil), 400)
	}
	list(2)
	change(map[string]any{"excludeShort": false})
	list(3)
	change(map[string]any{"enabled": false})
	list(0)
	assertStatus(t, request(s, "GET", localMusicPath+"/"+tracks[0].ID+"/audio", nil, nil), 404)
	assertStatus(t, request(s, "POST", localMusicPath+"/delete", map[string]any{"ids": []string{tracks[0].ID}}, nil), 404)
	s.Close()
	s = open()
	session := musicRequest[map[string]any](t, s, "/api/v1/auth/session", nil)
	if session["localMusicEnabled"] != false {
		t.Fatal("disabled navigation still exposed")
	}
	if saved := change(nil); saved.Enabled || saved.Configured || saved.Root != album || !saved.ExcludeSmall || saved.ExcludeShort {
		t.Fatal(saved)
	}
	change(map[string]any{"enabled": true})
	list(3)
	s.Close()
	cfg.MusicRoot = t.TempDir()
	s = open()
	list(0)
	if revoked := change(nil); revoked.Configured || revoked.Root != album {
		t.Fatal(revoked)
	}
	change(map[string]any{"root": ""})
	s.Close()
	cfg.MusicRoot = music
	s = open()
	if cleared := change(nil); cleared.Root != "" || cleared.Configured {
		t.Fatal(cleared)
	}
}

func TestLocalMusicSupplementSwitchKeepsIndex(t *testing.T) {
	s, db, root := setup(t, "")
	cfg := s.cfg
	cfg.MusicRoot = root
	path := filepath.Join(root, "例子")
	if err := os.WriteFile(path+".wav", musicWave(), 0600); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(path+".lrc", []byte("[00:01.01]歌词"), 0600); err != nil {
		t.Fatal(err)
	}
	server, err := New(cfg, db, s.demo, nil)
	if err != nil {
		t.Fatal(err)
	}
	defer server.Close()
	settings, index := server.musicSnapshot()
	if settings.AutoComplete {
		t.Fatal("must opt in")
	}
	tracks, err := index.List(t.Context(), false)
	if err != nil || len(tracks) != 1 {
		t.Fatal(err)
	}
	base := localMusicPath + "/" + tracks[0].ID
	response := musicRequest[struct {
		Lines []struct {
			Time float64
			Text string
		}
		Source string
	}](t, server, base+"/lyrics", nil)
	if len(response.Lines) != 1 || response.Lines[0].Time != 1.01 || response.Source != "同名歌词文件" {
		t.Fatal(response)
	}
	if got := musicRequest[any](t, server, base+"/match", nil); got != nil {
		t.Fatal(got)
	}
	next := musicRequest[musicResponse](t, server, musicSettingsPath, map[string]any{"autoComplete": true})
	if !next.AutoComplete {
		t.Fatal(next)
	}
	if _, after := server.musicSnapshot(); index != after {
		t.Fatal("changed the library index")
	}
	server.Close()
	restarted, err := New(cfg, db, s.demo, nil)
	if err != nil {
		t.Fatal(err)
	}
	defer restarted.Close()
	if saved, _ := restarted.musicSnapshot(); !saved.AutoComplete {
		t.Fatal("not persisted")
	}
}

func TestPreferLocalPlaybackPersistsWithoutRebuildingLibrary(t *testing.T) {
	fixture, db, root := setup(t, "")
	cfg := fixture.cfg
	cfg.MusicRoot = root
	open := func() *Server {
		t.Helper()
		server, err := New(cfg, db, fixture.demo, nil)
		if err != nil {
			t.Fatal(err)
		}
		t.Cleanup(server.Close)
		return server
	}
	server := open()
	checkCapability := func(want bool) {
		t.Helper()
		session := musicRequest[map[string]any](t, server, "/api/v1/auth/session", nil)
		if session["localMusicEnabled"] != true || session["localPlaybackEnabled"] != want {
			t.Fatalf("session capabilities: localMusicEnabled=%v and localPlaybackEnabled=%v", session["localMusicEnabled"], session["localPlaybackEnabled"])
		}
	}
	checkCapability(true)
	_, index := server.musicSnapshot()
	if index == nil {
		t.Fatal("local library unavailable")
	}
	off := musicRequest[musicResponse](t, server, musicSettingsPath, map[string]any{"preferLocal": false})
	if off.PreferLocal || !off.Enabled || !off.Configured || off.Root != root {
		t.Fatal(off)
	}
	if _, after := server.musicSnapshot(); index != after {
		t.Fatal("preference change rebuilt the library")
	}
	checkCapability(false)
	server.Close()

	server = open()
	checkCapability(false)
	on := musicRequest[musicResponse](t, server, musicSettingsPath, map[string]any{"preferLocal": true})
	if !on.PreferLocal {
		t.Fatal(on)
	}
	checkCapability(true)
}
