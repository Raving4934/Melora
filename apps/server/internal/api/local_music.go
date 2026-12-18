package api

import (
	"archive/zip"
	"errors"
	"fmt"
	"io"
	"mime"
	"net/http"
	"os"
	"strings"
	"time"

	"melora/internal/localmusic"
	"melora/internal/model"
)

const localMusicPath = "/api/v1/local-music"
const localMusicBatchLimit = 100

func (s *Server) registerLocalMusicRoutes() {
	s.mux.HandleFunc(localMusicPath+"/settings", method(s.localMusicSettings, http.MethodGet, http.MethodPatch))
	s.mux.HandleFunc(localMusicPath+"/directories", method(s.musicDirectories, http.MethodGet))
	s.mux.HandleFunc(localMusicPath, method(s.listLocalMusic, http.MethodGet))
	s.mux.HandleFunc(localMusicPath+"/matches", method(s.localPlaybackMatches, http.MethodPost))
	s.mux.HandleFunc(localMusicPath+"/{id}", method(s.getLocalMusic, http.MethodGet))
	s.mux.HandleFunc(localMusicPath+"/{id}/lyrics", method(s.localLyrics, http.MethodGet))
	s.mux.HandleFunc(localMusicPath+"/{id}/match", method(s.localMatch, http.MethodGet))
	s.mux.HandleFunc(localMusicPath+"/{id}/audio", method(s.localMusicAudio, http.MethodGet, http.MethodHead))
	s.mux.HandleFunc(localMusicPath+"/{id}/cover", method(s.localMusicCover, http.MethodGet))
	s.mux.HandleFunc(localMusicPath+"/delete", method(s.deleteLocalMusic, http.MethodPost))
	s.mux.HandleFunc(localMusicPath+"/download", method(s.downloadLocalMusic, http.MethodPost))
	if s.gatewayMode() {
		s.mux.HandleFunc(localMusicPath+"/open-file", method(s.openFNOSMusicFile, http.MethodPost))
		s.mux.HandleFunc(localMusicPath+"/{id}/file-path", method(s.fnosMusicFilePath, http.MethodGet))
	}
}

// 搜索和歌单只需要曲库中的不透明 ID 和实测规格，文件名和目录不随匹配结果返回。
type localPlaybackMatch struct {
	ID        string           `json:"id"`
	AudioSpec *model.AudioSpec `json:"audioSpec,omitempty"`
}

func (s *Server) localPlaybackMatches(w http.ResponseWriter, r *http.Request) {
	var body struct {
		Tracks []model.Track `json:"tracks"`
	}
	if !decode(w, r, &body) {
		return
	}
	if len(body.Tracks) == 0 || len(body.Tracks) > localMusicBatchLimit {
		fail(w, http.StatusBadRequest, "invalid_tracks", "每次可匹配 1 到 100 首歌曲")
		return
	}
	result := struct {
		Matches  map[string]localPlaybackMatch `json:"matches"`
		Scanning bool                          `json:"scanning,omitempty"`
	}{Matches: make(map[string]localPlaybackMatch)}
	settings, library := s.musicSnapshot()
	if library == nil || !settings.Enabled || !settings.PreferLocal {
		writeJSON(w, http.StatusOK, result)
		return
	}
	if ready, scanning := library.MatchIndexStatus(); !ready {
		result.Scanning = scanning
		writeJSON(w, http.StatusOK, result)
		return
	}
	for _, song := range body.Tracks {
		switch song.ProviderID {
		case "kw", "kg", "wy", "tx", "mg":
		default:
			continue
		}
		if song.BookAlbumID != "" || !strings.HasPrefix(song.ID, song.ProviderID+":") ||
			strings.HasPrefix(song.ID, "kw:book_") || len(song.ID) > 256 || song.Duration < 0 || song.Duration > 86400 {
			continue
		}
		if local, ok := library.MatchSong(song); ok {
			result.Matches[song.ID] = localPlaybackMatch{ID: local.ID, AudioSpec: local.AudioSpec}
		}
	}
	writeJSON(w, http.StatusOK, result)
}

