package api

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"net"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"reflect"
	"strings"
	"sync"
	"testing"
	"time"

	"melora/internal/lxsource"
	"melora/internal/netguard"
)

const (
	sourceUpdateFixtureURL = "https://cdn.example.test/source.js?key=fixture"
	sourceUpdateOldScript  = "/*\n * @version 1.0\n */\nvoid 0;"
	sourceUpdateNewScript  = "/*\n * @version 2.0\n */\nconst marker = 'UPDATE-FIXTURE-CONTENT';"
)

func decodeSourceUpdate(t *testing.T, response *httptest.ResponseRecorder) sourceUpdateInfo {
	t.Helper()
	assertStatus(t, response, http.StatusOK)
	if response.Header().Get("Cache-Control") != "no-store" {
		t.Fatal("update confirmation response was cacheable")
	}
	var update sourceUpdateInfo
	if err := json.Unmarshal(response.Body.Bytes(), &update); err != nil || len(update.Token) != 48 {
		t.Fatalf("invalid source update: %+v, %v", update, err)
	}
	return update
}

func TestSourceUpdateStandaloneFlow(t *testing.T) {
	s, manager, _ := liveSetup(t, "source-url-token-01234567890123456789")
	previous, _, err := manager.Import(t.Context(), "original.JS", []byte(sourceUpdateOldScript), []string{"allow.example.test"})
	if err != nil {
		t.Fatal(err)
	}
	path := "/api/v1/sources/" + previous.ID
	calls := 0
	script := sourceUpdateOldScript
	s.fetchSourceURL = func(_ context.Context, raw string) (netguard.PublicFetchResult, error) {
		calls++
		if raw != sourceUpdateFixtureURL {
			t.Fatalf("unexpected remote source URL: %q", raw)
		}
		return netguard.PublicFetchResult{StatusCode: http.StatusOK, Body: []byte("\uFEFF" + script)}, nil
	}
	body := map[string]string{"url": sourceUpdateFixtureURL}
	assertStatus(t, request(s, http.MethodPost, path+"/check-update", body, nil), http.StatusUnauthorized)
	assertStatus(t, request(s, http.MethodPost, path+"/apply-update", map[string]string{"token": "absent"}, nil), http.StatusUnauthorized)
	if calls != 0 {
		t.Fatal("checked a remote script without a session")
	}
	firstSession, secondSession := sourceURLCookie(t, s), sourceURLCookie(t, s)
	same := request(s, http.MethodPost, path+"/check-update", body, firstSession)
	assertStatus(t, same, http.StatusOK)
	if strings.TrimSpace(same.Body.String()) != "null" {
		t.Fatalf("identical normalized bytes exposed an update: %s", same.Body)
	}
	script = sourceUpdateNewScript
	before := manager.List()
	response := request(s, http.MethodPost, path+"/check-update", body, firstSession)
	candidate := decodeSourceUpdate(t, response)
	want := sha256.Sum256([]byte(sourceUpdateNewScript))
	if candidate.Digest != hex.EncodeToString(want[:]) || candidate.CurrentVersion != "1.0" || candidate.RemoteVersion != "2.0" {
		t.Fatalf("inconsistent update preview: %+v", candidate)
	}
	if strings.Contains(response.Body.String(), "UPDATE-FIXTURE-CONTENT") ||
		strings.Contains(response.Body.String(), "cdn.example.test") || !reflect.DeepEqual(before, manager.List()) {
		t.Fatal("checking for updates exposed or installed the remote source")
	}

	apply := map[string]string{"token": candidate.Token}
	assertStatus(t, request(s, http.MethodPost, path+"/apply-update", apply, secondSession), http.StatusConflict)
	assertStatus(t, request(s, http.MethodPost, "/api/v1/sources/"+strings.Repeat("0", 24)+"/apply-update", apply, firstSession), http.StatusConflict)
	installed := request(s, http.MethodPost, path+"/apply-update", apply, firstSession)
	assertStatus(t, installed, http.StatusCreated)
	var updated lxsource.Source
	if err := json.Unmarshal(installed.Body.Bytes(), &updated); err != nil {
		t.Fatal(err)
	}
	if updated.ID != candidate.Digest[:24] || updated.Status != "ready" ||
		updated.Filename != previous.Filename || !reflect.DeepEqual(updated.AllowHTTPHosts, previous.AllowHTTPHosts) {
		t.Fatalf("unexpected updated source: %+v", updated)
	}
	if state := manager.List(); state.ActiveID != updated.ID || len(state.Items) != 2 || !reflect.DeepEqual(state.Items[0], previous) {
		t.Fatalf("update lost the original source or its selection: %+v", state)
	}
	assertStatus(t, request(s, http.MethodPost, path+"/apply-update", apply, firstSession), http.StatusConflict)
	assertStatus(t, request(s, http.MethodPost, path+"/read-update", apply, firstSession), http.StatusNotFound)
	if calls != 2 {
		t.Fatalf("confirmation downloaded the script again: %d requests", calls)
	}
}

