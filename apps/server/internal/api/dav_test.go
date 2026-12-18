package api

import (
	"bytes"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"melora/internal/davsync"
)

const davFixturePassword = "fixture-application-password"

func davAPI(t *testing.T, s *Server, method, route, generation string, body any, cookie *http.Cookie, peer string, prefer ...string) *httptest.ResponseRecorder {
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
	if len(prefer) > 0 {
		r.Header.Set("Prefer", prefer[0])
	}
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
	remote := httptest.NewServer(http.NotFoundHandler())
	defer remote.Close()
	config := davConfig{Server: remote.URL + "/dav/", Account: "fixture", Password: davFixturePassword, Enabled: true}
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

func TestDAVTestUsesOnlyCredentialsForItsAddressAndAccount(t *testing.T) {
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
		fmt.Fprint(w, davListing(r.URL.EscapedPath()))
	}))
	defer upstream.Close()
	profile := davConfig{
		Server: upstream.URL + "/dav/", Account: "account",
		Folder: "乐屿", Password: davFixturePassword,
	}
	saved := davViewAt(t, davAPI(t, s, "PUT", "config", generation, davUpdate("", profile), nil, local))
	send := func(rev string, candidate davConfig, peer string, want int) {
		t.Helper()
		assertStatus(t, davAPI(t, s, "POST", "test", generation, davUpdate(rev, candidate), nil, peer), want)
	}
	candidate := profile
	candidate.Password = ""
	send(saved.Revision, candidate, local, 200)
	send(saved.Revision, candidate, "192.0.2.1:12345", 400)
	candidate.Folder = "另一目录"
	send(saved.Revision, candidate, local, 200)
	candidate.Server = upstream.URL + "/redirect/"
	send(saved.Revision, candidate, local, 502)
	candidate.Server = profile.Server
	candidate.Account = "other"
	send(saved.Revision, candidate, local, 200)
	send("old", candidate, local, 409)
	assertStatus(t, davAPI(t, s, "POST", "test", generation, map[string]string{"method": "PUT"}, nil, local), 400)
	mu.Lock()
	defer mu.Unlock()
	if len(calls) != 4 || calls[0].authorization != davFixturePassword || calls[1].authorization != davFixturePassword || calls[2].authorization != "" || calls[3].authorization != "" {
		t.Fatalf("unexpected credential forwarding or redirects: total=%d", len(calls))
	}
	for _, call := range calls {
		if call.method != davPropfind || (call.path != "/dav/" && call.path != "/redirect/") {
			t.Fatal("test endpoint could access an arbitrary DAV object")
		}
	}
}

func davListing(directory string, names ...string) string {
	var value strings.Builder
	value.WriteString(`<?xml version="1.0"?><d:multistatus xmlns:d="DAV:"><d:response><d:href>` + directory + `</d:href><d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>`)
	for _, name := range names {
		value.WriteString(`<d:response><d:href>` + directory + name + `</d:href></d:response>`)
	}
	value.WriteString("</d:multistatus>")
	return value.String()
}

