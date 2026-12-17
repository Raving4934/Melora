package audiotags

import (
	"bytes"
	"encoding/binary"
	"image/color"
	"io"
	"strings"
	"unicode/utf8"
)

type flacBlock struct {
	kind byte
	data []byte
}

func leField(data []byte) ([]byte, []byte, error) {
	if len(data) < 4 {
		return nil, nil, ErrInvalid
	}
	n := int64(binary.LittleEndian.Uint32(data))
	if n > int64(len(data)-4) {
		return nil, nil, ErrInvalid
	}
	return data[4 : 4+n], data[4+n:], nil
}
func leAppend(out *bytes.Buffer, value []byte) {
	_ = binary.Write(out, binary.LittleEndian, uint32(len(value)))
	out.Write(value)
}
func flacComment(old []byte, t tagUpdate) ([]byte, error) {
	vendor := []byte("Melora")
	existing := [][]byte{}
	if old != nil {
		v, rest, err := leField(old)
		if err != nil || !utf8.Valid(v) || len(rest) < 4 {
			return nil, ErrInvalid
		}
		vendor = v
		count := binary.LittleEndian.Uint32(rest)
		rest = rest[4:]
		if count > 65536 {
			return nil, ErrLimit
		}
		for range count {
			entry, next, err := leField(rest)
			if err != nil || !utf8.Valid(entry) {
				return nil, ErrInvalid
			}
			existing = append(existing, entry)
			rest = next
		}
		if len(rest) != 0 {
			return nil, ErrInvalid
		}
	}
	var updates []string
	replace := map[string]bool{}
	for _, f := range []struct {
		key   string
		value *string
	}{{"TITLE", t.Title}, {"ARTIST", t.Artist}, {"ALBUM", t.Album}, {"LYRICS", t.Lyrics}, {"DATE", t.yearText()}} {
		if f.value != nil {
			replace[f.key] = true
			if *f.value != "" {
				updates = append(updates, f.key+"="+*f.value)
			}
		}
	}
	if t.Year != nil {
		replace["YEAR"] = true
	}
	fields := [][]byte{}
	for _, entry := range existing {
		key, _, ok := strings.Cut(string(entry), "=")
		if !ok {
			return nil, ErrInvalid
		}
		if t.manual {
			key = strings.TrimSpace(key)
		}
		if !replace[strings.ToUpper(key)] && !(t.manual && t.Lyrics != nil && lyricTagName(key)) {
			fields = append(fields, entry)
		}
	}
	for _, v := range updates {
		fields = append(fields, []byte(v))
	}
	if len(fields) > 65536 {
		return nil, ErrLimit
	}
	var out bytes.Buffer
	leAppend(&out, vendor)
	_ = binary.Write(&out, binary.LittleEndian, uint32(len(fields)))
	for _, v := range fields {
		leAppend(&out, v)
	}
	if out.Len() >= 1<<24 {
		return nil, ErrLimit
	}
	return out.Bytes(), nil
}
func flacPicture(t tagUpdate) []byte {
	mime, c, image := t.coverMIME, t.coverConfig, *t.Cover
	depth, colors := uint32(24), uint32(0)
	if mime == "image/png" {
		channels := uint32(1)
		switch image[25] {
		case 2:
			channels = 3
		case 4:
			channels = 2
		case 6:
			channels = 4
		}
		depth = uint32(image[24]) * channels
		if palette, ok := c.ColorModel.(color.Palette); ok {
			colors = uint32(len(palette))
		}
	} else if c.ColorModel == color.GrayModel {
		depth = 8
	}
	var out bytes.Buffer
	for _, v := range []uint32{3, uint32(len(mime))} {
		_ = binary.Write(&out, binary.BigEndian, v)
	}
	out.WriteString(mime)
	for _, v := range []uint32{0, uint32(c.Width), uint32(c.Height), depth, colors, uint32(len(image))} {
		_ = binary.Write(&out, binary.BigEndian, v)
	}
	out.Write(image)
	return out.Bytes()
}
func writeFLAC(out *output, src io.ReaderAt, size int64, t tagUpdate) error {
	marker, err := readAt(src, 0, 4)
	if err != nil || string(marker) != "fLaC" {
		return ErrInvalid
	}
	offset := int64(4)
	blocks := []flacBlock{}
	commentIndex := -1
	metadataSize := 0
	for i := 0; ; i++ {
		if i >= 4096 {
			return ErrLimit
		}
		header, err := readAt(src, offset, 4)
		if err != nil {
			return err
		}
		n := int(header[1])<<16 | int(header[2])<<8 | int(header[3])
		kind := header[0] & 127
		if kind == 127 || kind == 0 && (i != 0 || n != 34) || i == 0 && (kind != 0 || n != 34) || offset+4+int64(n) > size {
			return ErrInvalid
		}
		metadataSize += n + 4
		if metadataSize > MaxMetadataBytes {
			return ErrLimit
		}
		data, err := readAt(src, offset+4, n)
		if err != nil {
			return err
		}
		offset += int64(n) + 4
		switch kind {
		case 4:
			if commentIndex >= 0 {
				return ErrInvalid
			}
			commentIndex = len(blocks)
			blocks = append(blocks, flacBlock{kind, data})
		case 1: // 下载时丢弃 padding，手动编辑保留它。
			if t.manual {
				blocks = append(blocks, flacBlock{kind, data})
			}
		case 6:
			if len(data) < 4 {
				return ErrInvalid
			}
			// 无封面操作时完整保留块。包括部分历史文件里的 0xffffffff 类型。
			if t.Cover == nil || (!t.manual && binary.BigEndian.Uint32(data) != 3) {
				blocks = append(blocks, flacBlock{kind, data})
			}
		default:
			blocks = append(blocks, flacBlock{kind, data})
		}
		if header[0]&128 != 0 {
			break
		}
	}
	frame, err := readAt(src, offset, 2)
	if err != nil || frame[0] != 255 || frame[1]&252 != 248 {
		return ErrInvalid
	}
	if t.Title != nil || t.Artist != nil || t.Album != nil || t.Year != nil || t.Lyrics != nil {
		var original []byte
		if commentIndex >= 0 {
			original = blocks[commentIndex].data
		}
		comments, err := flacComment(original, t)
		if err != nil {
			return err
		}
		if commentIndex >= 0 {
			blocks[commentIndex].data = comments
		} else {
			blocks = append(blocks, flacBlock{4, comments})
		}
	}
	if t.Cover != nil && len(*t.Cover) != 0 {
		blocks = append(blocks, flacBlock{6, flacPicture(t)})
	}
	total := 0
	for _, b := range blocks {
		total += len(b.data) + 4
	}
	if total > MaxMetadataBytes {
		return ErrLimit
	}
	if _, err := out.Write([]byte("fLaC")); err != nil {
		return err
	}
	for i, b := range blocks {
		n := len(b.data)
		if n >= 1<<24 {
			return ErrLimit
		}
		flag := b.kind
		if i == len(blocks)-1 {
			flag |= 128
		}
		if _, err := out.Write([]byte{flag, byte(n >> 16), byte(n >> 8), byte(n)}); err != nil {
			return err
		}
		if _, err := out.Write(b.data); err != nil {
			return err
		}
	}
	return copyRange(out, src, offset, size-offset)
}
