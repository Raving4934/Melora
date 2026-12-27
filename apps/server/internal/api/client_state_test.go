package api

import (
	"database/sql"
	"encoding/json"
	"maps"
	"path/filepath"
	"strings"
	"testing"

	"melora/internal/store"
)

func TestClientStatePersistAndMerge(t *testing.T) {
	s, db, _ := setup(t, "")
	path := "/api/v1/client-state"
	database := filepath.Join(s.cfg.DataDir, "melora.db")
	generation := db.DataIdentity().Generation
	patch := func(input map[string]any, status int) {
		if input["generation"] == nil {
			input["generation"] = generation
		}
		assertStatus(t, request(s, "PATCH", path, input, nil), status)
	}
	// 升级前的数据库可能仍有以前共享的设备偏好，或已失效的字段值。
	legacyDB, err := sql.Open("sqlite", database)
	if err != nil {
		t.Fatal(err)
	}
	defer legacyDB.Close()
	if _, err := legacyDB.ExecContext(t.Context(), "UPDATE client_state SET preferences=? WHERE id=1",
		`{"theme":"dark","lyricsBold":true,"lyricFont":"large","startup":"/library","wordLyrics":"true","retired":true}`); err != nil {
		t.Fatal(err)
	}
	before := request(s, "GET", path, nil, nil)
	assertStatus(t, before, 200)
	var initial store.ClientState
	if err := json.Unmarshal(before.Body.Bytes(), &initial); err != nil || !maps.Equal(initial.Preferences, map[string]any{"startup": "/library"}) {
		t.Fatal("legacy preferences leaked", before.Body.String(), err)
	}
	patch(map[string]any{"preferences": map[string]any{"simulateWordLyrics": true}}, 204)
	for _, mode := range []string{"auto", "words", "file"} {
		patch(map[string]any{"preferences": map[string]any{"localLyricMode": mode}}, 204)
		saved := request(s, "GET", path, nil, nil)
		assertStatus(t, saved, 200)
		var state store.ClientState
		if err := json.Unmarshal(saved.Body.Bytes(), &state); err != nil || state.Preferences["localLyricMode"] != mode {
			t.Fatalf("localLyricMode %q not returned: %s (%v)", mode, saved.Body.String(), err)
		}
	}
	patch(map[string]any{"preferences": map[string]any{"lyricFont": "large", "theme": "light"}, "seed": true}, 204)
	patch(map[string]any{"preferences": map[string]any{"startup": "/discover", "wordLyrics": false, "localLyricMode": "words"}, "seed": true}, 204)
	patch(map[string]any{"preferences": map[string]any{"coverStyle": "vinyl", "sourceAliases": true, "preferMaster": true}}, 204)
	patch(map[string]any{"generation": "invalid", "preferences": map[string]any{"theme": "light"}}, 409)
	for _, prefs := range []map[string]any{
		{"autoPlay": "true"}, {"startup": "https://invalid"}, {"secret": "no"}, {"lyricFont": "12"},
		{"simulateWordLyrics": "true"}, {"localLyricMode": "manual"}, {"localLyricMode": true}, {"localLyricMode": nil},
	} {
		patch(map[string]any{"preferences": prefs}, 400)
	}
	track := s.demo.Tracks()[0]
	queue := map[string]any{"track": track, "version": 1, "queue": s.demo.Tracks()}
	progress := map[string]any{"version": 1, "trackId": track.ID, "position": 20, "playbackRate": 1, "mode": "list"}
	key := strings.Repeat("c", 32)
	patch(map[string]any{"queueKey": key, "queue": queue, "playback": progress}, 204)
	progress["position"] = 37
	patch(map[string]any{"queueKey": key, "playback": progress}, 204)
	progress["position"] = 92
	patch(map[string]any{"queueKey": strings.Repeat("e", 32), "playback": progress}, 204)
	patch(map[string]any{"queueKey": strings.Repeat("e", 32), "queue": queue, "playback": progress, "seed": true}, 204)
	queue["url"] = "forbidden"
	patch(map[string]any{"queueKey": key, "queue": queue, "playback": progress}, 400)
	w := request(s, "GET", path, nil, nil)
	assertStatus(t, w, 200)
	var result struct {
		Preferences map[string]any
		Queue       clientQueue
		Playback    clientPlayback
		QueueKey    string
	}
	if err := json.Unmarshal(w.Body.Bytes(), &result); err != nil {
		t.Fatal(err)
	}
	wantPrefs := map[string]any{
		"startup": "/library", "wordLyrics": false, "simulateWordLyrics": true, "sourceAliases": true,
		"preferMaster": true, "localLyricMode": "file",
	}
	if !maps.Equal(result.Preferences, wantPrefs) || result.QueueKey != key || result.Playback.Position != 37 || len(result.Queue.Queue) != 2 {
		t.Fatal(w.Body.String())
	}
	var persisted string
	if err := legacyDB.QueryRowContext(t.Context(), "SELECT preferences FROM client_state WHERE id=1").Scan(&persisted); err != nil {
		t.Fatal(err)
	}
	var persistedPrefs map[string]any
	if err := json.Unmarshal([]byte(persisted), &persistedPrefs); err != nil || !maps.Equal(persistedPrefs, wantPrefs) {
		t.Fatal("legacy device preferences persisted", persisted, err)
	}
	reopened, err := store.Open(database)
	if err != nil {
		t.Fatal(err)
	}
	defer reopened.Close()
	state, err := reopened.ClientState(t.Context())
	if err != nil || state.QueueKey != key || !maps.Equal(state.Preferences, wantPrefs) {
		t.Fatal("not persisted", err)
	}
	protected, _, _ := setup(t, strings.Repeat("z", 32))
	assertStatus(t, request(protected, "GET", path, nil, nil), 401)
	assertStatus(t, request(protected, "PATCH", path, map[string]any{}, nil), 401)
}