func TestDAVListingAndImmutableWrites(t *testing.T) {
	payload := []byte(`{"record":"` + strings.Repeat("x", 80<<10) + `"}`)
	hash := sha256.Sum256(payload)
	name := "melora-records-v2-12345678-1234-1234-1234-123456789123-7-" + hex.EncodeToString(hash[:]) + ".json"
	root, _ := url.Parse("https://example.org/dav/音乐/")
	dir := root.EscapedPath()
	listing := davListing(dir, name, name, "records/"+name, "unknown.json", davsync.LegacyFilename)
	names, err := parseDavListing([]byte(listing), *root)
	if err != nil || len(names) != 2 || names[0] != name || names[1] != davsync.LegacyFilename {
		t.Fatalf("names %+v: %v", names, err)
	}
	for _, bad := range []string{davListing("/other/"), `<!DOCTYPE data>` + listing, listing + listing, `<html/>`, strings.ReplaceAll(listing, "DAV:", "wrong:"), davListing("https://elsewhere.example" + dir)} {
		if _, err := parseDavListing([]byte(bad), *root); err == nil {
			t.Fatal("accepted wrong directory or invalid XML")
		}
	}
	var puts atomic.Int32
	upstream := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/dav/音乐/records/"+name {
			t.Error("unexpected write target")
		}
		switch r.Method {
		case "PUT":
			body, _ := io.ReadAll(r.Body)
			if !bytes.Equal(body, payload) || r.Header.Get("If-None-Match") != "*" {
				t.Error("invalid immutable upload")
			}
			if puts.Add(1) > 1 {
				w.WriteHeader(412)
				return
			}
			w.WriteHeader(201)
		case "GET":
			if puts.Load() == 2 {
				w.Write(payload)
			}
		default:
			t.Error("unexpected request")
		}
	}))
	defer upstream.Close()
	base, closeIdle := openDav(davConfig{Server: upstream.URL + "/dav/"})
	defer closeIdle()
	files := base.child("音乐").child("records")
	if files.Write(t.Context(), name, payload) == nil {
		t.Fatal("wrote outside records")
	}
	files.writable = true
	if files.Write(t.Context(), name, []byte("[]")) == nil {
		t.Fatal("wrong hash")
	}
	if _, err := files.Read(t.Context(), "../"+name); err == nil {
		t.Fatal("read outside records")
	}
	for i := 1; i <= 3; i++ {
		err := files.Write(t.Context(), name, payload)
		if (err != nil) != (i == 3) {
			t.Fatalf("retry %d: %v", i, err)
		}
	}
}

const davLocal = "127.0.0.1:12345"

func davCall(t *testing.T, s *Server, method, path string, body any) *httptest.ResponseRecorder {
	t.Helper()
	return davAPI(t, s, method, path, s.store.DataIdentity().Generation, body, nil, davLocal)
}

func waitDAV(t *testing.T, s *Server) davView {
	t.Helper()
	until := time.Now().Add(5 * time.Second)
	for time.Now().Before(until) {
		s.dav.mu.Lock()
		view := s.dav.view()
		s.dav.mu.Unlock()
		if !view.Status.Busy {
			return view
		}
		time.Sleep(5 * time.Millisecond)
	}
	t.Fatal("worker did not finish")
	return davView{}
}

func TestDAVBrowserRecordsGenerationAndRemoval(t *testing.T) {
	s, db, _ := setup(t, "")
	artist := davsync.Row{"source": "kw", "name": "示例歌手"}
	song := davsync.Row{"source": "kw", "name": "示例歌曲", "songmid": "11", "playedAt": 1720000000011}
	rows := davsync.Rows{"favoriteArtists": {artist}, "recents": {song}}
	before := davViewAt(t, davCall(t, s, "GET", "config", nil))
	merge := func(input davInput) davRecordsView {
		w := davCall(t, s, "POST", "records", input)
		assertStatus(t, w, 200)
		var reply davRecordsView
		if err := json.Unmarshal(w.Body.Bytes(), &reply); err != nil {
			t.Fatal(err)
		}
		return reply
	}
	input := davInput{Records: rows}
	first := merge(input)
	if len(first.Records["favoriteArtists"]) != 1 || len(first.Records["recents"]) != 1 {
		t.Fatalf("unexpected records %+v", first)
	}
	after := davViewAt(t, davCall(t, s, "GET", "config", nil))
	merge(input)
	if before.Status.DataVersion == after.Status.DataVersion || after.Status.DataVersion != davViewAt(t, davCall(t, s, "GET", "config", nil)).Status.DataVersion {
		t.Fatal("dataVersion must change exactly on merge")
	}
	if err := db.ClearHistory(t.Context()); err != nil {
		t.Fatal(err)
	}
	out := merge(davInput{Records: davsync.Rows{"recents": {song}}, HistoryGeneration: &first.HistoryGeneration, Removed: davsync.Rows{"favoriteArtists": {artist}}})
	if len(out.Records["favoriteArtists"])+len(out.Records["recents"]) != 0 || out.HistoryGeneration == first.HistoryGeneration {
		t.Fatalf("stale history or cancelled favorite: %+v", out)
	}
	assertStatus(t, davCall(t, s, "POST", "records", davInput{Revision: "stale", Records: rows}), 409)
	assertStatus(t, davCall(t, s, "POST", "records", davInput{Records: davsync.Rows{"favorites": {song}}}), 400)
	assertStatus(t, davCall(t, s, "POST", "records", davInput{Removed: rows}), 400)
	assertStatus(t, davCall(t, s, "POST", "records", davInput{Records: davsync.Rows{"favoriteArtists": {{"source": "local", "name": "private"}}}}), 400)
	assertStatus(t, davCall(t, s, "POST", "sync", map[string]string{"revision": ""}), 400)
}

