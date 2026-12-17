package api

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"testing"

	"melora/internal/config"
)

func downloadModeSession(t *testing.T, response *httptest.ResponseRecorder) map[string]any {
	t.Helper()
	assertStatus(t, response, http.StatusOK)
	var body map[string]any
	if err := json.Unmarshal(response.Body.Bytes(), &body); err != nil {
		t.Fatal(err)
	}
	return body
}

func TestSessionDownloadModeForStandalone(t *testing.T) {
	const path = "/api/v1/auth/session"
	const token = "test-only-strong-authentication-token"
	cases := []struct {
		name       string
		deployMode string
		authorized bool
		savedPath  string
		savedMode  string
		want       string
	}{
		{name: "NAS with authorized legacy directory", deployMode: config.DeployModeNAS, authorized: true, savedPath: ".", want: "server"},
		{name: "NAS with stale legacy directory", deployMode: config.DeployModeNAS, authorized: true, savedPath: "..", want: "browser"},
		{name: "cloud before directory selection", deployMode: config.DeployModeCloud, authorized: true, want: "browser"},
		{name: "cloud explicit server mode", deployMode: config.DeployModeCloud, authorized: true, savedMode: "server", want: "server"},
		{name: "cloud explicit browser mode", deployMode: config.DeployModeCloud, authorized: true, savedPath: ".", savedMode: "browser", want: "browser"},
		{name: "cloud authorization missing", deployMode: config.DeployModeCloud, savedPath: ".", savedMode: "server", want: "browser"},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			s, db, music := setup(t, token)
			s.cfg.DeployMode = tc.deployMode
			if !tc.authorized {
				s.cfg.DownloadRoot = ""
			}
			settings, err := db.Settings(t.Context())
			if err != nil {
				t.Fatal(err)
			}
			settings.DownloadMode = tc.savedMode
			if tc.savedPath != "" {
				settings.DownloadRoot = filepath.Join(music, tc.savedPath)
			}
			if err := db.SaveSettings(t.Context(), settings); err != nil {
				t.Fatal(err)
			}
			before := downloadModeSession(t, request(s, http.MethodGet, path, nil, nil))
			if before["authenticated"] != false || before["deployMode"] != tc.deployMode {
				t.Fatalf("before login: %v", before)
			}
			requireNoSessionCapabilities(t, before)
			login := request(s, http.MethodPost, path, map[string]string{"token": token}, nil)
			assertStatus(t, login, http.StatusOK)
			cookies := login.Result().Cookies()
			if len(cookies) != 1 {
				t.Fatalf("login returned %d cookies, want 1", len(cookies))
			}
			after := downloadModeSession(t, request(s, http.MethodGet, path, nil, cookies[0]))
			if after["authenticated"] != true || after["deployMode"] != tc.deployMode ||
				after["downloadMode"] != tc.want || after["serverDownloads"] != tc.authorized || after["clientState"] != true {
				t.Fatalf("after login: %v, want mode %q", after, tc.want)
			}
		})
	}
}

func TestSessionDownloadModeFallsBackWhenSettingsUnavailable(t *testing.T) {
	const path = "/api/v1/auth/session"
	s, db, _ := setup(t, "")
	settings, err := db.Settings(t.Context())
	if err != nil {
		t.Fatal(err)
	}
	settings.DownloadMode = "server"
	if err := db.SaveSettings(t.Context(), settings); err != nil {
		t.Fatal(err)
	}
	before := downloadModeSession(t, request(s, http.MethodGet, path, nil, nil))
	if before["downloadMode"] != "server" {
		t.Fatalf("stored mode missing: %v", before)
	}
	if err := db.Close(); err != nil {
		t.Fatal(err)
	}
	after := downloadModeSession(t, request(s, http.MethodGet, path, nil, nil))
	if after["authenticated"] != true || after["downloadMode"] != "browser" ||
		after["serverDownloads"] != true || after["clientState"] != true {
		t.Fatalf("fallback session: %v", after)
	}
}

func TestSessionDownloadModeForGateway(t *testing.T) {
	const path = "/app/melora/api/v1/auth/session"
	s := gatewayServer(t)
	s.cfg.DeployMode = config.DeployModeNAS
	s.cfg.DownloadRoot = ""
	admin := downloadModeSession(t, gatewayRequest(s, http.MethodGet, path, "true", "", true))
	if admin["authenticated"] != true || admin["downloadMode"] != "browser" ||
		admin["serverDownloads"] != false || admin["clientState"] != true {
		t.Fatalf("gateway admin session: %v", admin)
	}
	if _, exists := admin["deployMode"]; exists {
		t.Fatalf("gateway session gained deploy mode: %v", admin)
	}
	viewer := downloadModeSession(t, gatewayRequest(s, http.MethodGet, path, "false", "", true))
	if viewer["authenticated"] != false {
		t.Fatalf("gateway viewer session: %v", viewer)
	}
	requireNoSessionCapabilities(t, viewer)
}

func requireNoSessionCapabilities(t *testing.T, body map[string]any) {
	t.Helper()
	for _, key := range []string{"serverDownloads", "downloadMode", "clientState"} {
		if _, exists := body[key]; exists {
			t.Fatalf("session exposed %q before authentication: %v", key, body)
		}
	}
}
