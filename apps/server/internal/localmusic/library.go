// Package localmusic 索引管理员授权目录中的本地音乐。
package localmusic

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"

	"melora/internal/audiotags"
	"melora/internal/model"
	"melora/internal/storage"
)

var ErrNotFound = errors.New("本地歌曲不存在或已更改")

type Track struct {
	model.Track
	Size       int64            `json:"size"`
	ModifiedAt int64            `json:"modifiedAt"`
	FileName   string           `json:"fileName"`
	Folder     string           `json:"folder,omitempty"`
	AudioSpec  *model.AudioSpec `json:"audioSpec,omitempty"`
}

type entry struct {
	track Track
	song  songIdentity
	rel   string
	info  os.FileInfo
	mime  string
	cover picture
}

type Library struct {
	root     *os.Root
	settings model.LocalMusicSettings
	ctx      context.Context
	cancel   context.CancelFunc
	mu       sync.Mutex
	latest   *scanIndex
	complete *scanIndex
	edited   map[string]string
}

// New 接管已经通过授权校验的目录句柄，避免按路径二次打开。
func New(root *os.Root, settings model.LocalMusicSettings, edited map[string]string) *Library {
	ctx, cancel := context.WithCancel(context.Background())
	return &Library{root: root, settings: settings, edited: edited, ctx: ctx, cancel: cancel}
}

func (l *Library) Close() error {
	l.mu.Lock()
	defer l.mu.Unlock()
	l.cancel()
	return l.root.Close()
}

func (l *Library) fileKey(rel string, info os.FileInfo, version string) string {
	identity := fmt.Sprintf("%s\x00%s\x00%d\x00%d\x00%s", filepath.Clean(l.root.Name()), filepath.ToSlash(rel),
		info.Size(), info.ModTime().UnixNano(), version)
	hash := sha256.Sum256([]byte(identity))
	return hex.EncodeToString(hash[:])
}

func (l *Library) idFor(rel string, info os.FileInfo) string {
	return "local:" + l.fileKey(rel, info, fileVersion(info))
}

func (l *Library) indexedID(rel string, info os.FileInfo) string {
	id := l.idFor(rel, info)
	l.mu.Lock()
	defer l.mu.Unlock()
	if len(l.edited) > 0 {
		if stable := l.edited[l.editKey(rel, info)]; stable != "" {
			return stable
		}
	}
	return id
}

func ValidID(id string) bool {
	if len(id) != len("local:")+64 || !strings.HasPrefix(id, "local:") {
		return false
	}
	for _, char := range id[len("local:"):] {
		if !(char >= '0' && char <= '9' || char >= 'a' && char <= 'f') {
			return false
		}
	}
	return true
}

func sameRecording(previous, current os.FileInfo) bool {
	return safeAudioFile(current) && os.SameFile(previous, current) &&
		previous.Size() == current.Size() && previous.ModTime().Equal(current.ModTime()) &&
		fileVersion(previous) == fileVersion(current)
}

// find 查找已发布的歌曲。冷启动恢复队列时只等待该歌曲所在的批次。
func (l *Library) find(ctx context.Context, id string) (entry, error) {
	if !ValidID(id) {
		return entry{}, ErrNotFound
	}
	if err := ctx.Err(); err != nil {
		return entry{}, err
	}
	// 音频流只在查找条目时限制等待时间，已开启的播放流不受影响。
	if _, bounded := ctx.Deadline(); !bounded {
		var cancel context.CancelFunc
		ctx, cancel = context.WithTimeout(ctx, 15*time.Second)
		defer cancel()
	}
	l.mu.Lock()
	if l.ctx.Err() != nil {
		l.mu.Unlock()
		return entry{}, ErrNotFound
	}
	index := l.latest
	if index == nil || (l.complete == nil && index.err != nil) {
		index = l.startScanLocked()
	}
	for {
		if l.ctx.Err() != nil || index.removed[removedRecording{id: id}] {
			l.mu.Unlock()
			return entry{}, ErrNotFound
		}
		if item, ok := index.entries[id]; ok {
			l.mu.Unlock()
			return item, nil
		}
		if l.complete != nil && l.complete != index {
			if item, ok := l.complete.entries[id]; ok {
				l.mu.Unlock()
				return item, nil
			}
		}
		changed := index.changed
		if changed == nil {
			err := index.err
			l.mu.Unlock()
			if err != nil {
				return entry{}, err
			}
			return entry{}, ErrNotFound
		}
		l.mu.Unlock()
		if err := l.waitForScan(ctx, changed); err != nil {
			return entry{}, err
		}
		l.mu.Lock()
	}
}

func (l *Library) Open(ctx context.Context, id string) (Track, string, *os.File, error) {
	item, err := l.find(ctx, id)
	if err != nil {
		return Track{}, "", nil, err
	}
	file, err := l.open(item)
	return item.track, item.mime, file, err
}

