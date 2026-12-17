package api

import (
	"encoding/json"
	"path/filepath"
	"strings"
	"testing"

	"melora/internal/store"
)

func TestClientStatePersistAndMerge(t *testing.T) {
	s, db, _ := setup(t, "")
	path := "/api/v1/client-state"
	generation := db.DataIdentity().Generation
	patch := func(input map[string]any, status int) {
		if input["generation"] == nil {
			input["generation"] = generation
		}
		assertStatus(t, request(s, "PATCH", path, input, nil), status)
	}
	patch(map[string]any{"preferences": map[string]any{"theme": "dark", "lyricsBold": true}}, 204)
	patch(map[string]any{"preferences": map[string]any{"simulateWordLyrics": true}}, 204)
	patch(map[string]any{"preferences": map[string]any{"lyricFont": "large", "theme": "light"}, "seed": true}, 204)
	patch(map[string]any{"preferences": map[string]any{"coverStyle": "vinyl", "sourceAliases": true, "preferMaster": true}}, 204)
	patch(map[string]any{"generation": "invalid", "preferences": map[string]any{"theme": "light"}}, 409)
	for _, prefs := range []map[string]any{{"autoPlay": "true"}, {"startup": "https://invalid"}, {"secret": "no"}, {"lyricFont": "12"}, {"simulateWordLyrics": "true"}} {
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
	if result.Preferences["theme"] != "dark" || result.Preferences["lyricFont"] != "large" || result.Preferences["coverStyle"] != "vinyl" || result.Preferences["lyricsBold"] != true || result.Preferences["preferMaster"] != true || result.Preferences["sourceAliases"] != true || result.QueueKey != key || result.Playback.Position != 37 || len(result.Queue.Queue) != 2 {
		t.Fatal(w.Body.String())
	}
	if result.Preferences["simulateWordLyrics"] != true {
		t.Fatal("missing simulated word lyrics preference")
	}
	reopened, err := store.Open(filepath.Join(s.cfg.DataDir, "melora.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer reopened.Close()
	state, err := reopened.ClientState(t.Context())
	if err != nil || state.QueueKey != key {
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
