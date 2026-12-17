package download

import (
	"bytes"
	"context"
	"encoding/binary"
	"errors"
	"io"
	"mime"
	"net/http"
	"slices"
	"strings"
	"sync"
	"sync/atomic"

	"melora/internal/model"
	"melora/internal/netguard"
)

// 浏览器直传只保留格式识别所需的有界前缀，覆盖常见的内嵌封面和 MP4 元数据。
const browserAudioPrefixBytes = 2 << 20

var (
	ErrBrowserRateLimited = errRateLimited
	ErrBrowserAudioSize   = errSize
)

// BrowserAudio 包含已核验的上游正文，Size 为 -1 时上游未声明长度。
// 调用方拥有 Body，传输结束或客户端断开时均须关闭。
type BrowserAudio struct {
	Body        io.ReadCloser
	Size        int64
	Name        string
	ContentType string
}

// OpenBrowserAudio 只接收已解析且获准下载的同曲资源。验证文件头后继续读取同一个响应。
func OpenBrowserAudio(ctx context.Context, track model.Track, info model.PlayInfo, fileNameFormat string) (BrowserAudio, error) {
	client, closeIdle := netguard.NewDownloadClient(nil, nil)
	return openBrowserAudio(ctx, track, info, fileNameFormat, client, closeIdle, defaultMaxBytes)
}

func openBrowserAudio(ctx context.Context, track model.Track, info model.PlayInfo, fileNameFormat string, client *http.Client, closeIdle func(), maximum int64) (result BrowserAudio, err error) {
	// 成功后关闭责任移交给 Body，失败始终关闭已经建立的上游。
	var body io.ReadCloser
	defer func() {
		if result.Body == nil {
			if body != nil {
				_ = body.Close()
			}
			closeIdle()
		}
	}()
	if !track.CanDownload || track.ID == "" || info.TrackID != track.ID || !info.Direct {
		return BrowserAudio{}, errResolve
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, info.URL, nil)
	if err != nil || validateURL(req.URL) != nil {
		return BrowserAudio{}, errUnsafeURL
	}
	req.Header.Set("Accept", "audio/*, application/ogg, application/octet-stream;q=0.5")
	req.Header.Set("Accept-Encoding", "identity")
	resp, err := client.Do(req)
	if err != nil {
		return BrowserAudio{}, browserNetworkError(ctx, err)
	}
	body = resp.Body
	declared, size, err := browserAudioResponse(resp, maximum)
	if err != nil {
		return BrowserAudio{}, err
	}
	readLimit := min(int64(browserAudioPrefixBytes), maximum)
	if size >= 0 {
		readLimit = min(readLimit, size)
	}
	probe := browserAudioProbe{input: body, limit: readLimit}
	total := size
	if total < 0 {
		total = maximum
	}
	extension, err := inspectBrowserAudio(ctx, &probe, total)
	if probe.err != nil {
		if probe.err != io.EOF {
			return BrowserAudio{}, browserNetworkError(ctx, probe.err)
		}
		if size >= 0 && int64(len(probe.data)) != size {
			return BrowserAudio{}, errSize
		}
	}
	if err != nil {
		return BrowserAudio{}, err
	}
	if !matchingMIME(declared, extension) && extension != ".mp3" && extension != ".flac" {
		return BrowserAudio{}, mediaMismatchDiagnostic(declared, extension)
	}
	if !validNameFormat(fileNameFormat) {
		fileNameFormat = "title-artist"
	}
	remaining := maximum
	if size >= 0 {
		remaining = size
	}
	return BrowserAudio{
		Body: &browserAudioStream{
			ctx: ctx, upstream: body, closeIdle: closeIdle, expectedSize: size,
			reader: io.MultiReader(bytes.NewReader(probe.data), body), remaining: remaining,
		},
		Size:        size,
		Name:        baseStem(model.DownloadJob{Track: track, FileNameFormat: fileNameFormat}) + extension,
		ContentType: browserAudioTypes[extension],
	}, nil
}

func browserNetworkError(ctx context.Context, err error) error {
	switch {
	case ctx.Err() != nil:
		return ctx.Err()
	case errors.Is(err, context.DeadlineExceeded):
		return errTimeout
	case errors.Is(err, errUnsafeURL):
		return errUnsafeURL
	case errors.Is(err, errDNS):
		return errDNS
	case errors.Is(err, errRedirect):
		return errRedirect
	default:
		return errNetwork
	}
}

