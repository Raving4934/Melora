package api

import (
	"encoding/json"
	"io"
	"net/http"
	"slices"
	"strings"
	"testing"

	"melora/internal/catalog"
	"melora/internal/provider"
)

type hotSearchFixture struct{}

func (hotSearchFixture) Do(r *http.Request) (*http.Response, error) {
	var body string
	switch r.URL.Host {
	case "music.163.com":
		body = `{"code":200,"result":{"hots":[{"first":"网易测试热词"}]}}`
	case "u.y.qq.com":
		body = `{"code":0,"hotkey":{"code":0,"data":{"vec_hotkey":[{"query":"QQ测试热词"}]}}}`
	default:
		return nil, catalog.ErrUnavailable
	}
	return &http.Response{StatusCode: http.StatusOK, Body: io.NopCloser(strings.NewReader(body))}, nil
}

func TestGatewayHotSearchUsesAuthenticatedServerRoute(t *testing.T) {
	s := gatewayServer(t)
	s.UseLiveSources(nil, provider.NewLive(nil, catalog.NewWY(hotSearchFixture{})))
	const path = "/app/melora/api/v1/search/hot?source=all&enabled=wy,tx,kw"
	assertStatus(t, gatewayRequest(s, http.MethodGet, path, "true", "", false), http.StatusUnauthorized)
	assertStatus(t, gatewayRequest(s, http.MethodGet, path, "false", "", true), http.StatusForbidden)
	response := gatewayRequest(s, http.MethodGet, path, "true", "", true)
	assertStatus(t, response, http.StatusOK)
	var got hotSearchResponse
	if err := json.Unmarshal(response.Body.Bytes(), &got); err != nil {
		t.Fatal(err)
	}
	if !slices.Equal(got.Words, []catalog.HotWord{{Term: "网易测试热词", Source: "wy"}, {Term: "QQ测试热词", Source: "tx"}}) || response.Header().Get("X-Melora-Unavailable-Sources") != "kw" {
		t.Fatalf("hot search returned %+v, headers %v", got, response.Header())
	}
	assertStatus(t, gatewayRequest(s, http.MethodGet, "/app/melora/api/v1/search/hot?source=kw", "true", "", true), http.StatusServiceUnavailable)
}
