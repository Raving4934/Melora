package localmusic

import (
	"bytes"
	"context"
	"crypto/rand"
	"errors"
	"os"
	"path/filepath"
	"strings"

	"melora/internal/audiotags"
	"melora/internal/model"
	"melora/internal/storage"
)

var ErrRevision = errors.New("歌曲文件已更新，请重新打开编辑器")
var ErrIndexCommit = errors.New("文件已保存，曲库记录更新失败，请重新扫描")

// rename 会改变 ctime。仅对本应用主动保存的版本记录文件与原曲目 ID 的对应关系。
// 编辑令牌仍含 ctime，用于阻止旧窗口覆盖他人的新修改。
func (l *Library) editKey(rel string, info os.FileInfo) string {
	return l.fileKey(rel, info, editInode(info))
}

type Metadata struct {
	Track    Track  `json:"track"`
	Revision string `json:"revision"`
	Lyrics   string `json:"lyrics"`
	Sidecar  bool   `json:"sidecar"`
	Writable bool   `json:"writable"`
}

func (l *Library) Metadata(ctx context.Context, id string) (Metadata, error) {
	item, err := l.find(ctx, id)
	if err != nil {
		return Metadata{}, err
	}
	file, err := l.open(item)
	if err != nil {
		return Metadata{}, err
	}
	defer file.Close()
	ext := strings.ToLower(filepath.Ext(item.rel))
	if ext != ".flac" && ext != ".mp3" && ext != ".m4a" {
		return Metadata{}, audiotags.ErrUnsupported
	}
	raw, timed := embeddedLyrics(file, item.info.Size(), ext)
	if raw == "" {
		raw = timed
	}
	parent, err := storage.OpenRelativeDirectory(l.root, filepath.Dir(item.rel))
	if err != nil {
		return Metadata{}, ErrNotFound
	}
	defer parent.Close()
	name := filepath.Base(item.rel)
	hasSidecar := false
	for range sidecarLyrics(parent, name) {
		hasSidecar = true
		break
	}
	return Metadata{Track: item.track, Revision: l.idFor(item.rel, item.info), Lyrics: raw,
		Sidecar: hasSidecar, Writable: storage.CheckWritableDirectory(parent) == nil && canWriteRecording(parent, name, item.info)}, nil
}

type EditCommit func(context.Context, string, model.Track, func() error) error

func (l *Library) Edit(ctx context.Context, id, revision string, changes audiotags.Changes, commit EditCommit) (Track, error) {
	item, err := l.find(ctx, id)
	if err != nil {
		return Track{}, err
	}
	if l.idFor(item.rel, item.info) != revision {
		return Track{}, ErrRevision
	}
	ext := strings.ToLower(filepath.Ext(item.rel))
	if ext != ".flac" && ext != ".mp3" && ext != ".m4a" {
		return Track{}, audiotags.ErrUnsupported
	}
	parent, err := storage.OpenRelativeDirectory(l.root, filepath.Dir(item.rel))
	if err != nil {
		return Track{}, ErrNotFound
	}
	defer parent.Close()
	name := filepath.Base(item.rel)
	src, err := openRecording(parent, name, item.info)
	if err != nil {
		return Track{}, err
	}
	defer src.Close()
	if !canWriteRecording(parent, name, item.info) {
		return Track{}, os.ErrPermission
	}
	tmp := ".melora-" + rand.Text() + ".tmp"
	dst, err := parent.OpenFile(tmp, os.O_RDWR|os.O_CREATE|os.O_EXCL, 0600)
	if err != nil {
		return Track{}, err
	}
	defer dst.Close()
	installed := false
	defer func() {
		if !installed {
			_ = parent.Remove(tmp)
		}
	}()
	result, err := audiotags.Edit(ctx, src, item.info.Size(), dst, ext[1:], changes)
	if err != nil {
		return Track{}, err
	}
	if err := dst.Chmod(item.info.Mode().Perm()); err != nil {
		return Track{}, err
	}
	if err := dst.Sync(); err != nil {
		return Track{}, err
	}
	staged, err := dst.Stat()
	if err != nil {
		return Track{}, err
	}
	meta, ok := readMetadata(dst, staged.Size(), ext)
	if !ok || staged.Size() != result.Size || !verifyEdit(meta, dst, staged.Size(), ext, changes) {
		return Track{}, audiotags.ErrInvalid
	}
	updated := l.makeEntry(item.rel, ext, item.mime, id, staged, meta)
	l.mu.Lock()
	defer l.mu.Unlock()
	if err := ctx.Err(); err != nil {
		return Track{}, err
	}
	if l.ctx.Err() != nil || !l.hasEntryLocked(id) {
		return Track{}, ErrNotFound
	}
	key := l.editKey(item.rel, staged)
	err = commit(ctx, key, updated.track.Track, func() error {
		if err := ctx.Err(); err != nil {
			return err
		}
		current, err := parent.Lstat(name)
		if err != nil || !sameRecording(item.info, current) {
			return ErrRevision
		}
		stage, err := parent.Lstat(tmp)
		if err != nil || !sameRecording(staged, stage) {
			return ErrRevision
		}
		if err := parent.Rename(tmp, name); err != nil {
			return err
		}
		installed = true
		return nil
	})
	if !installed {
		return Track{}, err
	}
	info, statErr := dst.Stat()
	if statErr != nil {
		return Track{}, ErrIndexCommit
	}
	updated.info = info
	if l.edited == nil {
		l.edited = make(map[string]string)
	}
	delete(l.edited, l.editKey(item.rel, item.info))
	l.edited[key] = id
	l.latest.ignoreRecording(id, revision)
	if _, ok := l.latest.entries[id]; ok || l.latest.changed != nil {
		l.latest.putEntry(updated)
		// 正在刷新的索引可能还没扫到此文件。发布已校验的编辑结果，后续批次会按 ID 去重。
		if !ok {
			l.latest.order = append(l.latest.order, id)
		}
	}
	if l.complete != nil && l.complete != l.latest {
		if _, ok := l.complete.entries[id]; ok {
			l.complete.putEntry(updated)
		}
	}
	if err != nil {
		return updated.track, ErrIndexCommit
	}
	return updated.track, nil
}

func verifyEdit(meta metadata, file *os.File, size int64, ext string, c audiotags.Changes) bool {
	if c.Title != nil && *c.Title != meta.title || c.Artist != nil && *c.Artist != meta.artist || c.Album != nil && *c.Album != meta.album || c.Year != nil && *c.Year != meta.year {
		return false
	}
	if c.Cover != nil {
		data := make([]byte, meta.cover.size)
		if _, err := file.ReadAt(data, meta.cover.offset); err != nil && len(data) > 0 {
			return false
		}
		if meta.cover.unsync {
			data = audiotags.DecodeUnsync(data)
		}
		if !bytes.Equal(*c.Cover, data) {
			return false
		}
	}
	if c.Lyrics != nil {
		raw, timed := embeddedLyrics(file, size, ext)
		if raw != *c.Lyrics || timed != "" {
			return false
		}
	}
	return true
}
