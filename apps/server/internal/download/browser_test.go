package download

import (
	"bytes"
	"context"
	"encoding/binary"
	"errors"
	"fmt"
	"io"
	"net/http"
	"strings"
	"testing"

	"melora/internal/model"
	"melora/internal/netguard"
)

const browserFixtureURL = "https://media.example.com/audio?token=FIXTURE_ONLY"

type browserTestBody struct {
	io.Reader
	read, closed int
}

func (b *browserTestBody) Read(p []byte) (int, error) {
	n, err := b.Reader.Read(p)
	b.read += n
	return n, err
}

func (b *browserTestBody) Close() error {
	b.closed++
	return nil
}

func browserTestInfo(track model.Track) model.PlayInfo {
	return model.PlayInfo{TrackID: track.ID, URL: browserFixtureURL, MIMEType: "audio/ogg", Direct: true}
}

func TestOpenBrowserAudioPreservesBytes(t *testing.T) {
	tests := []struct {
		name, declared, actual, nameFormat, fileName string
		data                                         []byte
		unknown, partial                             bool
	}{
		{
			name: "mislabeled FLAC", declared: "audio/mpeg", actual: "audio/flac",
			nameFormat: "artist-title", fileName: "_NUL - 测试_歌曲.flac", data: v9MIMEFixture(t, ".flac"),
		},
		{
			name: "MP3 with large ID3 and no length", actual: "audio/mpeg",
			fileName: "测试_歌曲 - _NUL.mp3", data: id3Fixture(v9MIMEFixture(t, ".mp3"), 96<<10, true),
			unknown: true,
		},
		{
			name: "complete 206", declared: "application/octet-stream", actual: "audio/mpeg",
			nameFormat: "title", fileName: "测试_歌曲.mp3", data: v9MIMEFixture(t, ".mp3"), partial: true,
		},
	}
	for _, tc := range tests {
		t.Run(tc.name, func(t *testing.T) {
			track := testTrack("test_id")
			track.Title, track.Artist = " 测试/歌曲  ", "NUL"
			body := &browserTestBody{Reader: bytes.NewReader(tc.data)}
			calls := 0
			client, _ := netguard.NewDownloadClient(publicLookup, roundTripFunc(func(r *http.Request) (*http.Response, error) {
				calls++
				if r.Method != http.MethodGet || r.Header.Get("Accept-Encoding") != "identity" ||
					r.Header.Get("Range") != "" || r.Header.Get("Authorization") != "" || r.Header.Get("Cookie") != "" {
					t.Error("unexpected upstream method or headers")
				}
				resp := response(r, http.StatusOK, tc.data)
				resp.Body = body
				resp.Header.Del("Content-Type")
				if tc.declared != "" {
					resp.Header.Set("Content-Type", tc.declared)
				}
				if tc.unknown {
					resp.ContentLength = -1
				}
				if tc.partial {
					resp.StatusCode = http.StatusPartialContent
					resp.Header.Set("Content-Range", fmt.Sprintf("bytes 0-%d/%d", len(tc.data)-1, len(tc.data)))
				}
				return resp, nil
			}))
			idleClosed := 0
			a, err := openBrowserAudio(t.Context(), track, browserTestInfo(track), tc.nameFormat, client, func() { idleClosed++ }, defaultMaxBytes)
			if err != nil {
				t.Fatal(err)
			}
			defer a.Body.Close()
			if body.read == 0 || body.read >= len(tc.data) || body.closed != 0 {
				t.Fatalf("open consumed the upstream rather than reading only a prefix: bytes=%d closes=%d", body.read, body.closed)
			}
			wantSize := int64(len(tc.data))
			if tc.unknown {
				wantSize = -1
			}
			if a.Size != wantSize || a.Name != tc.fileName || a.ContentType != tc.actual {
				t.Fatalf("unexpected metadata: %+v", a)
			}
			out, err := io.ReadAll(a.Body)
			if err != nil || !bytes.Equal(out, tc.data) {
				t.Fatalf("streamed bytes differ: got %d of %d bytes, err=%v", len(out), len(tc.data), err)
			}
			if err := a.Body.Close(); err != nil || body.closed != 1 || idleClosed != 1 || calls != 1 {
				t.Fatalf("request or transport cleanup: calls=%d closes=%d idle=%d err=%v", calls, body.closed, idleClosed, err)
			}
		})
	}
}

