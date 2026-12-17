package api

import (
	"context"
	"net/http"
	"strings"
	"time"

	"melora/internal/catalog"
)

func (s *Server) localLyrics(w http.ResponseWriter, r *http.Request) {
	_, library := s.musicSnapshot()
	if library == nil {
		missing(w)
		return
	}
	raw, timed, source, err := library.Lyrics(r.Context(), r.PathValue("id"))
	if err != nil {
		localMusicFailure(w, err)
		return
	}
	lines := catalog.ParseLocalLyrics(timed)
	if len(lines) == 0 {
		lines = catalog.ParseLocalLyrics(raw)
	}
	plain := ""
	if len(lines) == 0 {
		plain = strings.TrimSpace(strings.TrimPrefix(raw, "\ufeff"))
	}
	writeJSON(w, 200, struct {
		catalog.Lyrics
		Plain string `json:"plain,omitempty"`
	}{catalog.Lyrics{Lines: lines, Source: source}, plain})
}

func (s *Server) localMatch(w http.ResponseWriter, r *http.Request) {
	settings, library := s.musicSnapshot()
	if library == nil {
		missing(w)
		return
	}
	// 和安卓一样，歌词匹配独立于元数据补全。关闭补全时仍可查找当前录音的歌词。
	lyrics := r.URL.Query().Get("purpose") == "lyrics"
	if (!settings.AutoComplete && !lyrics) || s.live == nil {
		writeJSON(w, 200, nil)
		return
	}
	track, _, file, err := library.Open(r.Context(), r.PathValue("id"))
	if err != nil {
		localMusicFailure(w, err)
		return
	}
	file.Close()
	ctx, cancel := context.WithTimeout(r.Context(), 6*time.Second)
	defer cancel()
	match, ok := s.live.Catalog.LocalMatch(ctx, track.Track)
	if !ok {
		writeJSON(w, 200, nil)
		return
	}
	match.CoverURL = catalog.NormalizeCoverURL(match.CoverURL)
	writeJSON(w, 200, match)
}
