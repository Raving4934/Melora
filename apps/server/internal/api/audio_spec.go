package api

import (
	"context"
	"crypto/rand"
	"net/http"
	"strconv"
	"strings"
	"sync"
	"time"

	"melora/internal/download"
	"melora/internal/model"
	"melora/internal/netguard"
)

type playbackInfoResponse struct {
	model.PlayInfo
	AudioSpecID string `json:"audioSpecId,omitempty"`
	StreamID    string `json:"streamId,omitempty"`
}

func (a *audioSpecRefs) playbackResponse(info model.PlayInfo) playbackInfoResponse {
	response := playbackInfoResponse{PlayInfo: info}
	if info.AudioSpec == nil {
		response.AudioSpecID = a.issue(info.TrackID, info.URL)
	}
	return response
}

// 未在档位竞争中取得规格时，为最终选中的地址签发一次性探测引用。
type audioSpecRefs struct {
	mu      sync.Mutex
	pending map[string]audioSpecRef
}
type audioSpecRef struct {
	track, url string
	expires    time.Time
}

func (a *audioSpecRefs) issue(track, url string) string {
	a.mu.Lock()
	defer a.mu.Unlock()
	if a.pending == nil {
		a.pending = make(map[string]audioSpecRef)
	}
	if len(a.pending) >= 128 {
		return ""
	}
	ref := rand.Text()
	const lifetime = 30 * time.Second
	a.pending[ref] = audioSpecRef{track, url, time.Now().Add(lifetime)}
	time.AfterFunc(lifetime, func() {
		a.mu.Lock()
		delete(a.pending, ref)
		a.mu.Unlock()
	})
	return ref
}

func (a *audioSpecRefs) take(track, ref string) string {
	a.mu.Lock()
	defer a.mu.Unlock()
	item, ok := a.pending[ref]
	if !ok || track != item.track {
		return ""
	}
	delete(a.pending, ref)
	if !time.Now().Before(item.expires) {
		return ""
	}
	return item.url
}

var audioProbeSlots = make(chan struct{}, 4)

func (s *Server) audioSpec(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Cache-Control", "no-store")
	raw := s.audioRefs.take(r.PathValue("id"), r.URL.Query().Get("ref"))
	if raw == "" {
		missing(w)
		return
	}
	writeJSON(w, http.StatusOK, struct {
		Spec *model.AudioSpec `json:"audioSpec,omitempty"`
	}{probeAudio(r.Context(), raw)})
}

func probeAudio(ctx context.Context, raw string) *model.AudioSpec {
	select {
	case audioProbeSlots <- struct{}{}:
		defer func() { <-audioProbeSlots }()
	default:
		return nil
	}
	b, err := netguard.NewBroker(netguard.Options{AllowPublicHTTP: strings.HasPrefix(raw, "http://"), MaxRequests: 3})
	if err != nil {
		return nil
	}
	defer b.Close()
	// Broker 即使收到 200 也会在达到前缀长度时关闭响应流。
	response, err := b.Do(ctx, netguard.Request{
		URL: raw, Timeout: 2500, Binary: true,
		MaxResponseBytes: download.AudioSpecPrefixBytes,
		Headers:          map[string]string{"Range": "bytes=0-" + strconv.Itoa(download.AudioSpecPrefixBytes-1)},
	})
	if err != nil {
		return nil
	}
	return audioHeadSpec(response)
}

func audioHeadSpec(response netguard.Response) *model.AudioSpec {
	if response.StatusCode != http.StatusOK && (response.StatusCode != http.StatusPartialContent ||
		!strings.HasPrefix(strings.ToLower(response.Headers["content-range"]), "bytes 0-")) {
		return nil
	}
	return download.ProbeAudioSpec(response.Body)
}
