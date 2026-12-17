package api

import (
	"bytes"
	"encoding/json"
	"net/http"
	"os"
	"path/filepath"
	"testing"

	"melora/internal/localmusic"
	"melora/internal/model"
	"melora/internal/provider"
)

func TestLocalMusicPersistsFavoritesHistoryAndPlaylists(t *testing.T) {
	fixture, db, root := setup(t, "")
	cfg := fixture.cfg
	cfg.MusicRoot = root
	file := filepath.Join(root, "本地录音.wav")
	wave := musicWave()
	if err := os.WriteFile(file, wave, 0600); err != nil {
		t.Fatal(err)
	}
	start := func() *Server {
		t.Helper()
		s, err := New(cfg, db, fixture.demo, nil)
		if err != nil {
			t.Fatal(err)
		}
		t.Cleanup(s.Close)
		// 走 FPK/cloud 的真实目录模式。没有在线目录也可以管理本地曲目。
		s.live = &provider.Live{}
		return s
	}
	s := start()
	w := request(s, "GET", localMusicPath, nil, nil)
	assertStatus(t, w, http.StatusOK)
	var library struct{ Tracks []localmusic.Track }
	if err := json.Unmarshal(w.Body.Bytes(), &library); err != nil || len(library.Tracks) != 1 {
		t.Fatalf("local music list: %s (%v)", w.Body.String(), err)
	}
	id := library.Tracks[0].ID
	favorites := "/api/v1/library/favorites/tracks"
	history := "/api/v1/library/history"
	playlist := createAPIPlaylist(t, s)
	path := userPlaylistsPath + "/" + playlist.ID
	assertStatus(t, request(s, "POST", favorites+"/"+id, nil, nil), http.StatusOK)
	assertStatus(t, request(s, "POST", path+"/tracks", map[string]string{"trackId": id}, nil), http.StatusOK)
	assertStatus(t, request(s, "POST", history, map[string]string{
		"trackId": id, "kind": "playlist", "contextId": playlist.ID,
	}, nil), http.StatusOK)

	s.Close()
	s = start()
	assertTrack := func(track model.Track) {
		t.Helper()
		if track.ID != id || track.ProviderID != "local" || track.Title != "本地录音" || !track.CanDownload {
			t.Fatalf("unexpected track %+v", track)
		}
		audio := request(s, "GET", localMusicPath+"/"+track.ID+"/audio", nil, nil)
		assertStatus(t, audio, http.StatusOK)
		if !bytes.Equal(audio.Body.Bytes(), wave) {
			t.Fatal("saved track no longer points to the authorized file")
		}
	}
	w = request(s, "GET", favorites, nil, nil)
	assertStatus(t, w, http.StatusOK)
	var liked []model.Track
	if err := json.Unmarshal(w.Body.Bytes(), &liked); err != nil || len(liked) != 1 {
		t.Fatalf("favorites: %s (%v)", w.Body.String(), err)
	}
	assertTrack(liked[0])
	w = request(s, "GET", history+"/entries", nil, nil)
	assertStatus(t, w, http.StatusOK)
	var entries []model.HistoryEntry
	if err := json.Unmarshal(w.Body.Bytes(), &entries); err != nil || len(entries) != 1 ||
		entries[0].Kind != "playlist" || entries[0].ContextID != playlist.ID {
		t.Fatalf("history: %s (%v)", w.Body.String(), err)
	}
	assertTrack(entries[0].Track)
	detail := playlistResponse(t, request(s, "GET", path, nil, nil), http.StatusOK)
	if len(detail.Tracks) != 1 {
		t.Fatalf("playlist: %+v", detail)
	}
	assertTrack(detail.Tracks[0])

	if err := os.Remove(file); err != nil {
		t.Fatal(err)
	}
	assertStatus(t, request(s, "GET", localMusicPath+"/"+id+"/audio", nil, nil), http.StatusNotFound)
	assertStatus(t, request(s, "POST", favorites+"/"+id, nil, nil), http.StatusNotFound)
	assertStatus(t, request(s, "POST", history, map[string]string{"trackId": id}, nil), http.StatusNotFound)
	assertStatus(t, request(s, "POST", path+"/tracks", map[string]string{"trackId": id}, nil), http.StatusNotFound)
	assertStatus(t, request(s, "DELETE", favorites+"/"+id, nil, nil), http.StatusOK)
	assertStatus(t, request(s, "DELETE", path+"/tracks/"+id, nil, nil), http.StatusOK)
}
