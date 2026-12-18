package api

import (
	"bytes"
	"context"
	"encoding/json"
	"net"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"melora/internal/localmusic"
	"melora/internal/model"
)

func TestFNOSFileEntryUsesGatewayAuthorizationWithoutRedirect(t *testing.T) {
	s := gatewayServer(t)
	query := "?" + url.Values{"path": {"/vol1/1000/音乐/曲目 + 与 &.wav"}}.Encode()
	for _, path := range []string{"/app/melora", "/app/melora/"} {
		w := gatewayRequest(s, http.MethodGet, path+query, "true", "", true)
		assertStatus(t, w, http.StatusOK)
		if w.Header().Get("Referrer-Policy") != "no-referrer" || w.Header().Get("Cache-Control") != "no-store" ||
			w.Header().Get("Location") != "" || strings.Contains(w.Body.String(), "曲目") {
			t.Fatal("unexpected entry response", w.Header())
		}
		assertStatus(t, gatewayRequest(s, http.MethodGet, path+query, "false", "", true), http.StatusForbidden)
		assertStatus(t, gatewayRequest(s, http.MethodGet, path+query, "true", "", false), http.StatusUnauthorized)
	}
	assertStatus(t, gatewayRequest(s, http.MethodGet, "/app/melora", "true", "", true), http.StatusPermanentRedirect)
}

func TestFNOSOpenIndexedMusicAndShowFileDetails(t *testing.T) {
	standalone, db, grant := setup(t, "")
	music := filepath.Join(grant, "曲库")
	if err := os.Mkdir(music, 0700); err != nil {
		t.Fatal(err)
	}
	fileName := "曲目 + 与 &.wav"
	trackPath := filepath.Join(music, fileName)
	otherPath := filepath.Join(grant, fileName)
	invalidAudio := filepath.Join(music, "损坏.wav")
	for path, contents := range map[string][]byte{trackPath: musicWave(), otherPath: musicWave(), invalidAudio: []byte("bad audio")} {
		if err := os.WriteFile(path, contents, 0600); err != nil {
			t.Fatal(err)
		}
	}
	fileLink := filepath.Join(music, "链接.wav")
	alias := filepath.Join(filepath.Dir(grant), "我的音乐")
	if err := os.Symlink(otherPath, fileLink); err != nil {
		t.Fatal(err)
	}
	if err := os.Symlink(music, alias); err != nil {
		t.Fatal(err)
	}
	if err := db.SaveLocalMusicSettings(t.Context(), model.LocalMusicSettings{Enabled: true, Root: music}); err != nil {
		t.Fatal(err)
	}
	cfg := standalone.cfg
	cfg.BasePath = "/app/melora"
	cfg.SocketPath = "/tmp/melora-unit-gateway.sock"
	cfg.GatewayAuth = "fnos-admin"
	cfg.DownloadRoots = []string{grant}
	s, err := New(cfg, db, standalone.demo, nil)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(s.Close)

	openPath := localMusicPath + "/open-file"
	open := func(path, role string, csrf, socket bool) *httptest.ResponseRecorder {
		t.Helper()
		body, err := json.Marshal(map[string]string{"path": path})
		if err != nil {
			t.Fatal(err)
		}
		const origin = "http://192.168.88.2:5666"
		r := httptest.NewRequest(http.MethodPost, origin+cfg.BasePath+openPath, bytes.NewReader(body))
		if socket {
			r = r.WithContext(context.WithValue(r.Context(), http.LocalAddrContextKey, &net.UnixAddr{Name: cfg.SocketPath, Net: "unix"}))
		}
		r.Header.Set("Content-Type", "application/json")
		r.Header.Set("Origin", origin)
		r.Header.Set("X-Trim-Userid", "1000")
		r.Header.Set("X-Trim-Username", "fnOS Admin")
		r.Header.Set("X-Trim-Isadmin", role)
		if csrf {
			r.Header.Set(csrfHeader, s.csrfToken("1000", origin, time.Now().Add(csrfLifetime)))
		}
		w := httptest.NewRecorder()
		s.ServeHTTP(w, r)
		return w
	}
	assertStatus(t, open(trackPath, "false", true, true), http.StatusForbidden)
	assertStatus(t, open(trackPath, "true", false, true), http.StatusForbidden)
	assertStatus(t, open(trackPath, "true", true, false), http.StatusUnauthorized)
	assertStatus(t, open("曲目.wav", "true", true, true), http.StatusBadRequest)
	for _, candidate := range []string{otherPath, fileLink, invalidAudio, filepath.Join(t.TempDir(), fileName)} {
		w := open(candidate, "true", true, true)
		assertStatus(t, w, http.StatusNotFound)
		if strings.Contains(w.Body.String(), candidate) {
			t.Fatal("lookup error exposed a path")
		}
	}
	w := open(trackPath, "true", true, true)
	assertStatus(t, w, http.StatusOK)
	var track localmusic.Track
	if err := json.Unmarshal(w.Body.Bytes(), &track); err != nil || !localmusic.ValidID(track.ID) ||
		track.FileName != fileName || strings.Contains(w.Body.String(), music) {
		t.Fatal("unexpected track result", err)
	}
	aliased := open(filepath.Join(alias, fileName), "true", true, true)
	assertStatus(t, aliased, http.StatusOK)
	if aliased.Body.String() != w.Body.String() {
		t.Fatal("authorized directory alias returned a different track")
	}
	details := localMusicPath + "/" + track.ID + "/file-path"
	assertStatus(t, request(standalone, http.MethodPost, openPath, map[string]string{"path": trackPath}, nil), http.StatusMethodNotAllowed)
	assertStatus(t, request(standalone, http.MethodGet, details, nil, nil), http.StatusNotFound)
	assertStatus(t, gatewayRequest(s, http.MethodGet, cfg.BasePath+details, "true", "", false), http.StatusUnauthorized)
	assertStatus(t, gatewayRequest(s, http.MethodGet, cfg.BasePath+details, "false", "", true), http.StatusForbidden)
	w = gatewayRequest(s, http.MethodGet, cfg.BasePath+details, "true", "", true)
	assertStatus(t, w, http.StatusOK)
	var result struct{ Path string }
	if err := json.Unmarshal(w.Body.Bytes(), &result); err != nil || result.Path != trackPath || w.Header().Get("Cache-Control") != "no-store" {
		t.Fatal("invalid file details response", err)
	}
	if err := os.Remove(trackPath); err != nil {
		t.Fatal(err)
	}
	assertStatus(t, gatewayRequest(s, http.MethodGet, cfg.BasePath+details, "true", "", true), http.StatusNotFound)
}
