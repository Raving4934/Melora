package localmusic

import (
	"bytes"
	"encoding/binary"
	"errors"
	"image"
	"image/png"
	"os"
	"path/filepath"
	"testing"

	"melora/internal/model"
)

func mp3WithCover(t *testing.T) (data, cover []byte) {
	t.Helper()
	var pictureBytes bytes.Buffer
	if err := png.Encode(&pictureBytes, image.NewRGBA(image.Rect(0, 0, 1, 1))); err != nil {
		t.Fatal(err)
	}
	cover = pictureBytes.Bytes()
	var tags []byte
	for _, frame := range []struct {
		id   string
		data []byte
	}{
		{"TIT2", append([]byte{3}, "真实曲名"...)},
		{"TPE1", append([]byte{3}, "歌手"...)},
		{"TALB", append([]byte{3}, "专辑"...)},
		{"TDRC", append([]byte{3}, "2023-11-19"...)},
		{"TLEN", []byte{0, '4', '2', '0', '0', '0'}},
		{"APIC", append([]byte{0, 'i', 'm', 'a', 'g', 'e', '/', 'p', 'n', 'g', 0, 3, 0}, cover...)},
	} {
		tags = append(tags, frame.id...)
		tags = binary.BigEndian.AppendUint32(tags, uint32(len(frame.data)))
		tags = append(tags, 0, 0)
		tags = append(tags, frame.data...)
	}
	length := len(tags)
	data = append([]byte("ID3\x03\x00\x00"), byte(length>>21&127), byte(length>>14&127), byte(length>>7&127), byte(length&127))
	data = append(data, tags...)
	const frameSize = 417
	stream := make([]byte, 3*frameSize)
	for index := range 3 {
		copy(stream[index*frameSize:], []byte{0xff, 0xfb, 0x90, 0x00})
	}
	return append(data, stream...), cover
}

func writeMusicFixture(t *testing.T, path string, data []byte) {
	t.Helper()
	if err := os.WriteFile(path, data, 0600); err != nil {
		t.Fatal(err)
	}
}

func TestLocalMusicUsesEmbeddedMetadataAndCover(t *testing.T) {
	root := t.TempDir()
	data, picture := mp3WithCover(t)
	writeMusicFixture(t, filepath.Join(root, "fallback.mp3"), data)
	opened, err := os.OpenRoot(root)
	if err != nil {
		t.Fatal(err)
	}
	library := New(opened, model.LocalMusicSettings{}, nil)
	t.Cleanup(func() { library.Close() })
	tracks, err := library.List(t.Context(), false)
	if err != nil || len(tracks) != 1 {
		t.Fatalf("got %v, %v", tracks, err)
	}
	track := tracks[0]
	if track.Title != "真实曲名" || track.Artist != "歌手" || track.Album != "专辑" || track.Duration != 42 || track.Year != 2023 ||
		track.AudioSpec == nil || track.AudioSpec.Codec != "mp3" || track.CoverURL != "/api/v1/local-music/"+track.ID+"/cover" {
		t.Fatal(track)
	}
	cover, mime, err := library.Cover(t.Context(), track.ID)
	if err != nil || mime != "image/png" || !bytes.Equal(cover, picture) {
		t.Fatal("incorrect embedded picture", mime, err)
	}
}

func TestLocalMusicRejectsLinksAndStaleDeletion(t *testing.T) {
	root, outside := t.TempDir(), t.TempDir()
	data, _ := mp3WithCover(t)
	original := filepath.Join(root, "song.mp3")
	protected := filepath.Join(outside, "protected.mp3")
	writeMusicFixture(t, original, data)
	writeMusicFixture(t, protected, data)
	writeMusicFixture(t, filepath.Join(root, "fake.mp3"), []byte("not audio"))
	if err := os.Symlink(protected, filepath.Join(root, "symlink.mp3")); err != nil {
		t.Fatal(err)
	}
	if err := os.Symlink(outside, filepath.Join(root, "escape")); err != nil {
		t.Fatal(err)
	}
	opened, err := os.OpenRoot(root)
	if err != nil {
		t.Fatal(err)
	}
	library := New(opened, model.LocalMusicSettings{}, nil)
	t.Cleanup(func() { library.Close() })
	tracks, err := library.List(t.Context(), false)
	if err != nil || len(tracks) != 1 {
		t.Fatalf("got %v, %v", tracks, err)
	}
	first := tracks[0]
	originalInfo, err := os.Stat(original)
	if err != nil {
		t.Fatal(err)
	}
	if err := os.Rename(original, filepath.Join(outside, "old.mp3")); err != nil {
		t.Fatal(err)
	}
	writeMusicFixture(t, original, data)
	if err := os.Chtimes(original, originalInfo.ModTime(), originalInfo.ModTime()); err != nil {
		t.Fatal(err)
	}
	if err := library.Delete(t.Context(), first.ID); !errors.Is(err, ErrNotFound) {
		t.Fatalf("stale ID should fail deletion, got %v", err)
	}
	refreshed, err := library.List(t.Context(), true)
	if err != nil || len(refreshed) != 1 || refreshed[0].ID == first.ID {
		t.Fatalf("replacement should have a new ID, got %v, %v", refreshed, err)
	}
	if err := library.Delete(t.Context(), first.ID); !errors.Is(err, ErrNotFound) {
		t.Fatalf("stale ID should still fail after refresh, got %v", err)
	}
	if _, err := os.Stat(original); err != nil {
		t.Fatal("replacement was modified", err)
	}
	if _, err := os.Stat(protected); err != nil {
		t.Fatal("file outside root was modified", err)
	}
}