func TestDAVCancelAndRetry(t *testing.T) {
	s, _, _ := setup(t, "")
	started := make(chan struct{})
	cancelled := make(chan struct{})
	var calls atomic.Int32
	upstream := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		io.Copy(io.Discard, r.Body)
		if calls.Add(1) == 1 {
			close(started)
			select {
			case <-r.Context().Done():
				close(cancelled)
			case <-time.After(5 * time.Second):
			}
			return
		}
		w.WriteHeader(429)
	}))
	defer upstream.Close()
	profile := davConfig{Server: upstream.URL, Enabled: true}
	active := davViewAt(t, davCall(t, s, "PUT", "config", davUpdate("", profile)))
	select {
	case <-started:
	case <-time.After(4 * time.Second):
		t.Fatal("enabled but no background request")
	}
	for range 3 {
		view := davViewAt(t, davCall(t, s, "POST", "sync", map[string]string{"revision": active.Revision}))
		if !view.Status.Busy {
			t.Fatal("running sync not coalesced")
		}
	}
	off := davViewAt(t, davCall(t, s, "PUT", "config", map[string]any{"revision": active.Revision, "enabled": false}))
	select {
	case <-cancelled:
	case <-time.After(2 * time.Second):
		t.Fatal("request not cancelled")
	}
	if calls.Load() != 1 || off.Status.Busy || off.Status.Problem {
		t.Fatal("stale state")
	}
	assertStatus(t, davCall(t, s, "POST", "sync", map[string]string{"revision": active.Revision}), 409)
	manual := davViewAt(t, davCall(t, s, "POST", "sync", map[string]string{"revision": off.Revision}))
	if !manual.Status.Busy {
		t.Fatal("no manual work")
	}
	view := waitDAV(t, s)
	if !view.Status.Problem || !strings.Contains(view.Status.Message, "429") || view.Config.Enabled {
		t.Fatalf("missing manual error %+v", view)
	}
	s.dav.mu.Lock()
	queued := !s.dav.next.IsZero()
	s.dav.mu.Unlock()
	if queued {
		t.Fatal("manual sync scheduled by itself")
	}
	davViewAt(t, davCall(t, s, "PUT", "config", davUpdate(off.Revision, profile)))
	view = waitDAV(t, s)
	if !view.Status.Problem {
		t.Fatal("missing background error")
	}
	s.libraryChanged()
	s.dav.mu.Lock()
	defer s.dav.mu.Unlock()
	if s.dav.retry != 30*time.Second || time.Until(s.dav.next) < 25*time.Second {
		t.Fatal("write bypassed retry backoff")
	}
}

