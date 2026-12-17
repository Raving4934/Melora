package api

import (
	"archive/zip"
	"bytes"
	"context"
	"io"
	"mime"
	"net/http"
	"strings"
	"testing"

	"melora/internal/config"
	"melora/internal/download"
	"melora/internal/model"
)

func TestBrowserAttachmentsWithoutServerJobs(t *testing.T) {
	for _, mode := range []string{config.DeployModeNAS, config.DeployModeCloud} {
		t.Run(mode, func(t *testing.T) {
			s, db, _ := setup(t, "")
			s.cfg.DeployMode = mode
			s.cfg.DownloadRoot = ""
			s.downloads = nil
			tracks := s.demo.Tracks()
			assertStatus(t, request(s, "PATCH", "/api/v1/settings", map[string]string{"fileNameFormat": "title"}, nil), 200)
			calls := 0
			s.openAudio = func(ctx context.Context, track model.Track, info model.PlayInfo, format string) (download.BrowserAudio, error) {
				calls++
				if track.ID != info.TrackID || info.URL == "" || format != "title" || !track.CanDownload {
					t.Fatal("not using verified server track and settings")
				}
				return download.BrowserAudio{Body: io.NopCloser(strings.NewReader("OggSdata")), Size: 8, ContentType: "audio/ogg", Name: "乐屿.ogg"}, nil
			}
			get := func(ids ...string) map[string]any { return map[string]any{"trackIds": ids, "quality": "standard"} }
			w := request(s, "POST", browserDownloadPath, get(tracks[0].ID), nil)
			assertStatus(t, w, 200)
			kind, args, err := mime.ParseMediaType(w.Header().Get("Content-Disposition"))
			if err != nil || kind != "attachment" || args["filename"] != "乐屿.ogg" || w.Body.String() != "OggSdata" || w.Header().Get("Content-Length") != "8" || w.Header().Get("Cache-Control") != "no-store" {
				t.Fatal("invalid attachment", w.Header())
			}
			w = request(s, "POST", browserDownloadPath, get(tracks[0].ID, "demo:missing", tracks[1].ID), nil)
			assertStatus(t, w, 200)
			z, err := zip.NewReader(bytes.NewReader(w.Body.Bytes()), int64(w.Body.Len()))
			if err != nil || len(z.File) != 3 {
				t.Fatalf("invalid ZIP: %v", err)
			}
			for i, name := range []string{"001 乐屿.ogg", "003 乐屿.ogg", "未下载.txt"} {
				if z.File[i].Name != name {
					t.Fatalf("expected %s got %s", name, z.File[i].Name)
				}
				f, err := z.File[i].Open()
				if err != nil {
					t.Fatal(err)
				}
				b, err := io.ReadAll(f)
				f.Close()
				if err != nil || i < 2 && string(b) != "OggSdata" || i == 2 && !strings.Contains(string(b), "demo:missing") {
					t.Fatal("incorrect ZIP entry")
				}
			}
			assertStatus(t, request(s, "POST", browserDownloadPath, get("demo:missing"), nil), 404)
			assertStatus(t, request(s, "POST", browserDownloadPath, get(tracks[0].ID, tracks[0].ID), nil), 400)
			assertStatus(t, request(s, "POST", browserDownloadPath, map[string]any{"url": "https://example.org/file"}, nil), 400)
			assertStatus(t, request(s, "POST", browserDownloadPath, map[string]any{"trackIds": []string{tracks[0].ID}, "quality": "flac"}, nil), 400)
			if err := db.SetProviderEnabled(t.Context(), false); err != nil {
				t.Fatal(err)
			}
			assertStatus(t, request(s, "POST", browserDownloadPath, get(tracks[0].ID), nil), 409)
			jobs, err := db.Downloads(t.Context())
			if err != nil || len(jobs) != 0 || calls != 3 {
				t.Fatal("unexpected background job or external request")
			}
		})
	}
}
func TestBrowserRequiresAuthentication(t *testing.T) {
	s, _, _ := setup(t, strings.Repeat("a", 32))
	assertStatus(t, request(s, http.MethodPost, browserDownloadPath, map[string]any{"trackIds": []string{"demo:a"}}, nil), 401)
}
func TestBrowserAbortTruncatedTransfer(t *testing.T) {
	defer func() {
		if recover() != http.ErrAbortHandler {
			t.Fatal("truncated attachment completed")
		}
	}()
	streamBrowserAudio(io.Discard, download.BrowserAudio{Size: 32, Body: io.NopCloser(strings.NewReader("partial"))})
}

func TestBrowserAudioErrorsAndSlots(t *testing.T) {
	s, _, _ := setup(t, "")
	tracks := s.demo.Tracks()
	get := func(ids ...string) *http.Response {
		return request(s, "POST", browserDownloadPath, map[string]any{"trackIds": ids, "quality": "standard"}, nil).Result()
	}
	for i := 0; i < cap(s.browserSlots); i++ {
		s.browserSlots <- struct{}{}
	}
	if r := get(tracks[0].ID); r.StatusCode != 429 {
		t.Fatal(r.StatusCode)
	}
	<-s.browserSlots
	reason := download.ErrBrowserAudioSize
	calls := 0
	s.openAudio = func(ctx context.Context, track model.Track, info model.PlayInfo, format string) (download.BrowserAudio, error) {
		calls++
		return download.BrowserAudio{}, reason
	}
	if r := get(tracks[0].ID); r.StatusCode != 413 {
		t.Fatal(r.StatusCode)
	}
	reason = download.ErrBrowserRateLimited
	if r := get(tracks[0].ID, tracks[1].ID); r.StatusCode != 429 || calls != 2 {
		t.Fatal(r.StatusCode, calls)
	}
}
