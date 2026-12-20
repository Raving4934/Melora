package api

import (
	"errors"
	"net/http"

	"melora/internal/catalog"
	"melora/internal/model"
)

// 酷沃听书目录提供只读发现、排行榜、分类书库和章节分页。
func (s *Server) registerAudiobookRoutes() {
	s.mux.HandleFunc("/api/v1/audiobooks/home", method(s.audiobookHome, "GET"))
	s.mux.HandleFunc("/api/v1/audiobooks/ranks/{tabId}", method(s.audiobookRank, "GET"))
	s.mux.HandleFunc("/api/v1/audiobooks/albums/{id}", method(s.audiobookAlbum, "GET"))
	s.mux.HandleFunc("/api/v1/audiobooks/library/categories", method(s.audiobookLibraryCategories, "GET"))
	s.mux.HandleFunc("/api/v1/audiobooks/library/sorts", method(s.audiobookLibrarySorts, "GET"))
	s.mux.HandleFunc("/api/v1/audiobooks/library", method(s.audiobookLibrary, "GET"))
}
func (s *Server) audiobookHome(w http.ResponseWriter, r *http.Request) {
	if s.live == nil {
		s.liveError(w, catalog.ErrUnsupported)
		return
	}
	home, err := s.live.Catalog.BookHome(r.Context())
	if err != nil {
		s.liveError(w, err)
		return
	}
	for i := range home.Channels {
		for j := range home.Channels[i].Sections {
			items := home.Channels[i].Sections[j].Items
			for k := range items {
				items[k] = s.live.EnrichCollection(items[k])
			}
			home.Channels[i].Sections[j].Items = items
		}
	}
	writeJSON(w, 200, home)
}
func (s *Server) audiobookRank(w http.ResponseWriter, r *http.Request) {
	if s.live == nil {
		s.liveError(w, catalog.ErrUnsupported)
		return
	}
	page := catalogPage(w, r)
	if page == 0 {
		return
	}
	result, err := s.live.Catalog.BookRank(r.Context(), r.PathValue("tabId"), r.URL.Query().Get("tagId"), page)
	if err != nil {
		s.liveError(w, err)
		return
	}
	items := make([]model.Collection, len(result.Items))
	for i, item := range result.Items {
		items[i] = s.live.EnrichCollection(item)
	}
	result.Items = items
	writeJSON(w, 200, result)
}
func (s *Server) audiobookAlbum(w http.ResponseWriter, r *http.Request) {
	if s.live == nil {
		s.liveError(w, catalog.ErrUnsupported)
		return
	}
	page := catalogPage(w, r)
	if page == 0 {
		return
	}
	album, err := s.live.Catalog.BookAlbum(r.Context(), r.PathValue("id"), page)
	if err != nil {
		switch {
		case errors.Is(err, catalog.ErrBookAlbumMissing):
			fail(w, http.StatusNotFound, "book_album_missing", catalog.ErrBookAlbumMissing.Error())
		case errors.Is(err, catalog.ErrBookAlbumRestricted):
			fail(w, http.StatusUnprocessableEntity, "book_album_restricted", catalog.ErrBookAlbumRestricted.Error())
		default:
			s.liveError(w, err)
		}
		return
	}
	album.Collection = s.live.EnrichCollection(album.Collection)
	writeJSON(w, 200, album)
}

func (s *Server) audiobookLibraryCategories(w http.ResponseWriter, r *http.Request) {
	if s.live == nil {
		s.liveError(w, catalog.ErrUnsupported)
		return
	}
	items, err := s.live.Catalog.BookLibraryCategories(r.Context())
	s.writeCatalog(w, map[string][]catalog.BookRankTag{"items": items}, err)
}

func (s *Server) audiobookLibrarySorts(w http.ResponseWriter, r *http.Request) {
	if s.live == nil {
		s.liveError(w, catalog.ErrUnsupported)
		return
	}
	items, err := s.live.Catalog.BookLibrarySorts(r.Context(), r.URL.Query().Get("classifyId"))
	s.writeCatalog(w, map[string][]catalog.BookRankTag{"items": items}, err)
}

func (s *Server) audiobookLibrary(w http.ResponseWriter, r *http.Request) {
	if s.live == nil {
		s.liveError(w, catalog.ErrUnsupported)
		return
	}
	page := catalogPage(w, r)
	if page == 0 {
		return
	}
	query := r.URL.Query()
	result, err := s.live.Catalog.BookLibraryAlbums(r.Context(), query.Get("classifyId"), query.Get("sortId"), page)
	if err != nil {
		s.liveError(w, err)
		return
	}
	for i := range result.Items {
		result.Items[i] = s.live.EnrichCollection(result.Items[i])
	}
	writeJSON(w, 200, result)
}