// 在没有网页轮询的情况下，启用、重启都应执行同步。仅本地新增时才写下一版。
func TestDAVServerOwnsSyncAcrossRestart(t *testing.T) {
	s, db, _ := setup(t, "")
	var puts, lists atomic.Int32
	var lock sync.Mutex
	dirs := map[string]bool{"/dav/": true}
	files := map[string][]byte{}
	const parent = "/dav/乐屿/"
	const root = parent + "records/"
	upstream := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		lock.Lock()
		defer lock.Unlock()
		path := r.URL.Path
		if _, password, _ := r.BasicAuth(); password != davFixturePassword {
			t.Error("missing credentials")
			w.WriteHeader(401)
			return
		}
		switch r.Method {
		case davPropfind:
			if !dirs[path] {
				w.WriteHeader(404)
				return
			}
			var names []string
			if path == root && r.Header.Get("Depth") == "1" {
				lists.Add(1)
				for name := range files {
					names = append(names, name)
				}
			}
			w.WriteHeader(207)
			fmt.Fprint(w, davListing(r.URL.EscapedPath(), names...))
		case davMakeDir:
			if path != parent && (path != root || !dirs[parent]) {
				t.Error("unexpected MKCOL order")
				w.WriteHeader(409)
				return
			}
			dirs[path] = true
			if path == root {
				w.WriteHeader(405)
				return
			}
			w.WriteHeader(201)
		case http.MethodPut:
			name, ok := strings.CutPrefix(path, root)
			if !ok || !davsync.IsRecordName(name) {
				t.Error("bad record path")
				w.WriteHeader(403)
				return
			}
			puts.Add(1)
			files[name], _ = io.ReadAll(r.Body)
			w.WriteHeader(201)
		case http.MethodGet:
			name := strings.TrimPrefix(path, root)
			if data, ok := files[name]; ok {
				w.Write(data)
				return
			}
			w.WriteHeader(404)
		default:
			t.Errorf("unexpected DAV method %s", r.Method)
		}
	}))
	defer upstream.Close()
	cfg := davConfig{Server: upstream.URL + "/dav/", Folder: "乐屿", Account: "tester", Password: davFixturePassword, Enabled: true}
	if _, err := db.CreateUserPlaylist(t.Context(), "先听这里", ""); err != nil {
		t.Fatal(err)
	}
	view := davViewAt(t, davCall(t, s, "PUT", "config", davUpdate("", cfg)))
	if !view.Status.Busy || view.Status.Message == "" {
		t.Fatalf("not scheduled: %+v", view)
	}
	first := waitDAV(t, s)
	if first.Status.Problem || first.Status.LastSync == 0 || puts.Load() != 1 {
		t.Fatalf("first sync: %+v, puts=%d", first, puts.Load())
	}
	s.Close()
	again, err := New(s.cfg, db, s.demo, s.downloads)
	if err != nil {
		t.Fatal(err)
	}
	defer again.Close()
	after := waitDAV(t, again)
	if after.Status.Problem || after.Status.LastSync == 0 || after.Revision != first.Revision || lists.Load() != 2 || puts.Load() != 1 {
		t.Fatalf("resume: %+v, lists=%d, puts=%d", after, lists.Load(), puts.Load())
	}
	again.dav.mu.Lock()
	due := time.Until(again.dav.next)
	again.dav.mu.Unlock()
	if due <= davPeriod-5*time.Second || due > davPeriod {
		t.Fatalf("idle cadence %v", due)
	}
	assertStatus(t, request(again, "POST", "/api/v1/library/playlists", map[string]string{"title": "新建歌单"}, nil), 201)
	again.dav.mu.Lock()
	due = time.Until(again.dav.next)
	again.dav.mu.Unlock()
	if due <= 0 || due > davChangeDelay {
		t.Fatalf("native write not scheduled: %v", due)
	}
	davViewAt(t, davCall(t, again, "POST", "sync", map[string]string{"revision": after.Revision}))
	if final := waitDAV(t, again); final.Status.Problem || puts.Load() != 2 {
		t.Fatalf("manual sync: %+v", final)
	}
	// 不同的资料库能直接从同一目录恢复，两端未打开任何播放器。
	other, otherDB, _ := setup(t, "")
	defer other.Close()
	davViewAt(t, davCall(t, other, "PUT", "config", davUpdate("", cfg)))
	restored := waitDAV(t, other)
	playlists, err := otherDB.UserPlaylists(t.Context())
	if err != nil || restored.Status.Problem || len(playlists) != 2 || puts.Load() != 2 {
		t.Fatalf("restore: %+v count=%d err=%v", restored, len(playlists), err)
	}
}