func localMusicStream(r *http.Request) bool {
	return r.Method == http.MethodPost && r.URL.Path == localMusicPath+"/download" ||
		(r.Method == http.MethodGet || r.Method == http.MethodHead) &&
			strings.HasPrefix(r.URL.Path, localMusicPath+"/") && strings.HasSuffix(r.URL.Path, "/audio")
}

func (s *Server) listLocalMusic(w http.ResponseWriter, r *http.Request) {
	_, library := s.musicSnapshot()
	query := r.URL.Query()
	refresh := query.Get("refresh") == "1"
	if query.Get("progressive") == "1" {
		page := localmusic.Page{Tracks: []localmusic.Track{}}
		if library != nil {
			var err error
			page, err = library.Page(r.Context(), query.Get("cursor"), refresh)
			if err != nil {
				localMusicFailure(w, err)
				return
			}
		}
		writeJSON(w, http.StatusOK, struct {
			Configured bool `json:"configured"`
			localmusic.Page
		}{library != nil, page})
		return
	}
	tracks := []localmusic.Track{}
	if library != nil {
		var err error
		tracks, err = library.List(r.Context(), refresh)
		if err != nil {
			localMusicFailure(w, err)
			return
		}
	}
	writeJSON(w, http.StatusOK, struct {
		Configured bool               `json:"configured"`
		Tracks     []localmusic.Track `json:"tracks"`
	}{library != nil, tracks})
}

func localMusicFailure(w http.ResponseWriter, err error) {
	if errors.Is(err, localmusic.ErrNotFound) {
		missing(w)
		return
	}
	fail(w, http.StatusInternalServerError, "local_music_unavailable", "暂时无法读取本地音乐目录")
}

func (s *Server) getLocalMusic(w http.ResponseWriter, r *http.Request) {
	_, library := s.musicSnapshot()
	if library == nil {
		missing(w)
		return
	}
	track, _, file, err := library.Open(r.Context(), r.PathValue("id"))
	if err != nil {
		localMusicFailure(w, err)
		return
	}
	file.Close()
	writeJSON(w, http.StatusOK, track)
}

func (s *Server) localMusicAudio(w http.ResponseWriter, r *http.Request) {
	_, library := s.musicSnapshot()
	if library == nil {
		missing(w)
		return
	}
	track, mediaType, file, err := library.Open(r.Context(), r.PathValue("id"))
	if err != nil {
		localMusicFailure(w, err)
		return
	}
	defer file.Close()
	w.Header().Set("Cache-Control", "no-store")
	w.Header().Set("X-Content-Type-Options", "nosniff")
	w.Header().Set("Content-Type", mediaType)
	var content io.ReadSeeker = file
	if r.URL.Query().Get("download") == "1" {
		w.Header().Set("Content-Disposition", attachmentName(track.FileName))
	} else if mediaType == "audio/flac" {
		content = localmusic.FLACPlayback(file, track.Size)
	}
	stream := newAudioStreamWriter(w)
	defer stream.clearDeadline()
	http.ServeContent(stream, r, track.FileName, time.UnixMilli(track.ModifiedAt), content)
}

func (s *Server) localMusicCover(w http.ResponseWriter, r *http.Request) {
	_, library := s.musicSnapshot()
	if library == nil {
		missing(w)
		return
	}
	data, mediaType, err := library.Cover(r.Context(), r.PathValue("id"))
	if err != nil {
		localMusicFailure(w, err)
		return
	}
	w.Header().Set("Cache-Control", "private, max-age=300")
	w.Header().Set("Content-Type", mediaType)
	w.Header().Set("X-Content-Type-Options", "nosniff")
	_, _ = w.Write(data)
}

