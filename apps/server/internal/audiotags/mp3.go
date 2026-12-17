package audiotags

import (
	"bytes"
	"encoding/binary"
	"io"
)

type id3Frame struct {
	id   string
	data []byte
}

func syncInt(b []byte) (int, bool) {
	if len(b) != 4 {
		return 0, false
	}
	n := 0
	for _, v := range b {
		if v&128 != 0 {
			return 0, false
		}
		n = n<<7 | int(v)
	}
	return n, true
}
func syncBytes(n int) []byte {
	return []byte{byte(n>>21) & 127, byte(n>>14) & 127, byte(n>>7) & 127, byte(n) & 127}
}
func unsync(b []byte) []byte {
	out := make([]byte, 0, len(b))
	for i, v := range b {
		out = append(out, v)
		if v == 255 && (i+1 == len(b) || b[i+1] == 0 || b[i+1] >= 224) {
			out = append(out, 0)
		}
	}
	return out
}

// DecodeUnsync 去掉 ID3 标签或帧在 0xff 后插入的填充字节。
func DecodeUnsync(b []byte) []byte {
	out := make([]byte, 0, len(b))
	for i := 0; i < len(b); i++ {
		out = append(out, b[i])
		if b[i] == 255 && i+1 < len(b) && b[i+1] == 0 {
			i++
		}
	}
	return out
}
func frameID(id []byte) bool {
	if len(id) != 4 {
		return false
	}
	for _, b := range id {
		if !(b >= 'A' && b <= 'Z' || b >= '0' && b <= '9') {
			return false
		}
	}
	return true
}
func readID3(body []byte, version byte) ([]id3Frame, error) {
	out := []id3Frame{}
	for len(body) > 0 {
		if body[0] == 0 {
			for _, b := range body {
				if b != 0 {
					return nil, ErrInvalid
				}
			}
			break
		}
		if len(body) < 10 || !frameID(body[:4]) {
			return nil, ErrInvalid
		}
		size := int(binary.BigEndian.Uint32(body[4:8]))
		if version == 4 {
			var ok bool
			size, ok = syncInt(body[4:8])
			if !ok {
				return nil, ErrInvalid
			}
		}
		if size <= 0 || size > len(body)-10 {
			return nil, ErrInvalid
		}
		payload := append([]byte(nil), body[10:10+size]...)
		if body[8] != 0 {
			return nil, ErrUnsupported
		}
		if version == 3 && body[9] != 0 || version == 4 && body[9]&^byte(2) != 0 {
			return nil, ErrUnsupported
		}
		if version == 4 && body[9]&2 != 0 {
			payload = DecodeUnsync(payload)
		}
		out = append(out, id3Frame{string(body[:4]), payload})
		if len(out) > 4096 {
			return nil, ErrLimit
		}
		body = body[10+size:]
	}
	return out, nil
}

// 识别 TXXX 的字段名。只需读取短的 ASCII 名称，保留其他自定义帧原样。
func id3UserTextName(data []byte) string {
	if len(data) < 2 {
		return ""
	}
	value := data[1:min(len(data), 129)]
	switch data[0] {
	case 0, 3:
		if end := bytes.IndexByte(value, 0); end >= 0 {
			return string(value[:end])
		}
	case 1, 2:
		order := binary.ByteOrder(binary.BigEndian)
		if data[0] == 1 && len(value) >= 2 {
			switch binary.BigEndian.Uint16(value) {
			case 0xfffe:
				order, value = binary.LittleEndian, value[2:]
			case 0xfeff:
				value = value[2:]
			}
		}
		var name []byte
		for len(value) >= 2 {
			ch := order.Uint16(value)
			if ch == 0 {
				return string(name)
			}
			if ch > 127 {
				return ""
			}
			name = append(name, byte(ch))
			value = value[2:]
		}
	}
	return ""
}

