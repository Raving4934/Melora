package localmusic

import (
	"bytes"
	"encoding/binary"
	"os"
	"path/filepath"
	"reflect"
	"strings"
	"testing"
	"unicode/utf16"

	"melora/internal/model"
)

const timedLyricFixture = `<tt xmlns="http://www.w3.org/ns/ttml"><body><div><p begin="1s" end="2s"><span begin="1s" end="1.5s">第一</span><span begin="1.5s" end="2s">行</span></p></div></body></tt>`

func TestLocalMusicLyricSources(t *testing.T) {
	folder := t.TempDir()
	mp3, _ := mp3WithCover(t)
	length, _ := syncSafe(mp3[6:10])
	text := "[00:01.00]第一行\n[00:02.00]第二行"
	body := append([]byte{3, 'z', 'h', 'o', 0}, text...)
	frames := lyricID3Frame("USLT", body)
	frames = append(frames, lyricID3Frame("TXXX", append([]byte{3}, "不相关\x00ignore me"...))...)
	// UTF-16LE 编码的描述有 BOM，值沿用字节序，兼容没有重复 BOM 的文件。
	rich := append([]byte{1, 0xff, 0xfe}, lyricUTF16LE("lyrics_ttml")...)
	rich = append(append(rich, 0, 0), lyricUTF16LE(timedLyricFixture)...)
	frames = append(frames, lyricID3Frame("TXXX", rich)...)
	frames = append(frames, mp3[10:10+length]...)
	data := append(lyricID3Tag(frames), mp3[10+length:]...)
	if raw, timed := embeddedLyrics(bytes.NewReader(data), int64(len(data)), ".mp3"); raw != text || timed != timedLyricFixture {
		t.Fatalf("got text=%q timed=%q", raw, timed)
	}
	writeMusicFixture(t, filepath.Join(folder, "歌曲.mp3"), data)
	scope, err := os.OpenRoot(folder)
	if err != nil {
		t.Fatal(err)
	}
	lib := New(scope, model.LocalMusicSettings{}, nil)
	defer lib.Close()
	tracks, err := lib.List(t.Context(), false)
	if err != nil || len(tracks) != 1 {
		t.Fatal(err)
	}
	check := func(raw, timed, source string) {
		t.Helper()
		got, err := lib.Lyrics(t.Context(), tracks[0].ID, false)
		want := parseLyrics(raw, timed, source, false)
		if err != nil || !reflect.DeepEqual(got, want) {
			t.Fatalf("got %+v, want %+v: %v", got, want, err)
		}
	}
	check(text, timedLyricFixture, "内嵌歌词")
	out := filepath.Join(t.TempDir(), "not-a-lyric")
	writeMusicFixture(t, out, []byte("outside"))
	link := filepath.Join(folder, "歌曲.lrc")
	if err = os.Symlink(out, link); err != nil {
		t.Fatal(err)
	}
	check(text, timedLyricFixture, "内嵌歌词")
	if err = os.Remove(link); err != nil {
		t.Fatal(err)
	}
	writeMusicFixture(t, link, bytes.Repeat([]byte{'x'}, maxLyricsBytes+1))
	check(text, timedLyricFixture, "内嵌歌词")
	writeMusicFixture(t, link, []byte("同名文件歌词"))
	check("同名文件歌词", "", "同名歌词文件")
}

func TestLocalMusicFLACReadsNativeTTMLAndAssociatedPlainText(t *testing.T) {
	const plain = "[00:01.00]第一行"
	const old = "[00:01.00]前置 ID3"
	id3 := lyricID3Tag(lyricID3Frame("USLT", append([]byte{3, 'z', 'h', 'o', 0}, old...)))
	for _, tc := range []struct {
		name, plain, timed string
		fields             []string
	}{
		{"lyrics pair", plain, timedLyricFixture, []string{"LYRICS=" + plain, "lyrics_ttml=" + timedLyricFixture}},
		{"TTML only", "", timedLyricFixture, []string{"LYRICS_TTML=" + timedLyricFixture}},
		{"oversize TTML", plain, "", []string{"UNSYNCED LYRICS=" + plain, "LYRICS_TTML=" + strings.Repeat("x", maxLyricsBytes+1)}},
		{"malformed TTML with fallback", plain, "<tt", []string{"LYRICS_TTML=<tt", "LYRICS=" + plain}},
		{"leading ID3 fallback", old, "", []string{"TITLE=歌曲"}},
	} {
		t.Run(tc.name, func(t *testing.T) {
			blob := append(bytes.Clone(id3), lyricFLACFixture(tc.fields)...)
			folder := t.TempDir()
			path := filepath.Join(folder, "歌曲.flac")
			writeMusicFixture(t, path, blob)
			root, err := os.OpenRoot(folder)
			if err != nil {
				t.Fatal(err)
			}
			lib := New(root, model.LocalMusicSettings{}, nil)
			defer lib.Close()
			tracks, err := lib.List(t.Context(), false)
			if err != nil || len(tracks) != 1 {
				t.Fatalf("index FLAC: %+v %v", tracks, err)
			}
			got, err := lib.Lyrics(t.Context(), tracks[0].ID, false)
			want := parseLyrics(tc.plain, tc.timed, "内嵌歌词", false)
			if err != nil || !reflect.DeepEqual(got, want) {
				t.Fatalf("got %+v, want %+v: %v", got, want, err)
			}
			after, err := os.ReadFile(path)
			if err != nil || !bytes.Equal(after, blob) {
				t.Fatal("lyric reading changed the fixture", err)
			}
			if plain, timed := embeddedLyrics(bytes.NewReader(after), int64(len(after)), ".flac"); plain != tc.plain || timed != tc.timed {
				t.Fatalf("got lyric sizes %d/%d", len(plain), len(timed))
			}
		})
	}
}

func lyricID3Tag(frames []byte) []byte {
	size := len(frames)
	header := append([]byte("ID3\x03\x00\x00"), byte(size>>21&127), byte(size>>14&127), byte(size>>7&127), byte(size&127))
	return append(header, frames...)
}

func lyricID3Frame(id string, value []byte) []byte {
	frame := binary.BigEndian.AppendUint32([]byte(id), uint32(len(value)))
	return append(append(frame, 0, 0), value...)
}

func lyricUTF16LE(value string) []byte {
	var bytes []byte
	for _, char := range utf16.Encode([]rune(value)) {
		bytes = binary.LittleEndian.AppendUint16(bytes, char)
	}
	return bytes
}

func lyricFLACFixture(fields []string) []byte {
	info := make([]byte, 34)
	binary.BigEndian.PutUint16(info[:2], 4096)
	binary.BigEndian.PutUint16(info[2:4], 4096)
	// STREAMINFO 中采样率占 20 位，其后依次是声道数、位深与样本总数。
	binary.BigEndian.PutUint64(info[10:18], (44100<<44)|(1<<41)|(15<<36)|44100)
	data := append([]byte("fLaC\x00\x00\x00\x22"), info...)
	comments := append(binary.LittleEndian.AppendUint32(nil, 6), "Melora"...)
	comments = binary.LittleEndian.AppendUint32(comments, uint32(len(fields)))
	for _, field := range fields {
		comments = append(binary.LittleEndian.AppendUint32(comments, uint32(len(field))), field...)
	}
	size := len(comments)
	data = append(data, 0x84, byte(size>>16), byte(size>>8), byte(size))
	return append(append(data, comments...), 0xff, 0xf8)
}
