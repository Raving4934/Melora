package api

import (
	"context"
	"errors"
	"net/http"
	"os"
	"path/filepath"
	"strings"

	"melora/internal/localmusic"
)

func (s *Server) openFNOSMusicFile(w http.ResponseWriter, r *http.Request) {
	var input struct {
		Path string `json:"path"`
	}
	if !decode(w, r, &input) {
		return
	}
	if !filepath.IsAbs(input.Path) || filepath.Clean(input.Path) != input.Path ||
		len(input.Path) > 4096 || strings.ContainsAny(input.Path, "\x00\r\n") {
		fail(w, http.StatusBadRequest, "invalid_file_path", "飞牛文件路径无效")
		return
	}
	_, library := s.musicSnapshot()
	if library == nil {
		fail(w, http.StatusConflict, "music_directory_required", "请先在本地音乐设置中启用曲库并选择音乐目录")
		return
	}
	parent, _, err := s.cfg.OpenMusicDirectory(filepath.Dir(input.Path))
	if err != nil {
		fnosMusicFileNotFound(w)
		return
	}
	defer parent.Close()
	track, err := library.TrackByFile(r.Context(), parent, filepath.Base(input.Path))
	if err != nil {
		if errors.Is(err, localmusic.ErrNotFound) {
			fnosMusicFileNotFound(w)
		} else if errors.Is(err, context.DeadlineExceeded) {
			fail(w, http.StatusGatewayTimeout, "music_scan_timeout", "曲库尚未找到该文件，请刷新本地歌曲后再打开")
		} else {
			localMusicFailure(w, err)
		}
		return
	}
	writeJSON(w, http.StatusOK, track)
}

func fnosMusicFileNotFound(w http.ResponseWriter) {
	fail(w, http.StatusNotFound, "music_file_not_indexed", "本地曲库中未找到这个文件，请检查目录授权和筛选条件后刷新曲库")
}

func (s *Server) fnosMusicFilePath(w http.ResponseWriter, r *http.Request) {
	_, library := s.musicSnapshot()
	if library == nil {
		missing(w)
		return
	}
	path, err := library.FilePath(r.Context(), r.PathValue("id"), func(path string) (*os.Root, error) {
		root, _, err := s.cfg.OpenMusicDirectory(path)
		return root, err
	})
	if err != nil {
		localMusicFailure(w, err)
		return
	}
	// 只在打开飞牛文件详情时返回经过授权的路径。普通曲目和播放记录不包含该字段。
	writeJSON(w, http.StatusOK, struct {
		Path string `json:"path"`
	}{Path: path})
}
