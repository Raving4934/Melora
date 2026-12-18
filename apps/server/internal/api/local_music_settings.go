package api

import (
	"context"
	"encoding/json"
	"net/http"

	"melora/internal/localmusic"
	"melora/internal/model"
)

func (s *Server) musicDirectories(w http.ResponseWriter, r *http.Request) {
	listDirectories(w, r, s.cfg.AuthorizedMusicRoots(), s.cfg.OpenMusicDirectory, nil)
}

func (s *Server) openMusicLibrary(settings *model.LocalMusicSettings, selecting bool) (*localmusic.Library, error) {
	if settings.Root == "" || (!settings.Enabled && !selecting) {
		return nil, nil
	}
	root, directory, err := s.cfg.OpenMusicDirectory(settings.Root)
	if err != nil {
		// 旧目录撤权时允许启动、关闭功能或重选。主动选择无效目录时保留原设置。
		if selecting {
			return nil, err
		}
		s.logger.Warn("本地音乐目录不可用，请检查授权或重新选择目录")
		return nil, nil
	}
	settings.Root = directory.CanonicalPath
	if !settings.Enabled {
		root.Close()
		return nil, nil
	}
	edited, err := s.store.LocalMusicEdits()
	if err != nil {
		root.Close()
		return nil, err
	}
	return localmusic.New(root, *settings, edited), nil
}

func (s *Server) loadLocalMusic() error {
	// 首次使用已有曲库时不改变收录范围。之后即便用户清空了目录，也以数据库为准。
	initial := model.LocalMusicSettings{PreferLocal: true, ExcludeShort: true, ExcludeSmall: true}
	if root := s.cfg.MusicRoot; root != "" {
		initial = model.LocalMusicSettings{PreferLocal: true, Enabled: true, Root: root}
	}
	settings, err := s.store.LocalMusicSettings(context.Background(), initial)
	if err != nil {
		return err
	}
	s.musicSettings = settings
	s.localMusic, err = s.openMusicLibrary(&s.musicSettings, false)
	return err
}

func (s *Server) musicSnapshot() (model.LocalMusicSettings, *localmusic.Library) {
	s.musicMu.Lock()
	defer s.musicMu.Unlock()
	return s.musicSettings, s.localMusic
}

// 只关闭旧索引的根句柄。已打开的音频流可继续读取，新请求只访问当前目录。
func (s *Server) replaceMusicLibrary(next *localmusic.Library) {
	if s.localMusic != nil {
		_ = s.localMusic.Close()
	}
	s.localMusic = next
}

func (s *Server) localMusicSettings(w http.ResponseWriter, r *http.Request) {
	var patch map[string]json.RawMessage
	if r.Method == http.MethodPatch {
		if !decode(w, r, &patch) {
			return
		}
		if len(patch) == 0 {
			fail(w, 400, "invalid_settings", "请提供要修改的设置")
			return
		}
	}
	s.musicMu.Lock()
	defer s.musicMu.Unlock()
	if patch != nil {
		next := s.musicSettings
		fields := map[string]any{
			"autoComplete": &next.AutoComplete,
			"preferLocal":  &next.PreferLocal,
			"enabled":      &next.Enabled,
			"root":         &next.Root,
			"excludeSmall": &next.ExcludeSmall,
			"excludeShort": &next.ExcludeShort,
		}
		for key, value := range patch {
			if field := fields[key]; field == nil || string(value) == "null" || json.Unmarshal(value, field) != nil {
				fail(w, 400, "invalid_settings", "本地音乐设置项或值无效")
				return
			}
		}
		// 联网补全和优先播放本地歌曲都无需重建目录索引。
		reindex := patch["root"] != nil || next.Enabled != s.musicSettings.Enabled ||
			next.ExcludeShort != s.musicSettings.ExcludeShort || next.ExcludeSmall != s.musicSettings.ExcludeSmall
		var library *localmusic.Library
		var err error
		if reindex {
			library, err = s.openMusicLibrary(&next, patch["root"] != nil)
		}
		if err != nil {
			status, _ := storageFailure(err)
			fail(w, status, "invalid_music_root", err.Error())
			return
		}
		if err := s.store.SaveLocalMusicSettings(r.Context(), next); err != nil {
			if library != nil {
				library.Close()
			}
			s.dbError(w, err)
			return
		}
		s.musicSettings = next
		if reindex {
			s.replaceMusicLibrary(library)
		}
	}
	writeJSON(w, http.StatusOK, struct {
		model.LocalMusicSettings
		Configured bool `json:"configured"`
		FNOS       bool `json:"fnos"`
	}{s.musicSettings, s.localMusic != nil, s.gatewayMode()})
}
