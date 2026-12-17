package download

import (
	"bytes"
	"encoding/binary"

	"melora/internal/model"
)

// AudioSpecPrefixBytes 是网络读取与音频头解析的共用上限。
const AudioSpecPrefixBytes = 4096

// ProbeAudioSpec 读取媒体开头的有限字节，不补发请求或用首选音质猜档位。
func ProbeAudioSpec(prefix []byte) *model.AudioSpec {
	prefix = prefix[:min(len(prefix), AudioSpecPrefixBytes)]
	format, offset, err := fileFormat(bytes.NewReader(prefix), int64(len(prefix)))
	if err != nil {
		return nil
	}
	audio := prefix[offset:]
	switch format {
	case ".flac":
		if len(audio) >= 42 && binary.BigEndian.Uint32(audio[4:8])&0x7fffffff == 34 {
			if rate, bits, valid := parseFLACStreamInfo(audio[8:42]); valid {
				return &model.AudioSpec{Codec: "flac", SampleRate: rate, BitDepth: bits}
			}
		}
	case ".mp3":
		// 确认至少两帧。下载完结时的三帧校验不依赖此处分支。
		frame, err := readMP3Frames(bytes.NewReader(audio), 0, int64(len(audio)), 2)
		if err == nil {
			average := mp3AverageKbps(audio[:frame.size], frame)
			return &model.AudioSpec{Codec: "mp3", SampleRate: frame.sampleRate, BitrateKbps: average}
		}
	case ".wav":
		return waveAudioSpec(audio)
	case ".ogg":
		return oggAudioSpec(audio)
	case ".aac":
		if hasADTSFrames(audio) {
			return &model.AudioSpec{Codec: "aac"}
		}
	}
	return nil
}

// 只有 Xing、Info 或 VBRI 提供的字节数与帧数能够给出全流平均码率。
// 局部帧即使全为同一标称码率，仍可能是 VBR 片段。
func mp3AverageKbps(data []byte, first mp3Frame) int {
	sideInfo := 17
	if first.samples == 1152 {
		sideInfo = 32
	}
	if data[3]>>6 == 3 {
		sideInfo = sideInfo/2 + 1
	}
	var frames, size uint64
	offset := 4 + sideInfo
	if len(data) >= offset+16 {
		tag := string(data[offset : offset+4])
		flags := binary.BigEndian.Uint32(data[offset+4 : offset+8])
		if (tag == "Xing" || tag == "Info") && flags&3 == 3 {
			frames = uint64(binary.BigEndian.Uint32(data[offset+8 : offset+12]))
			size = uint64(binary.BigEndian.Uint32(data[offset+12 : offset+16]))
			if tag == "Info" && size > uint64(first.size) {
				// Info 写入的文件字节数包含元数据帧，帧数只统计音频帧。
				size -= uint64(first.size)
			}
		}
	}
	if len(data) >= 54 && string(data[36:40]) == "VBRI" && binary.BigEndian.Uint16(data[40:42]) == 1 {
		size = uint64(binary.BigEndian.Uint32(data[46:50]))
		frames = uint64(binary.BigEndian.Uint32(data[50:54]))
	}
	if frames == 0 || size == 0 {
		return 0
	}
	denominator := frames * uint64(first.samples) * 1000
	rate := (size*8*uint64(first.sampleRate) + denominator/2) / denominator
	if first.samples == 1152 && rate >= 32 && rate <= 320 ||
		first.samples == 576 && rate >= 8 && rate <= 160 {
		return int(rate)
	}
	return 0
}

func waveAudioSpec(data []byte) *model.AudioSpec {
	// 调用方已确认 RIFF/WAVE。fmt 块可位于 JUNK、LIST 等块之后。
	remaining := data[:min(uint64(len(data)), uint64(binary.LittleEndian.Uint32(data[4:8]))+8)]
	for offset := 12; offset+8 <= len(remaining); {
		chunk := remaining[offset:]
		size := uint64(binary.LittleEndian.Uint32(chunk[4:8]))
		if size > uint64(len(chunk)-8) {
			break
		}
		if string(chunk[:4]) == "fmt " {
			return pcmAudioSpec(chunk[8 : 8+size])
		}
		offset += 8 + int(size) + int(size&1)
	}
	return nil
}