func makeBrowserOggHeaders() []byte {
	packet := make([]byte, 30)
	copy(packet, "\x01vorbis")
	packet[11], packet[28], packet[29] = 2, 0xb8, 1
	binary.LittleEndian.PutUint32(packet[12:16], 44100)
	page := make([]byte, 28)
	copy(page, "OggS")
	page[5], page[26], page[27] = 2, 1, byte(len(packet))
	return append(page, packet...)
}

func makeBrowserWAV() []byte {
	format := make([]byte, 16)
	binary.LittleEndian.PutUint16(format[:2], 1)
	binary.LittleEndian.PutUint16(format[2:4], 1)
	binary.LittleEndian.PutUint32(format[4:8], 44100)
	binary.LittleEndian.PutUint32(format[8:12], 88200)
	binary.LittleEndian.PutUint16(format[12:14], 2)
	binary.LittleEndian.PutUint16(format[14:16], 16)
	file := appendWaveChunk([]byte("RIFF\x00\x00\x00\x00WAVE"), "JUNK", []byte{1, 2, 3})
	file = appendWaveChunk(file, "fmt ", format)
	file = appendWaveChunk(file, "data", make([]byte, 128))
	binary.LittleEndian.PutUint32(file[4:8], uint32(len(file)-8))
	return file
}

func browserTestBox(w *bytes.Buffer, kind string, payload []byte) {
	header := binary.BigEndian.AppendUint32(nil, uint32(8+len(payload)))
	w.Write(header)
	w.WriteString(kind)
	w.Write(payload)
}

func makeBrowserMP4(handlers ...string) []byte {
	var tracks, file bytes.Buffer
	for _, handler := range handlers {
		var media, track bytes.Buffer
		fullBox := make([]byte, 24)
		copy(fullBox[8:12], handler)
		browserTestBox(&media, "hdlr", fullBox)
		browserTestBox(&track, "mdia", media.Bytes())
		browserTestBox(&tracks, "trak", track.Bytes())
	}
	browserTestBox(&file, "ftyp", []byte("M4A \x00\x00\x00\x00M4A "))
	browserTestBox(&file, "moov", tracks.Bytes())
	browserTestBox(&file, "mdat", make([]byte, 128))
	return file.Bytes()
}

func TestOpenBrowserAudioHonorsActualContainer(t *testing.T) {
	adts := make([]byte, 20)
	copy(adts, []byte{0xff, 0xf1, 0x50, 0x80, 0x02, 0x9f, 0xfc})
	for _, tc := range []struct {
		name, declared, extension string
		data                      []byte
	}{
		{"demo Vorbis", "audio/ogg", ".ogg", makeBrowserOggHeaders()},
		{"PCM with odd chunks", "audio/wav", ".wav", makeBrowserWAV()},
		{"audio-only MP4", "audio/mp4", ".m4a", makeBrowserMP4("soun")},
		{"ADTS AAC", "audio/aac", ".aac", bytes.Repeat(adts, 2)},
		{"Theora", "application/ogg", "", []byte("OggS\x00\x02\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x01\x07\x80theora")},
		{"MP4 with a video track", "audio/mp4", "", makeBrowserMP4("soun", "vide")},
		{"MP4 without a track", "audio/mp4", "", makeBrowserMP4()},
		{"wrong container declaration", "audio/mp4", "", makeBrowserWAV()},
		{"bare MP3 sync word", "audio/mpeg", "", audio(4096)},
		{"metadata beyond probe limit", "audio/mpeg", "", id3Fixture(nil, browserAudioPrefixBytes, false)},
		{"HTML disguised as audio", "application/octet-stream", "", []byte("<!doctype html><html>invalid content</html>")},
	} {
		t.Run(tc.name, func(t *testing.T) {
			body := &browserTestBody{Reader: bytes.NewReader(tc.data)}
			client, closeIdle := netguard.NewDownloadClient(publicLookup, roundTripFunc(func(r *http.Request) (*http.Response, error) {
				resp := response(r, http.StatusOK, tc.data)
				resp.Body = body
				resp.Header.Set("Content-Type", tc.declared)
				return resp, nil
			}))
			track := testTrack("test_id")
			a, err := openBrowserAudio(t.Context(), track, browserTestInfo(track), "title", client, closeIdle, defaultMaxBytes)
			if tc.extension == "" {
				if err == nil || a.Body != nil || body.closed != 1 || body.read > browserAudioPrefixBytes {
					t.Fatalf("invalid audio was served or left open: audio=%+v err=%v read=%d closes=%d", a, err, body.read, body.closed)
				}
				return
			}
			if err != nil {
				t.Fatal(err)
			}
			defer a.Body.Close()
			out, err := io.ReadAll(a.Body)
			if err != nil || !bytes.Equal(out, tc.data) || a.Name != "测试歌曲"+tc.extension || a.ContentType != tc.declared {
				t.Fatalf("unexpected stream: audio=%+v bytes=%d err=%v", a, len(out), err)
			}
		})
	}
}

