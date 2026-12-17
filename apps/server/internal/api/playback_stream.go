package api

import (
	"bufio"
	"crypto/rand"
	"io"
	"mime"
	"net/http"
	"regexp"
	"strconv"
	"strings"
	"sync"
	"time"

	"melora/internal/model"
	"melora/internal/netguard"
)

const (
	playbackStreamRefLimit = 256
	playbackStreamLifetime = time.Hour
	playbackStreamMaxBytes = 2 << 30
)

type playbackStreamRef struct {
	trackID string
	url     string
	expires time.Time
}

type playbackStreams struct {
	mu        sync.Mutex
	refs      map[string]playbackStreamRef
	slots     chan struct{}
	client    *http.Client
	closeIdle func()
}

func newPlaybackStreams() *playbackStreams {
	client, closeIdle := netguard.NewDownloadClient(nil, nil)
	return &playbackStreams{
		refs: make(map[string]playbackStreamRef), slots: make(chan struct{}, 8),
		client: client, closeIdle: closeIdle,
	}
}

func (s *playbackStreams) issue(info model.PlayInfo) string {
	if !info.Direct || info.TrackID == "" || info.URL == "" {
		return ""
	}
	now := time.Now()
	s.mu.Lock()
	defer s.mu.Unlock()
	var oldestID string
	var oldest time.Time
	for id, ref := range s.refs {
		if !now.Before(ref.expires) {
			delete(s.refs, id)
		} else if oldestID == "" || ref.expires.Before(oldest) {
			oldestID, oldest = id, ref.expires
		}
	}
	if len(s.refs) >= playbackStreamRefLimit {
		delete(s.refs, oldestID)
	}
	id := rand.Text()
	s.refs[id] = playbackStreamRef{trackID: info.TrackID, url: info.URL, expires: now.Add(playbackStreamLifetime)}
	return id
}

func (s *playbackStreams) lookup(trackID, id string) string {
	s.mu.Lock()
	defer s.mu.Unlock()
	ref, ok := s.refs[id]
	if !ok || ref.trackID != trackID || !time.Now().Before(ref.expires) {
		return ""
	}
	return ref.url
}

func onlineMusicStream(r *http.Request) bool {
	return (r.Method == http.MethodGet || r.Method == http.MethodHead) &&
		strings.HasPrefix(r.URL.Path, "/api/v1/tracks/") && strings.HasSuffix(r.URL.Path, "/stream")
}

var playbackRequestRange = regexp.MustCompile(`(?i)^bytes=([0-9]{0,19})-([0-9]{0,19})$`)
var playbackContentRange = regexp.MustCompile(`(?i)^bytes ([0-9]{1,19})-([0-9]{1,19})/([0-9]{1,19})$`)
var playbackUnsatisfiableRange = regexp.MustCompile(`(?i)^bytes \*/([0-9]{1,19})$`)

// first 为 -1 表示后缀区间。last 为 -1 表示读取至结尾。
type playbackRange struct {
	first, last int64
	raw         string
}

func playbackRangeNumber(value string) int64 {
	n, err := strconv.ParseInt(value, 10, 64)
	if err != nil {
		return -1
	}
	return n
}

func parsePlaybackRange(headers []string) (playbackRange, bool) {
	if len(headers) == 0 {
		return playbackRange{}, true
	}
	if len(headers) != 1 {
		return playbackRange{}, false
	}
	match := playbackRequestRange.FindStringSubmatch(headers[0])
	if match == nil {
		return playbackRange{}, false
	}
	from, to := playbackRangeNumber(match[1]), playbackRangeNumber(match[2])
	if match[1] == "" {
		if to <= 0 {
			return playbackRange{}, false
		}
	} else if from < 0 || match[2] != "" && to < from {
		return playbackRange{}, false
	}
	return playbackRange{from, to, headers[0]}, true
}

func playbackRangeBounds(requested playbackRange, value string) (first, length int64, ok bool) {
	match := playbackContentRange.FindStringSubmatch(value)
	if match == nil {
		return 0, 0, false
	}
	from, to, total := playbackRangeNumber(match[1]), playbackRangeNumber(match[2]), playbackRangeNumber(match[3])
	if from < 0 || to < from || to >= total || total > playbackStreamMaxBytes {
		return 0, 0, false
	}
	wantFrom, wantTo := requested.first, total-1
	if requested.raw == "" {
		if from != 0 || to != wantTo {
			return 0, 0, false
		}
	} else if requested.first < 0 {
		wantFrom = max(0, total-requested.last)
	} else if requested.last >= 0 {
		wantTo = min(wantTo, requested.last)
	}
	return from, to - from + 1, from == wantFrom && to <= wantTo
}

