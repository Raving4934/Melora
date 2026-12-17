package localmusic

import (
	"encoding/binary"
	"io"

	"melora/internal/model"
)

type mp4Box struct{ start, end int64 }

func findBox(file io.ReaderAt, span mp4Box, kind string) (mp4Box, bool) {
	var header [8]byte
	for pos, count := span.start, 0; pos+8 <= span.end && count < 512; count++ {
		if _, err := file.ReadAt(header[:], pos); err != nil {
			break
		}
		name := string(header[4:])
		length := uint64(binary.BigEndian.Uint32(header[:4]))
		prefix := int64(8)
		if length == 1 {
			prefix = 16
			if _, err := file.ReadAt(header[:], pos+8); err != nil {
				break
			}
			length = binary.BigEndian.Uint64(header[:])
		} else if length == 0 {
			length = uint64(span.end - pos)
		}
		if length < uint64(prefix) || length > uint64(span.end-pos) {
			break
		}
		end := pos + int64(length)
		if name == kind {
			return mp4Box{pos + prefix, end}, true
		}
		pos = end
	}
	return mp4Box{}, false
}

// 确认 ISOBMFF 文件确有音轨，避免仅靠扩展名将视频或其他容器当成歌曲。
func readMP4Audio(file io.ReaderAt, offset, size int64, meta *metadata) bool {
	span := mp4Box{offset, size}
	if _, ok := findBox(file, span, "ftyp"); !ok {
		return false
	}
	movie, ok := findBox(file, span, "moov")
	if !ok {
		return false
	}
	readMP4Tags(file, movie, meta)
	for range 128 {
		track, ok := findBox(file, movie, "trak")
		if !ok {
			break
		}
		movie.start = track.end
		media, ok := findBox(file, track, "mdia")
		if !ok {
			continue
		}
		handler, ok := findBox(file, media, "hdlr")
		var kind [4]byte
		if !ok || handler.end-handler.start < 12 {
			continue
		}
		if _, err := file.ReadAt(kind[:], handler.start+8); err != nil || string(kind[:]) != "soun" {
			continue
		}
		if header, ok := findBox(file, media, "mdhd"); ok {
			meta.duration = mp4Duration(file, header)
		}
		if info, ok := findBox(file, media, "minf"); ok {
			if table, ok := findBox(file, info, "stbl"); ok {
				if desc, ok := findBox(file, table, "stsd"); ok && desc.end-desc.start >= 16 {
					if _, err := file.ReadAt(kind[:], desc.start+12); err == nil {
						switch string(kind[:]) {
						case "alac":
							meta.spec = &model.AudioSpec{Codec: "alac"}
						case "Opus":
							meta.spec = &model.AudioSpec{Codec: "opus"}
						}
					}
				}
			}
		}
		return true
	}
	return false
}

func mp4Duration(file io.ReaderAt, box mp4Box) float64 {
	var header [32]byte
	buffer := header[:min(int64(len(header)), box.end-box.start)]
	if len(buffer) < 20 {
		return 0
	}
	if _, err := file.ReadAt(buffer, box.start); err != nil {
		return 0
	}
	var scale, duration uint64
	switch buffer[0] {
	case 0:
		scale = uint64(binary.BigEndian.Uint32(buffer[12:16]))
		duration = uint64(binary.BigEndian.Uint32(buffer[16:20]))
	case 1:
		if len(buffer) >= 32 {
			scale = uint64(binary.BigEndian.Uint32(buffer[20:24]))
			duration = binary.BigEndian.Uint64(buffer[24:32])
		}
	}
	if scale == 0 || duration/scale > 1<<31-1 {
		return 0
	}
	return float64(duration) / float64(scale)
}

// iTunes ilst 的每一项包含一个 data 子块，前八字节为类型与区域。
func readMP4Tags(file io.ReaderAt, movie mp4Box, meta *metadata) {
	box := movie
	for _, kind := range []string{"udta", "meta", "ilst"} {
		var ok bool
		box, ok = findBox(file, box, kind)
		if !ok {
			return
		}
		if kind == "meta" {
			box.start += 4
		}
	}
	for _, name := range []string{"\xa9nam", "\xa9ART", "\xa9alb", "\xa9day", "covr"} {
		field, ok := findBox(file, box, name)
		if !ok {
			continue
		}
		data, ok := findBox(file, field, "data")
		if !ok {
			continue
		}
		start := data.start + 8
		n := data.end - start
		if name == "covr" {
			meta.setCover(start, n, true)
			continue
		}
		if n <= 0 || n > 4096 {
			continue
		}
		b := make([]byte, n)
		if _, err := file.ReadAt(b, start); err != nil {
			continue
		}
		text := cleanTag(string(b))
		switch name {
		case "\xa9nam":
			meta.title = text
		case "\xa9ART":
			meta.artist = text
		case "\xa9alb":
			meta.album = text
		case "\xa9day":
			meta.year = tagYear(text)
		}
	}
}
