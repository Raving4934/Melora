package audiotags

import (
	"bytes"
	"encoding/binary"
	"encoding/json"
	"errors"
	"image"
	"image/jpeg"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"
)

func editedTags(t *testing.T, original []byte, format string, changes Changes) []byte {
	t.Helper()
	var dst bytes.Buffer
	result, err := Edit(t.Context(), bytes.NewReader(original), int64(len(original)), &dst, format, changes)
	if err != nil || result.Size != int64(dst.Len()) {
		t.Fatalf("edit %s: %v, size=%d, written=%d", format, err, result.Size, dst.Len())
	}
	return dst.Bytes()
}

func flacPictureForTest(t *testing.T, data []byte) []byte {
	t.Helper()
	for p := 4; p+4 <= len(data); {
		size := int(data[p+1])<<16 | int(data[p+2])<<8 | int(data[p+3])
		if p+4+size > len(data) {
			t.Fatal("truncated FLAC block")
		}
		if data[p]&127 == 6 {
			return data[p+4 : p+4+size]
		}
		if data[p]&128 != 0 {
			break
		}
		p += 4 + size
	}
	return nil
}

func TestFLACEditPreservesLegacyPictureType(t *testing.T) {
	image := testCover(t)
	src := editedTags(t, testFLAC(), "flac", Changes{Cover: &image})
	picture := flacPictureForTest(t, src)
	if len(picture) < 4 {
		t.Fatal("no embedded picture")
	}
	binary.BigEndian.PutUint32(picture, 0xffffffff)
	title := "编辑标题"
	dst := editedTags(t, src, "flac", Changes{Title: &title})
	if got := flacPictureForTest(t, dst); !bytes.Equal(got, picture) {
		t.Fatal("unselected legacy front image changed")
	}
	var empty []byte
	cleared := editedTags(t, dst, "flac", Changes{Cover: &empty})
	if flacPictureForTest(t, cleared) != nil || !bytes.Equal(flacAudio(t, src), flacAudio(t, cleared)) {
		t.Fatal("clearing legacy picture failed or changed audio frames")
	}
}

func TestEditMP3ClearsOnlySelectedLegacyFields(t *testing.T) {
	audio := testMP3()
	old := make([]byte, 128)
	copy(old, "TAG")
	copy(old[3:33], "Old title")
	copy(old[33:63], "Keep artist")
	copy(old[63:93], "Keep album")
	copy(old[93:97], "1998")
	copy(old[97:127], "Keep comment")
	old[127] = 20
	src := append(bytes.Clone(audio), old...)
	blank := ""
	year := 0
	dst := editedTags(t, src, "mp3", Changes{Title: &blank, Year: &year})
	after := mp3Audio(t, dst)
	legacy := after[len(after)-128:]
	if !bytes.Equal(audio, after[:len(after)-128]) {
		t.Fatal("encoded audio changed")
	}
	expected := bytes.Clone(old)
	clear(expected[3:33])
	clear(expected[93:97])
	if !bytes.Equal(legacy, expected) {
		t.Fatal("old title/year retained or other ID3v1 fields changed")
	}
}

func TestEditM4ALyricsClearsRichFreeformTag(t *testing.T) {
	freeform := func(name, raw string) []byte {
		data := mp4Atom("mean", append(make([]byte, 4), "com.apple.iTunes"...))
		data = append(data, mp4Atom("name", append(make([]byte, 4), name...))...)
		data = append(data, mp4Atom("data", append(make([]byte, 8), raw...))...)
		return mp4Atom("----", data)
	}
	unknown := freeform("REPLAYGAIN_TRACK_GAIN", "-5 dB")
	old := append(mp4Tag("\xa9lyr", []byte("old lyrics"), 1), freeform("LYRICS_TTML", "old rich")...)
	old = append(old, unknown...)
	newLyrics := "[00:01.000]新歌词"
	data, err := mp4ILST(old, tagUpdate{Changes: Changes{Lyrics: &newLyrics}, manual: true})
	if err != nil || !bytes.Contains(data, []byte(newLyrics)) || bytes.Contains(data, []byte("old lyrics")) ||
		bytes.Contains(data, []byte("old rich")) || !bytes.Contains(data, unknown) {
		t.Fatal("changed the wrong M4A freeform tags", err)
	}
}