func TestDAVPollOnlyReusesListedImmutableFiles(t *testing.T) {
	data := []byte(`{"immutable":true}`)
	name := fmt.Sprintf("melora-records-v2-12345678-1234-1234-1234-123456789123-7-%x.json", sha256.Sum256(data))
	var gets atomic.Int32
	var removed atomic.Bool
	upstream := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Method == davPropfind {
			w.WriteHeader(207)
			if removed.Load() {
				fmt.Fprint(w, davListing("/"))
				return
			}
			fmt.Fprint(w, davListing("/", name, davsync.LegacyFilename))
			return
		}
		gets.Add(1)
		if removed.Load() {
			w.WriteHeader(404)
			return
		}
		w.Write(data)
	}))
	defer upstream.Close()
	files, closeIdle := openDav(davConfig{Server: upstream.URL + "/"})
	defer closeIdle()
	files.cache = &davReadCache{}
	files.writable = true
	for round := range 3 {
		removed.Store(round == 2)
		if _, err := files.List(t.Context()); err != nil {
			t.Fatal(err)
		}
		for _, entry := range []string{name, davsync.LegacyFilename} {
			got, err := files.Read(t.Context(), entry)
			if err != nil || (got == nil) != removed.Load() {
				t.Fatalf("stale data in round %d, err=%v", round, err)
			}
		}
	}
	if gets.Load() != 5 {
		t.Fatalf("expected one saved transfer, got %d requests", gets.Load())
	}
}

func TestBrowserBookCheckpointMinimalReply(t *testing.T) {
	s, db, _ := setup(t, "")
	chapter := davsync.Row{"source": "kw", "songmid": "321", "name": "第一章", "albumId": "456", "isBookChapter": true}
	progress := davsync.Row{"song": chapter, "updatedAt": 1720000000000, "positionMs": 37000, "durationMs": 120000, "completed": false}
	input := davInput{Records: davsync.Rows{"books": {progress}}}
	post := func(generation string) *httptest.ResponseRecorder {
		return davAPI(t, s, "POST", "records", generation, input, nil, davLocal, "return=minimal")
	}
	assertStatus(t, post("stale"), 409)
	w := post(db.DataIdentity().Generation)
	assertStatus(t, w, 204)
	if w.Body.Len() != 0 {
		t.Fatal("断点确认不应返回整份资料库")
	}
	records, err := db.DAVExtras(t.Context())
	if err != nil || len(records["books"]) != 1 || records["books"][0]["positionMs"] != float64(37000) {
		t.Fatalf("断点未落库 %+v %v", records, err)
	}
}

func TestLibraryRecordsSurviveUnreadableDAVConfig(t *testing.T) {
	s, _, _ := setup(t, "")
	s.dav.mu.Lock()
	s.dav.configErr = errDavConfig
	s.dav.mu.Unlock()
	initial := davViewAt(t, davCall(t, s, "GET", "config", nil))
	if !initial.Status.Problem || initial.Config != nil || initial.Status.DataVersion == "" {
		t.Fatalf("应保留资料库版本并报告连接故障 %+v", initial)
	}
	album := davsync.Row{"source": "kw", "name": "专辑"}
	input := davInput{Records: davsync.Rows{"favoriteAlbums": {album}}}
	assertStatus(t, davCall(t, s, "POST", "records", input), http.StatusOK)
	assertStatus(t, davCall(t, s, "DELETE", "config", map[string]string{"revision": ""}), http.StatusInternalServerError)
	after := davViewAt(t, davCall(t, s, "GET", "config", nil))
	if after.Status.DataVersion == initial.Status.DataVersion || !after.Status.Problem {
		t.Fatal("连接配置故障时应独立保存资料库")
	}
}
