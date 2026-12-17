package api

import (
	"net/http"
	"net/http/httptest"
	"testing"

	"melora/internal/config"
)

// 未授权的 cloud 部署直接拒绝任务请求。
func TestCloudDeployWithoutAuthorizationDisablesServerDownloadAPIs(t *testing.T) {
	s := &Server{cfg: config.Config{DeployMode: config.DeployModeCloud}}
	cases := map[string]func(http.ResponseWriter, *http.Request){
		"list":                s.downloadListCreate,
		"action":              s.downloadAction,
		"events":              s.downloadEvents,
		"byID":                s.downloadByID,
		"clear":               s.clearDownloadRecords,
		"storage-status":      s.storageStatus,
		"storage-directories": s.storageDirectories,
		"storage-validate":    s.validateStorage,
	}
	for name, handler := range cases {
		r := httptest.NewRequest("GET", "/api/v1/downloads", nil)
		r.SetPathValue("id", "fixture")
		r.SetPathValue("action", "pause")
		w := httptest.NewRecorder()
		handler(w, r)
		if w.Code != 404 {
			t.Fatalf("%s: status %d; want 404", name, w.Code)
		}
	}
	w := httptest.NewRecorder()
	s.downloadListCreate(w, httptest.NewRequest(http.MethodPost, "/api/v1/downloads", nil))
	assertStatus(t, w, http.StatusNotFound)
}

func TestCloudDeployRejectsDownloadSettingsWithoutMutation(t *testing.T) {
	s, db, _ := setup(t, "")
	s.cfg.DeployMode = config.DeployModeCloud
	s.cfg.DownloadRoot = ""
	before, err := db.Settings(t.Context())
	if err != nil {
		t.Fatal(err)
	}
	w := request(s, http.MethodPatch, "/api/v1/settings", map[string]any{"concurrency": 2}, nil)
	if w.Code != http.StatusNotFound {
		t.Fatalf("status %d; want 404: %s", w.Code, w.Body.String())
	}
	after, err := db.Settings(t.Context())
	if err != nil {
		t.Fatal(err)
	}
	if after != before {
		t.Fatalf("cloud download settings mutated: before=%+v after=%+v", before, after)
	}
}

func TestCloudDeployWithAuthorizationAllowsServerDownloads(t *testing.T) {
	s, _, music := setup(t, "")
	s.cfg.DeployMode = config.DeployModeCloud
	recorder := &recordingDownloads{Downloads: s.downloads}
	s.downloads = recorder
	assertStatus(t, request(s, http.MethodGet, "/api/v1/downloads", nil, nil), http.StatusOK)
	assertStatus(t, request(s, http.MethodGet, "/api/v1/storage/status", nil, nil), http.StatusOK)
	assertStatus(t, request(s, http.MethodGet, "/api/v1/storage/directories", nil, nil), http.StatusOK)
	assertStatus(t, request(s, http.MethodPost, "/api/v1/storage/validate", map[string]string{"path": s.cfg.DataDir}, nil), http.StatusBadRequest)
	assertStatus(t, request(s, http.MethodPost, "/api/v1/storage/validate", map[string]string{"path": music}, nil), http.StatusOK)
	assertStatus(t, request(s, http.MethodPatch, "/api/v1/settings", map[string]string{"downloadRoot": music, "downloadMode": "server"}, nil), http.StatusOK)
	const trackID = "demo:maple-leaf-rag-1906"
	assertStatus(t, request(s, http.MethodPost, "/api/v1/downloads", map[string]string{"trackId": trackID}, nil), http.StatusCreated)
	if recorder.created.Track.ID != trackID || recorder.created.State != "queued" {
		t.Fatal("server download did not enter the existing task queue")
	}
}
