package api

import (
	"errors"
	"io/fs"
	"net/http"
	"strings"
	"syscall"

	"melora/internal/audiotags"
	"melora/internal/localmusic"
)

type localMetadataPatch struct {
	Revision string  `json:"revision"`
	Title    *string `json:"title"`
	Artist   *string `json:"artist"`
	Album    *string `json:"album"`
	Year     *int    `json:"year"`
	Lyrics   *string `json:"lyrics"`
	Cover    *[]byte `json:"cover"`
	CoverURL string  `json:"coverUrl"`
}

func (s *Server) localMetadata(w http.ResponseWriter, r *http.Request) {
	_, library := s.musicSnapshot()
	if library == nil {
		missing(w)
		return
	}
	id := r.PathValue("id")
	if r.Method == http.MethodGet {
		data, err := library.Metadata(r.Context(), id)
		if err != nil {
			editFailure(w, err)
			return
		}
		writeJSON(w, http.StatusOK, data)
		return
	}
	var p localMetadataPatch
	if !decode(w, r, &p) {
		return
	}
	if !localmusic.ValidID(p.Revision) || !localmusic.ValidID(id) || (p.Cover != nil && p.CoverURL != "") ||
		(p.Title == nil && p.Artist == nil && p.Album == nil && p.Year == nil && p.Lyrics == nil && p.Cover == nil && p.CoverURL == "") {
		fail(w, 400, "invalid_metadata", "请选择要修改的字段并重新读取文件信息")
		return
	}
	for _, text := range []*string{p.Title, p.Artist, p.Album} {
		if text != nil {
			*text = strings.TrimSpace(*text)
			if len(*text) > 512 {
				fail(w, 400, "invalid_metadata", "标签内容过长，请缩短歌曲名、歌手或专辑")
				return
			}
		}
	}
	if p.Title != nil && *p.Title == "" {
		fail(w, 400, "invalid_metadata", "歌曲名不能为空")
		return
	}
	if p.Lyrics != nil && len(*p.Lyrics) > 256<<10 {
		fail(w, 400, "invalid_metadata", "歌词不能超过 256 KiB")
		return
	}
	if p.CoverURL != "" {
		if len(p.CoverURL) > 2048 {
			fail(w, 400, "invalid_cover", "封面地址过长")
			return
		}
		image, _, err := s.covers.Get(r.Context(), p.CoverURL)
		if err != nil {
			fail(w, 422, "invalid_cover", "未能读取该封面，请更换图片或保留原封面")
			return
		}
		p.Cover = &image
	}
	if p.Cover != nil && len(*p.Cover) > 4<<20 {
		fail(w, 400, "invalid_cover", "封面不能超过 4 MiB")
		return
	}
	track, err := library.Edit(r.Context(), id, p.Revision, audiotags.Changes{Title: p.Title, Artist: p.Artist, Album: p.Album, Year: p.Year, Cover: p.Cover, Lyrics: p.Lyrics}, s.store.CommitLocalEdit)
	if err != nil {
		editFailure(w, err)
		return
	}
	writeJSON(w, 200, track)
}

func editFailure(w http.ResponseWriter, err error) {
	switch {
	case errors.Is(err, localmusic.ErrNotFound), errors.Is(err, localmusic.ErrRevision):
		fail(w, 409, "local_music_changed", "文件已变更，请刷新曲库后重新编辑")
	case errors.Is(err, fs.ErrPermission), errors.Is(err, syscall.EROFS):
		fail(w, 403, "music_read_only", "歌曲或目录没有写入权限，请检查飞牛授权或挂载设置")
	case errors.Is(err, audiotags.ErrUnsupported):
		fail(w, 422, "tag_unsupported", "此文件的标签结构暂不支持写入，仅支持 MP3、FLAC 和 M4A")
	case errors.Is(err, audiotags.ErrInvalid), errors.Is(err, audiotags.ErrLimit):
		fail(w, 422, "invalid_metadata", "无法验证标签，请检查音频、年份、歌词和封面格式。原文件未更改")
	case errors.Is(err, localmusic.ErrIndexCommit):
		fail(w, 500, "music_index_changed", localmusic.ErrIndexCommit.Error())
	case errors.Is(err, syscall.ENOSPC):
		fail(w, 507, "music_full", "写入需要临时空间，请检查目录可用容量")
	default:
		fail(w, 500, "tag_write_failed", "无法保存歌曲，请检查文件及目录权限")
	}
}