func TestOpenBrowserAudioRejectsInvalidUpstreamHeaders(t *testing.T) {
	data := v9MIMEFixture(t, ".mp3")
	for _, tc := range []struct {
		name   string
		change func(*http.Response)
		want   error
	}{
		{"rate limited", func(r *http.Response) { r.StatusCode = http.StatusTooManyRequests }, ErrBrowserRateLimited},
		{"not found", func(r *http.Response) { r.StatusCode = http.StatusNotFound }, errSource},
		{"oversized", func(r *http.Response) { r.ContentLength = defaultMaxBytes + 1 }, ErrBrowserAudioSize},
		{"empty", func(r *http.Response) { r.ContentLength = 0 }, ErrBrowserAudioSize},
		{"contradictory length", func(r *http.Response) { r.Header.Set("Content-Length", "12000") }, ErrBrowserAudioSize},
		{"binary encoding", func(r *http.Response) { r.Header.Set("Content-Encoding", "gzip") }, errMedia},
		{"duplicate MIME", func(r *http.Response) { r.Header.Add("Content-Type", "audio/flac") }, errMedia},
		{"JSON MIME", func(r *http.Response) { r.Header.Set("Content-Type", "application/json") }, errMedia},
		{"bounded 206", func(r *http.Response) {
			r.StatusCode = http.StatusPartialContent
			r.Header.Set("Content-Range", "bytes 0-991/9920")
		}, errRangeStatus},
	} {
		t.Run(tc.name, func(t *testing.T) {
			body := &browserTestBody{Reader: bytes.NewReader(data)}
			calls := 0
			client, closeIdle := netguard.NewDownloadClient(publicLookup, roundTripFunc(func(r *http.Request) (*http.Response, error) {
				calls++
				resp := response(r, http.StatusOK, data)
				resp.Body = body
				tc.change(resp)
				return resp, nil
			}))
			track := testTrack("test_id")
			got, err := openBrowserAudio(t.Context(), track, browserTestInfo(track), "", client, closeIdle, defaultMaxBytes)
			if !errors.Is(err, tc.want) || got.Body != nil || calls != 1 || body.read != 0 || body.closed != 1 {
				t.Fatalf("unexpected result: audio=%+v err=%v calls=%d read=%d closes=%d", got, err, calls, body.read, body.closed)
			}
		})
	}
}

type browserTestReaderError struct{ err error }

func (r browserTestReaderError) Read([]byte) (int, error) { return 0, r.err }

