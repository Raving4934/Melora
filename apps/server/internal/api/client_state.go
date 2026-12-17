package api

import (
	"encoding/json"
	"net/http"
	"slices"
	"strings"

	"melora/internal/model"
	"melora/internal/store"
)

// 只保存展示元数据和队列顺序，拒绝媒体地址、请求头及解析结果。
type clientQueue struct {
	Version      int           `json:"version"`
	Track        *model.Track  `json:"track"`
	Queue        []model.Track `json:"queue"`
	CollectionID *string       `json:"collectionId"`
	TrackIDs     []string      `json:"trackIds"`
	BookQueue    *string       `json:"bookQueue"`
	NextTrackIDs []string      `json:"nextTrackIds"`
}
type clientPlayback struct {
	Version           int     `json:"version"`
	TrackID           *string `json:"trackId"`
	Position          float64 `json:"position"`
	Duration          float64 `json:"duration"`
	Rate              float64 `json:"playbackRate"`
	Quality           string  `json:"quality"`
	Mode              string  `json:"mode"`
	HistoryRecorded   bool    `json:"historyRecorded"`
	HistoryGeneration *int64  `json:"historyGeneration,omitempty"`
}

func validPreferences(prefs map[string]any) bool {
	for key, raw := range prefs {
		var options []string
		switch key {
		case "theme", "playerTheme":
			options = []string{"auto", "dark", "light"}
		case "coverStyle":
			options = []string{"default", "circle", "vinyl"}
		case "badge":
			options = []string{"compact", "icon-label", "split"}
		case "startup":
			options = []string{"/", "/search", "/discover", "/playlists", "/audiobooks", "/local-music", "/library"}
		case "lyricFont":
			options = []string{"small", "standard", "large", "extra-large"}
		case "lyricsCentered", "lyricsBold", "lyricsBlur", "lyricsLift", "wordLyrics", "simulateWordLyrics",
			"preferMaster", "sourceAliases", "showCovers", "autoPlay", "rememberProgress", "clearPlayed":
			if _, ok := raw.(bool); !ok {
				return false
			}
			continue
		default:
			return false
		}
		if value, ok := raw.(string); !ok || !slices.Contains(options, value) {
			return false
		}
	}
	return true
}
func validClientTrack(t model.Track) bool {
	return len(t.ID) > 0 && len(t.ID) <= 600 && t.Title != "" && t.Duration >= 0 && len(t.Qualities) <= 16 && len(t.CatalogQualities) <= 16 && !strings.ContainsAny(t.CoverURL, "?#@")
}
func (s *Server) clientState(w http.ResponseWriter, r *http.Request) {
	if r.Method == http.MethodGet {
		state, err := s.store.ClientState(r.Context())
		if err != nil {
			s.dbError(w, err)
			return
		}
		writeJSON(w, 200, state)
		return
	}
	var input struct {
		Generation  string          `json:"generation"`
		Seed        bool            `json:"seed"`
		Preferences map[string]any  `json:"preferences"`
		QueueKey    string          `json:"queueKey"`
		Queue       *clientQueue    `json:"queue"`
		Playback    *clientPlayback `json:"playback"`
	}
	if !decode(w, r, &input) {
		return
	}
	if input.Generation != s.store.DataIdentity().Generation {
		fail(w, 409, "data_identity_changed", "资料库已切换，请刷新页面")
		return
	}
	invalid := func() { fail(w, 400, "invalid_client_state", "偏好或播放队列格式无效") }
	patch := store.ClientState{QueueKey: input.QueueKey}
	if len(input.Preferences) > 0 {
		if !validPreferences(input.Preferences) {
			invalid()
			return
		}
		patch.Preferences, _ = json.Marshal(input.Preferences)
	}
	if q := input.Queue; q != nil {
		if q.Version != 1 || len(q.Queue) > 200 || len(q.TrackIDs) > 200 || len(q.NextTrackIDs) > 200 || input.Playback == nil || q.Track != nil && !validClientTrack(*q.Track) {
			invalid()
			return
		}
		for _, track := range q.Queue {
			if !validClientTrack(track) {
				invalid()
				return
			}
		}
		patch.Queue, _ = json.Marshal(q)
	}
	if p := input.Playback; p != nil {
		if len(input.QueueKey) != 32 || p.Version != 1 || p.Position < 0 || p.Duration < 0 || p.Rate < 0.5 || p.Rate > 2 || len(p.Quality) > 32 || (p.Mode != "list" && p.Mode != "single" && p.Mode != "shuffle") || (p.TrackID != nil && len(*p.TrackID) > 600) {
			invalid()
			return
		}
		patch.Playback, _ = json.Marshal(p)
	} else if len(input.Preferences) == 0 {
		invalid()
		return
	}
	if err := s.store.UpdateClientState(r.Context(), patch, input.Seed); err != nil {
		s.dbError(w, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}