func TestEditRejectsInvalidFieldsBeforeOutput(t *testing.T) {
	outOfRange := 999
	huge := strings.Repeat("x", MaxLyricsBytes+1)
	invalidCover := []byte("not an image")
	src := testMP3()
	for _, changes := range []Changes{{Year: &outOfRange}, {Lyrics: &huge}, {Cover: &invalidCover}} {
		var dst bytes.Buffer
		if _, err := Edit(t.Context(), bytes.NewReader(src), int64(len(src)), &dst, "mp3", changes); !errors.Is(err, ErrInvalid) || dst.Len() != 0 {
			t.Fatal("invalid edit accepted or wrote partial output", err)
		}
	}
	title := "A title"
	var dst bytes.Buffer
	if _, err := Edit(t.Context(), bytes.NewReader(src), 4, &dst, "mp3", Changes{Title: &title}); err == nil || dst.Len() != 0 {
		t.Fatal("truncated logical input accepted")
	}
	if copy := editedTags(t, src, "mp3", Changes{}); !bytes.Equal(copy, src) {
		t.Fatal("empty edit changed the source content")
	}
}

func TestEditGeneratedAudioPreservesSamplesAndUnselectedTags(t *testing.T) {
	for _, tool := range []string{"ffmpeg", "ffprobe"} {
		if _, err := exec.LookPath(tool); err != nil {
			t.Skip(tool + " not installed")
		}
	}
	const oldLyric = "[00:00.00]Original lyrics"
	for _, tc := range []struct {
		name, format, codec string
		extra               []string
		encodedAudio        func(*testing.T, []byte) []byte
	}{
		{"mp3", "mp3", "libmp3lame", []string{"-write_xing", "0", "-id3v2_version", "3"}, mp3Audio},
		{"flac", "flac", "flac", nil, flacAudio},
		{"aac-faststart", "m4a", "aac", []string{"-movflags", "+faststart"}, mdatBytes},
		{"alac", "m4a", "alac", nil, mdatBytes},
	} {
		t.Run(tc.name, func(t *testing.T) {
			dir := t.TempDir()
			originalPath := filepath.Join(dir, "original."+tc.format)
			args := []string{"-v", "error", "-f", "lavfi", "-i", "sine=frequency=210:sample_rate=44100:duration=0.16", "-c:a", tc.codec}
			for _, field := range []string{"title=Original title", "artist=Original artist", "album=Original album", "date=1998", "composer=Keep composer", "comment=Keep comment", "lyrics=" + oldLyric, "LYRICS_TTML=Old TTML value"} {
				args = append(args, "-metadata", field)
			}
			args = append(append(args, tc.extra...), originalPath)
			if output, err := exec.CommandContext(t.Context(), "ffmpeg", args...).CombinedOutput(); err != nil {
				t.Fatalf("generate audio: %v %s", err, output)
			}
			src, err := os.ReadFile(originalPath)
			if err != nil {
				t.Fatal(err)
			}
			dirAudio := tc.encodedAudio(t, src)
			write := func(name string, data []byte) string {
				t.Helper()
				if !bytes.Equal(dirAudio, tc.encodedAudio(t, data)) {
					t.Fatal("compressed audio packets changed")
				}
				path := filepath.Join(dir, name+"."+tc.format)
				if err := os.WriteFile(path, data, 0600); err != nil {
					t.Fatal(err)
				}
				return path
			}
			probe := func(path string) (map[string]string, string) {
				t.Helper()
				var result struct {
					Format struct {
						Tags map[string]string
					}
					Streams []struct {
						CodecName   string `json:"codec_name"`
						Disposition struct {
							Attached int `json:"attached_pic"`
						}
					}
				}
				out, err := exec.CommandContext(t.Context(), "ffprobe", "-v", "error", "-show_entries", "format_tags:stream=codec_name:stream_disposition=attached_pic", "-of", "json", path).Output()
				if err != nil || json.Unmarshal(out, &result) != nil {
					t.Fatalf("probe %s: %v %s", path, err, out)
				}
				tags := make(map[string]string, len(result.Format.Tags))
				for key, value := range result.Format.Tags {
					tags[strings.ToLower(key)] = value
				}
				var cover string
				for _, stream := range result.Streams {
					if stream.Disposition.Attached == 1 {
						cover = stream.CodecName
					}
				}
				return tags, cover
			}
			cover := testCover(t)
			seed := editedTags(t, src, tc.format, Changes{Cover: &cover})
			if tc.format == "flac" {
				binary.BigEndian.PutUint32(flacPictureForTest(t, seed), 0xffffffff)
			}
			title := "只改标题 🪷"
			partial := editedTags(t, seed, tc.format, Changes{Title: &title})
			tags, picture := probe(write("partial", partial))
			if tags["title"] != title || tags["artist"] != "Original artist" || tags["album"] != "Original album" ||
				tags["date"] != "1998" || tags["composer"] != "Keep composer" || tags["comment"] != "Keep comment" ||
				!hasLyricValue(tags, oldLyric) || picture != "png" {
				t.Fatalf("title-only update lost other tags: %v, cover %q", tags, picture)
			}
			if tc.format != "m4a" && tags["lyrics_ttml"] != "Old TTML value" {
				t.Fatal("unselected rich lyrics changed")
			}
			artist, album, lyric, year := "新歌手", "新专辑", "[00:00.00]新歌词", 2026
			var jpg bytes.Buffer
			if err := jpeg.Encode(&jpg, image.NewRGBA(image.Rect(0, 0, 2, 2)), nil); err != nil {
				t.Fatal(err)
			}
			newCover := jpg.Bytes()
			set := editedTags(t, partial, tc.format, Changes{Artist: &artist, Album: &album, Year: &year, Lyrics: &lyric, Cover: &newCover})
			updatedPath := write("updated", set)
			tags, picture = probe(updatedPath)
			if tags["title"] != title || tags["artist"] != artist || tags["album"] != album || tags["date"] != "2026" ||
				!hasLyricValue(tags, lyric) || tags["lyrics_ttml"] != "" || picture != "mjpeg" || tags["comment"] != "Keep comment" {
				t.Fatalf("incorrect updated tags: %v, cover %q", tags, picture)
			}
			blank, zero := "", 0
			var empty []byte
			cleared := editedTags(t, set, tc.format, Changes{Title: &blank, Artist: &blank, Album: &blank, Year: &zero, Lyrics: &blank, Cover: &empty})
			clearedPath := write("cleared", cleared)
			tags, picture = probe(clearedPath)
			for _, key := range []string{"title", "artist", "album", "date", "lyrics_ttml"} {
				if tags[key] != "" {
					t.Fatalf("cleared %s still present: %v", key, tags)
				}
			}
			if hasLyricValue(tags, lyric) || picture != "" || tags["composer"] != "Keep composer" || tags["comment"] != "Keep comment" {
				t.Fatalf("incorrect cleared tags: %v, cover %q", tags, picture)
			}
			pcm := func(path string) []byte {
				t.Helper()
				b, err := exec.CommandContext(t.Context(), "ffmpeg", "-v", "error", "-i", path, "-map", "0:a:0", "-f", "s16le", "-").Output()
				if err != nil || len(b) == 0 {
					t.Fatalf("decode %s: %v", path, err)
				}
				return b
			}
			samples := pcm(originalPath)
			if !bytes.Equal(samples, pcm(updatedPath)) || !bytes.Equal(samples, pcm(clearedPath)) {
				t.Fatal("decoded PCM samples changed")
			}
		})
	}
}

func hasLyricValue(tags map[string]string, value string) bool {
	for k, v := range tags {
		if strings.HasPrefix(k, "lyrics") && v == value {
			return true
		}
	}
	return false
}