func playbackStreamType(header http.Header) string {
	if len(header.Values("Content-Type")) > 1 || len(header.Values("Content-Encoding")) > 1 {
		return ""
	}
	if encoding := header.Get("Content-Encoding"); encoding != "" && !strings.EqualFold(encoding, "identity") {
		return ""
	}
	value := header.Get("Content-Type")
	if value == "" {
		return "application/octet-stream"
	}
	kind, _, err := mime.ParseMediaType(value)
	if err != nil {
		return ""
	}
	switch kind {
	case "audio/x-flac", "application/x-flac":
		return "audio/flac"
	case "binary/octet-stream", "application/x-octet-stream", "application/octet-stream":
		return "application/octet-stream"
	case "application/ogg":
		return kind
	}
	if strings.HasPrefix(kind, "audio/") {
		return kind
	}
	return ""
}

func playbackStreamFailure(w http.ResponseWriter) {
	fail(w, http.StatusBadGateway, "audio_unavailable", "暂时无法读取音频，请重试或切换音源")
}

func (s *Server) playbackStream(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Cache-Control", "no-store")
	refs := r.URL.Query()["ref"]
	if len(refs) != 1 {
		missing(w)
		return
	}
	streams := s.playbackStreams
	raw := streams.lookup(r.PathValue("id"), refs[0])
	if raw == "" {
		missing(w)
		return
	}
	requested, ok := parsePlaybackRange(r.Header.Values("Range"))
	if !ok {
		fail(w, http.StatusRequestedRangeNotSatisfiable, "invalid_audio_range", "音频仅支持单个字节区间")
		return
	}
	select {
	case streams.slots <- struct{}{}:
		defer func() { <-streams.slots }()
	default:
		fail(w, http.StatusServiceUnavailable, "audio_busy", "音频请求较多，请稍后重试")
		return
	}
	req, err := http.NewRequestWithContext(r.Context(), r.Method, raw, nil)
	if err != nil {
		playbackStreamFailure(w)
		return
	}
	req.Header.Set("Accept", "audio/*, application/ogg, application/octet-stream;q=0.5")
	req.Header.Set("Accept-Encoding", "identity")
	if requested.raw != "" {
		req.Header.Set("Range", requested.raw)
	}
	resp, err := streams.client.Do(req)
	if err != nil {
		if r.Context().Err() == nil {
			playbackStreamFailure(w)
		}
		return
	}
	defer resp.Body.Close()
	if len(resp.Header.Values("Content-Range")) > 1 {
		playbackStreamFailure(w)
		return
	}
	rangeValue := resp.Header.Get("Content-Range")
	first, size := int64(0), resp.ContentLength
	switch resp.StatusCode {
	case http.StatusOK:
		if rangeValue != "" {
			playbackStreamFailure(w)
			return
		}
	case http.StatusPartialContent:
		var length int64
		first, length, ok = playbackRangeBounds(requested, rangeValue)
		if !ok || size >= 0 && size != length {
			playbackStreamFailure(w)
			return
		}
		size = length
	case http.StatusRequestedRangeNotSatisfiable:
		match := playbackUnsatisfiableRange.FindStringSubmatch(rangeValue)
		if requested.raw == "" || match == nil || playbackRangeNumber(match[1]) < 0 {
			playbackStreamFailure(w)
			return
		}
		w.Header().Set("Content-Range", rangeValue)
		w.WriteHeader(http.StatusRequestedRangeNotSatisfiable)
		return
	default:
		playbackStreamFailure(w)
		return
	}
	contentType := playbackStreamType(resp.Header)
	if contentType == "" || resp.Uncompressed || size == 0 || size > playbackStreamMaxBytes {
		playbackStreamFailure(w)
		return
	}
	var body io.Reader = resp.Body
	if r.Method == http.MethodGet && first == 0 {
		// 首段保留少量字节，拒绝伪装成音频的 HTML 和 XML 错误页。
		buffer := bufio.NewReaderSize(body, 512)
		prefix, readErr := buffer.Peek(512)
		kind := http.DetectContentType(prefix)
		if readErr != nil && readErr != io.EOF || len(prefix) == 0 ||
			strings.HasPrefix(kind, "text/html") || strings.HasPrefix(kind, "text/xml") {
			playbackStreamFailure(w)
			return
		}
		body = buffer
	}
	w.Header().Set("Content-Type", contentType)
	w.Header().Set("Cross-Origin-Resource-Policy", "same-origin")
	w.Header().Set("Content-Security-Policy", "sandbox")
	if resp.StatusCode == http.StatusPartialContent {
		w.Header().Set("Content-Range", rangeValue)
	}
	if resp.StatusCode == http.StatusPartialContent || strings.EqualFold(resp.Header.Get("Accept-Ranges"), "bytes") {
		w.Header().Set("Accept-Ranges", "bytes")
	}
	if size >= 0 {
		w.Header().Set("Content-Length", strconv.FormatInt(size, 10))
	}
	stream := newAudioStreamWriter(w)
	defer stream.clearDeadline()
	w.WriteHeader(resp.StatusCode)
	if r.Method == http.MethodHead {
		return
	}
	written, err := io.Copy(stream, io.LimitReader(body, playbackStreamMaxBytes))
	if err != nil || size >= 0 && written != size || size < 0 && written == playbackStreamMaxBytes {
		panic(http.ErrAbortHandler)
	}
}
