package api

import (
	"bytes"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"strconv"
	"strings"
	"testing"
	"time"

	"melora/internal/model"
)

type playbackRoundTripper func(*http.Request) (*http.Response, error)

func (fn playbackRoundTripper) RoundTrip(r *http.Request) (*http.Response, error) {
	return fn(r)
}

func TestPlaybackStreamIssuedOnlyWhenRequested(t *testing.T) {
	s, _, _, _, _ := playbackV7Setup(t, map[string][]string{"tx": {"flac"}})
	playbackV7Settings(t, s, false, "flac")
	for _, mode := range []string{"", "&stream=0", "&stream=1"} {
		w := playbackV7Request(s, "?quality=flac"+mode)
		assertStatus(t, w, http.StatusOK)
		var info playbackInfoResponse
		if err := json.Unmarshal(w.Body.Bytes(), &info); err != nil {
			t.Fatal(err)
		}
		if !info.Direct || info.URL != playbackV7URL || info.TrackID != playbackV7TrackID {
			t.Fatalf("playback address changed: %+v", info)
		}
		if (info.StreamID != "") != (mode == "&stream=1") {
			t.Fatalf("stream=%q unexpectedly returned %q", mode, info.StreamID)
		}
		if info.StreamID != "" && s.playbackStreams.lookup(info.TrackID, info.StreamID) != info.URL {
			t.Fatal("issued reference is not bound to the resolved track")
		}
	}
}

func TestPlaybackStreamRangesAndSession(t *testing.T) {
	const token = "test-only-strong-playback-stream-token"
	s, _, music := setup(t, token)
	wave := musicWave()
	calls := 0
	s.playbackStreams.client.Transport = playbackRoundTripper(func(r *http.Request) (*http.Response, error) {
		calls++
		if r.URL.String() != playbackV7URL || r.Header.Get("Cookie") != "" ||
			r.Header.Get("Authorization") != "" || r.Header.Get("Origin") != "" {
			t.Fatal("request forwarded browser credentials or changed the resolved address")
		}
		upstream := httptest.NewRecorder()
		upstream.Header().Set("Content-Type", "audio/wav")
		upstream.Header().Set("Set-Cookie", "untrusted=value")
		upstream.Header().Set("X-Upstream-Internal", "private")
		http.ServeContent(upstream, r, "fixture.wav", time.Time{}, bytes.NewReader(wave))
		return upstream.Result(), nil
	})
	ref := s.playbackStreams.issue(model.PlayInfo{TrackID: playbackV7TrackID, URL: playbackV7URL, Direct: true})
	path := "/api/v1/tracks/" + url.PathEscape(playbackV7TrackID) + "/stream?ref=" + ref
	// 带有效引用的请求也沿用现有会话检查。
	assertStatus(t, request(s, http.MethodGet, path, nil, nil), http.StatusUnauthorized)
	login := request(s, http.MethodPost, "/api/v1/auth/session", map[string]string{"token": token}, nil)
	assertStatus(t, login, http.StatusOK)
	cookie := login.Result().Cookies()[0]

	for _, tc := range []struct {
		name, method, byteRange, contentRange string
		status                                int
		body                                  []byte
	}{
		{"whole", http.MethodGet, "", "", 200, wave},
		{"first", http.MethodGet, "bytes=0-1", fmt.Sprintf("bytes 0-1/%d", len(wave)), 206, wave[:2]},
		{"seek", http.MethodGet, "bytes=512-767", fmt.Sprintf("bytes 512-767/%d", len(wave)), 206, wave[512:768]},
		{"remaining", http.MethodGet, "bytes=8192-", fmt.Sprintf("bytes 8192-%d/%d", len(wave)-1, len(wave)), 206, wave[8192:]},
		{"suffix", http.MethodGet, "bytes=-64", fmt.Sprintf("bytes %d-%d/%d", len(wave)-64, len(wave)-1, len(wave)), 206, wave[len(wave)-64:]},
		{"past end", http.MethodGet, fmt.Sprintf("bytes=%d-", len(wave)), fmt.Sprintf("bytes */%d", len(wave)), 416, nil},
		{"head", http.MethodHead, "bytes=0-1", fmt.Sprintf("bytes 0-1/%d", len(wave)), 206, nil},
	} {
		t.Run(tc.name, func(t *testing.T) {
			target := "http://127.0.0.1:3780" + path + "&url=https%3A%2F%2Fexample.invalid"
			r := httptest.NewRequest(tc.method, target, nil)
			r.AddCookie(cookie)
			r.Header.Set("Origin", "http://127.0.0.1:3780")
			if tc.byteRange != "" {
				r.Header.Set("Range", tc.byteRange)
			}
			w := httptest.NewRecorder()
			s.ServeHTTP(w, r)
			assertStatus(t, w, tc.status)
			if !bytes.Equal(tc.body, w.Body.Bytes()) || w.Header().Get("Content-Range") != tc.contentRange {
				t.Fatalf("incorrect range or bytes: %s, len=%d", w.Header().Get("Content-Range"), w.Body.Len())
			}
			if w.Header().Get("Set-Cookie") != "" || w.Header().Get("X-Upstream-Internal") != "" ||
				w.Header().Get("Cache-Control") != "no-store" {
				t.Fatal("response leaked an upstream header or can be cached")
			}
			if tc.status != http.StatusRequestedRangeNotSatisfiable {
				length := len(tc.body)
				if tc.method == http.MethodHead {
					length = 2
				}
				if w.Header().Get("Content-Type") != "audio/wav" || w.Header().Get("Accept-Ranges") != "bytes" ||
					w.Header().Get("Content-Length") != strconv.Itoa(length) {
					t.Fatalf("bad media headers: %v", w.Header())
				}
			}
		})
	}
	assertStatus(t, request(s, http.MethodGet, "/api/v1/tracks/tx:another/stream?ref="+ref, nil, cookie), http.StatusNotFound)
	assertStatus(t, request(s, http.MethodGet, path+"invalid", nil, cookie), http.StatusNotFound)
	assertStatus(t, request(s, http.MethodGet, path+"&ref="+ref, nil, cookie), http.StatusNotFound)
	r := httptest.NewRequest(http.MethodGet, "http://127.0.0.1:3780"+path, nil)
	r.AddCookie(cookie)
	r.Header.Set("Range", "bytes=0-1,3-4")
	w := httptest.NewRecorder()
	s.ServeHTTP(w, r)
	assertStatus(t, w, http.StatusRequestedRangeNotSatisfiable)
	if calls != 7 || len(s.downloads.List()) != 0 {
		t.Fatalf("unexpected upstream calls or download jobs: %d, %v", calls, s.downloads.List())
	}
	files, err := os.ReadDir(music)
	if err != nil || len(files) != 0 {
		t.Fatalf("stream touched the music directory: %v %v", files, err)
	}
}

