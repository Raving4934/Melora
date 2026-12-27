package api

import (
	"database/sql"
	"errors"
	"net/http"
	"strings"

	"melora/internal/model"
	"melora/internal/store"
)

// 最长的本地 ID 含 64 位十六进制散列，按每首最多 128 字节预留 JSON 空间。
const playlistIDsLimit int64 = 128*store.MaxUserPlaylistTracks + 1024

func (s *Server) registerUserPlaylistRoutes() {
	s.registerPlaylistImports()
	s.mux.HandleFunc("/api/v1/library/playlists", method(s.userPlaylists, "GET", "POST"))
	s.mux.HandleFunc("/api/v1/library/playlists/{id}", method(s.userPlaylist, "GET", "PUT", "DELETE"))
	s.mux.HandleFunc("/api/v1/library/playlists/{id}/tracks", method(s.userPlaylistTracks, "POST", "PUT"))
	s.mux.HandleFunc("/api/v1/library/playlists/{id}/tracks/{trackId}", method(s.removeUserPlaylistTrack, "DELETE"))
}

type userPlaylistBody struct {
	Title       string `json:"title"`
	Description string `json:"description"`
}

func (s *Server) userPlaylists(w http.ResponseWriter, r *http.Request) {
	if r.Method == http.MethodGet {
		playlists, err := s.store.UserPlaylists(r.Context())
		if err != nil {
			s.userPlaylistError(w, err)
			return
		}
		writeJSON(w, http.StatusOK, playlists)
		return
	}
	var body userPlaylistBody
	if !decode(w, r, &body) {
		return
	}
	playlist, err := s.store.CreateUserPlaylist(r.Context(), body.Title, body.Description)
	if err != nil {
		s.userPlaylistError(w, err)
		return
	}
	s.libraryChanged()
	writeJSON(w, http.StatusCreated, s.enrichUserPlaylist(playlist))
}

func (s *Server) userPlaylist(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	switch r.Method {
	case http.MethodGet:
		playlist, err := s.store.UserPlaylist(r.Context(), id)
		if err != nil {
			s.userPlaylistError(w, err)
			return
		}
		writeJSON(w, http.StatusOK, s.enrichUserPlaylist(playlist))
	case http.MethodPut:
		var body userPlaylistBody
		if !decode(w, r, &body) {
			return
		}
		playlist, err := s.store.UpdateUserPlaylist(r.Context(), id, body.Title, body.Description)
		if err != nil {
			s.userPlaylistError(w, err)
			return
		}
		s.libraryChanged()
		writeJSON(w, http.StatusOK, s.enrichUserPlaylist(playlist))
	case http.MethodDelete:
		if err := s.store.DeleteUserPlaylist(r.Context(), id); err != nil {
			s.userPlaylistError(w, err)
			return
		}
		s.libraryChanged()
		ok(w)
	}
}

func (s *Server) userPlaylistTracks(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	if r.Method == http.MethodPost {
		var body struct {
			TrackID  string   `json:"trackId"`
			TrackIDs []string `json:"trackIds"`
		}
		if !decode(w, r, &body) {
			return
		}
		if body.TrackIDs == nil {
			body.TrackIDs = []string{body.TrackID}
		} else if body.TrackID != "" || len(body.TrackIDs) == 0 {
			fail(w, 400, "invalid_track", "请提供单曲或批量歌曲 ID")
			return
		}
		if len(body.TrackIDs) > store.MaxUserPlaylistTracks {
			s.userPlaylistError(w, store.ErrUserPlaylistTrackLimit)
			return
		}
		// 全部解析成功后才写入，客户端只提交 ID。
		tracks := make([]model.Track, 0, len(body.TrackIDs))
		seen := make(map[string]bool)
		for _, trackID := range body.TrackIDs {
			if strings.TrimSpace(trackID) == "" {
				fail(w, 400, "invalid_track", "trackId 不能为空")
				return
			}
			if seen[trackID] {
				continue
			}
			seen[trackID] = true
			track, exists := s.libraryTrack(w, r, trackID)
			if !exists {
				return
			}
			tracks = append(tracks, track)
		}
		playlist, err := s.store.AddUserPlaylistTracks(r.Context(), id, tracks)
		if err != nil {
			s.userPlaylistError(w, err)
			return
		}
		s.libraryChanged()
		writeJSON(w, http.StatusOK, s.enrichUserPlaylist(playlist))
		return
	}
	var body struct {
		ExpectedUpdatedAt string   `json:"expectedUpdatedAt"`
		TrackIDs          []string `json:"trackIds"`
	}
	if !decode(w, r, &body) {
		return
	}
	playlist, err := s.store.ReorderUserPlaylistTracks(r.Context(), id, body.TrackIDs, body.ExpectedUpdatedAt)
	if err != nil {
		s.userPlaylistError(w, err)
		return
	}
	s.libraryChanged()
	writeJSON(w, http.StatusOK, s.enrichUserPlaylist(playlist))
}

func (s *Server) removeUserPlaylistTrack(w http.ResponseWriter, r *http.Request) {
	// 删除仅验证已有成员，不要求音源仍在线或目录中仍包含该曲目。
	playlist, err := s.store.RemoveUserPlaylistTrack(r.Context(), r.PathValue("id"), r.PathValue("trackId"))
	if err != nil {
		s.userPlaylistError(w, err)
		return
	}
	s.libraryChanged()
	writeJSON(w, http.StatusOK, s.enrichUserPlaylist(playlist))
}

func (s *Server) userPlaylistError(w http.ResponseWriter, err error) {
	switch {
	case errors.Is(err, sql.ErrNoRows):
		missing(w)
	case errors.Is(err, store.ErrPlaylistConflict):
		fail(w, 409, "playlist_changed", "歌单已发生变化，请重新预览。")
	case errors.Is(err, store.ErrInvalidPlaylistImport), errors.Is(err, store.ErrDAVPlaylistLink):
		fail(w, 400, "invalid_playlist_source", "歌单来源或备份中的更新记录无效。")
	case errors.Is(err, store.ErrInvalidUserPlaylist):
		fail(w, http.StatusBadRequest, "invalid_playlist", err.Error())
	case errors.Is(err, store.ErrInvalidUserPlaylistTrack):
		fail(w, http.StatusBadRequest, "invalid_track", err.Error())
	case errors.Is(err, store.ErrInvalidUserPlaylistOrder):
		fail(w, http.StatusBadRequest, "invalid_playlist_order", err.Error())
	case errors.Is(err, store.ErrUserPlaylistLimit):
		fail(w, http.StatusConflict, "playlist_limit", err.Error())
	case errors.Is(err, store.ErrUserPlaylistTrackLimit):
		fail(w, http.StatusConflict, "playlist_track_limit", err.Error())
	default:
		s.dbError(w, err)
	}
}
