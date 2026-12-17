package api

import (
	"bytes"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
)

const davFixturePassword = "fixture-application-password"

func davAPI(t *testing.T, s *Server, method, route, generation string, body any, cookie *http.Cookie, peer string) *httptest.ResponseRecorder {
	t.Helper()
	var raw []byte
	if body != nil {
		var err error
		raw, err = json.Marshal(body)
		if err != nil {
			t.Fatal(err)
		}
	}
	r := httptest.NewRequest(method, "http://127.0.0.1:3780/api/v1/dav/"+route, bytes.NewReader(raw))
	r.RemoteAddr = peer
	r.Header.Set("Origin", "http://127.0.0.1:3780")
	r.Header.Set(davGenerationHeader, generation)
	if body != nil {
		r.Header.Set("Content-Type", "application/json")
	}
	if cookie != nil {
		r.AddCookie(cookie)
	}
	w := httptest.NewRecorder()
	s.ServeHTTP(w, r)
	if strings.Contains(w.Body.String(), davFixturePassword) || w.Header().Get("Cache-Control") != "no-store" {
		t.Fatal("WebDAV response exposed credentials or may be cached")
	}
	return w
}

func davViewAt(t *testing.T, w *httptest.ResponseRecorder) davView {
	t.Helper()
	assertStatus(t, w, http.StatusOK)
	var view davView
	if err := json.Unmarshal(w.Body.Bytes(), &view); err != nil {
		t.Fatal(err)
	}
	return view
}

func davUpdate(revision string, config davConfig) map[string]any {
	return map[string]any{"revision": revision, "config": config}
}

func TestDAVSettingsAcrossSessionsAndGenerations(t *testing.T) {
	const local = "127.0.0.1:12345"
	const token = "dav-fixture-admin-token-sufficient-length-12345678"
	s, db, _ := setup(t, token)
	generation := db.DataIdentity().Generation
	read := func(cookie *http.Cookie, gen string) *httptest.ResponseRecorder {
		return davAPI(t, s, http.MethodGet, "config", gen, nil, cookie, local)
	}
	login := func() *http.Cookie {
		w := request(s, http.MethodPost, "/api/v1/auth/session", map[string]string{"token": token}, nil)
		assertStatus(t, w, http.StatusOK)
		return w.Result().Cookies()[0]
	}
	a, b := login(), login()
	assertStatus(t, read(nil, generation), http.StatusUnauthorized)
	assertStatus(t, read(a, strings.Repeat("a", 32)), http.StatusConflict)
	initial := davViewAt(t, read(a, generation))
	if initial.Config != nil || initial.Revision != "" {
		t.Fatal("unexpected initial config")
	}
	config := davConfig{Server: "https://dav.example.net/dav/", Account: "fixture", Password: davFixturePassword, Enabled: true}
	updated := davViewAt(t, davAPI(t, s, http.MethodPut, "config", generation, davUpdate(initial.Revision, config), a, local))
	other := davViewAt(t, read(b, generation))
	if updated.Revision != other.Revision || other.Config == nil || !other.Config.Enabled || !other.Config.HasPassword || other.Config.Folder != "Melora" {
		t.Fatalf("authenticated browser got different config: %+v", other)
	}
	for _, name := range []string{davKeyFile, davConfigFile} {
		path := filepath.Join(s.cfg.DataDir, name)
		info, err := os.Lstat(path)
		if err != nil || !info.Mode().IsRegular() || info.Mode().Perm() != 0600 {
			t.Fatalf("unexpected file protection for %s: %v %v", name, info, err)
		}
		raw, err := os.ReadFile(path)
		if err != nil || bytes.Contains(raw, []byte(davFixturePassword)) {
			t.Fatalf("credential was written as plaintext in %s", name)
		}
	}
	stored, saved, err := readDavConfig(s.cfg.DataDir, generation)
	if err != nil || saved == nil || saved.Password != davFixturePassword || stored.Revision != updated.Revision {
		t.Fatalf("persistent config does not decrypt for current generation: %v", err)
	}
	different, stale, err := readDavConfig(s.cfg.DataDir, strings.Repeat("b", 32))
	if err != nil || stale != nil || different.Revision != "" {
		t.Fatal("new generation reused another library's config")
	}
	off := davViewAt(t, davAPI(t, s, http.MethodPut, "config", generation, map[string]any{
		"revision": updated.Revision, "enabled": false,
	}, b, local))
	if off.Config == nil || off.Config.Enabled || !off.Config.HasPassword {
		t.Fatalf("disabling changed credentials: %+v", off)
	}
	assertStatus(t, davAPI(t, s, http.MethodDelete, "config", generation, map[string]string{"revision": updated.Revision}, a, local), http.StatusConflict)
	cleared := davViewAt(t, davAPI(t, s, http.MethodDelete, "config", generation, map[string]string{"revision": off.Revision}, a, local))
	if cleared.Config != nil || cleared.Revision == "" {
		t.Fatal("clear did not persist a tombstone")
	}
	assertStatus(t, davAPI(t, s, http.MethodPut, "config", generation, davUpdate("", config), b, local), http.StatusConflict)
}

