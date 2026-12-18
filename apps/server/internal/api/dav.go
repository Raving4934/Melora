package api

import (
	"context"
	"errors"
	"net/http"

	"melora/internal/davsync"
	"melora/internal/store"
)

func (d *davWorker) valid(w http.ResponseWriter, revision string) bool {
	if d.configErr != nil {
		internalError(w)
		return false
	}
	if d.revision != revision {
		davRevisionConflict(w)
		return false
	}
	return true
}

func (s *Server) davTest(w http.ResponseWriter, r *http.Request) {
	if _, ok := s.davGeneration(w, r); !ok {
		return
	}
	var input struct {
		Revision string    `json:"revision"`
		Config   davConfig `json:"config"`
	}
	if !decode(w, r, &input) {
		return
	}
	target, err := normalizeDavConfig(input.Config, s.localDav(r))
	if err != nil {
		fail(w, 400, "invalid_dav_config", err.Error())
		return
	}
	d := &s.dav
	d.mu.Lock()
	valid := d.valid(w, input.Revision)
	if valid {
		useSavedDavPassword(&target, d.config)
	}
	d.mu.Unlock()
	if !valid {
		return
	}
	base, closeIdle := openDav(target)
	defer closeIdle()
	if _, err = base.list(r.Context(), "0"); err != nil {
		code := http.StatusBadGateway
		if errors.Is(err, context.DeadlineExceeded) {
			code = http.StatusGatewayTimeout
		}
		fail(w, code, "dav_unavailable", davErrorText(err))
		return
	}
	ok(w)
}

func (s *Server) davSync(w http.ResponseWriter, r *http.Request) {
	if _, ok := s.davGeneration(w, r); !ok {
		return
	}
	var input struct {
		Revision string `json:"revision"`
	}
	if !decode(w, r, &input) {
		return
	}
	d := &s.dav
	d.mu.Lock()
	defer d.mu.Unlock()
	if !d.valid(w, input.Revision) {
		return
	}
	if d.config == nil {
		fail(w, 400, "dav_not_configured", "请先配置 WebDAV")
		return
	}
	if !d.status.Busy {
		d.schedule(0)
	}
	writeJSON(w, http.StatusOK, d.view())
}

type davInput struct {
	Revision          string            `json:"revision"`
	Records           davsync.Rows      `json:"records"`
	PlaylistLinks     map[string]string `json:"playlistLinks"`
	Originals         []davsync.Row     `json:"originals"`
	Removed           davsync.Rows      `json:"removed"`
	HistoryGeneration *int64            `json:"historyGeneration"`
}

func (input davInput) valid() bool {
	return len(input.PlaylistLinks) <= 50000 && davsync.Validate(input.Records) == nil &&
		davsync.Validate(input.Removed) == nil &&
		davsync.Validate(davsync.Rows{"recents": input.Originals}) == nil
}

type davRecordsView struct {
	Records           davsync.Rows      `json:"records"`
	PlaylistLinks     map[string]string `json:"playlistLinks"`
	HistoryGeneration int64             `json:"historyGeneration"`
}

func (s *Server) davRecords(w http.ResponseWriter, r *http.Request) {
	if _, ok := s.davGeneration(w, r); !ok {
		return
	}
	var input davInput
	post := r.Method == http.MethodPost
	if post {
		if !decode(w, r, &input) {
			return
		}
		if !input.valid() {
			fail(w, 400, "invalid_dav_records", "同步记录格式或大小不符合要求")
			return
		}
	}
	d := &s.dav
	d.mu.Lock()
	// 写入的是当前资料库，不要求 WebDAV 凭据可用。
	if post && d.revision != input.Revision {
		d.mu.Unlock()
		davRevisionConflict(w)
		return
	}
	minimal := post && r.Header.Get("Prefer") == "return=minimal"
	view, err := s.mergeDavInput(r.Context(), &input, post, minimal)
	d.mu.Unlock()
	switch {
	case errors.Is(err, store.ErrDAVPlaylistLink), errors.Is(err, store.ErrDAVInputField):
		fail(w, 400, "invalid_dav_records", "无效的同步记录或歌单关联")
	case err != nil:
		s.dbError(w, err)
	case minimal:
		w.WriteHeader(http.StatusNoContent)
	default:
		writeJSON(w, http.StatusOK, view)
	}
}

func (s *Server) mergeDavInput(ctx context.Context, input *davInput, post, minimal bool) (davRecordsView, error) {
	var view davRecordsView
	generation, err := s.store.HistoryGeneration(ctx)
	if err != nil {
		return view, err
	}
	view.HistoryGeneration = generation
	if post {
		if input.HistoryGeneration != nil && generation != *input.HistoryGeneration {
			delete(input.Records, "recents")
			delete(input.Records, "recentContainers")
		}
		changed, err := s.store.MergeDAVInput(ctx, input.Records, input.PlaylistLinks, input.Originals, input.Removed)
		if err != nil {
			return view, err
		}
		if changed > 0 {
			s.dav.changed()
		}
		// 频繁上报听书断点时只确认写入，避免每次都查询并返回全部收藏。
		if minimal {
			return view, nil
		}
	}
	view.Records, err = s.store.DAVExtras(ctx)
	if err != nil {
		return view, err
	}
	view.PlaylistLinks, err = s.store.DAVPlaylistLinks(ctx)
	return view, err
}
