package localmusic

import (
	"bytes"
	"encoding/binary"
	"io"
	"os"
	"path/filepath"
	"testing"
)

func flacPictureFixture(types ...uint32) ([]byte, []int64) {
	data := append([]byte("fLaC\x00\x00\x00\x22"), make([]byte, 34)...)
	offsets := make([]int64, 0, len(types))
	lastBlock := 4
	for _, kind := range types {
		lastBlock = len(data)
		data = append(data, 6, 0, 0, 32)
		offsets = append(offsets, int64(len(data)))
		data = binary.BigEndian.AppendUint32(data, kind)
		data = append(data, make([]byte, 28)...)
	}
	data[lastBlock] |= 0x80
	return append(data, 0xff, 0xf8, 0x00, 0x12, 0xcd, 0xab), offsets
}

func openFLACFixture(t *testing.T, data []byte) *os.File {
	t.Helper()
	path := filepath.Join(t.TempDir(), "audio.flac")
	if err := os.WriteFile(path, data, 0600); err != nil {
		t.Fatal(err)
	}
	file, err := os.Open(path)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { file.Close() })
	return file
}

func TestFLACPlaybackPictureTypes(t *testing.T) {
	for _, tag := range []struct {
		name string
		data string
	}{{"native", ""}, {"ID3v2", "ID3\x04\x00\x10\x00\x00\x00\x04data3DI\x04\x00\x10\x00\x00\x00\x04"}} {
		t.Run(tag.name, func(t *testing.T) {
			data, offsets := flacPictureFixture(0, ^uint32(0), 20, 21)
			original := append([]byte(tag.data), data...)
			expected := bytes.Clone(original)
			for _, index := range []int{1, 3} {
				offset := offsets[index] + int64(len(tag.data))
				binary.BigEndian.PutUint32(expected[offset:], 3)
			}
			file := openFLACFixture(t, original)
			playback := FLACPlayback(file, int64(len(original)))
			got, err := io.ReadAll(playback)
			if err != nil || !bytes.Equal(got, expected) {
				t.Fatal("playback differs outside the reserved picture types", err)
			}
			for _, position := range offsets {
				position += int64(len(tag.data))
				for offset := position - 1; offset <= position+4; offset++ {
					if _, err := playback.Seek(offset, io.SeekStart); err != nil {
						t.Fatal(err)
					}
					var part [1]byte
					if _, err := io.ReadFull(playback, part[:]); err != nil || part[0] != expected[offset] {
						t.Fatalf("wrong byte after seeking to %d, got %x, err %v", offset, part, err)
					}
				}
			}
			stored, err := os.ReadFile(file.Name())
			if err != nil || !bytes.Equal(stored, original) {
				t.Fatal("original FLAC changed", err)
			}
		})
	}
}

func TestFLACPlaybackKeepsDirectReaderForOrdinaryFiles(t *testing.T) {
	ordinary, _ := flacPictureFixture(0, 3, 20)
	broken, _ := flacPictureFixture(^uint32(0))
	for _, test := range []struct {
		name string
		data []byte
	}{
		{"no cover", append([]byte("fLaC\x80\x00\x00\x22"), make([]byte, 34)...)},
		{"ordinary covers", ordinary},
		{"truncated cover", broken[:len(broken)-10]},
		{"invalid header", []byte("not a FLAC")},
	} {
		t.Run(test.name, func(t *testing.T) {
			file := openFLACFixture(t, test.data)
			if FLACPlayback(file, int64(len(test.data))) != file {
				t.Fatal("expected direct reading from the original file")
			}
			if offset, err := file.Seek(0, io.SeekCurrent); err != nil || offset != 0 {
				t.Fatalf("metadata scan moved the file cursor to %d: %v", offset, err)
			}
		})
	}
}
