package api

import (
	"context"
	"crypto/rand"
	"crypto/sha256"
	"errors"
	"net/http"
	"slices"
	"strings"
	"sync"
	"time"
	"unicode/utf8"

	"melora/internal/catalog"
	"melora/internal/davsync"
	"melora/internal/model"
	"melora/internal/store"
)

const importBase = "/api/v1/library/playlist-import"
const importPreviewPath = importBase + "/preview"

var errPlatformBusy = errors.New("该平台正在读取歌单，请稍后重试。")

type playlistImports struct {
	platforms sync.Map
	resolvers chan struct{}
	mu        sync.Mutex
	previews  []playlistDraft
	workerMu  sync.Mutex
	cancel    context.CancelFunc
	done      chan struct{}
}

type playlistDraft struct {
	token    string
	owner    [32]byte
	expires  time.Time
	playlist model.UserPlaylist
}

type duplicatePlaylist struct {
	ID    string `json:"id"`
	Title string `json:"title"`
}

type importPreview struct {
	Token        string                `json:"token"`
	Source       *model.PlaylistSource `json:"source"`
	Title        string                `json:"title"`
	CoverURL     string                `json:"coverUrl"`
	Total        int                   `json:"total"`
	Tracks       []model.Track         `json:"tracks"`
	Added        []model.Track         `json:"added"`
	Removed      []model.Track         `json:"removed"`
	AddedCount   int                   `json:"addedCount"`
	RemovedCount int                   `json:"removedCount"`
	Duplicates   []duplicatePlaylist   `json:"duplicates"`
	Partial      bool                  `json:"partial"`
	Warning      string                `json:"warning,omitempty"`
	Changed      bool                  `json:"changed"`
}

func (s *Server) registerPlaylistImports() {
	s.imports.resolvers = make(chan struct{}, 3)
	s.mux.HandleFunc(importBase+"/restore", method(s.restoreImportedPlaylist, "POST"))
	s.mux.HandleFunc(importPreviewPath, method(s.previewPlaylist, "POST"))
	s.mux.HandleFunc(importBase+"/commit", method(s.commitPlaylist, "POST"))
	s.mux.HandleFunc(importBase+"/settings", method(s.playlistUpdateSettings, "GET", "PATCH"))
}

// 恢复备份只接受与 Android 同步层相同的歌单记录，不访问分享地址。
func (s *Server) restoreImportedPlaylist(w http.ResponseWriter, r *http.Request) {
	var row davsync.Row
	if !decode(w, r, &row) {
		return
	}
	p, err := s.store.RestoreImportedPlaylist(r.Context(), row)
	if err != nil {
		s.userPlaylistError(w, err)
		return
	}
	s.libraryChanged()
	writeJSON(w, 200, s.enrichUserPlaylist(p))
}

func (s *Server) importOwner(r *http.Request) [32]byte {
	if user, ok := s.gatewayIdentity(r); ok {
		return sha256.Sum256([]byte(user.UID))
	}
	if c, err := r.Cookie(sessionCookie); err == nil {
		return sha256.Sum256([]byte(c.Value))
	}
	return [32]byte{}
}

// 预览不接受客户端回传曲目。短期保存确认的具体内容，限制同时保留的快照数。
func (m *playlistImports) remember(owner [32]byte, p model.UserPlaylist) string {
	m.mu.Lock()
	defer m.mu.Unlock()
	now := time.Now()
	m.previews = slices.DeleteFunc(m.previews, func(d playlistDraft) bool { return !now.Before(d.expires) })
	token := rand.Text()
	if len(m.previews) >= 6 {
		m.previews[0] = playlistDraft{}
		m.previews = m.previews[1:]
	}
	m.previews = append(m.previews, playlistDraft{token, owner, now.Add(10 * time.Minute), p})
	return token
}

func (s *Server) loadImport(ctx context.Context, old model.UserPlaylist, text string) (model.UserPlaylist, string, error) {
	if ref := old.ImportSource; ref != nil {
		text = ref.ID
		if text == "" {
			text = ref.Value
		}
	}
	// 短链在得知平台前就可能访问网络，独立限制并发数。
	select {
	case s.imports.resolvers <- struct{}{}:
	case <-ctx.Done():
		return model.UserPlaylist{}, "", ctx.Err()
	}
	id, url, err := catalog.ResolvePlaylistSource(ctx, text)
	<-s.imports.resolvers
	if err != nil {
		return model.UserPlaylist{}, "", err
	}
	platform, _, _ := strings.Cut(id, ":")
	if src := old.ImportSource; src != nil && (src.Source != platform || (src.ID != "" && src.ID != id)) {
		return model.UserPlaylist{}, "", errWrongPlaylist
	}
	if _, busy := s.imports.platforms.LoadOrStore(platform, true); busy {
		return model.UserPlaylist{}, "", errPlatformBusy
	}
	defer s.imports.platforms.Delete(platform)
	src := model.PlaylistSource{ID: id, Source: platform, Value: url}
	if old.ImportSource != nil {
		// 保留备份中的原始短链，便于离线同步时识别同一来源。
		src.Value = old.ImportSource.Value
	}
	remote, partial, err := readImportPages(ctx, s.live.Catalog.Playlist, src)
	if err != nil {
		return model.UserPlaylist{}, "", err
	}
	p, err := mergePlaylist(old, src, remote, partial)
	return p, remote.CoverURL, err
}

func (s *Server) importDuplicates(ctx context.Context, src *model.PlaylistSource) ([]duplicatePlaylist, error) {
	lists, err := s.store.UserPlaylists(ctx)
	if err != nil {
		return nil, err
	}
	result := []duplicatePlaylist{}
	for _, p := range lists {
		if ref := p.ImportSource; ref != nil && (ref.ID == src.ID || ref.Value == src.Value) {
			result = append(result, duplicatePlaylist{p.ID, p.Title})
		}
	}
	return result, nil
}

