package api

import (
	"errors"
	"net/http"
	"strings"

	"melora/internal/catalog"
)

type hotSearchResponse struct {
	Words []catalog.HotWord `json:"words"`
}

func (s *Server) hotSearch(w http.ResponseWriter, r *http.Request) {
	if !liveSource(w, r) {
		return
	}
	if s.live == nil {
		writeJSON(w, http.StatusOK, hotSearchResponse{Words: []catalog.HotWord{}})
		return
	}
	params := r.URL.Query()
	var enabled []string
	if params.Has("enabled") {
		enabled = strings.Split(params.Get("enabled"), ",")
	}
	words, err := s.live.Catalog.HotSearchFor(r.Context(), params.Get("source"), enabled)
	if _, partial := catalog.IsPartial(err); err != nil && !partial {
		if errors.Is(err, catalog.ErrInput) {
			s.liveError(w, err)
			return
		}
		writeJSON(w, http.StatusServiceUnavailable, hotSearchResponse{Words: words})
		return
	}
	s.writeCatalog(w, hotSearchResponse{Words: words}, err)
}
