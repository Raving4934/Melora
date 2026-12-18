package api

import (
	"context"
	"errors"
	"net/http"
	"time"

	"melora/internal/catalog"
	"melora/internal/model"
	"melora/internal/store"
)

func (m *playlistImports) stop() {
	m.workerMu.Lock()
	defer m.workerMu.Unlock()
	m.stopLocked()
}
func (m *playlistImports) stopLocked() {
	if m.cancel != nil {
		m.cancel()
		<-m.done
		m.cancel = nil
	}
}

func (s *Server) playlistUpdateSettings(w http.ResponseWriter, r *http.Request) {
	if r.Method == http.MethodPatch {
		var body struct {
			Enabled *bool `json:"enabled"`
		}
		if !decode(w, r, &body) {
			return
		}
		if body.Enabled == nil {
			fail(w, 400, "invalid_settings", "请指定是否自动更新在线歌单。")
			return
		}
		if err := s.store.SetPlaylistAutoUpdate(r.Context(), *body.Enabled); err != nil {
			s.dbError(w, err)
			return
		}
		s.startPlaylistUpdates()
	}
	enabled, err := s.store.PlaylistAutoUpdate(r.Context())
	if err != nil {
		s.dbError(w, err)
		return
	}
	writeJSON(w, 200, map[string]bool{"enabled": enabled})
}

// 只有正式目录已初始化且用户主动开启时才运行。停用时取消正在进行的读取。
func (s *Server) startPlaylistUpdates() {
	m := &s.imports
	m.workerMu.Lock()
	defer m.workerMu.Unlock()
	select {
	case <-s.done:
		return
	default:
	}
	enabled, err := s.store.PlaylistAutoUpdate(context.Background())
	if s.live == nil || err != nil || !enabled {
		m.stopLocked()
		return
	}
	if m.cancel != nil {
		return
	}
	ctx, cancel := context.WithCancel(context.Background())
	m.cancel = cancel
	m.done = make(chan struct{})
	go func() {
		defer close(m.done)
		for ctx.Err() == nil {
			s.checkPlaylistUpdates(ctx)
			select {
			case <-ctx.Done():
				return
			case <-time.After(5 * time.Minute):
			}
		}
	}()
}

func playlistDue(p model.UserPlaylist, now time.Time) bool {
	if p.ImportSource == nil {
		return false
	}
	last, err := time.Parse(time.RFC3339Nano, p.LastAttemptAt)
	return err != nil || now.Sub(last) >= 24*time.Hour || last.After(now.Add(24*time.Hour))
}

func (s *Server) checkPlaylistUpdates(ctx context.Context) {
	lists, err := s.store.UserPlaylists(ctx)
	if err != nil {
		return
	}
	wait := false
	for _, p := range lists {
		if !playlistDue(p, time.Now()) {
			continue
		}
		if wait {
			select {
			case <-ctx.Done():
				return
			case <-time.After(5 * time.Second):
			}
		}
		wait = true
		s.updatePlaylist(ctx, p.ID)
	}
}

func (s *Server) updatePlaylist(ctx context.Context, id string) {
	old, err := s.store.UserPlaylist(ctx, id)
	if err != nil || !playlistDue(old, time.Now()) {
		return
	}
	readCtx, cancel := context.WithTimeout(ctx, 2*time.Minute)
	p, _, err := s.loadImport(readCtx, old, "")
	cancel()
	if err == nil && ctx.Err() == nil {
		_, err = s.saveImport(ctx, p)
	}
	if ctx.Err() != nil || err == nil || errors.Is(err, errPlatformBusy) || errors.Is(err, store.ErrPlaylistConflict) {
		return
	}
	warning := "自动更新失败，已保留原歌单，请稍后手动重试。"
	if _, limited := catalog.CatalogRateLimit(err); limited {
		warning = "平台暂时限制请求，已保留原歌单。"
	} else if errors.Is(err, errWrongPlaylist) || errors.Is(err, errEmptyPlaylist) || errors.Is(err, store.ErrUserPlaylistTrackLimit) {
		warning = err.Error()
	}
	if s.store.RecordPlaylistAttempt(ctx, id, old.UpdatedAt, time.Now().UTC().Format(time.RFC3339Nano), warning) == nil {
		s.libraryChanged()
	}
}
