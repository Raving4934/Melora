package netguard

import (
	"bytes"
	"encoding/base64"
	"errors"
	"net/http"
	"testing"
)

func TestBrokerGetImageAcceptsRecognizedCovers(t *testing.T) {
	webp, err := base64.StdEncoding.DecodeString("UklGRjwAAABXRUJQVlA4IDAAAADQAQCdASoQABAAAgA0JaACdLoB+AADsAD+72SX/u837eb9vN/w0f/PTNeYP6aAAAA=")
	if err != nil {
		t.Fatal(err)
	}
	jpeg := []byte("\xff\xd8\xff\xe0")
	png := []byte("\x89PNG\r\n\x1a\n")
	for _, tc := range []struct {
		name, declared, want string
		body                 []byte
	}{
		{"jpeg-alias", "image/jpg", "image/jpeg", jpeg},
		{"binary-jpeg", "application/octet-stream", "image/jpeg", jpeg},
		{"png-with-parameters", "IMAGE/PNG; charset=binary", "image/png", png},
		{"webp", "image/webp", "image/webp", webp},
		{"image-label-html-body", "image/jpeg", "", []byte("<html>cover unavailable</html>")},
		{"image-label-audio-body", "image/webp", "", []byte("RIFF\x08\x00\x00\x00WAVEfmt ")},
		{"html-label-image-body", "text/html", "", jpeg},
		{"different-raster-image-label", "image/jpeg", "image/png", png},
		{"other-binary", "application/octet-stream", "", []byte("fLaC")},
	} {
		t.Run(tc.name, func(t *testing.T) {
			broker := v10Broker(t, Options{AllowedRedirectHostSuffixes: []string{"example.com"}}, publicLookup, roundTripFunc(func(r *http.Request) (*http.Response, error) {
				if r.Method != http.MethodGet || r.Header.Get("Accept") != "image/jpeg,image/png,image/webp" {
					t.Fatalf("unexpected cover request: %s %s", r.Method, r.Header.Get("Accept"))
				}
				resp := response(r, http.StatusOK, tc.body)
				resp.Header.Set("Content-Type", tc.declared)
				return resp, nil
			}))
			data, kind, err := broker.GetImage(t.Context(), "https://cover.example.com/music-cover")
			if tc.want == "" {
				if !errors.Is(err, ErrMedia) || len(data) != 0 {
					t.Fatalf("unexpected response: %d bytes %q %v", len(data), kind, err)
				}
				return
			}
			if err != nil || kind != tc.want || !bytes.Equal(data, tc.body) {
				t.Fatalf("cover download failed: %d bytes %q %v", len(data), kind, err)
			}
		})
	}
}

func TestBrokerGetImageBoundsWireAndDecodedBytes(t *testing.T) {
	const target = "https://cover.example.com/large.png"
	for _, tc := range []struct {
		name      string
		size      int
		compress  bool
		chunked   bool
		wantError error
	}{
		{"at-cover-limit", MaxImageResponseBytes, false, false, nil},
		{"length-exceeds-cover-limit", MaxImageResponseBytes + 1, false, false, ErrLimit},
		{"chunked-exceeds-cover-limit", MaxImageResponseBytes + 1, false, true, ErrLimit},
		{"decoded-at-cover-limit", MaxImageResponseBytes, true, false, nil},
		{"decoded-exceeds-cover-limit", MaxImageResponseBytes + 1, true, false, ErrLimit},
	} {
		t.Run(tc.name, func(t *testing.T) {
			png := make([]byte, tc.size)
			copy(png, "\x89PNG\r\n\x1a\n")
			wire := png
			if tc.compress {
				wire = compressedV12(t, "gzip", png)
			}
			broker := v10Broker(t, Options{AllowedRedirectHostSuffixes: []string{"example.com"}}, publicLookup, roundTripFunc(func(r *http.Request) (*http.Response, error) {
				resp := response(r, http.StatusOK, wire)
				resp.Header.Set("Content-Type", "image/png")
				if tc.compress {
					resp.Header.Set("Content-Encoding", "gzip")
				}
				if tc.chunked {
					resp.ContentLength = -1
				}
				return resp, nil
			}))
			data, kind, err := broker.GetImage(t.Context(), target)
			if !errors.Is(err, tc.wantError) {
				t.Fatalf("image error %v, want %v", err, tc.wantError)
			}
			if (err != nil && len(data) != 0) || (err == nil && (kind != "image/png" || !bytes.Equal(data, png))) {
				t.Fatalf("unexpected image response: %d bytes %q", len(data), kind)
			}
			if _, err := broker.Do(t.Context(), Request{URL: target}); !errors.Is(err, ErrLimit) {
				t.Fatalf("ordinary requests still use the 1 MiB limit, got %v", err)
			}
		})
	}
}