func TestSourceUpdateRechecksSourceBeforeSaving(t *testing.T) {
	s, manager, _ := liveSetup(t, "")
	previous, _, err := manager.Import(t.Context(), "before.js", []byte(sourceUpdateOldScript), nil)
	if err != nil {
		t.Fatal(err)
	}
	s.fetchSourceURL = func(context.Context, string) (netguard.PublicFetchResult, error) {
		return netguard.PublicFetchResult{StatusCode: 200, Body: []byte(sourceUpdateNewScript)}, nil
	}
	path := "/api/v1/sources/" + previous.ID
	body := map[string]string{"url": sourceUpdateFixtureURL}
	candidate := decodeSourceUpdate(t, request(s, http.MethodPost, path+"/check-update", body, nil))
	if _, err = manager.Delete(previous.ID); err != nil {
		t.Fatal(err)
	}
	assertStatus(t, request(s, http.MethodPost, path+"/apply-update", map[string]string{"token": candidate.Token}, nil), http.StatusNotFound)
	if state := manager.List(); len(state.Items) != 0 || state.ActiveID != "" {
		t.Fatalf("confirmed update recreated a deleted source: %+v", state)
	}
}

func TestSourceUpdateGatewaySessionAndCSRF(t *testing.T) {
	s := gatewayServer(t)
	manager, err := lxsource.New(filepath.Join(t.TempDir(), "sources"), &sourceRunner{})
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = manager.Close() })
	s.UseLiveSources(manager, nil)
	previous, _, err := manager.Import(t.Context(), "gateway.js", []byte(sourceUpdateOldScript), nil)
	if err != nil {
		t.Fatal(err)
	}
	s.fetchSourceURL = func(context.Context, string) (netguard.PublicFetchResult, error) {
		return netguard.PublicFetchResult{StatusCode: 200, Body: []byte(sourceUpdateNewScript)}, nil
	}

	const origin = "https://fnos.example.test"
	requestGateway := func(method, path, uid, csrf string, body any) *httptest.ResponseRecorder {
		data, _ := json.Marshal(body)
		r := httptest.NewRequest(method, "http://melora-gateway"+s.cfg.BasePath+"/api/v1"+path, bytes.NewReader(data))
		r = r.WithContext(context.WithValue(r.Context(), http.LocalAddrContextKey, &net.UnixAddr{Name: s.cfg.SocketPath, Net: "unix"}))
		r.Header.Set("Origin", origin)
		r.Header.Set("Content-Type", "application/json")
		r.Header.Set("X-Trim-Userid", uid)
		r.Header.Set("X-Trim-Username", "fnOS Admin")
		r.Header.Set("X-Trim-Isadmin", "true")
		if csrf != "" {
			r.Header.Set(csrfHeader, csrf)
		}
		w := httptest.NewRecorder()
		s.ServeHTTP(w, r)
		return w
	}
	session := func(uid string) string {
		response := requestGateway(http.MethodGet, "/auth/session", uid, "", nil)
		assertStatus(t, response, http.StatusOK)
		var data struct {
			CSRFToken string `json:"csrfToken"`
		}
		if err := json.Unmarshal(response.Body.Bytes(), &data); err != nil || data.CSRFToken == "" {
			t.Fatalf("gateway session failed: %v", err)
		}
		return data.CSRFToken
	}
	path := "/sources/" + previous.ID
	url := map[string]string{"url": sourceUpdateFixtureURL}
	csrf := session("1000")
	assertStatus(t, requestGateway(http.MethodPost, path+"/check-update", "1000", "", url), http.StatusForbidden)
	check := decodeSourceUpdate(t, requestGateway(http.MethodPost, path+"/check-update", "1000", csrf, url))
	apply := map[string]string{"token": check.Token}
	assertStatus(t, requestGateway(http.MethodPost, path+"/apply-update", "1000", "", apply), http.StatusForbidden)
	assertStatus(t, requestGateway(http.MethodPost, path+"/apply-update", "1001", session("1001"), apply), http.StatusConflict)
	assertStatus(t, requestGateway(http.MethodPost, path+"/apply-update", "1000", csrf, apply), http.StatusCreated)
}

