package api

import (
	"archive/zip"
	"bytes"
	"encoding/binary"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strconv"
	"testing"

	"melora/internal/localmusic"
)

func TestLocalMusicFLACPlaybackRepairsPictureTypeOnly(t *testing.T) {
	fixture, db, music := setup(t, "")
	cfg := fixture.cfg
	cfg.MusicRoot = music
	s, err := New(cfg, db, fixture.demo, nil)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(s.Close)
	info := make([]byte, 34)
	binary.BigEndian.PutUint16(info[:2], 4096)
	binary.BigEndian.PutUint16(info[2:4], 4096)
	binary.BigEndian.PutUint64(info[10:18], (44100<<44)|(1<<41)|(15<<36)|44100)
	original := append([]byte("fLaC\x00\x00\x00\x22"), info...)
	original = append(original, 0x86, 0, 0, 32)
	pictureType := len(original)
	original = append(original, 0xff, 0xff, 0xff, 0xff)
	original = append(original, make([]byte, 28)...)
	original = append(original, 0xff, 0xf8, 0xaa, 0x77)
	path := filepath.Join(music, "Local.flac")
	if err := os.WriteFile(path, original, 0600); err != nil {
		t.Fatal(err)
	}
	list := request(s, http.MethodGet, localMusicPath+"?refresh=1", nil, nil)
	assertStatus(t, list, http.StatusOK)
	var library struct{ Tracks []localmusic.Track }
	if err := json.Unmarshal(list.Body.Bytes(), &library); err != nil || len(library.Tracks) != 1 {
		t.Fatalf("expected one valid FLAC, response %s, error %v", list.Body, err)
	}
	id := library.Tracks[0].ID
	audioPath := localMusicPath + "/" + id + "/audio"
	expected := bytes.Clone(original)
	binary.BigEndian.PutUint32(expected[pictureType:], 3)

	play := request(s, http.MethodGet, audioPath, nil, nil)
	assertStatus(t, play, http.StatusOK)
	if !bytes.Equal(play.Body.Bytes(), expected) || play.Header().Get("Content-Type") != "audio/flac" {
		t.Fatal("playback differs outside the picture type or returned the wrong content type")
	}
	head := request(s, http.MethodHead, audioPath, nil, nil)
	assertStatus(t, head, http.StatusOK)
	if head.Body.Len() != 0 || head.Header().Get("Content-Length") != strconv.Itoa(len(original)) ||
		head.Header().Get("Accept-Ranges") != "bytes" {
		t.Fatal("wrong HEAD response", head.Header())
	}
	for _, span := range [][2]int{{0, 3}, {pictureType - 1, pictureType + 1}, {pictureType + 2, pictureType + 4}, {len(original) - 4, len(original) - 1}} {
		start, end := span[0], span[1]
		r := httptest.NewRequest(http.MethodGet, "http://127.0.0.1:3780"+audioPath, nil)
		r.Header.Set("Range", fmt.Sprintf("bytes=%d-%d", start, end))
		part := httptest.NewRecorder()
		s.ServeHTTP(part, r)
		assertStatus(t, part, http.StatusPartialContent)
		contentRange := fmt.Sprintf("bytes %d-%d/%d", start, end, len(original))
		if part.Header().Get("Content-Range") != contentRange || !bytes.Equal(part.Body.Bytes(), expected[start:end+1]) {
			t.Fatal("unexpected range response for", contentRange, part.Header(), part.Body.Bytes())
		}
	}
	attachment := request(s, http.MethodGet, audioPath+"?download=1", nil, nil)
	assertStatus(t, attachment, http.StatusOK)
	if !bytes.Equal(attachment.Body.Bytes(), original) || attachment.Header().Get("Content-Disposition") == "" {
		t.Fatal("single download must return the original attachment")
	}
	zipped := request(s, http.MethodPost, localMusicPath+"/download", map[string][]string{"ids": {id}}, nil)
	assertStatus(t, zipped, http.StatusOK)
	archive, err := zip.NewReader(bytes.NewReader(zipped.Body.Bytes()), int64(zipped.Body.Len()))
	if err != nil || len(archive.File) != 1 {
		t.Fatal("expected one archived file", err)
	}
	entry, err := archive.File[0].Open()
	if err != nil {
		t.Fatal(err)
	}
	defer entry.Close()
	data, err := io.ReadAll(entry)
	if err != nil || !bytes.Equal(data, original) {
		t.Fatal("ZIP must preserve the original file", err)
	}
	data, err = os.ReadFile(path)
	if err != nil || !bytes.Equal(data, original) {
		t.Fatal("source file must remain byte-identical", err)
	}
}
