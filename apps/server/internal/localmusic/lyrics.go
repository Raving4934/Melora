package localmusic

import (
	"context"
	"encoding/binary"
	"io"
	"iter"
	"os"
	"path/filepath"
	"strings"
	"unicode/utf8"

	"melora/internal/catalog"
	"melora/internal/storage"
)

const (
	maxLyricsBytes     = 256 << 10
	maxLyricsBlockSize = 2*maxLyricsBytes + 64<<10
	ttmlLyricsField    = "LYRICS_TTML"
)

type Lyrics struct {
	catalog.Lyrics
	Plain string `json:"plain,omitempty"`
}

// 取词时才读取正文，扫描曲库不持有歌词文本。
func (l *Library) Lyrics(ctx context.Context, id string, preferWords bool) (Lyrics, error) {
	item, err := l.find(ctx, id)
	if err != nil {
		return Lyrics{}, err
	}
	file, err := l.open(item)
	if err != nil {
		return Lyrics{}, err
	}
	defer file.Close()
	base := filepath.Base(item.rel)
	var sidecar Lyrics
	if dir, err := storage.OpenRelativeDirectory(l.root, filepath.Dir(item.rel)); err == nil {
		defer dir.Close()
		for raw := range sidecarLyrics(dir, base) {
			candidate := parseLyrics(raw, "", "同名歌词文件", false)
			if !preferWords || catalog.HasTimedWords(candidate.Lines) {
				return candidate, nil
			}
			if sidecar.Source == "" {
				sidecar = candidate
			}
		}
	}
	raw, timed := embeddedLyrics(file, item.info.Size(), strings.ToLower(filepath.Ext(base)))
	embedded := parseLyrics(raw, timed, "内嵌歌词", preferWords)
	if sidecar.Source != "" && !catalog.HasTimedWords(embedded.Lines) {
		return sidecar, nil
	}
	return embedded, nil
}

func parseLyrics(raw, timed, source string, preferWords bool) Lyrics {
	lines := catalog.ParseLocalLyrics(timed)
	if len(lines) == 0 || preferWords && !catalog.HasTimedWords(lines) {
		if fallback := catalog.ParseLocalLyrics(raw); len(lines) == 0 || catalog.HasTimedWords(fallback) {
			lines = fallback
		}
	}
	if raw == "" && timed == "" {
		source = ""
	}
	result := Lyrics{Lyrics: catalog.Lyrics{Lines: lines, Source: source}}
	if len(lines) == 0 {
		result.Plain = strings.TrimSpace(strings.TrimPrefix(raw, "\ufeff"))
	}
	return result
}

func validLyricsText(value string) bool {
	return len(value) <= maxLyricsBytes && utf8.ValidString(value) && strings.TrimSpace(value) != ""
}

func (m *metadata) setLyric(key, value string) {
	if !m.readLyrics || !validLyricsText(value) {
		return
	}
	switch key {
	case ttmlLyricsField:
		if m.timedLyrics == "" {
			m.timedLyrics = value
		}
	case "LYRICS", "UNSYNCEDLYRICS", "UNSYNCED LYRICS", "SYNCEDLYRICS":
		if m.lyrics == "" || key == "SYNCEDLYRICS" {
			m.lyrics = value
		}
	}
}

// USLT 的描述前含语言代码，TXXX 只有一个编码字节。
func id3LyricFields(data []byte, prefix int) (description, text string) {
	if len(data) <= prefix {
		return "", ""
	}
	step := 1
	if data[0] == 1 || data[0] == 2 {
		step = 2
	}
	for i := prefix; i+step <= len(data); i += step {
		if data[i] == 0 && data[i+step-1] == 0 {
			desc := data[prefix:i]
			value := data[i+step:]
			encoding := []byte{data[0]}
			if data[0] == 1 && hasUTF16BOM(desc) && !hasUTF16BOM(value) {
				// ID3 文本可以只在描述起首写 BOM，后续值沿用同一个字节序。
				encoding = append(encoding, desc[:2]...)
			}
			description = decodeID3(append([]byte{data[0]}, desc...))
			text = decodeID3(append(encoding, value...))
			return strings.TrimPrefix(description, "\uFEFF"), strings.TrimPrefix(text, "\uFEFF")
		}
	}
	return "", ""
}

func hasUTF16BOM(value []byte) bool {
	if len(value) < 2 {
		return false
	}
	order := binary.BigEndian.Uint16(value)
	return order == 0xfeff || order == 0xfffe
}

func embeddedLyrics(file io.ReaderAt, size int64, ext string) (text, timed string) {
	meta := metadata{readLyrics: true}
	var header [10]byte
	if _, err := file.ReadAt(header[:], 0); err != nil {
		return "", ""
	}
	var offset int64
	if string(header[:3]) == "ID3" {
		n, ok := syncSafe(header[6:])
		if !ok || int64(n)+10 > size {
			return "", ""
		}
		offset = int64(n) + 10
		if header[3] >= 3 && header[3] <= 4 && header[5]&0xc0 == 0 {
			readID3(file, offset, header[3], &meta)
		}
		if header[3] == 4 && header[5]&0x10 != 0 {
			offset += 10
		}
	}
	switch ext {
	case ".flac":
		// 旧 FLAC 可能带前置 ID3。优先使用 FLAC 自身的歌词对，缺失时再用旧标签。
		native := metadata{readLyrics: true}
		readFLAC(file, offset, size, &native)
		if native.lyrics != "" || native.timedLyrics != "" {
			return native.lyrics, native.timedLyrics
		}
	case ".m4a", ".m4b":
		if meta.lyrics != "" || meta.timedLyrics != "" {
			return meta.lyrics, meta.timedLyrics
		}
		box := mp4Box{offset, size}
		for _, kind := range []string{"moov", "udta", "meta", "ilst", "\xa9lyr", "data"} {
			var ok bool
			box, ok = findBox(file, box, kind)
			if !ok {
				return "", ""
			}
			if kind == "meta" {
				box.start += 4
			}
		}
		n := box.end - box.start - 8
		if n > 0 && n <= maxLyricsBytes {
			data := make([]byte, n)
			if _, err := file.ReadAt(data, box.start+8); err == nil {
				meta.setLyric("LYRICS", string(data))
			}
		}
	}
	return meta.lyrics, meta.timedLyrics
}

func sidecarLyrics(dir *os.Root, base string) iter.Seq[string] {
	ext := filepath.Ext(base)
	stem := strings.TrimSuffix(base, ext)
	return func(yield func(string) bool) {
		for _, name := range []string{stem + ".lrc", stem + ".LRC", base + ".lrc"} {
			info, err := dir.Lstat(name)
			if err != nil || !safeAudioFile(info) || info.Size() > maxLyricsBytes {
				continue
			}
			lyrics, err := openRecording(dir, name, info)
			if err != nil {
				continue
			}
			data, err := io.ReadAll(io.LimitReader(lyrics, maxLyricsBytes+1))
			lyrics.Close()
			if value := string(data); err == nil && validLyricsText(value) && !yield(value) {
				return
			}
		}
	}
}