func TestDownloadModeChoice(t *testing.T) {
	s, db, root := setup(t, "")
	change := func(mode string, status int) {
		assertStatus(t, request(s, "PATCH", "/api/v1/settings", map[string]string{"downloadMode": mode}, nil), status)
	}
	change("invalid", 400)
	change("server", 200)
	assertStatus(t, request(s, "PATCH", "/api/v1/settings", map[string]string{"downloadRoot": root}, nil), 200)
	change("browser", 200)
	settings, err := db.Settings(t.Context())
	if err != nil || settings.DownloadMode != "browser" || settings.DownloadRoot != root {
		t.Fatal("mode change removed server directory")
	}
	change("server", 200)
	s.cfg.DownloadRoot = ""
	change("server", 403)
	change("browser", 200)
}

func TestClientStateAcceptsCoverScaleInPath(t *testing.T) {
	s, db, _ := setup(t, "")
	for cover, status := range map[string]int{
		"https://example.test/images/art@2x.png": 204,
		"/images/list@2x.jpg":                    204,
		"https://user@example.test/art@2x.png":   400,
		"//user@example.test/art.png":            400,
		"/images/list@2x.jpg?session=1":          400,
		"/images/list@2x.jpg#title":              400,
	} {
		track := map[string]any{"id": "wy:1", "title": "测试", "coverUrl": cover}
		body := map[string]any{
			"generation": db.DataIdentity().Generation, "queueKey": strings.Repeat("1", 32),
			"queue":    map[string]any{"version": 1, "track": track, "queue": []any{track}},
			"playback": map[string]any{"version": 1, "trackId": "wy:1", "playbackRate": 1, "mode": "list"},
		}
		assertStatus(t, request(s, "PATCH", "/api/v1/client-state", body, nil), status)
	}
}

func TestClientStateOfflineQueueRetry(t *testing.T) {
	s, db, _ := setup(t, "")
	const path = "/api/v1/client-state"
	first, next := strings.Repeat("a", 32), strings.Repeat("b", 32)
	body := map[string]any{
		"generation": db.DataIdentity().Generation, "queueKey": first,
		"expectedQueueKey": "",
		"queue":            map[string]any{"version": 1, "queue": s.demo.Tracks()},
		"playback":         map[string]any{"version": 1, "trackId": s.demo.Tracks()[0].ID, "playbackRate": 1, "mode": "list", "position": 77},
		"preferences":      map[string]any{"startup": "/library"},
	}
	patch := func(status int) {
		t.Helper()
		reply := request(s, "PATCH", path, body, nil)
		assertStatus(t, reply, status)
		if status == 409 && !strings.Contains(reply.Body.String(), "queue_changed") {
			t.Fatal(reply.Body.String())
		}
	}
	body["seed"] = true
	patch(400)
	delete(body, "seed")
	patch(204)
	body["queueKey"] = next
	body["expectedQueueKey"] = "invalid"
	patch(400)
	body["expectedQueueKey"] = ""
	patch(409)
	body["expectedQueueKey"] = first
	body["playback"].(map[string]any)["position"] = 42
	patch(204)
	body["queueKey"] = strings.Repeat("c", 32)
	body["preferences"] = map[string]any{"startup": "/discover"}
	body["playback"].(map[string]any)["position"] = 0
	patch(409)
	delete(body, "queue")
	patch(400)
	state, err := db.ClientState(t.Context())
	var playback clientPlayback
	if err != nil || state.QueueKey != next || state.Preferences["startup"] != "/library" ||
		json.Unmarshal(state.Playback, &playback) != nil || playback.Position != 42 {
		t.Fatalf("stale retry changed state: %v %v", state, err)
	}
}
