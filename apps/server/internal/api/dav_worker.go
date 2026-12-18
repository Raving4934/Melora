package api

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"sync"
	"time"

	"melora/internal/davsync"
	"melora/internal/store"
)

const (
	davPeriod      = 2 * time.Minute
	davChangeDelay = 15 * time.Second
	davMaxRetry    = 15 * time.Minute
)

type davStatus struct {
	Busy        bool   `json:"busy"`
	Problem     bool   `json:"problem"`
	Message     string `json:"message"`
	LastSync    int64  `json:"lastSync,omitempty"`
	DataVersion string `json:"dataVersion"`
}

// 同一个资料库只有一个同步执行者。锁保护配置切换、调度与本地提交，不跨网络请求。
type davWorker struct {
	cache     *davReadCache
	mu        sync.Mutex
	cancel    context.CancelFunc
	running   context.CancelFunc
	done      chan struct{}
	wake      chan struct{}
	next      time.Time
	retry     time.Duration
	revision  string
	config    *davConfig
	configErr error
	status    davStatus
}

func (s *Server) startDAV() {
	d := &s.dav
	ctx, cancel := context.WithCancel(context.Background())
	d.cancel = cancel
	d.wake = make(chan struct{}, 1)
	d.done = make(chan struct{})
	generation := s.store.DataIdentity().Generation
	stored, saved, err := readDavConfig(s.cfg.DataDir, generation)
	d.configErr = err
	d.markChanged()
	s.configureDAV(stored.Revision, saved)
	go s.davLoop(ctx)
}

func (d *davWorker) stop() {
	d.cancel()
	<-d.done
}

func (d *davWorker) markChanged() {
	d.status.DataVersion = fmt.Sprint(time.Now().UnixNano())
}

func (s *Server) configureDAV(revision string, saved *davConfig) {
	d := &s.dav
	if d.running != nil {
		d.running()
	}
	d.config, d.revision = saved, revision
	d.cache = nil
	d.status = davStatus{DataVersion: d.status.DataVersion}
	d.retry = 0
	d.next = time.Time{}
	if saved != nil {
		_, path := s.davIdentity(*saved)
		if info, err := os.Lstat(path); err == nil && info.Mode().IsRegular() {
			d.status.LastSync = info.ModTime().UnixMilli()
		}
		if saved.Enabled {
			d.schedule(0)
		}
	}
	d.notify()
}

func (d *davWorker) notify() {
	select {
	case d.wake <- struct{}{}:
	default:
	}
}

func (d *davWorker) schedule(delay time.Duration) {
	if delay == 0 {
		d.cache = nil
		d.begin()
	}
	due := time.Now().Add(delay)
	if d.next.IsZero() || due.Before(d.next) {
		d.next = due
		d.notify()
	}
}

func (d *davWorker) begin() {
	d.status.Busy = true
	d.status.Problem = false
	d.status.Message = "正在同步…"
}

func (d *davWorker) changed() {
	d.markChanged()
	if d.config != nil && d.config.Enabled && d.retry == 0 {
		d.schedule(davChangeDelay)
	}
}

func (s *Server) libraryChanged() {
	s.dav.mu.Lock()
	s.dav.changed()
	s.dav.mu.Unlock()
}

func (s *Server) davLoop(ctx context.Context) {
	d := &s.dav
	defer close(d.done)
	for ctx.Err() == nil {
		d.mu.Lock()
		due := d.next
		if due.IsZero() || time.Until(due) > 0 {
			d.mu.Unlock()
			var tick <-chan time.Time
			if !due.IsZero() {
				tick = time.After(time.Until(due))
			}
			select {
			case <-ctx.Done():
				return
			case <-d.wake:
			case <-tick:
			}
			continue
		}
		d.next = time.Time{}
		run, cancel := context.WithTimeout(ctx, 2*time.Minute)
		d.running = cancel
		d.begin()
		cfg, revision := *d.config, d.revision
		var cache *davReadCache
		if cfg.Enabled {
			if d.cache == nil || time.Now().After(d.cache.expires) {
				d.cache = &davReadCache{expires: time.Now().Add(15 * time.Minute)}
			}
			cache = d.cache
		}
		d.mu.Unlock()

		message, err := s.exchangeDAV(run, cfg, revision, cache)
		cancel()
		d.mu.Lock()
		d.running = nil
		if d.revision == revision && ctx.Err() == nil {
			d.status.Busy = false
			d.status.Problem = err != nil
			if err == nil {
				d.status.LastSync = time.Now().UnixMilli()
				d.status.Message = message
				d.retry = 0
				if cfg.Enabled {
					d.schedule(davPeriod)
				}
			} else {
				d.status.Message = davErrorText(err)
				d.cache = nil
				if cfg.Enabled {
					d.retry = min(davMaxRetry, max(30*time.Second, d.retry*2))
					d.next = time.Now().Add(d.retry)
				}
			}
		}
		d.mu.Unlock()
	}
}