func pcmAudioSpec(format []byte) *model.AudioSpec {
	if len(format) < 16 {
		return nil
	}
	tag := binary.LittleEndian.Uint16(format[:2])
	channels := uint64(binary.LittleEndian.Uint16(format[2:4]))
	rate := uint64(binary.LittleEndian.Uint32(format[4:8]))
	byteRate := uint64(binary.LittleEndian.Uint32(format[8:12]))
	align := uint64(binary.LittleEndian.Uint16(format[12:14]))
	containerBits := int(binary.LittleEndian.Uint16(format[14:16]))
	if rate == 0 || rate > 0x7fffffff || channels == 0 || containerBits == 0 || containerBits%8 != 0 ||
		align != channels*uint64(containerBits/8) || byteRate != rate*align {
		return nil
	}
	bits := containerBits
	switch tag {
	case 1: // WAVE_FORMAT_PCM
	case 0xfffe: // WAVE_FORMAT_EXTENSIBLE
		const pcmSubtype = "\x01\x00\x00\x00\x00\x00\x10\x00\x80\x00\x00\xaa\x00\x38\x9b\x71"
		if len(format) < 40 || string(format[24:40]) != pcmSubtype {
			return nil
		}
		extra := int(binary.LittleEndian.Uint16(format[16:18]))
		if extra < 22 || extra > len(format)-18 {
			return nil
		}
		bits = int(binary.LittleEndian.Uint16(format[18:20]))
		if bits == 0 || bits > containerBits {
			return nil
		}
	default:
		return nil
	}
	return &model.AudioSpec{Codec: "wav", SampleRate: int(rate), BitDepth: bits, BitrateKbps: int((byteRate*8 + 500) / 1000)}
}

func oggAudioSpec(data []byte) *model.AudioSpec {
	// Vorbis 和常见 Opus 的首个 Ogg 页只有一个完整的识别包。
	if len(data) < 28 || data[4] != 0 || data[5] != 2 || data[26] != 1 || len(data) < 28+int(data[27]) {
		return nil
	}
	packet := data[28 : 28+int(data[27])]
	switch {
	case len(packet) == 30 && string(packet[:7]) == "\x01vorbis":
		rate := binary.LittleEndian.Uint32(packet[12:16])
		small, large := packet[28]&15, packet[28]>>4
		if binary.LittleEndian.Uint32(packet[7:11]) == 0 && packet[11] > 0 && rate > 0 && rate <= 0x7fffffff &&
			small >= 6 && large >= small && large <= 13 && packet[29]&1 != 0 {
			// Vorbis 头里的标称码率只是编码器提示。
			return &model.AudioSpec{Codec: "vorbis", SampleRate: int(rate)}
		}
	case len(packet) == 19 && string(packet[:8]) == "OpusHead":
		if packet[8] == 1 && (packet[9] == 1 || packet[9] == 2) && packet[18] == 0 {
			// OpusHead 中的输入采样率只供参考。
			return &model.AudioSpec{Codec: "opus"}
		}
	}
	return nil
}

func hasADTSFrames(data []byte) bool {
	var sampleIndex byte
	for i := range 2 {
		if len(data) < 7 || data[0] != 0xff || data[1]&0xf6 != 0xf0 {
			return false
		}
		index := data[2] >> 2 & 15
		headerSize := 9 - 2*int(data[1]&1)
		size := int(data[3]&3)<<11 | int(data[4])<<3 | int(data[5]>>5)
		if index > 12 || i > 0 && index != sampleIndex || size <= headerSize || size > len(data) {
			return false
		}
		sampleIndex = index
		data = data[size:]
	}
	return true
}
