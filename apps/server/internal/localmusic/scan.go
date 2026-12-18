package localmusic

import (
	"context"
	"crypto/rand"
	"errors"
	"io"
	"os"
	"path/filepath"
	"slices"
	"strconv"
	"strings"
	"time"
	"unicode/utf8"

	"melora/internal/model"
	"melora/internal/storage"
)

const (
	scanBatchSize = 64
	pageSize      = 200
	firstPageWait = 70 * time.Millisecond
)

// scanIndex 的状态由 Library.mu 保护。changed 为 nil 表示扫描已结束。
type scanIndex struct {
	generation string
	entries    map[string]entry
	songs      map[songKey][]string
	order      []string
	removed    map[removedRecording]bool
	scanned    int
	changed    chan struct{}
	done       chan struct{}
	err        error
}

type removedRecording struct {
	id       string
	revision string // 为空时是主动删除，整个曲目不应在当前扫描中再次发布。
}

type Page struct {
	Tracks   []Track `json:"tracks"`
	Cursor   string  `json:"cursor"`
	Pending  bool    `json:"pending"` // 客户端还需读取下一批，含已完成索引的分页。
	Scanning bool    `json:"scanning"`
	Scanned  int     `json:"scanned"`
	Indexed  int     `json:"indexed"`
	Reset    bool    `json:"reset,omitempty"`
}

func (l *Library) startScanLocked() *scanIndex {
	index := &scanIndex{
		generation: rand.Text(), entries: map[string]entry{},
		changed: make(chan struct{}), done: make(chan struct{}),
	}
	l.latest = index
	go l.scan(index, l.complete)
	return index
}

func (l *Library) waitForScan(ctx context.Context, ready <-chan struct{}) error {
	select {
	case <-ctx.Done():
		return ctx.Err()
	case <-l.ctx.Done():
		return ErrNotFound
	case <-ready:
		return nil
	}
}

func (l *Library) List(ctx context.Context, refresh bool) ([]Track, error) {
	l.mu.Lock()
	if l.ctx.Err() != nil {
		l.mu.Unlock()
		return nil, ErrNotFound
	}
	index := l.complete
	if index == nil || refresh {
		index = l.latest
		if index == nil || index.changed == nil {
			index = l.startScanLocked()
		}
	}
	l.mu.Unlock()
	if err := l.waitForScan(ctx, index.done); err != nil {
		return nil, err
	}
	l.mu.Lock()
	if l.ctx.Err() != nil {
		l.mu.Unlock()
		return nil, ErrNotFound
	}
	if index.err != nil {
		l.mu.Unlock()
		return nil, index.err
	}
	items := make([]entry, 0, len(index.entries))
	for _, item := range index.entries {
		items = append(items, item)
	}
	l.mu.Unlock()

	// 渐进扫描按文件系统读取顺序发布，完整快照保持原有的路径排序。
	slices.SortFunc(items, func(a, b entry) int { return comparePath(a.rel, b.rel) })
	tracks := make([]Track, 0, len(items))
	for _, item := range items {
		tracks = append(tracks, item.track)
	}
	return tracks, nil
}

func comparePath(a, b string) int {
	for i := range min(len(a), len(b)) {
		switch {
		case a[i] == b[i]:
		case a[i] == filepath.Separator:
			return -1
		case b[i] == filepath.Separator:
			return 1
		default:
			return int(a[i]) - int(b[i])
		}
	}
	return len(a) - len(b)
}

