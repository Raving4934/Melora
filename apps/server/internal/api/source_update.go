package api

import (
	"crypto/rand"
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"net/http"
	"net/url"
	"strings"
	"sync"
	"time"

	"melora/internal/lxsource"
)

const (
	sourceUpdateLifetime = 5 * time.Minute
	sourceUpdateLimit    = 24
	sourceFetchLimit     = 3
)

type sourceUpdateOwner struct {
	origin  string
	uid     string
	session [sha256.Size]byte
}

type sourceUpdateCandidate struct {
	owner    sourceUpdateOwner
	sourceID string
	content  []byte
	url      string
	expires  time.Time
}

type sourceUpdateInfo struct {
	Token          string `json:"token"`
	Digest         string `json:"digest"`
	CurrentVersion string `json:"currentVersion"`
	RemoteVersion  string `json:"remoteVersion"`
	OriginURL      string `json:"originUrl,omitempty"`
}

type sourceUpdateChecks struct {
	mu      sync.Mutex
	fetches int
	pending map[string]sourceUpdateCandidate
}

func (c *sourceUpdateChecks) startFetch() bool {
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.fetches >= sourceFetchLimit {
		return false
	}
	c.fetches++
	return true
}

func (c *sourceUpdateChecks) endFetch() {
	c.mu.Lock()
	c.fetches--
	c.mu.Unlock()
}

func (c *sourceUpdateChecks) issue(owner sourceUpdateOwner, id string, content []byte, raw string) string {
	var random [24]byte
	rand.Read(random[:])
	token := hex.EncodeToString(random[:])
	now := time.Now()
	c.mu.Lock()
	defer c.mu.Unlock()
	var oldestToken string
	var oldestExpiry time.Time
	for key, item := range c.pending {
		if !now.Before(item.expires) {
			delete(c.pending, key)
		} else if oldestToken == "" || item.expires.Before(oldestExpiry) {
			oldestToken, oldestExpiry = key, item.expires
		}
	}
	if c.pending == nil {
		c.pending = make(map[string]sourceUpdateCandidate)
	} else if len(c.pending) >= sourceUpdateLimit {
		delete(c.pending, oldestToken)
	}
	if strings.Contains(raw, "?") {
		raw = ""
	}
	c.pending[token] = sourceUpdateCandidate{owner: owner, sourceID: id, content: content, url: raw, expires: now.Add(sourceUpdateLifetime)}
	return token
}

func (c *sourceUpdateChecks) take(owner sourceUpdateOwner, id, token string) sourceUpdateCandidate {
	c.mu.Lock()
	defer c.mu.Unlock()
	item, ok := c.pending[token]
	if !ok || item.sourceID != id || item.owner != owner {
		return sourceUpdateCandidate{}
	}
	delete(c.pending, token)
	if !time.Now().Before(item.expires) {
		return sourceUpdateCandidate{}
	}
	return item
}

func (s *Server) updateOwner(r *http.Request) sourceUpdateOwner {
	origin, _ := s.csrfClientOrigin(r)
	owner := sourceUpdateOwner{origin: origin}
	if s.gatewayMode() {
		user, _ := s.gatewayIdentity(r)
		owner.uid = user.UID
	} else if s.auth.required {
		if cookie, err := r.Cookie(sessionCookie); err == nil {
			owner.session = sha256.Sum256([]byte(cookie.Value))
		}
	}
	return owner
}

func (s *Server) sourceCheckUpdate(w http.ResponseWriter, r *http.Request) {
	if !s.sourceAvailable(w) {
		return
	}
	id := r.PathValue("id")
	source, savedURL, ok := s.sources.UpdateTarget(id)
	if !ok {
		fail(w, http.StatusNotFound, "source_missing", "原音源已移除，请刷新音源列表")
		return
	}
	raw, ok := readSourceURL(w, r)
	if !ok {
		return
	}
	useSaved := savedURL != "" && !strings.Contains(raw, "?")
	if useSaved {
		raw = savedURL
	}
	result, ok := s.fetchOnlineSource(w, r, raw)
	if !ok {
		return
	}
	digest, version := lxsource.UpdateMetadata(result.Body)
	if source.SHA256 == digest {
		if savedURL == "" && !strings.Contains(raw, "?") {
			if err := s.sources.RememberUpdateURL(id, digest, raw); err != nil {
				s.sourceError(w, err)
				return
			}
		}
		writeJSON(w, http.StatusOK, nil)
		return
	}
	preview := sourceUpdateInfo{
		Token:  s.sourceUpdates.issue(s.updateOwner(r), id, result.Body, raw),
		Digest: digest, CurrentVersion: source.Version, RemoteVersion: version,
	}
	if useSaved {
		u, _ := url.Parse(raw) // 注册表已校验。
		preview.OriginURL = u.Scheme + "://" + u.Host
	}
	writeJSON(w, http.StatusOK, preview)
}

func (s *Server) sourceApplyUpdate(w http.ResponseWriter, r *http.Request) {
	if !s.sourceAvailable(w) {
		return
	}
	var body struct {
		Token string `json:"token"`
	}
	if !decode(w, r, &body) || requestEnded(w, r) {
		return
	}
	id := r.PathValue("id")
	candidate := s.sourceUpdates.take(s.updateOwner(r), id, body.Token)
	if candidate.content == nil {
		fail(w, http.StatusConflict, "source_update_expired", "更新确认已过期，请重新检查")
		return
	}
	source, created, err := s.sources.Update(r.Context(), id, candidate.content, candidate.url)
	if created || err == nil && source.Status == "ready" {
		s.invalidateRecommendations()
	}
	if requestEnded(w, r) {
		return
	}
	if errors.Is(err, lxsource.ErrMissing) {
		fail(w, http.StatusNotFound, "source_missing", "原音源已移除，请刷新音源列表")
		return
	}
	if err != nil {
		s.sourceError(w, err)
		return
	}
	writeSourceImport(w, source, created)
}
