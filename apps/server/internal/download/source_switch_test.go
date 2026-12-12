package download

import (
	"context"
	"encoding/json"
	"net/http"
	"path/filepath"
	"reflect"
	"sync"
	"testing"

	"melora/internal/catalog"
	"melora/internal/lxruntime"
	"melora/internal/lxsource"
	"melora/internal/model"
	"melora/internal/provider"
)

type downloadSwitchRunner struct{}

func (downloadSwitchRunner) Inspect(context.Context, string, lxruntime.Options) (lxruntime.Descriptor, error) {
	return lxruntime.Descriptor{Status: true, Sources: map[string]lxruntime.Source{
		"wy": {Name: "WY", Type: "music", Actions: []string{"musicUrl"}, Qualitys: []string{"128k"}},
	}}, nil
}
func (downloadSwitchRunner) Invoke(_ context.Context, code, _, _ string, _ map[string]any, _ lxruntime.Options) (json.RawMessage, error) {
	raw := "https://8.8.8.8/active.mp3"
	if code == "// ready alternate" {
		raw = "https://8.8.8.8/alternate.mp3"
	}
	return json.Marshal(raw)
}

type downloadSwitchCatalog struct{ catalog.Adapter }

func (downloadSwitchCatalog) Track(context.Context, string) (model.Track, error) {
	return model.Track{ID: "wy:123", ProviderID: "wy", Title: "测试曲目", Artist: "歌手", Duration: 180}, nil
}
func (downloadSwitchCatalog) MusicInfo(context.Context, string) (map[string]any, error) {
	return map[string]any{"source": "wy", "songmid": "123", "name": "测试曲目", "singer": "歌手"}, nil
}

func TestDownloadSwitchesAfterRepeatedLinkFailure(t *testing.T) {
	for _, tc := range []struct {
		name                  string
		auto, backup, refresh bool
		htmlType              string
	}{
		{"same-quality backup", true, true, false, ""},
		{"auto switch disabled", false, true, false, ""},
		{"no backup", true, false, false, ""},
		{"refresh succeeds", true, true, true, ""},
		{"HTML content type", true, true, false, "text/html"},
		{"HTML under audio content type", true, true, false, "audio/mpeg"},
		{"HTML with switching disabled", false, true, false, "text/html"},
		{"HTML without backup", true, false, false, "text/html"},
	} {
		t.Run(tc.name, func(t *testing.T) {
			sources, err := lxsource.New(filepath.Join(t.TempDir(), "sources"), downloadSwitchRunner{})
			if err != nil {
				t.Fatal(err)
			}
			t.Cleanup(func() { _ = sources.Close() })
			first, _, err := sources.Import(t.Context(), "primary.js", []byte("// active fixture"), nil)
			if err != nil {
				t.Fatal(err)
			}
			if tc.backup {
				if _, _, err := sources.Import(t.Context(), "alternate.js", []byte("// ready alternate"), nil); err != nil {
					t.Fatal(err)
				}
			}
			live := &provider.Live{Sources: sources, Catalog: catalog.NewRegistry(map[string]catalog.Adapter{"wy": downloadSwitchCatalog{}})}
			var mu sync.Mutex
			var requests []string
			manager := testManager(t, t.TempDir(), func(req *http.Request) (*http.Response, error) {
				mu.Lock()
				defer mu.Unlock()
				requests = append(requests, req.URL.Path)
				if req.URL.Path == "/active.mp3" && (!tc.refresh || len(requests) == 1) {
					if tc.htmlType != "" {
						res := response(req, http.StatusOK, []byte("<html>Link expired</html>"))
						res.Header.Set("Content-Type", tc.htmlType)
						return res, nil
					}
					return response(req, http.StatusForbidden, nil), nil
				}
				return response(req, http.StatusOK, audio(8192)), nil
			}, func(ctx context.Context, track model.Track, quality string, excluded []string) (model.PlayInfo, error) {
				return live.ResolveWithOptions(ctx, track, quality, provider.ResolveOptions{AutoSwitch: tc.auto, ExcludeSources: excluded})
			}, nil, nil, nil)
			track, err := live.Track(t.Context(), "wy:123")
			if err != nil {
				t.Fatal(err)
			}
			job, err := manager.Create(track, "128k")
			if err != nil {
				t.Fatal(err)
			}
			want := []string{"/active.mp3", "/active.mp3", "/active.mp3"}
			status := "failed"
			if tc.refresh {
				want, status = want[:2], "completed"
			} else if tc.auto && tc.backup {
				want[2], status = "/alternate.mp3", "completed"
			}
			if tc.htmlType != "" {
				want = want[:1]
				if status == "completed" {
					want = append(want, "/alternate.mp3")
				}
			}
			done := waitJob(t, manager, job.ID, status)
			waitIdle(t, manager, job.ID)
			mu.Lock()
			defer mu.Unlock()
			if !reflect.DeepEqual(requests, want) || status == "completed" && done.BytesDone != 8192 {
				t.Fatalf("download %s under configured policy, requests=%v bytes=%d", done.State, requests, done.BytesDone)
			}
			if sources.List().ActiveID != first.ID {
				t.Fatal("a single download changed the global source preference")
			}
		})
	}
}