// Page 通过游标增量读取单次扫描，期间不持有锁访问磁盘。
func (l *Library) Page(ctx context.Context, cursor string, refresh bool) (Page, error) {
	l.mu.Lock()
	if l.ctx.Err() != nil {
		l.mu.Unlock()
		return Page{}, ErrNotFound
	}
	index := l.latest
	if index == nil || (cursor == "" && index.changed == nil && (refresh || index.err != nil)) {
		index = l.startScanLocked()
	}
	if cursor == "" && index.changed != nil && len(index.order) == 0 {
		changed := index.changed
		l.mu.Unlock()
		wait, cancel := context.WithTimeout(ctx, firstPageWait)
		err := l.waitForScan(wait, changed)
		cancel()
		if err != nil && !errors.Is(err, context.DeadlineExceeded) {
			return Page{}, err
		}
		l.mu.Lock()
	}
	defer l.mu.Unlock()
	if l.ctx.Err() != nil {
		return Page{}, ErrNotFound
	}
	if err := ctx.Err(); err != nil {
		return Page{}, err
	}
	if index.err != nil {
		return Page{}, index.err
	}
	offset := 0
	page := Page{Scanned: index.scanned, Indexed: len(index.entries)}
	if cursor != "" {
		generation, rawOffset, _ := strings.Cut(cursor, ":")
		start, err := strconv.Atoi(rawOffset)
		if generation != index.generation || err != nil || start < 0 || start > len(index.order) {
			page.Reset = true
		} else {
			offset = start
		}
	}
	end := min(offset+pageSize, len(index.order))
	page.Tracks = make([]Track, 0, end-offset)
	for _, id := range index.order[offset:end] {
		if item, ok := index.entries[id]; ok {
			page.Tracks = append(page.Tracks, item.track)
		}
	}
	page.Cursor = index.generation + ":" + strconv.Itoa(end)
	page.Scanning = index.changed != nil
	page.Pending = page.Scanning || end < len(index.order)
	return page, nil
}

func (l *Library) hasEntryLocked(id string) bool {
	if _, ok := l.latest.entries[id]; ok {
		return true
	}
	if l.complete != nil {
		_, ok := l.complete.entries[id]
		return ok
	}
	return false
}

func (l *Library) removeRecordingLocked(item entry, deleted bool) {
	id := item.track.ID
	for _, index := range []*scanIndex{l.latest, l.complete} {
		if index != nil {
			if current, ok := index.entries[id]; ok && (deleted || sameRecording(item.info, current.info)) {
				index.removeEntry(id)
			}
		}
	}
	var revision string
	if !deleted {
		revision = l.idFor(item.rel, item.info)
	}
	l.latest.ignoreRecording(id, revision)
}

func (index *scanIndex) ignoreRecording(id, revision string) {
	if index.changed == nil {
		return
	}
	if index.removed == nil {
		index.removed = make(map[removedRecording]bool)
	}
	index.removed[removedRecording{id, revision}] = true
}

func (index *scanIndex) putEntry(item entry) {
	id := item.track.ID
	index.removeEntry(id)
	index.entries[id] = item
	if key := item.song.key; key.title != "" {
		if index.songs == nil {
			index.songs = make(map[songKey][]string)
		}
		index.songs[key] = append(index.songs[key], id)
	}
}

func (index *scanIndex) removeEntry(id string) {
	item, ok := index.entries[id]
	if !ok {
		return
	}
	delete(index.entries, id)
	key := item.song.key
	if ids := index.songs[key]; len(ids) <= 1 {
		delete(index.songs, key)
	} else if i := slices.Index(ids, id); i >= 0 {
		index.songs[key] = slices.Delete(ids, i, i+1)
	}
}

func (l *Library) publish(index *scanIndex, items []entry, scanned int) {
	l.mu.Lock()
	defer l.mu.Unlock()
	if l.ctx.Err() != nil {
		return
	}
	for _, item := range items {
		id := item.track.ID
		if _, exists := index.entries[id]; exists || index.removed[removedRecording{id: id}] {
			continue
		}
		if len(index.removed) > 0 && index.removed[removedRecording{id, l.idFor(item.rel, item.info)}] {
			continue
		}
		index.putEntry(item)
		index.order = append(index.order, id)
	}
	index.scanned += scanned
	close(index.changed)
	index.changed = make(chan struct{})
}

func (l *Library) scan(index, previous *scanIndex) {
	batch := make([]entry, 0, scanBatchSize)
	scanned, first := 0, true
	lastBatch := time.Now()
	flush := func() {
		l.publish(index, batch, scanned)
		first = first && len(batch) == 0
		clear(batch)
		batch = batch[:0]
		scanned = 0
		lastBatch = time.Now()
	}
	err := l.walkFiles(func(parent *os.Root, relative string, item os.DirEntry) {
		ext := strings.ToLower(filepath.Ext(item.Name()))
		mediaType, audio := mediaTypes[ext]
		if !audio || !item.Type().IsRegular() {
			return
		}
		scanned++
		if track, ok := l.readTrack(parent, relative, ext, mediaType, previous); ok {
			batch = append(batch, track)
		}
		if (first && len(batch) != 0) || scanned >= scanBatchSize || time.Since(lastBatch) >= 30*time.Millisecond {
			flush()
		}
	})
	if scanned != 0 {
		flush()
	}
	l.mu.Lock()
	defer l.mu.Unlock()
	if err == nil {
		err = l.ctx.Err()
	}
	index.err = err
	if err == nil {
		l.complete = index
	}
	index.removed = nil
	close(index.changed)
	index.changed = nil
	close(index.done)
}

