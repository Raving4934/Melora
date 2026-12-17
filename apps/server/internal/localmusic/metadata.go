package localmusic

import (
	"bytes"
	"encoding/binary"
	"io"
	"net/http"
	"strconv"
	"strings"
	"unicode/utf16"

	"melora/internal/audiotags"
	"melora/internal/download"
	"melora/internal/model"
)

var mediaTypes = map[string]string{
	".mp3": "audio/mpeg", ".flac": "audio/flac", ".wav": "audio/wav", ".wave": "audio/wav",
	".m4a": "audio/mp4", ".m4b": "audio/mp4", ".aac": "audio/aac", ".ape": "audio/ape",
	".ogg": "audio/ogg", ".oga": "audio/ogg", ".opus": "audio/ogg",
}

const maxPictureBytes = 4 << 20

type picture struct {
	unsync bool
	offset int64
	size   int
	front  bool
}

type metadata struct {
	readLyrics           bool
	lyrics               string
	timedLyrics          string
	title, artist, album string
	duration             float64
	year                 int
	spec                 *model.AudioSpec
	cover                picture
}

func readMetadata(file io.ReaderAt, size int64, ext string) (metadata, bool) {
	var meta metadata
	offset := int64(0)
	var id3 [10]byte
	if _, err := file.ReadAt(id3[:], 0); err == nil && string(id3[:3]) == "ID3" {
		tagSize, valid := syncSafe(id3[6:])
		if !valid || id3[3] < 2 || id3[3] > 4 {
			return meta, false
		}
		offset = int64(tagSize) + 10
		if id3[3] == 4 && id3[5]&0x10 != 0 {
			offset += 10
		}
		if offset >= size {
			return meta, false
		}
		if id3[3] >= 3 && id3[5]&0xc0 == 0 {
			readID3(file, int64(tagSize)+10, id3[3], &meta)
		}
	}
	prefix := make([]byte, download.AudioSpecPrefixBytes)
	n, _ := file.ReadAt(prefix, offset)
	audio := prefix[:n]
	meta.spec = download.ProbeAudioSpec(audio)
	switch ext {
	case ".flac":
		if !hasCodec(meta.spec, "flac") {
			return metadata{}, false
		}
		readFLAC(file, offset, size, &meta)
	case ".mp3":
		if !hasCodec(meta.spec, "mp3") {
			return metadata{}, false
		}
		if meta.duration == 0 && meta.spec.BitrateKbps > 0 {
			meta.duration = float64(size-offset) / float64(meta.spec.BitrateKbps*125)
		}
	case ".wav", ".wave":
		if !hasCodec(meta.spec, "wav", "pcm") {
			return metadata{}, false
		}
		meta.duration = waveDuration(file, offset, size)
	case ".ogg", ".oga", ".opus":
		if !hasCodec(meta.spec, "vorbis", "opus", "ogg") {
			return metadata{}, false
		}
	case ".aac":
		if !hasCodec(meta.spec, "aac") {
			return metadata{}, false
		}
	case ".ape":
		if len(audio) < 16 || string(audio[:4]) != "MAC " {
			return metadata{}, false
		}
		version := binary.LittleEndian.Uint16(audio[4:6])
		if version < 3800 || version >= 5000 {
			return metadata{}, false
		}
		meta.spec = &model.AudioSpec{Codec: "ape"}
	case ".m4a", ".m4b":
		if !readMP4Audio(file, offset, size, &meta) {
			return metadata{}, false
		}
	default:
		return metadata{}, false
	}
	return meta, true
}

func hasCodec(spec *model.AudioSpec, codes ...string) bool {
	if spec != nil {
		for _, code := range codes {
			if strings.EqualFold(spec.Codec, code) {
				return true
			}
		}
	}
	return false
}

func syncSafe(data []byte) (int, bool) {
	var size int
	for _, b := range data {
		if b&0x80 != 0 {
			return 0, false
		}
		size = size<<7 | int(b)
	}
	return size, true
}

func tagYear(value string) int {
	if len(value) >= 4 {
		if year, err := strconv.Atoi(value[:4]); err == nil && year >= 1000 {
			return year
		}
	}
	return 0
}