func TestSourceUpdateCacheExpiryAndLimit(t *testing.T) {
	var checks sourceUpdateChecks
	owner := sourceUpdateOwner{uid: "1000"}
	oldest := checks.issue(owner, "a", []byte("old"))
	item := checks.pending[oldest]
	item.expires = time.Now().Add(-time.Second)
	checks.pending[oldest] = item
	if checks.take(owner, "a", oldest) != nil || len(checks.pending) != 0 {
		t.Fatal("expired confirmation remained usable")
	}

	oldest = checks.issue(owner, "a", []byte("old"))
	item = checks.pending[oldest]
	item.expires = time.Now().Add(time.Minute)
	checks.pending[oldest] = item
	for i := 0; i < sourceUpdateLimit; i++ {
		checks.issue(owner, "a", []byte("new"))
	}
	if len(checks.pending) != sourceUpdateLimit || checks.take(owner, "a", oldest) != nil {
		t.Fatal("confirmation cache failed to evict the oldest entry")
	}
}

func TestSourceUpdateAndImportShareFetchLimit(t *testing.T) {
	s, manager, _ := liveSetup(t, "")
	previous, _, err := manager.Import(t.Context(), "before.js", []byte(sourceUpdateOldScript), nil)
	if err != nil {
		t.Fatal(err)
	}
	entered := make(chan struct{}, sourceFetchLimit)
	release := make(chan struct{})
	results := make(chan *httptest.ResponseRecorder, sourceFetchLimit)
	s.fetchSourceURL = func(ctx context.Context, _ string) (netguard.PublicFetchResult, error) {
		entered <- struct{}{}
		select {
		case <-release:
		case <-ctx.Done():
		}
		return netguard.PublicFetchResult{}, netguard.ErrRequest
	}
	var releaseOnce sync.Once
	unblock := func() { releaseOnce.Do(func() { close(release) }) }
	var active sync.WaitGroup
	t.Cleanup(func() { unblock(); active.Wait() })
	body := map[string]string{"url": sourceUpdateFixtureURL}
	path := "/api/v1/sources/" + previous.ID + "/check-update"
	for i := 0; i < sourceFetchLimit; i++ {
		active.Add(1)
		go func() {
			defer active.Done()
			results <- request(s, http.MethodPost, path, body, nil)
		}()
	}
	for i := 0; i < sourceFetchLimit; i++ {
		select {
		case <-entered:
		case <-time.After(4 * time.Second):
			t.Fatal("concurrent checks did not reach the shared fetcher")
		}
	}
	assertStatus(t, request(s, http.MethodPost, "/api/v1/sources/import-url", body, nil), http.StatusTooManyRequests)
	unblock()
	for i := 0; i < sourceFetchLimit; i++ {
		select {
		case result := <-results:
			assertStatus(t, result, http.StatusUnprocessableEntity)
		case <-time.After(4 * time.Second):
			t.Fatal("pending check did not return after the fetch failed")
		}
	}
	active.Wait()
	s.fetchSourceURL = func(context.Context, string) (netguard.PublicFetchResult, error) {
		return netguard.PublicFetchResult{StatusCode: 200, Body: []byte(sourceUpdateNewScript)}, nil
	}
	decodeSourceUpdate(t, request(s, http.MethodPost, path, body, nil))
}