// 同一资料库和远端目录跨重启使用相同的设备标识。改密码和开关不重置合并进度。
func (s *Server) davIdentity(cfg davConfig) (string, string) {
	scope := sha256.Sum256([]byte(s.store.DataIdentity().Generation + "\n" + cfg.Server + "\n" + cfg.Account + "\n" + cfg.Folder))
	id := scope[:16]
	id[6] = id[6]&0x0f | 0x50
	id[8] = id[8]&0x3f | 0x80
	device := fmt.Sprintf("%x-%x-%x-%x-%x", id[:4], id[4:6], id[6:8], id[8:10], id[10:])
	return device, filepath.Join(s.cfg.DataDir, ".webdav-records-"+device+".json")
}

var errDavStorage = errors.New("本地同步进度读写失败，请检查数据目录")
var errDavLibrary = errors.New("无法读写本地音乐记录，请稍后重试")

func (s *Server) exchangeDAV(ctx context.Context, cfg davConfig, revision string, cache *davReadCache) (string, error) {
	cfg, err := normalizeDavConfig(cfg, s.localDavServer())
	if err != nil {
		return "", err
	}
	id, path := s.davIdentity(cfg)
	const maxBaseline = davsync.MaxFileBytes
	baseline, err := readDavFile(path, maxBaseline)
	if err != nil && !errors.Is(err, os.ErrNotExist) {
		return "", errDavStorage
	}
	history, err := s.store.HistoryGeneration(ctx)
	if err != nil {
		return "", errDavLibrary
	}
	local, err := s.store.DAVSnapshot(ctx)
	if err != nil {
		return "", errDavLibrary
	}
	base, closeIdle := openDav(cfg)
	defer closeIdle()
	legacy := base.child(cfg.Folder)
	files := legacy.child("records")
	files.writable = true
	files.cache = cache
	result, err := davsync.Sync(ctx, files, legacy, id, local, json.RawMessage(baseline))
	if err != nil {
		return "", err
	}
	if len(result.Baseline) > maxBaseline || len(result.Baseline) == 0 {
		return "", errDavStorage
	}
	d := &s.dav
	d.mu.Lock()
	defer d.mu.Unlock()
	if err := ctx.Err(); err != nil {
		return "", err
	}
	if revision != d.revision {
		return "", context.Canceled
	}
	generation, err := s.store.HistoryGeneration(ctx)
	if err != nil {
		return "", errDavLibrary
	}
	if history != generation {
		delete(result.Incoming, "recents")
		delete(result.Incoming, "recentContainers")
	}
	changed := 0
	if len(result.Incoming) > 0 || len(result.PlaylistUpdates) > 0 {
		changed, err = s.store.MergeDAVRecords(ctx, result.Incoming, result.PlaylistUpdates...)
		if errors.Is(err, store.ErrUserPlaylistLimit) || errors.Is(err, store.ErrUserPlaylistTrackLimit) ||
			errors.Is(err, store.ErrPlaylistConflict) || errors.Is(err, store.ErrInvalidPlaylistImport) {
			return "", err
		}
		if err != nil {
			return "", errDavLibrary
		}
		if changed > 0 {
			d.markChanged()
			s.invalidateRecommendations()
		}
	}
	// 先完成本地事务，失败时保留原进度供幂等重试。无变化的轮询避免重写整个文件。
	if bytes.Equal(baseline, result.Baseline) {
		now := time.Now()
		err = os.Chtimes(path, now, now)
	} else {
		err = atomicDavFile(path, result.Baseline, false)
	}
	if err != nil {
		return "", errDavStorage
	}
	if result.Conflicts > 0 {
		return fmt.Sprintf("已同步，保留 %d 项冲突记录", result.Conflicts), nil
	}
	if changed > 0 || result.Changed {
		return "记录已同步", nil
	}
	return "记录已是最新", nil
}

func davErrorText(err error) string {
	if errors.Is(err, context.DeadlineExceeded) {
		return "WebDAV 连接超时，请稍后重试"
	}
	if errors.Is(err, context.Canceled) {
		return "同步已取消"
	}
	return err.Error()
}