func localMusicIDs(w http.ResponseWriter, r *http.Request) ([]string, bool) {
	var input struct {
		IDs []string `json:"ids"`
	}
	if !decode(w, r, &input) {
		return nil, false
	}
	if len(input.IDs) == 0 || len(input.IDs) > localMusicBatchLimit {
		fail(w, http.StatusBadRequest, "invalid_local_tracks", "请选择 1–100 首本地歌曲")
		return nil, false
	}
	seen := make(map[string]bool, len(input.IDs))
	for _, id := range input.IDs {
		if !localmusic.ValidID(id) || seen[id] {
			fail(w, http.StatusBadRequest, "invalid_local_tracks", "本地歌曲 ID 无效或重复")
			return nil, false
		}
		seen[id] = true
	}
	return input.IDs, true
}

func (s *Server) deleteLocalMusic(w http.ResponseWriter, r *http.Request) {
	_, library := s.musicSnapshot()
	if library == nil {
		missing(w)
		return
	}
	ids, ok := localMusicIDs(w, r)
	if !ok {
		return
	}
	deleted, failed := []string{}, []string{}
	for _, id := range ids {
		if err := library.Delete(r.Context(), id); err == nil {
			deleted = append(deleted, id)
		} else {
			failed = append(failed, id)
		}
	}
	writeJSON(w, http.StatusOK, struct {
		Deleted []string `json:"deleted"`
		Failed  []string `json:"failed"`
	}{deleted, failed})
}

func (s *Server) downloadLocalMusic(w http.ResponseWriter, r *http.Request) {
	_, library := s.musicSnapshot()
	if library == nil {
		missing(w)
		return
	}
	ids, ok := localMusicIDs(w, r)
	if !ok {
		return
	}
	type item struct {
		track localmusic.Track
		file  *os.File
	}
	items := make([]item, 0, len(ids))
	defer func() {
		for _, entry := range items {
			entry.file.Close()
		}
	}()
	for _, id := range ids {
		track, _, file, err := library.Open(r.Context(), id)
		if err != nil {
			localMusicFailure(w, err)
			return
		}
		items = append(items, item{track, file})
	}
	w.Header().Set("Content-Type", "application/zip")
	w.Header().Set("Cache-Control", "no-store")
	w.Header().Set("Content-Disposition", attachmentName("melora-local-music.zip"))
	stream := newAudioStreamWriter(w)
	defer stream.clearDeadline()
	archive := zip.NewWriter(stream)
	for i, entry := range items {
		// 序号消除同名冲突。ZIP 条目只使用文件名，兼容 Windows 解压路径。
		name := strings.NewReplacer(":", "_", "<", "_", ">", "_", "\"", "_", "|", "_", "?", "_", "*", "_").Replace(entry.track.FileName)
		header := &zip.FileHeader{Name: fmt.Sprintf("%03d %s", i+1, name), Method: zip.Store}
		header.SetModTime(time.UnixMilli(entry.track.ModifiedAt))
		dst, err := archive.CreateHeader(header)
		if err != nil {
			panic(http.ErrAbortHandler)
		}
		if _, err := io.CopyN(dst, entry.file, entry.track.Size); err != nil {
			panic(http.ErrAbortHandler)
		}
	}
	if err := archive.Close(); err != nil {
		panic(http.ErrAbortHandler)
	}
}

func attachmentName(name string) string {
	return mime.FormatMediaType("attachment", map[string]string{"filename": name})
}

type audioStreamWriter struct {
	http.ResponseWriter
	controller *http.ResponseController
}

func newAudioStreamWriter(w http.ResponseWriter) *audioStreamWriter {
	return &audioStreamWriter{w, http.NewResponseController(w)}
}

func (w *audioStreamWriter) Write(data []byte) (int, error) {
	_ = w.controller.SetWriteDeadline(time.Now().Add(responseWriteTimeout))
	return w.ResponseWriter.Write(data)
}

func (w *audioStreamWriter) clearDeadline() { _ = w.controller.SetWriteDeadline(time.Time{}) }
