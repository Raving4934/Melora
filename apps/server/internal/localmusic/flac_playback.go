package localmusic

import (
	"encoding/binary"
	"io"
	"os"
)

// FLACPlayback presents reserved picture types as front covers to the decoder.
// It preserves stream length and positions and never changes the source file.
func FLACPlayback(file *os.File, size int64) io.ReadSeeker {
	offsets := flacPictureRepairs(file, size)
	if len(offsets) == 0 {
		return file
	}
	return io.NewSectionReader(flacPlaybackReader{file, offsets}, 0, size)
}

func flacPictureRepairs(file io.ReaderAt, size int64) []int64 {
	var prefix [10]byte
	if _, err := file.ReadAt(prefix[:], 0); err != nil {
		return nil
	}
	offset := int64(0)
	if string(prefix[:3]) == "ID3" {
		tagSize, valid := syncSafe(prefix[6:])
		if !valid || prefix[3] < 2 || prefix[3] > 4 {
			return nil
		}
		offset = int64(tagSize) + 10
		if prefix[3] == 4 && prefix[5]&0x10 != 0 {
			offset += 10
		}
	}
	var field [4]byte
	if _, err := file.ReadAt(field[:], offset); err != nil || string(field[:]) != "fLaC" {
		return nil
	}
	offset += 4
	var repairs []int64
	for block := 0; block < 128 && offset <= size-4; block++ {
		if _, err := file.ReadAt(field[:], offset); err != nil {
			return nil
		}
		header := binary.BigEndian.Uint32(field[:])
		kind, last := header>>24&0x7f, header>>31 != 0
		length := int64(header & 0xffffff)
		offset += 4
		if length > size-offset || (block == 0 && (kind != 0 || length != 34)) || kind == 127 {
			return nil
		}
		if kind == 6 && length >= 32 {
			if _, err := file.ReadAt(field[:], offset); err != nil {
				return nil
			}
			// RFC 9639 defines picture types from 0 through 20.
			if binary.BigEndian.Uint32(field[:]) > 20 {
				repairs = append(repairs, offset)
			}
		}
		if last {
			return repairs
		}
		offset += length
	}
	return nil
}

type flacPlaybackReader struct {
	file    io.ReaderAt
	offsets []int64
}

func (r flacPlaybackReader) ReadAt(p []byte, offset int64) (int, error) {
	n, err := r.file.ReadAt(p, offset)
	end := offset + int64(n)
	frontCover := [4]byte{0, 0, 0, 3}
	for _, repair := range r.offsets {
		if repair >= end {
			break
		}
		start, stop := max(offset, repair), min(end, repair+4)
		if start < stop {
			copy(p[start-offset:stop-offset], frontCover[start-repair:stop-repair])
		}
	}
	return n, err
}