func readID3(file io.ReaderAt, limit int64, version byte, meta *metadata) {
	var header [10]byte
	for pos, count := int64(10), 0; pos+10 <= limit && count < 256; count++ {
		if _, err := file.ReadAt(header[:], pos); err != nil || header[0] == 0 {
			break
		}
		length := int64(binary.BigEndian.Uint32(header[4:8]))
		if version == 4 {
			size, valid := syncSafe(header[4:8])
			if !valid {
				break
			}
			length = int64(size)
		}
		pos += 10
		if length == 0 || length > limit-pos {
			break
		}
		unsync := version == 4 && header[9] == 2
		if header[9] == 0 || unsync {
			switch id := string(header[:4]); id {
			case "USLT", "TXXX":
				if meta.readLyrics && length <= maxLyricsBytes+4096 && (meta.lyrics == "" || meta.timedLyrics == "") {
					data := make([]byte, length)
					if _, err := file.ReadAt(data, pos); err == nil {
						if unsync {
							data = audiotags.DecodeUnsync(data)
						}
						prefix := 1
						if id == "USLT" {
							prefix = 4
						}
						description, value := id3LyricFields(data, prefix)
						if strings.EqualFold(description, ttmlLyricsField) {
							meta.setLyric(ttmlLyricsField, value)
						} else if id == "USLT" {
							meta.setLyric("LYRICS", value)
						}
					}
				}
			case "TIT2", "TPE1", "TALB", "TLEN", "APIC", "TYER", "TDRC":
				data := make([]byte, min(length, 4096))
				if _, err := file.ReadAt(data, pos); err != nil {
					return
				}
				if unsync && id != "APIC" {
					data = audiotags.DecodeUnsync(data)
				}
				switch id {
				case "TIT2":
					meta.title = id3Text(data)
				case "TPE1":
					meta.artist = id3Text(data)
				case "TALB":
					meta.album = id3Text(data)
				case "TYER", "TDRC":
					meta.year = tagYear(id3Text(data))
				case "TLEN":
					if ms, err := strconv.ParseInt(id3Text(data), 10, 32); err == nil && ms > 0 {
						meta.duration = float64(ms) / 1000
					}
				case "APIC":
					readID3Picture(data, pos, length, unsync, meta)
				}
			}
		}
		pos += length
	}
}

func id3Text(data []byte) string { return cleanTag(decodeID3(data)) }

func decodeID3(data []byte) string {
	if len(data) < 2 {
		return ""
	}
	encoding := data[0]
	value := data[1:]
	switch encoding {
	case 0:
		runes := make([]rune, 0, len(value))
		for _, b := range value {
			if b == 0 {
				break
			}
			runes = append(runes, rune(b))
		}
		return string(runes)
	case 1, 2:
		order := binary.ByteOrder(binary.BigEndian)
		if encoding == 1 && len(value) >= 2 {
			switch binary.BigEndian.Uint16(value) {
			case 0xfffe:
				order, value = binary.LittleEndian, value[2:]
			case 0xfeff:
				value = value[2:]
			}
		}
		chars := make([]uint16, 0, len(value)/2)
		for len(value) >= 2 {
			char := order.Uint16(value)
			if char == 0 {
				break
			}
			chars = append(chars, char)
			value = value[2:]
		}
		return string(utf16.Decode(chars))
	case 3:
		if end := bytes.IndexByte(value, 0); end >= 0 {
			value = value[:end]
		}
		return string(value)
	}
	return ""
}

func cleanTag(raw string) string {
	raw = strings.TrimSpace(strings.ToValidUTF8(raw, ""))
	var out strings.Builder
	for _, char := range raw {
		if out.Len() >= 512 {
			break
		}
		if char >= 32 && char != 127 {
			out.WriteRune(char)
		}
	}
	return out.String()
}

func readID3Picture(data []byte, pos, length int64, unsync bool, meta *metadata) {
	if len(data) < 5 {
		return
	}
	mimeEnd := bytes.IndexByte(data[1:], 0)
	if mimeEnd < 0 || mimeEnd+3 >= len(data) {
		return
	}
	front := data[mimeEnd+2] == 3
	start := mimeEnd + 3
	end := -1
	if data[0] == 1 || data[0] == 2 {
		for i := start; i+1 < len(data); i += 2 {
			if data[i] == 0 && data[i+1] == 0 {
				end = i + 2
				break
			}
		}
	} else if offset := bytes.IndexByte(data[start:], 0); offset >= 0 {
		end = start + offset + 1
	}
	if end >= 0 && end < len(data) {
		prefix := data[end:]
		if unsync {
			prefix = audiotags.DecodeUnsync(prefix)
		}
		if pictureMIME(prefix) == "" {
			return
		}
		meta.setCover(pos+int64(end), length-int64(end), front)
		if meta.cover.offset == pos+int64(end) {
			meta.cover.unsync = unsync
		}
	}
}

func (m *metadata) setCover(offset, length int64, front bool) {
	if length > 0 && length <= maxPictureBytes && (m.cover.size == 0 || front && !m.cover.front) {
		m.cover = picture{offset: offset, size: int(length), front: front}
	}
}