func browserAudioResponse(resp *http.Response, maximum int64) (string, int64, error) {
	switch resp.StatusCode {
	case http.StatusTooManyRequests:
		return "", 0, ErrBrowserRateLimited
	case http.StatusOK, http.StatusPartialContent:
	default:
		return "", 0, errSource
	}
	for _, key := range []string{"Content-Type", "Content-Encoding", "Content-Length", "Content-Range"} {
		if len(resp.Header.Values(key)) > 1 {
			return "", 0, mediaDiagnostic(mediaHeaderDuplicate)
		}
	}
	if encoding := resp.Header.Get("Content-Encoding"); resp.Uncompressed || encoding != "" && !strings.EqualFold(encoding, "identity") {
		return "", 0, mediaDiagnostic(mediaEncodingUnsupported)
	}
	declared := "application/octet-stream"
	if value := resp.Header.Get("Content-Type"); value != "" {
		var err error
		declared, _, err = mime.ParseMediaType(value)
		if err != nil {
			return "", 0, mediaDiagnostic(mediaMIMEInvalid)
		}
	}
	if !allowedMIME(declared) {
		return "", 0, mediaDiagnostic(mediaMIMEUnsupported)
	}
	size := resp.ContentLength
	if size < -1 {
		return "", 0, errSize
	}
	if length := resp.Header.Values("Content-Length"); len(length) == 1 {
		value, valid := decimal(length[0])
		if !valid || size >= 0 && value != size {
			return "", 0, errSize
		}
		size = value
	}
	// 浏览器直传没有第二次请求，206 也必须完整覆盖同一个对象。
	if ranges := resp.Header.Values("Content-Range"); len(ranges) == 1 || resp.StatusCode == http.StatusPartialContent {
		start, end, total, ok := parseContentRange(resp.Header.Get("Content-Range"))
		if !ok || start != 0 || end != total-1 || size >= 0 && size != total {
			return "", 0, errRangeStatus
		}
		size = total
	}
	if size == 0 || size > maximum {
		return "", 0, errSize
	}
	return declared, size, nil
}

var browserAudioTypes = map[string]string{
	".mp3": "audio/mpeg", ".flac": "audio/flac", ".m4a": "audio/mp4",
	".wav": "audio/wav", ".ogg": "audio/ogg", ".aac": "audio/aac",
}

type browserAudioProbe struct {
	input io.Reader
	limit int64
	data  []byte
	err   error
}

// 对前缀内的偏移按需读取，使既有 ReaderAt 音频校验可以在不可 seek 的网络响应上运行。
func (p *browserAudioProbe) bytesAt(offset, size int64) []byte {
	if offset < 0 || offset >= p.limit || size <= 0 || size > p.limit-offset {
		return nil
	}
	end := int(offset + size)
	if old := len(p.data); end > old && p.err == nil {
		p.data = slices.Grow(p.data, end-old)[:end]
		n, err := io.ReadFull(p.input, p.data[old:])
		p.data = p.data[:old+n]
		if err == io.ErrUnexpectedEOF {
			err = io.EOF
		}
		p.err = err
	}
	if offset >= int64(len(p.data)) {
		return nil
	}
	return p.data[int(offset):min(end, len(p.data))]
}

func (p *browserAudioProbe) ReadAt(dst []byte, offset int64) (int, error) {
	n := copy(dst, p.bytesAt(offset, int64(len(dst))))
	if n != len(dst) {
		return n, io.EOF
	}
	return n, nil
}

func inspectBrowserAudio(ctx context.Context, probe *browserAudioProbe, total int64) (string, error) {
	head := probe.bytesAt(0, min(64, total))
	if trimmed := bytes.TrimSpace(head); len(trimmed) > 0 && strings.ContainsRune("<{[", rune(trimmed[0])) {
		return "", mediaDiagnostic(mediaNotAudio)
	}
	if probe.err == io.EOF {
		total = min(total, int64(len(probe.data)))
	}
	extension, offset, err := fileFormat(probe, total)
	if err != nil {
		return "", err
	}
	switch extension {
	case ".mp3", ".flac":
		return extension, confirmMedia(ctx, probe, total, extension)
	case ".ogg":
		header := probe.bytesAt(offset, min(total-offset, 28+255))
		if oggAudioSpec(header) != nil {
			return extension, nil
		}
	case ".aac":
		header := probe.bytesAt(offset, min(total-offset, 2*8191))
		if hasADTSFrames(header) {
			return extension, nil
		}
	case ".wav":
		if browserWaveAudio(probe, offset, total) {
			return extension, nil
		}
	case ".m4a":
		if browserMP4Audio(probe, offset, total) {
			return extension, nil
		}
	}
	return "", mediaDiagnostic(mediaStructureInvalid)
}

func browserWaveAudio(probe *browserAudioProbe, start, total int64) bool {
	header := probe.bytesAt(start, 12)
	if len(header) != 12 {
		return false
	}
	end := start + 8 + int64(binary.LittleEndian.Uint32(header[4:8]))
	if end > total {
		return false
	}
	format := false
	for offset, count := start+12, 0; end-offset >= 8 && count < 256; count++ {
		chunk := probe.bytesAt(offset, 8)
		if len(chunk) != 8 {
			return false
		}
		size := int64(binary.LittleEndian.Uint32(chunk[4:8]))
		if size+(size&1) > end-offset-8 {
			return false
		}
		switch string(chunk[:4]) {
		case "fmt ":
			data := probe.bytesAt(offset+8, min(size, 64))
			if pcmAudioSpec(data) == nil {
				return false
			}
			format = true
		case "data":
			return format && size > 0 && len(probe.bytesAt(offset+8, 1)) == 1
		}
		offset += 8 + size + (size & 1)
	}
	return false
}

