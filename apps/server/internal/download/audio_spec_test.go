package download

import (
	"bytes"
	"encoding/binary"
	"encoding/json"
	"testing"

	"melora/internal/model"
)

func requireAudioSpec(t *testing.T, data []byte, want model.AudioSpec) {
	t.Helper()
	if got := ProbeAudioSpec(data); got == nil || *got != want {
		t.Fatalf("audio spec: %+v, want %+v", got, want)
	}
}

func TestProbeAudioSpecFLAC(t *testing.T) {
	stream := v9MIMEFixture(t, ".flac")
	requireAudioSpec(t, stream[:42], model.AudioSpec{Codec: "flac", SampleRate: 44100, BitDepth: 16})

	// 新的字段值与文件名、请求等级及音源返回值无关。
	binary.BigEndian.PutUint64(stream[18:26], 96000<<44|1<<41|23<<36)
	highRes := model.AudioSpec{Codec: "flac", SampleRate: 96000, BitDepth: 24}
	requireAudioSpec(t, id3Fixture(stream, 20, true), highRes)
	if got := ProbeAudioSpec(id3Fixture(stream, AudioSpecPrefixBytes, false)); got != nil {
		t.Fatalf("read beyond audio probe limit: %+v", got)
	}
	wrongFooter := id3Fixture(stream, 20, true)
	wrongFooter[30] = 'x'
	wrongStreamInfo := bytes.Clone(stream)
	wrongStreamInfo[4] |= 1
	for _, malformed := range [][]byte{stream[:41], wrongFooter, wrongStreamInfo, []byte("fLaC")} {
		if got := ProbeAudioSpec(malformed); got != nil {
			t.Fatalf("accepted malformed FLAC: %+v", got)
		}
	}
}

func TestProbeAudioSpecMP3WithoutAverage(t *testing.T) {
	stream := v9MIMEFixture(t, ".mp3")
	mp3 := model.AudioSpec{Codec: "mp3", SampleRate: 44100}
	requireAudioSpec(t, stream, mp3)
	requireAudioSpec(t, id3Fixture(stream, 60, true), mp3)
	first, _ := parseMP3Frame(stream)
	if got := ProbeAudioSpec(stream[:first.size+4]); got != nil {
		t.Fatalf("accepted a lone full MP3 frame: %+v", got)
	}
	// 变更第二帧码率而保留采样率，仍可识别正确的流，但首帧不代表平均码率。
	stream[first.size+2] = (stream[first.size+2] & 15) | 5<<4
	requireAudioSpec(t, stream, mp3)
	stream[first.size+2] |= 1 << 2
	if got := ProbeAudioSpec(stream); got != nil {
		t.Fatalf("matched MP3 frames with conflicting sample rates: %+v", got)
	}
}

func TestProbeAudioSpecMP3Average(t *testing.T) {
	for _, tc := range []struct {
		tag  string
		rate uint32
	}{{"Info", 128}, {"Xing", 192}, {"VBRI", 256}} {
		t.Run(tc.tag, func(t *testing.T) {
			audio := v9MIMEFixture(t, ".mp3")
			first, _ := parseMP3Frame(audio)
			metadata := make([]byte, first.size)
			copy(metadata[:4], audio[:4])
			const frames = 100
			size := uint32(frames*144*1000) * tc.rate / 44100
			if tc.tag == "VBRI" {
				copy(metadata[36:], "VBRI")
				binary.BigEndian.PutUint16(metadata[40:42], 1)
				binary.BigEndian.PutUint32(metadata[46:50], size)
				binary.BigEndian.PutUint32(metadata[50:54], frames)
			} else {
				if tc.tag == "Info" {
					size += uint32(first.size)
				}
				copy(metadata[21:], tc.tag)
				binary.BigEndian.PutUint32(metadata[25:29], 3)
				binary.BigEndian.PutUint32(metadata[29:33], frames)
				binary.BigEndian.PutUint32(metadata[33:37], size)
			}
			stream := append(metadata, audio...)
			requireAudioSpec(t, stream, model.AudioSpec{Codec: "mp3", SampleRate: 44100, BitrateKbps: int(tc.rate)})
			if tc.tag == "Xing" {
				// 帧计数缺失或无效时，继续识别编码，但不猜码率。
				binary.BigEndian.PutUint32(stream[29:33], 0)
				requireAudioSpec(t, stream, model.AudioSpec{Codec: "mp3", SampleRate: 44100})
			}
		})
	}
}

func appendWaveChunk(data []byte, name string, payload []byte) []byte {
	data = append(data, name...)
	data = binary.LittleEndian.AppendUint32(data, uint32(len(payload)))
	data = append(data, payload...)
	if len(payload)&1 != 0 {
		data = append(data, 0)
	}
	return data
}