// TrackByFile 只查已通过音乐目录授权且符合曲库索引规则的文件。
func (l *Library) TrackByFile(ctx context.Context, parent *os.Root, name string) (Track, error) {
	if !filepath.IsLocal(name) || filepath.Base(name) != name || mediaTypes[strings.ToLower(filepath.Ext(name))] == "" {
		return Track{}, ErrNotFound
	}
	rel, err := filepath.Rel(l.root.Name(), filepath.Join(parent.Name(), name))
	if err != nil || rel == "." || !filepath.IsLocal(rel) {
		return Track{}, ErrNotFound
	}
	info, err := parent.Lstat(name)
	if err != nil || !safeAudioFile(info) {
		return Track{}, ErrNotFound
	}
	item, err := l.find(ctx, l.indexedID(rel, info))
	if err != nil {
		return Track{}, err
	}
	if item.rel != rel || !sameRecording(item.info, info) {
		return Track{}, ErrNotFound
	}
	file, err := l.open(item)
	if err != nil {
		return Track{}, err
	}
	file.Close()
	return item.track, nil
}

// FilePath 重新授权并核对当前文件，避免把失效的索引路径交给飞牛。
func (l *Library) FilePath(ctx context.Context, id string, openParent func(string) (*os.Root, error)) (string, error) {
	item, err := l.find(ctx, id)
	if err != nil {
		return "", err
	}
	path := filepath.Join(l.root.Name(), item.rel)
	parent, err := openParent(filepath.Dir(path))
	if err != nil {
		return "", ErrNotFound
	}
	defer parent.Close()
	info, err := parent.Lstat(filepath.Base(path))
	if err != nil || filepath.Clean(parent.Name()) != filepath.Dir(path) || !sameRecording(item.info, info) || l.ctx.Err() != nil {
		return "", ErrNotFound
	}
	return path, nil
}

func (l *Library) Cover(ctx context.Context, id string) ([]byte, string, error) {
	item, err := l.find(ctx, id)
	if err != nil {
		return nil, "", err
	}
	if item.cover.size == 0 {
		return nil, "", ErrNotFound
	}
	file, err := l.open(item)
	if err != nil {
		return nil, "", err
	}
	defer file.Close()
	data := make([]byte, item.cover.size)
	if _, err := file.ReadAt(data, item.cover.offset); err != nil {
		return nil, "", ErrNotFound
	}
	if item.cover.unsync {
		data = audiotags.DecodeUnsync(data)
	}
	if mime := pictureMIME(data); mime != "" {
		return data, mime, nil
	}
	return nil, "", ErrNotFound
}

func (l *Library) Delete(ctx context.Context, id string) error {
	item, err := l.find(ctx, id)
	if err != nil {
		return err
	}
	l.mu.Lock()
	defer l.mu.Unlock()
	if err := ctx.Err(); err != nil {
		return err
	}
	if l.ctx.Err() != nil || !l.hasEntryLocked(id) {
		return ErrNotFound
	}
	parent, err := storage.OpenRelativeDirectory(l.root, filepath.Dir(item.rel))
	if err != nil {
		return ErrNotFound
	}
	defer parent.Close()
	name := filepath.Base(item.rel)
	info, err := parent.Lstat(name)
	if err != nil || !sameRecording(item.info, info) {
		return ErrNotFound
	}
	if err := unlinkFile(parent, name); err != nil {
		return err
	}
	l.removeRecordingLocked(item, true)
	return nil
}

func (l *Library) forgetRecording(item entry) {
	l.mu.Lock()
	defer l.mu.Unlock()
	l.removeRecordingLocked(item, false)
}

func (l *Library) open(item entry) (*os.File, error) {
	parent, err := storage.OpenRelativeDirectory(l.root, filepath.Dir(item.rel))
	if err != nil {
		if errors.Is(err, os.ErrNotExist) {
			l.forgetRecording(item)
		}
		return nil, ErrNotFound
	}
	defer parent.Close()
	name := filepath.Base(item.rel)
	current, err := parent.Lstat(name)
	if err == nil && !sameRecording(item.info, current) || errors.Is(err, os.ErrNotExist) {
		l.forgetRecording(item)
		return nil, ErrNotFound
	}
	if err != nil {
		return nil, ErrNotFound
	}
	return openRecording(parent, name, item.info)
}

func openRecording(parent *os.Root, name string, expected os.FileInfo) (*os.File, error) {
	file, err := openFile(parent, name)
	if err != nil {
		return nil, ErrNotFound
	}
	actual, err := file.Stat()
	if err != nil || !sameRecording(expected, actual) {
		file.Close()
		return nil, ErrNotFound
	}
	return file, nil
}
