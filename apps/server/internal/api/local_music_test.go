package api

import (
	"archive/zip"
	"bytes"
	"encoding/binary"
	"encoding/json"
	"io"
	"mime"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"melora/internal/localmusic"
)

func musicWave() []byte {
	audio := make([]byte, 16000)
	wave := append([]byte("RIFF"), binary.LittleEndian.AppendUint32(nil, uint32(len(audio)+36))...)
	wave = append(wave, "WAVEfmt "...)
	wave = binary.LittleEndian.AppendUint32(wave, 16)
	wave = binary.LittleEndian.AppendUint16(wave, 1)
	wave = binary.LittleEndian.AppendUint16(wave, 1)
	wave = binary.LittleEndian.AppendUint32(wave, 8000)
	wave = binary.LittleEndian.AppendUint32(wave, 16000)
	wave = binary.LittleEndian.AppendUint16(wave, 2)
	wave = binary.LittleEndian.AppendUint16(wave, 16)
	wave = append(wave, "data"...)
	wave = binary.LittleEndian.AppendUint32(wave, uint32(len(audio)))
	return append(wave, audio...)
}

func TestLocalMusicUnconfigured(t *testing.T) {
	s, _, _ := setup(t, "")
	w := request(s, http.MethodGet, localMusicPath, nil, nil)
	assertStatus(t, w, http.StatusOK)
	if strings.TrimSpace(w.Body.String()) != `{"configured":false,"tracks":[]}` {
		t.Fatal(w.Body.String())
	}
}

func TestLocalMusicRoutes(t *testing.T) {
	const token = "local-music-integration-test-only-secret"
	fixture, db, music := setup(t, token)
	cfg := fixture.cfg
	cfg.MusicRoot = music
	s, err := New(cfg, db, fixture.demo, nil)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(s.Close)
	subdir := filepath.Join(music, "Disc")
	if err := os.Mkdir(subdir, 0700); err != nil {
		t.Fatal(err)
	}
	wave := musicWave()
	files := []string{filepath.Join(subdir, "歌曲.wav"), filepath.Join(music, "other.wav")}
	for _, file := range files {
		if err := os.WriteFile(file, wave, 0600); err != nil {
			t.Fatal(err)
		}
	}

	assertStatus(t, request(s, http.MethodGet, localMusicPath, nil, nil), http.StatusUnauthorized)
	login := request(s, http.MethodPost, "/api/v1/auth/session", map[string]string{"token": token}, nil)
	assertStatus(t, login, http.StatusOK)
	cookies := login.Result().Cookies()
	if len(cookies) != 1 {
		t.Fatal("missing login cookie")
	}
	cookie := cookies[0]

	list := request(s, http.MethodGet, localMusicPath+"?refresh=1", nil, cookie)
	assertStatus(t, list, http.StatusOK)
	var library struct {
		Configured bool
		Tracks     []localmusic.Track
	}
	if err := json.Unmarshal(list.Body.Bytes(), &library); err != nil {
		t.Fatal(err)
	}
	if !library.Configured || len(library.Tracks) != 2 {
		t.Fatal(list.Body.String())
	}
	first, second := library.Tracks[0], library.Tracks[1]
	if first.ProviderID != "local" || first.Title != "歌曲" || first.Folder != "Disc" || first.FileName != "歌曲.wav" ||
		first.Duration != 1 || first.Size != int64(len(wave)) || first.ModifiedAt <= 0 ||
		first.AudioSpec == nil || first.AudioSpec.Codec != "wav" || first.AudioSpec.SampleRate != 8000 ||
		!localmusic.ValidID(first.ID) || strings.Contains(list.Body.String(), music) {
		t.Fatal("wrong track metadata", first)
	}

	single := request(s, http.MethodGet, localMusicPath+"/"+first.ID, nil, cookie)
	assertStatus(t, single, http.StatusOK)
	var restored localmusic.Track
	if err := json.Unmarshal(single.Body.Bytes(), &restored); err != nil || restored.ID != first.ID {
		t.Fatal("single track metadata not restored", err)
	}
	assertStatus(t, request(s, http.MethodGet, localMusicPath+"/"+first.ID+"/cover", nil, cookie), http.StatusNotFound)

	audioPath := localMusicPath + "/" + first.ID + "/audio"
	r := httptest.NewRequest(http.MethodGet, "http://127.0.0.1:3780"+audioPath, nil)
	r.Header.Set("Range", "bytes=0-11")
	r.AddCookie(cookie)
	part := httptest.NewRecorder()
	s.ServeHTTP(part, r)
	assertStatus(t, part, http.StatusPartialContent)
	if !bytes.Equal(part.Body.Bytes(), wave[:12]) || !strings.HasPrefix(part.Header().Get("Content-Range"), "bytes 0-11/") {
		t.Fatal("wrong audio byte range", part.Header())
	}
	attachment := request(s, http.MethodGet, audioPath+"?download=1", nil, cookie)
	assertStatus(t, attachment, http.StatusOK)
	disposition, params, err := mime.ParseMediaType(attachment.Header().Get("Content-Disposition"))
	if err != nil || disposition != "attachment" || params["filename"] != first.FileName {
		t.Fatal("wrong audio attachment name", attachment.Header())
	}

	selection := map[string][]string{"ids": {first.ID, second.ID}}
	download := request(s, http.MethodPost, localMusicPath+"/download", selection, cookie)
	assertStatus(t, download, http.StatusOK)
	archive, err := zip.NewReader(bytes.NewReader(download.Body.Bytes()), int64(download.Body.Len()))
	if err != nil || len(archive.File) != 2 {
		t.Fatal("wrong ZIP", err)
	}
	for _, entry := range archive.File {
		file, err := entry.Open()
		if err != nil {
			t.Fatal(err)
		}
		data, err := io.ReadAll(file)
		file.Close()
		if err != nil || !bytes.Equal(data, wave) || strings.ContainsAny(entry.Name, "/\\") {
			t.Fatal("wrong ZIP entry", entry.Name, err)
		}
	}

	makeSelection := func(ids ...string) map[string][]string { return map[string][]string{"ids": ids} }
	assertStatus(t, request(s, http.MethodPost, localMusicPath+"/delete", makeSelection(first.ID), nil), http.StatusUnauthorized)
	assertStatus(t, request(s, http.MethodPost, localMusicPath+"/delete", makeSelection("../other.wav"), cookie), http.StatusBadRequest)
	absent := "local:" + strings.Repeat("0", 64)
	removed := request(s, http.MethodPost, localMusicPath+"/delete", makeSelection(first.ID, absent), cookie)
	assertStatus(t, removed, http.StatusOK)
	var result struct{ Deleted, Failed []string }
	if err := json.Unmarshal(removed.Body.Bytes(), &result); err != nil ||
		len(result.Deleted) != 1 || result.Deleted[0] != first.ID || len(result.Failed) != 1 || result.Failed[0] != absent {
		t.Fatal("wrong delete result", removed.Body.String())
	}
	if _, err := os.Stat(files[0]); !os.IsNotExist(err) {
		t.Fatal("selected music file still exists", err)
	}
	if _, err := os.Stat(files[1]); err != nil {
		t.Fatal("unselected music file changed", err)
	}
}