func TestPlaybackStreamInvalidUpstream(t *testing.T) {
	for _, tc := range []struct {
		name, contentType, contentRange, encoding, body string
		status                                          int
	}{
		{"CDN HTML", "text/html", "", "", "<!DOCTYPE html><p>unavailable</p>", 200},
		{"HTML in binary", "application/octet-stream", "", "", "<html><p>unavailable</p>", 200},
		{"script", "application/javascript", "", "", "alert()", 200},
		{"compressed range", "audio/flac", "bytes 0-3/123", "gzip", "fLaC", 206},
		{"mismatched seek", "audio/flac", "bytes 50-53/123", "", "fLaC", 206},
		{"expired URL", "text/html", "", "", "gone", 403},
	} {
		t.Run(tc.name, func(t *testing.T) {
			s, _, _ := setup(t, "")
			ref := s.playbackStreams.issue(model.PlayInfo{TrackID: playbackV7TrackID, URL: playbackV7URL, Direct: true})
			s.playbackStreams.client.Transport = playbackRoundTripper(func(*http.Request) (*http.Response, error) {
				header := http.Header{"Content-Type": {tc.contentType}}
				if tc.contentRange != "" {
					header.Set("Content-Range", tc.contentRange)
				}
				if tc.encoding != "" {
					header.Set("Content-Encoding", tc.encoding)
				}
				return &http.Response{
					StatusCode: tc.status, Header: header, Body: io.NopCloser(strings.NewReader(tc.body)),
					ContentLength: int64(len(tc.body)),
				}, nil
			})
			target := "http://127.0.0.1:3780/api/v1/tracks/" + playbackV7TrackID + "/stream?ref=" + ref
			req := httptest.NewRequest(http.MethodGet, target, nil)
			req.Header.Set("Range", "bytes=0-")
			w := httptest.NewRecorder()
			s.ServeHTTP(w, req)
			assertStatus(t, w, http.StatusBadGateway)
			if strings.Contains(w.Body.String(), tc.body) {
				t.Fatal("upstream response was forwarded")
			}
		})
	}
}

func TestPlaybackStreamReferencesExpireAndEvictOldest(t *testing.T) {
	streams := newPlaybackStreams()
	defer streams.closeIdle()
	info := model.PlayInfo{TrackID: playbackV7TrackID, URL: playbackV7URL, Direct: true}
	now := time.Now()
	streams.refs["expired"] = playbackStreamRef{trackID: info.TrackID, url: info.URL, expires: now.Add(-time.Second)}
	if got := streams.lookup(info.TrackID, "expired"); got != "" {
		t.Fatal("expired reference was accepted")
	}
	for n := range playbackStreamRefLimit {
		streams.refs[strconv.Itoa(n)] = playbackStreamRef{trackID: info.TrackID, url: info.URL, expires: now.Add(time.Minute + time.Duration(n)*time.Second)}
	}
	issued := streams.issue(info)
	if len(streams.refs) != playbackStreamRefLimit || streams.lookup(info.TrackID, "0") != "" ||
		streams.lookup(info.TrackID, "1") != info.URL || streams.lookup(info.TrackID, issued) != info.URL {
		t.Fatal("reference admission failed at capacity")
	}
}