type browserMP4Box struct {
	kind    string
	payload int64
	end     int64
}

func readBrowserMP4Box(probe *browserAudioProbe, start, end int64) (browserMP4Box, bool) {
	if end-start < 8 {
		return browserMP4Box{}, false
	}
	header := probe.bytesAt(start, 8)
	if len(header) != 8 {
		return browserMP4Box{}, false
	}
	kind := string(header[4:8])
	size := uint64(binary.BigEndian.Uint32(header[:4]))
	head := int64(8)
	switch size {
	case 0:
		size = uint64(end - start)
	case 1:
		wide := probe.bytesAt(start+8, 8)
		if len(wide) != 8 {
			return browserMP4Box{}, false
		}
		size = binary.BigEndian.Uint64(wide)
		head = 16
	}
	if size < uint64(head) || size > uint64(end-start) {
		return browserMP4Box{}, false
	}
	return browserMP4Box{kind: kind, payload: start + head, end: start + int64(size)}, true
}

func findBrowserMP4Box(probe *browserAudioProbe, start, end int64, kind string) (browserMP4Box, bool) {
	for count := 0; start < end && count < 256; count++ {
		box, ok := readBrowserMP4Box(probe, start, end)
		if !ok {
			break
		}
		if box.kind == kind {
			return box, true
		}
		start = box.end
	}
	return browserMP4Box{}, false
}

func browserMP4Audio(probe *browserAudioProbe, start, total int64) bool {
	// ftyp 的通用 MP4 品牌也可以承载视频，必须先看到真正的音频轨声明与非空 mdat。
	moov, ok := findBrowserMP4Box(probe, start, total, "moov")
	if !ok || moov.end > probe.limit {
		return false
	}
	mdat, ok := findBrowserMP4Box(probe, start, total, "mdat")
	if !ok || mdat.payload >= mdat.end || len(probe.bytesAt(mdat.payload, 1)) != 1 {
		return false
	}
	audio := false
	for offset, count := moov.payload, 0; offset < moov.end; count++ {
		if count >= 256 {
			return false
		}
		box, ok := readBrowserMP4Box(probe, offset, moov.end)
		if !ok {
			return false
		}
		offset = box.end
		if box.kind != "trak" {
			continue
		}
		media, ok := findBrowserMP4Box(probe, box.payload, box.end, "mdia")
		if !ok {
			return false
		}
		handler, ok := findBrowserMP4Box(probe, media.payload, media.end, "hdlr")
		if !ok || handler.end-handler.payload < 24 {
			return false
		}
		header := probe.bytesAt(handler.payload, 12)
		if len(header) != 12 || header[0] != 0 || string(header[8:12]) == "vide" {
			return false
		}
		audio = audio || string(header[8:12]) == "soun"
	}
	return audio
}

type browserAudioStream struct {
	ctx          context.Context
	reader       io.Reader
	upstream     io.ReadCloser
	closeIdle    func()
	remaining    int64
	expectedSize int64
	terminal     error
	closeOnce    sync.Once
	closed       atomic.Bool
	closeErr     error
}

func (s *browserAudioStream) Read(dst []byte) (int, error) {
	if s.terminal != nil {
		return 0, s.terminal
	}
	if s.closed.Load() {
		return 0, io.ErrClosedPipe
	}
	if len(dst) == 0 {
		return 0, nil
	}
	if err := s.ctx.Err(); err != nil {
		return s.finish(0, err)
	}
	if s.remaining == 0 {
		var extra [1]byte
		n, err := s.reader.Read(extra[:])
		if n != 0 {
			return s.finish(0, errSize)
		}
		return s.finish(0, err)
	}
	n, err := s.reader.Read(dst[:min(int64(len(dst)), s.remaining)])
	s.remaining -= int64(n)
	if err == io.EOF && s.expectedSize >= 0 && s.remaining != 0 {
		err = errSize
	}
	return s.finish(n, err)
}

func (s *browserAudioStream) finish(n int, err error) (int, error) {
	if err == nil {
		return n, nil
	}
	if err != io.EOF && !errors.Is(err, errSize) {
		if s.expectedSize >= 0 && errors.Is(err, io.ErrUnexpectedEOF) {
			err = errSize
		} else {
			err = browserNetworkError(s.ctx, err)
		}
	}
	s.terminal = err
	_ = s.Close()
	return n, err
}

func (s *browserAudioStream) Close() error {
	s.closeOnce.Do(func() {
		s.closed.Store(true)
		if err := s.upstream.Close(); err != nil {
			s.closeErr = browserNetworkError(s.ctx, err)
		}
		s.closeIdle()
	})
	return s.closeErr
}