func TestOpenBrowserAudioTerminatesInvalidStreams(t *testing.T) {
	data := v9MIMEFixture(t, ".mp3")
	length := int64(len(data))
	for _, tc := range []struct {
		name    string
		input   io.Reader
		size    int64
		maximum int64
		written int64
		want    error
	}{
		{"unknown and exactly at limit", bytes.NewReader(data), -1, length, length, nil},
		{"unknown overflow", bytes.NewReader(data), -1, length - 1, length - 1, ErrBrowserAudioSize},
		{"declared short body", bytes.NewReader(data), length + 1, defaultMaxBytes, length, ErrBrowserAudioSize},
		{"declared overlong body", bytes.NewReader(data), length - 1, defaultMaxBytes, length - 1, ErrBrowserAudioSize},
		{"upstream read failure", io.MultiReader(bytes.NewReader(data), browserTestReaderError{errors.New(browserFixtureURL)}), -1, defaultMaxBytes, length, errNetwork},
	} {
		t.Run(tc.name, func(t *testing.T) {
			body := &browserTestBody{Reader: tc.input}
			client, closeIdle := netguard.NewDownloadClient(publicLookup, roundTripFunc(func(r *http.Request) (*http.Response, error) {
				resp := response(r, http.StatusOK, data)
				resp.ContentLength = tc.size
				resp.Body = body
				return resp, nil
			}))
			track := testTrack("test_id")
			a, err := openBrowserAudio(t.Context(), track, browserTestInfo(track), "", client, closeIdle, tc.maximum)
			if err != nil {
				t.Fatal(err)
			}
			defer a.Body.Close()
			n, err := io.Copy(io.Discard, a.Body)
			if n != tc.written || !errors.Is(err, tc.want) || body.closed != 1 {
				t.Fatalf("stream termination: copied=%d want=%d err=%v want=%v closes=%d", n, tc.written, err, tc.want, body.closed)
			}
		})
	}
}

func TestOpenBrowserAudioGuardsRequestsAndCancels(t *testing.T) {
	data := v9MIMEFixture(t, ".mp3")
	track := testTrack("test_id")
	body := &browserTestBody{Reader: bytes.NewReader(data)}
	calls := 0
	client, closeIdle := netguard.NewDownloadClient(publicLookup, roundTripFunc(func(r *http.Request) (*http.Response, error) {
		calls++
		resp := response(r, http.StatusOK, data)
		resp.Body = body
		return resp, nil
	}))
	private := browserTestInfo(track)
	private.URL = "http://127.0.0.1/audio?token=FIXTURE_ONLY"
	if _, err := openBrowserAudio(t.Context(), track, private, "", client, closeIdle, defaultMaxBytes); !errors.Is(err, errUnsafeURL) {
		t.Fatalf("private URL was not rejected safely: %v", err)
	}
	info := browserTestInfo(track)
	info.TrackID = "other-test-id"
	if _, err := openBrowserAudio(t.Context(), track, info, "", client, closeIdle, defaultMaxBytes); !errors.Is(err, errResolve) || calls != 0 {
		t.Fatalf("mismatched track reached upstream: calls=%d err=%v", calls, err)
	}
	ctx, cancel := context.WithCancel(t.Context())
	defer cancel()
	a, err := openBrowserAudio(ctx, track, browserTestInfo(track), "", client, closeIdle, defaultMaxBytes)
	if err != nil {
		t.Fatal(err)
	}
	defer a.Body.Close()
	cancel()
	n, err := io.Copy(io.Discard, a.Body)
	if n != 0 || !errors.Is(err, context.Canceled) || calls != 1 || body.closed != 1 {
		t.Fatalf("canceled stream continued: copied=%d calls=%d closes=%d err=%v", n, calls, body.closed, err)
	}

	faultyClient, closeFaulty := netguard.NewDownloadClient(publicLookup, roundTripFunc(func(*http.Request) (*http.Response, error) {
		return nil, errors.New(browserFixtureURL)
	}))
	if _, err := openBrowserAudio(t.Context(), track, browserTestInfo(track), "", faultyClient, closeFaulty, defaultMaxBytes); !errors.Is(err, errNetwork) || strings.Contains(err.Error(), "FIXTURE_ONLY") {
		t.Fatalf("unsafe network error: %v", err)
	}
}