func playlistDiff(tracks, previous []model.Track) ([]model.Track, int) {
	known := make(map[string]bool, len(previous))
	for _, t := range previous {
		known[model.TrackKey(t)] = true
	}
	changed := []model.Track{}
	count := 0
	for _, t := range tracks {
		if !known[model.TrackKey(t)] {
			count++
			if count <= 100 {
				changed = append(changed, t)
			}
		}
	}
	return changed, count
}

func (s *Server) previewPlaylist(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Source string `json:"source"`
		ID     string `json:"playlistId"`
	}
	if !decode(w, r, &in) {
		return
	}
	in.Source = strings.TrimSpace(in.Source)
	if (in.Source == "") == (in.ID == "") || utf8.RuneCountInString(in.Source) > 4096 {
		fail(w, 400, "invalid_playlist_source", "请提供一条公开歌单链接或分享文本（最多 4096 字）。")
		return
	}
	if s.live == nil {
		fail(w, 422, "catalog_unavailable", "演示模式无法导入在线歌单。")
		return
	}
	ctx := r.Context()
	var old model.UserPlaylist
	var err error
	if in.ID != "" {
		old, err = s.store.UserPlaylist(ctx, in.ID)
		if err != nil {
			s.userPlaylistError(w, err)
			return
		}
		if old.ImportSource == nil {
			fail(w, 400, "not_imported", "该歌单未绑定在线来源。")
			return
		}
	}
	p, cover, err := s.loadImport(ctx, old, in.Source)
	if err != nil {
		if requestEnded(w, r) {
			return
		}
		switch {
		case errors.Is(err, errPlatformBusy):
			fail(w, 409, "playlist_busy", err.Error())
		case errors.Is(err, store.ErrUserPlaylistTrackLimit):
			s.userPlaylistError(w, err)
		case errors.Is(err, errWrongPlaylist), errors.Is(err, errEmptyPlaylist):
			fail(w, 422, "playlist_unavailable", err.Error())
		case errors.Is(err, catalog.ErrInput):
			fail(w, 400, "invalid_playlist_source", "未识别到唯一的公开歌单链接，请检查分享内容。")
		case errors.Is(err, catalog.ErrNotFound):
			fail(w, 404, "playlist_not_found", "歌单不存在、已设为私密或暂时不可访问。")
		default:
			s.liveError(w, err)
		}
		return
	}
	preview := importPreview{Source: p.ImportSource, Title: p.Title, CoverURL: cover, Total: len(p.Tracks),
		Tracks: append([]model.Track{}, p.Tracks[:min(30, len(p.Tracks))]...), Duplicates: []duplicatePlaylist{},
		Changed: playlistChanged(old, p), Partial: p.SyncWarning != "", Warning: p.SyncWarning}
	if p.ID == "" {
		preview.Duplicates, err = s.importDuplicates(ctx, p.ImportSource)
		if err != nil {
			s.dbError(w, err)
			return
		}
	}
	preview.Added, preview.AddedCount = playlistDiff(p.Tracks, old.Tracks)
	preview.Removed, preview.RemovedCount = playlistDiff(old.Tracks, p.Tracks)
	preview.Token = s.imports.remember(s.importOwner(r), p)
	writeJSON(w, 200, preview)
}

func (s *Server) saveImport(ctx context.Context, p model.UserPlaylist) (model.UserPlaylist, error) {
	p.LastAttemptAt = time.Now().UTC().Format(time.RFC3339Nano)
	if p.SyncWarning == "" {
		p.LastSyncedAt = p.LastAttemptAt
	}
	saved, err := s.store.SavePlaylistImport(ctx, p)
	if err == nil && saved.UpdatedAt != p.UpdatedAt {
		s.libraryChanged()
	}
	return saved, err
}

func (s *Server) commitPlaylist(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Token string `json:"token"`
		Copy  bool   `json:"copy"`
	}
	if !decode(w, r, &in) {
		return
	}
	p, err := s.commitPreview(r.Context(), s.importOwner(r), in.Token, in.Copy)
	if err != nil {
		switch {
		case errors.Is(err, errPreviewExpired):
			fail(w, 409, "preview_expired", err.Error())
		case errors.Is(err, errDuplicateSource):
			fail(w, 409, "duplicate_source", err.Error())
		default:
			s.userPlaylistError(w, err)
		}
		return
	}
	writeJSON(w, 200, s.enrichUserPlaylist(p))
}

var errPreviewExpired = errors.New("预览已失效，请重新读取歌单。")
var errDuplicateSource = errors.New("该来源已导入，请更新已有歌单或另存为副本。")

func (s *Server) commitPreview(ctx context.Context, owner [32]byte, token string, copyAsNew bool) (model.UserPlaylist, error) {
	m := &s.imports
	m.mu.Lock()
	defer m.mu.Unlock()
	for i, draft := range m.previews {
		if draft.token != token || draft.owner != owner || !time.Now().Before(draft.expires) {
			continue
		}
		p := draft.playlist
		if p.ID == "" && !copyAsNew {
			others, err := s.importDuplicates(ctx, p.ImportSource)
			if err != nil {
				return model.UserPlaylist{}, err
			}
			if len(others) > 0 {
				return model.UserPlaylist{}, errDuplicateSource
			}
		}
		if p.ID != "" && copyAsNew {
			return model.UserPlaylist{}, errPreviewExpired
		}
		saved, err := s.saveImport(ctx, p)
		if err == nil {
			m.previews = slices.Delete(m.previews, i, i+1)
		}
		return saved, err
	}
	return model.UserPlaylist{}, errPreviewExpired
}