func pictureMIME(data []byte) string {
	switch mime := http.DetectContentType(data); mime {
	case "image/jpeg", "image/png", "image/webp", "image/gif":
		return mime
	}
	return ""
}

func readFLAC(file io.ReaderAt, offset, size int64, meta *metadata) {
	var header [4]byte
	for pos, count := offset+4, 0; pos+4 <= size && count < 128; count++ {
		if _, err := file.ReadAt(header[:], pos); err != nil {
			return
		}
		length := int64(binary.BigEndian.Uint32(header[:]) & 0xffffff)
		pos += 4
		if length > size-pos {
			return
		}
		switch header[0] & 0x7f {
		case 0:
			var info [34]byte
			if length == int64(len(info)) {
				if _, err := file.ReadAt(info[:], pos); err == nil && meta.spec != nil && meta.spec.SampleRate > 0 {
					samples := binary.BigEndian.Uint64(info[10:18]) & ((1 << 36) - 1)
					meta.duration = float64(samples) / float64(meta.spec.SampleRate)
				}
			}
		case 4:
			if length > 0 && (length <= 64<<10 || (meta.readLyrics && length <= maxLyricsBlockSize)) {
				data := make([]byte, length)
				if _, err := file.ReadAt(data, pos); err == nil {
					readVorbisTags(data, meta)
				}
			}
		case 6:
			readFLACPicture(file, pos, length, meta)
		}
		if header[0]&0x80 != 0 {
			return
		}
		pos += length
	}
}

func readVorbisTags(data []byte, meta *metadata) {
	take := func() ([]byte, bool) {
		if len(data) < 4 {
			return nil, false
		}
		size := uint64(binary.LittleEndian.Uint32(data))
		data = data[4:]
		if size > uint64(len(data)) {
			return nil, false
		}
		field := data[:size]
		data = data[size:]
		return field, true
	}
	if _, ok := take(); !ok || len(data) < 4 {
		return
	}
	count := min(binary.LittleEndian.Uint32(data), 256)
	data = data[4:]
	for range count {
		field, valid := take()
		if !valid {
			return
		}
		key, value, _ := strings.Cut(string(field), "=")
		switch key := strings.ToUpper(strings.TrimSpace(key)); key {
		case "TITLE":
			meta.title = cleanTag(value)
		case "ARTIST":
			if meta.artist == "" {
				meta.artist = cleanTag(value)
			}
		case "ALBUM":
			meta.album = cleanTag(value)
		case "DATE", "YEAR":
			meta.year = tagYear(cleanTag(value))
		case "LYRICS", "UNSYNCEDLYRICS", "UNSYNCED LYRICS", "SYNCEDLYRICS", ttmlLyricsField:
			meta.setLyric(key, value)
		}
	}
}

func readFLACPicture(file io.ReaderAt, pos, length int64, meta *metadata) {
	data := make([]byte, min(length, 4096))
	if len(data) < 32 {
		return
	}
	if _, err := file.ReadAt(data, pos); err != nil {
		return
	}
	front := binary.BigEndian.Uint32(data) == 3
	offset := uint64(4)
	for range 2 {
		if offset+4 > uint64(len(data)) {
			return
		}
		offset += 4 + uint64(binary.BigEndian.Uint32(data[offset:]))
	}
	offset += 16
	if offset+4 >= uint64(len(data)) {
		return
	}
	size := int64(binary.BigEndian.Uint32(data[offset:]))
	offset += 4
	if int64(offset)+size <= length && pictureMIME(data[offset:]) != "" {
		meta.setCover(pos+int64(offset), size, front)
	}
}

func waveDuration(file io.ReaderAt, offset, size int64) float64 {
	var header [8]byte
	var byteRate, dataSize int64
	for pos, count := offset+12, 0; pos+8 <= size && count < 256; count++ {
		if _, err := file.ReadAt(header[:], pos); err != nil {
			break
		}
		length := int64(binary.LittleEndian.Uint32(header[4:]))
		pos += 8
		if length > size-pos {
			break
		}
		switch string(header[:4]) {
		case "fmt ":
			var format [12]byte
			if length >= int64(len(format)) {
				if _, err := file.ReadAt(format[:], pos); err == nil {
					byteRate = int64(binary.LittleEndian.Uint32(format[8:]))
				}
			}
		case "data":
			dataSize = length
		}
		if byteRate > 0 && dataSize > 0 {
			return float64(dataSize) / float64(byteRate)
		}
		pos += length + length&1
	}
	return 0
}