func writeMP3(out *output, src io.ReaderAt, size int64, t tagUpdate) error {
	header, err := readAt(src, 0, 10)
	if err != nil {
		return err
	}
	offset := int64(0)
	frames := []id3Frame{}
	if string(header[:3]) == "ID3" {
		version := header[3]
		if (version != 3 && version != 4) || header[4] != 0 || header[5]&^byte(128) != 0 || version == 4 && header[5] != 0 {
			return ErrUnsupported
		}
		n, ok := syncInt(header[6:10])
		if !ok || n > MaxMetadataBytes || int64(n)+10 > size {
			return ErrInvalid
		}
		body, err := readAt(src, 10, n)
		if err != nil {
			return err
		}
		if header[5]&128 != 0 {
			body = DecodeUnsync(body)
		}
		frames, err = readID3(body, version)
		if err != nil {
			return err
		}
		offset = int64(n) + 10
	}
	audio, err := readAt(src, offset, 4)
	if err != nil {
		return err
	}
	if audio[0] != 255 || audio[1]&224 != 224 || audio[1]&6 == 0 || (audio[1]>>3)&3 == 1 || audio[2]>>4 == 0 || audio[2]>>4 == 15 || (audio[2]>>2)&3 == 3 {
		return ErrInvalid
	}
	// 统一输出 ID3v2.4：UTF-8 可完整表示 Unicode，逐帧 unsync 的帧长
	// 明确包含编码后的字节，避免旧播放器对 v2.3 全标签 unsync 的歧义。
	replaced := map[string]bool{}
	var fresh []id3Frame
	for _, field := range []struct {
		id    string
		value *string
	}{{"TIT2", t.Title}, {"TPE1", t.Artist}, {"TALB", t.Album}, {"TDRC", t.yearText()}} {
		if field.value != nil {
			replaced[field.id] = true
			if *field.value != "" {
				fresh = append(fresh, id3Frame{field.id, append([]byte{3}, *field.value...)})
			}
		}
	}
	if t.Year != nil {
		replaced["TYER"] = true
	}
	if t.Lyrics != nil {
		replaced["USLT"] = true
		if t.manual {
			replaced["SYLT"] = true
		}
		if *t.Lyrics != "" {
			payload := append([]byte{3, 'u', 'n', 'd', 0}, *t.Lyrics...)
			fresh = append(fresh, id3Frame{"USLT", payload})
		}
	}
	if t.Cover != nil {
		replaced["APIC"] = true
		if len(*t.Cover) > 0 {
			data := append([]byte{0}, t.coverMIME...)
			data = append(data, 0, 3, 0)
			data = append(data, (*t.Cover)...)
			fresh = append(fresh, id3Frame{"APIC", data})
		}
	}
	for _, f := range frames {
		if replaced[f.id] || t.manual && t.Lyrics != nil && f.id == "TXXX" && lyricTagName(id3UserTextName(f.data)) {
			continue
		}
		fresh = append(fresh, f)
	}
	var body bytes.Buffer
	for _, f := range fresh {
		data := f.data
		flags := byte(0)
		encoded := unsync(data)
		if len(encoded) != len(data) {
			data = encoded
			flags = 2
		}
		h := make([]byte, 10)
		copy(h, f.id)
		copy(h[4:8], syncBytes(len(data)))
		h[9] = flags
		body.Write(h)
		body.Write(data)
		if body.Len() > MaxMetadataBytes {
			return ErrLimit
		}
	}
	legacy, err := updateLegacyMP3Fields(src, offset, size, t)
	if err != nil {
		return err
	}
	tag := []byte{'I', 'D', '3', 4, 0, 0}
	tag = append(tag, syncBytes(body.Len())...)
	if _, err := out.Write(tag); err != nil {
		return err
	}
	if _, err := out.Write(body.Bytes()); err != nil {
		return err
	}
	if err := copyRange(out, src, offset, size-offset-int64(len(legacy))); err != nil {
		return err
	}
	if len(legacy) != 0 {
		_, err := out.Write(legacy)
		return err
	}
	return nil
}

// 清除与编辑字段重复的 ID3v1 值，让旧播放器不再回退到过期标题或年份。
// 新值仅写入可正确表达 Unicode 的 ID3v2；其余 ID3v1 字段不动。
func updateLegacyMP3Fields(src io.ReaderAt, audioStart, size int64, t tagUpdate) ([]byte, error) {
	if !t.manual || size-audioStart < 132 || (t.Title == nil && t.Artist == nil && t.Album == nil && t.Year == nil) {
		return nil, nil
	}
	tail, err := readAt(src, size-128, 128)
	if err != nil {
		return nil, err
	}
	if string(tail[:3]) != "TAG" {
		return nil, nil
	}
	if t.Title != nil {
		clear(tail[3:33])
	}
	if t.Artist != nil {
		clear(tail[33:63])
	}
	if t.Album != nil {
		clear(tail[63:93])
	}
	if t.Year != nil {
		clear(tail[93:97])
	}
	return tail, nil
}
