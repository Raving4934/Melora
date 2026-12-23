package api

import (
	"archive/zip"
	"context"
	"errors"
	"fmt"
	"io"
	"mime"
	"net/http"
	"strconv"
	"strings"
	"time"

	"melora/internal/catalog"
	"melora/internal/download"
	"melora/internal/model"
	"melora/internal/provider"
)

type browserAudioOpener func(context.Context, model.Track, model.PlayInfo, string) (download.BrowserAudio, error)

var errNotDownloadable = errors.New("此曲目不支持下载")
var errAudioUnavailable = errors.New("暂时无法获取音频，请更换音质或音源后重试")

// 只接收曲目 ID。每首歌重新核对服务端目录、音源能力和下载授权，媒体仅保留在当前请求中。
func (s *Server) browserTrack(ctx context.Context, id, quality string, settings model.Settings, batch bool) (download.BrowserAudio, error) {
	var empty download.BrowserAudio
	var track model.Track
	var info model.PlayInfo
	var err error
	if s.live != nil {
		if err = s.live.RequireSourceForTrack(id, settings.AutoSwitchSource, false); err != nil {
			return empty, err
		}
		track, err = s.live.Track(ctx, id)
		if err != nil {
			return empty, err
		}
	} else {
		var ok bool
		track, ok = s.demo.Track(id)
		if !ok {
			return empty, catalog.ErrNotFound
		}
	}
	if !track.CanDownload || track.ID != id && model.TrackKey(track) != id {
		return empty, errNotDownloadable
	}
	if s.live != nil {
		chosen, e := s.live.ValidateQuality(track, quality)
		if batch && errors.Is(e, provider.ErrQuality) {
			chosen, e = s.live.ValidateQuality(track, "standard")
		}
		if e != nil {
			return empty, e
		}
		info, err = s.live.ResolveWithOptions(ctx, track, chosen, provider.ResolveOptions{AutoSwitch: settings.AutoSwitchSource})
	} else {
		if batch {
			quality = "standard"
		}
		info, err = s.demo.PlayInfo(id, quality)
		if err != nil {
			return empty, provider.ErrQuality
		}
	}
	if err != nil {
		return empty, err
	}
	audio, err := s.openAudio(ctx, track, info, settings.FileNameFormat)
	if errors.Is(err, download.ErrBrowserRateLimited) || errors.Is(err, download.ErrBrowserAudioSize) {
		return empty, err
	}
	if err != nil {
		return empty, errAudioUnavailable
	}
	return audio, nil
}

func (s *Server) browserDownload(w http.ResponseWriter, r *http.Request) {
	var input struct {
		Tracks  []string `json:"trackIds"`
		Quality string   `json:"quality"`
	}
	if !decode(w, r, &input) {
		return
	}
	if len(input.Tracks) == 0 || len(input.Tracks) > 500 || len(input.Quality) > 32 {
		fail(w, 400, "invalid_selection", "请一次选择 1 到 500 首歌曲和有效的音质")
		return
	}
	seen := make(map[string]bool, len(input.Tracks))
	for _, id := range input.Tracks {
		if id == "" || len(id) > 200 || seen[id] || strings.ContainsAny(id, "/\\\r\n\x00") {
			fail(w, 400, "invalid_track", "曲目编号无效或重复")
			return
		}
		seen[id] = true
	}
	if !s.activeProvider(w, r) {
		return
	}
	settings, err := s.store.Settings(r.Context())
	if err != nil {
		s.dbError(w, err)
		return
	}
	if input.Quality == "" {
		input.Quality = settings.DefaultQuality
	}
	select {
	case s.browserSlots <- struct{}{}:
		defer func() { <-s.browserSlots }()
	default:
		fail(w, 429, "download_busy", "当前下载较多，请稍后重试")
		return
	}
	// 有界长响应，不使用普通 JSON 请求的 15 秒期限。断开连接会立即取消目录、脚本和媒体读取。
	ctx, cancel := context.WithTimeout(r.Context(), 30*time.Minute)
	defer cancel()
	controller := http.NewResponseController(w)
	if deadline, ok := ctx.Deadline(); ok && controller.SetWriteDeadline(deadline) == nil {
		defer controller.SetWriteDeadline(time.Time{})
	}
	w.Header().Set("Cache-Control", "no-store")
	w.Header().Set("X-Accel-Buffering", "no")
	batch := len(input.Tracks) > 1
	var archive *zip.Writer
	var missed []string
	for index, id := range input.Tracks {
		if ctx.Err() != nil {
			break
		}
		audio, err := s.browserTrack(ctx, id, input.Quality, settings, batch)
		if err != nil {
			if errors.Is(err, download.ErrBrowserRateLimited) {
				if archive == nil {
					fail(w, 429, "source_rate_limited", "音源请求过于频繁，请稍后重试")
					return
				}
				missed = append(missed, fmt.Sprintf("音源限流，第 %d 首起未下载，请稍后重试。", index+1))
				break
			}
			if batch && (archive != nil || index+1 < len(input.Tracks)) {
				missed = append(missed, fmt.Sprintf("第 %d 首（%s）", index+1, id))
				continue
			}
			switch {
			case errors.Is(err, errNotDownloadable):
				fail(w, 403, "download_not_allowed", err.Error())
			case errors.Is(err, download.ErrBrowserAudioSize):
				fail(w, 413, "invalid_audio_size", "音频大小异常或超过下载限制")
			case errors.Is(err, errAudioUnavailable):
				fail(w, 502, "audio_unavailable", err.Error())
			default:
				s.liveError(w, err)
			}
			return
		}
		if !batch {
			w.Header().Set("Content-Disposition", mime.FormatMediaType("attachment", map[string]string{"filename": audio.Name}))
			w.Header().Set("Content-Type", audio.ContentType)
			if audio.Size > 0 {
				w.Header().Set("Content-Length", strconv.FormatInt(audio.Size, 10))
			}
			streamBrowserAudio(w, audio)
			return
		}
		if archive == nil {
			w.Header().Set("Content-Type", "application/zip")
			w.Header().Set("Content-Disposition", `attachment; filename="Melora.zip"`)
			archive = zip.NewWriter(w)
		}
		// 序号区分同名歌曲，并保留选择顺序。音频已压缩，直接存储。
		file, err := archive.CreateHeader(&zip.FileHeader{Name: fmt.Sprintf("%03d %s", index+1, audio.Name), Method: zip.Store})
		if err != nil {
			audio.Body.Close()
			panic(http.ErrAbortHandler)
		}
		streamBrowserAudio(file, audio)
	}
	if ctx.Err() != nil {
		panic(http.ErrAbortHandler)
	}
	if len(missed) > 0 {
		note, err := archive.Create("未下载.txt")
		if err != nil {
			panic(http.ErrAbortHandler)
		}
		if _, err = io.WriteString(note, strings.Join(missed, "\r\n")); err != nil {
			panic(http.ErrAbortHandler)
		}
	}
	if archive.Close() != nil {
		panic(http.ErrAbortHandler)
	}
}

func streamBrowserAudio(dst io.Writer, a download.BrowserAudio) {
	defer a.Body.Close()
	n, err := io.Copy(dst, a.Body)
	// 已发送响应头，不能向音频追加 JSON 或让浏览器把截断的文件当作完成。
	if err != nil || n == 0 || a.Size >= 0 && n != a.Size {
		panic(http.ErrAbortHandler)
	}
}