// walkFiles 分批读目录，单个大目录不必读完和排序后才能开始识别歌曲。
func (l *Library) walkFiles(visit func(*os.Root, string, os.DirEntry)) error {
	directories := []string{"."}
	for len(directories) > 0 {
		last := len(directories) - 1
		folder := directories[last]
		directories[last] = ""
		directories = directories[:last]
		err := l.walkDirectory(folder, func(parent *os.Root, item os.DirEntry) {
			name := item.Name()
			if !utf8.ValidString(name) || strings.ContainsAny(name, "\\\x00\r\n") {
				return
			}
			relative := filepath.Join(folder, name)
			if item.IsDir() {
				directories = append(directories, relative)
			} else {
				visit(parent, relative, item)
			}
		})
		if err != nil && (folder == "." || l.ctx.Err() != nil) {
			return err
		}
	}
	return nil
}

func (l *Library) walkDirectory(folder string, visit func(*os.Root, os.DirEntry)) error {
	if err := l.ctx.Err(); err != nil {
		return err
	}
	parent, err := storage.OpenRelativeDirectory(l.root, folder)
	if err != nil {
		return err
	}
	defer parent.Close()
	dir, err := parent.Open(".")
	if err != nil {
		return err
	}
	defer dir.Close()
	for {
		items, err := dir.ReadDir(scanBatchSize)
		for _, item := range items {
			if err := l.ctx.Err(); err != nil {
				return err
			}
			visit(parent, item)
		}
		if errors.Is(err, io.EOF) {
			return nil
		}
		if err != nil {
			return err
		}
	}
}

func (l *Library) readTrack(parent *os.Root, relative, ext, mediaType string, previous *scanIndex) (entry, bool) {
	name := filepath.Base(relative)
	info, err := parent.Lstat(name)
	if err != nil || !safeAudioFile(info) {
		return entry{}, false
	}
	if l.settings.ExcludeSmall && info.Size() > 0 && info.Size() < 1<<20 {
		return entry{}, false
	}
	id := l.indexedID(relative, info)
	if previous != nil {
		l.mu.Lock()
		old, ok := previous.entries[id]
		l.mu.Unlock()
		if ok && sameRecording(old.info, info) {
			return old, true
		}
	}
	file, err := openRecording(parent, name, info)
	if err != nil {
		return entry{}, false
	}
	meta, valid := readMetadata(file, info.Size(), ext)
	file.Close()
	if !valid || (l.settings.ExcludeShort && meta.duration > 0 && meta.duration < 60) {
		return entry{}, false
	}
	return l.makeEntry(relative, ext, mediaType, id, info, meta), true
}

func (l *Library) makeEntry(relative, ext, mediaType, id string, info os.FileInfo, meta metadata) entry {
	name := filepath.Base(relative)
	if meta.title == "" {
		meta.title = name[:len(name)-len(ext)]
	}
	folder := filepath.ToSlash(filepath.Dir(relative))
	if folder == "." {
		folder = ""
	}
	track := Track{
		Track: model.Track{
			ID: id, ProviderID: "local", Title: meta.title, Artist: meta.artist, Album: meta.album,
			Duration: int(meta.duration), Year: meta.year, CanDownload: true, Qualities: []string{},
		},
		Size: info.Size(), ModifiedAt: info.ModTime().UnixMilli(), FileName: name, Folder: folder, AudioSpec: meta.spec,
	}
	if meta.cover.size > 0 {
		track.CoverURL = "/api/v1/local-music/" + id + "/cover"
		if id != l.idFor(relative, info) {
			track.CoverURL += "/" + strconv.FormatInt(info.ModTime().UnixNano(), 36)
		}
	}
	return entry{track: track, song: identifySong(track.Track), rel: relative, info: info, mime: mediaType, cover: meta.cover}
}