func TestProbeAudioSpecWAV(t *testing.T) {
	makeWave := func(bitDepth uint16, extensible bool) []byte {
		const sampleRate = 48000
		var containerBits = bitDepth
		var tag, size uint16 = 1, 16
		if extensible {
			tag, size, containerBits = 0xfffe, 40, 32
		}
		data := appendWaveChunk([]byte("RIFF\x00\x00\x00\x00WAVE"), "JUNK", []byte{1, 2, 3})
		format := make([]byte, size)
		binary.LittleEndian.PutUint16(format[:2], tag)
		binary.LittleEndian.PutUint16(format[2:4], 2)
		binary.LittleEndian.PutUint32(format[4:8], sampleRate)
		align := 2 * (containerBits / 8)
		binary.LittleEndian.PutUint32(format[8:12], sampleRate*uint32(align))
		binary.LittleEndian.PutUint16(format[12:14], align)
		binary.LittleEndian.PutUint16(format[14:16], containerBits)
		if extensible {
			binary.LittleEndian.PutUint16(format[16:18], 22)
			binary.LittleEndian.PutUint16(format[18:20], bitDepth)
			copy(format[24:], "\x01\x00\x00\x00\x00\x00\x10\x00\x80\x00\x00\xaa\x00\x38\x9b\x71")
		}
		data = appendWaveChunk(data, "fmt ", format)
		data = appendWaveChunk(data, "data", make([]byte, align*2))
		binary.LittleEndian.PutUint32(data[4:8], uint32(len(data)-8))
		return data
	}
	requireAudioSpec(t, makeWave(16, false), model.AudioSpec{Codec: "wav", SampleRate: 48000, BitDepth: 16, BitrateKbps: 1536})
	ext := makeWave(24, true)
	requireAudioSpec(t, ext, model.AudioSpec{Codec: "wav", SampleRate: 48000, BitDepth: 24, BitrateKbps: 3072})
	const formatOffset = 32
	nonPCM := bytes.Clone(ext)
	nonPCM[formatOffset+24] = 3 // IEEE float 子类型。
	wrongAlign := bytes.Clone(ext)
	wrongAlign[formatOffset+12] = 3
	for _, incomplete := range [][]byte{ext[:formatOffset+12], nonPCM, wrongAlign} {
		if got := ProbeAudioSpec(incomplete); got != nil {
			t.Fatalf("accepted invalid or unsupported WAVE headers: %+v", got)
		}
	}
}

func TestProbeAudioSpecCompressedMetadata(t *testing.T) {
	oggPage := func(packet []byte) []byte {
		page := []byte("OggS")
		page = append(page, make([]byte, 24)...)
		page[5], page[26], page[27] = 2, 1, byte(len(packet))
		return append(page, packet...)
	}

	vorbis := make([]byte, 30)
	copy(vorbis, "\x01vorbis")
	vorbis[11], vorbis[28], vorbis[29] = 2, 0xb8, 1
	binary.LittleEndian.PutUint32(vorbis[12:16], 44100)
	binary.LittleEndian.PutUint32(vorbis[20:24], 192000) // 编码器提示，不是实际平均码率。
	requireAudioSpec(t, oggPage(vorbis), model.AudioSpec{Codec: "vorbis", SampleRate: 44100})
	opus := make([]byte, 19)
	copy(opus, "OpusHead")
	opus[8], opus[9] = 1, 2
	binary.LittleEndian.PutUint32(opus[12:16], 32000) // 录入时的采样率，不是实际解码的采样率。
	requireAudioSpec(t, oggPage(opus), model.AudioSpec{Codec: "opus"})

	adts := make([]byte, 20)
	copy(adts, []byte{0xff, 0xf1, 0x50, 0x80, 0x02, 0x9f, 0xfc})
	requireAudioSpec(t, bytes.Repeat(adts, 2), model.AudioSpec{Codec: "aac"})
	for _, malformed := range [][]byte{adts, oggPage([]byte("OpusHead")), []byte("OggS"), nil} {
		if got := ProbeAudioSpec(malformed); got != nil {
			t.Fatalf("accepted incomplete compressed audio: %+v", got)
		}
	}
}

func TestAudioSpecOmitsUnknownFields(t *testing.T) {
	value, err := json.Marshal(&model.AudioSpec{Codec: "mp3", SampleRate: 44100})
	if err != nil || string(value) != `{"codec":"mp3","sampleRate":44100}` {
		t.Fatalf("unexpected audio spec payload: %s, %v", value, err)
	}
}