func TestDAVRelayUsesOnlyCredentialsForItsAddressAndAccount(t *testing.T) {
	const local = "127.0.0.1:12345"
	s, db, _ := setup(t, "")
	generation := db.DataIdentity().Generation
	var mu sync.Mutex
	var calls []struct{ path, authorization, method string }
	upstream := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		_, password, _ := r.BasicAuth()
		mu.Lock()
		calls = append(calls, struct{ path, authorization, method string }{r.URL.Path, password, r.Method})
		mu.Unlock()
		if r.URL.Path == "/redirect/" {
			http.Redirect(w, r, "/unrelated/", http.StatusTemporaryRedirect)
			return
		}
		w.WriteHeader(http.StatusMultiStatus)
		w.Write([]byte("<multistatus xmlns=\"DAV:\"/>"))
	}))
	defer upstream.Close()
	profile := davConfig{
		Server: upstream.URL + "/dav/", Account: "account",
		Folder: "乐屿", Password: davFixturePassword, Enabled: true,
	}
	saved := davViewAt(t, davAPI(t, s, http.MethodPut, "config", generation, davUpdate("", profile), nil, local))
	send := func(input davRelayRequest, peer string, want int) {
		t.Helper()
		assertStatus(t, davAPI(t, s, http.MethodPost, "relay", generation, input, nil, peer), want)
	}
	base := davRelayRequest{Revision: saved.Revision, Method: davPropfind, Location: "base"}
	send(base, local, http.StatusOK)
	send(base, "192.0.2.1:12345", http.StatusBadRequest)
	test := base
	candidate := profile
	candidate.Password = ""
	candidate.Folder = "另一目录"
	test.Config = &candidate
	send(test, local, http.StatusOK)
	candidate.Server = upstream.URL + "/redirect/"
	w := davAPI(t, s, http.MethodPost, "relay", generation, test, nil, local)
	assertStatus(t, w, http.StatusOK)
	var redirect davRelayResponse
	if err := json.Unmarshal(w.Body.Bytes(), &redirect); err != nil || redirect.Status != http.StatusTemporaryRedirect {
		t.Fatalf("unexpected redirect behavior: %+v %v", redirect, err)
	}
	candidate.Server = profile.Server
	candidate.Account = "other"
	send(test, local, http.StatusOK)

	// 同步记录使用自己的有界信封，普通 API 的 64 KiB 限制不应截断它。
	record := `{"record":"` + strings.Repeat("x", 80<<10) + `"}`
	hash := sha256.Sum256([]byte(record))
	filename := "melora-records-v2-12345678-1234-1234-1234-123456789123-7-" + hex.EncodeToString(hash[:]) + ".json"
	send(davRelayRequest{Revision: saved.Revision, Method: http.MethodPut, Location: "records", Name: filename, Body: record}, local, http.StatusOK)
	send(davRelayRequest{Revision: saved.Revision, Method: http.MethodPut, Location: "records", Name: filename, Body: "[]"}, local, http.StatusBadRequest)
	send(davRelayRequest{Revision: saved.Revision, Method: http.MethodGet, Location: "records", Name: "../other.json"}, local, http.StatusBadRequest)
	send(davRelayRequest{Revision: saved.Revision, Method: http.MethodDelete, Location: "records", Name: filename}, local, http.StatusBadRequest)
	send(davRelayRequest{Revision: "old", Method: davPropfind, Location: "base"}, local, http.StatusConflict)
	mu.Lock()
	defer mu.Unlock()
	if len(calls) != 5 || calls[0].authorization != davFixturePassword || calls[1].authorization != davFixturePassword ||
		calls[2].authorization != "" || calls[3].authorization != "" || calls[4].authorization != davFixturePassword ||
		calls[4].path != "/dav/乐屿/records/"+filename || calls[4].method != http.MethodPut {
		t.Fatalf("unexpected relay calls or credential forwarding policy: total=%d", len(calls))
	}
}
