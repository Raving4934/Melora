package catalog

import (
	"bytes"
	"context"
	"encoding/json"
	"melora/internal/model"
	"strings"
	"sync"
	"time"
)

// MetadataStore 是可选的私有目录缓存；不可用时仍可正常请求真实上游，不缓存失败或媒体地址。
type MetadataStore interface {
	CatalogMetadata(context.Context, string) (model.CatalogMetadata, error)
	// 成功提交后将 items 更新为实际写入的合并结果。
	SaveCatalogMetadata(context.Context, []model.CatalogMetadata) error
}
type metadataEntry struct {
	payload     []byte
	expires     time.Time
	bookAlbumID string
}

func (e metadataEntry) decode() (model.CatalogMetadata, bool) {
	var item model.CatalogMetadata
	decoder := json.NewDecoder(bytes.NewReader(e.payload))
	decoder.UseNumber()
	err := decoder.Decode(&item)
	return item, err == nil
}

type metadataMemory struct {
	mu      sync.Mutex
	entries map[string]metadataEntry
	order   []string
	bytes   int
}

func (m *metadataMemory) put(snapshot model.CatalogMetadata) {
	if snapshot.Track.ID == "" || snapshot.Track.Title == "" || !strings.HasPrefix(snapshot.Track.ID, snapshot.Track.ProviderID+":") {
		return
	}
	snapshot.Track.CanDownload = false
	snapshot.Track.Qualities = []string{}
	if key := model.TrackKey(snapshot.Track); key != snapshot.Track.ID {
		m.putAt(key, snapshot)
	}
	m.putAt(snapshot.Track.ID, snapshot)
}
func (m *metadataMemory) putAt(id string, snapshot model.CatalogMetadata) {
	payload, err := json.Marshal(snapshot)
	if err != nil {
		return
	}
	now := time.Now()
	entry := metadataEntry{payload: payload, expires: now.Add(24 * time.Hour), bookAlbumID: snapshot.Track.BookAlbumID}
	m.mu.Lock()
	defer m.mu.Unlock()
	if m.entries == nil {
		m.entries = make(map[string]metadataEntry)
	}
	old, exists := m.entries[id]
	if exists && now.Before(old.expires) &&
		(!snapshot.HasCompleteMusicInfo() || old.bookAlbumID != "" || entry.bookAlbumID != "") {
		if previous, ok := old.decode(); ok {
			merged, keepAge := model.MergeCatalogMetadata(previous, snapshot)
			entry.payload, err = json.Marshal(merged)
			entry.bookAlbumID = merged.Track.BookAlbumID
			if keepAge {
				entry.expires = old.expires
			}
		}
	}
	if err != nil || len(entry.payload) > 32<<10 {
		return
	}
	if exists {
		m.bytes -= len(old.payload)
	} else {
		m.order = append(m.order, id)
	}
	m.entries[id] = entry
	m.bytes += len(entry.payload)
	for len(m.entries) > 4000 || m.bytes > 16<<20 {
		old := m.order[0]
		m.order = m.order[1:]
		m.bytes -= len(m.entries[old].payload)
		delete(m.entries, old)
	}
}
func (m *metadataMemory) get(id string) (model.CatalogMetadata, bool) {
	m.mu.Lock()
	entry, ok := m.entries[id]
	m.mu.Unlock()
	if !ok || time.Now().After(entry.expires) {
		return model.CatalogMetadata{}, false
	}
	return entry.decode()
}
func (r *Registry) SetMetadataStore(store MetadataStore) { r.metadataStore = store }
func (r *Registry) cachedMetadata(ctx context.Context, id string, needsMusicInfo bool) (model.CatalogMetadata, bool) {
	current, cached := r.metadata.get(id)
	// 旧客户端可能按裸 RID 命中章节。持久层可能另有同号歌曲，
	// 只有精确命中的成员才可直接复用内存结果。
	if cached && model.TrackKey(current.Track) == id && (current.HasCompleteMusicInfo() || len(current.MusicInfo) == 0 && !needsMusicInfo) {
		return current, true
	}
	if r.metadataStore != nil {
		item, err := r.metadataStore.CatalogMetadata(ctx, id)
		if err == nil && (item.Track.ID == id || model.TrackKey(item.Track) == id) && strings.HasPrefix(id, item.Track.ProviderID+":") {
			if cached {
				item, _ = model.MergeCatalogMetadata(item, current)
			}
			r.metadata.put(item)
			return item, true
		}
	}
	return current, cached
}
func adapterMetadata(a Adapter, id string) (model.CatalogMetadata, bool) {
	switch a := a.(type) {
	case *WY:
		return a.metadata.get(id)
	case *TX:
		return a.metadata.get(id)
	case *KW:
		return a.metadata.get(id)
	case *KG:
		return a.metadata.get(id)
	case *MG:
		return a.metadata.get(id)
	}
	return model.CatalogMetadata{}, false
}
func (r *Registry) rememberTracks(ctx context.Context, tracks []model.Track) {
	snapshots := make([]model.CatalogMetadata, 0, min(len(tracks), 1000))
	for _, track := range tracks {
		a, err := r.byID(track.ID)
		if err != nil || track.ProviderID == "" {
			continue
		}
		item, ok := adapterMetadata(a, model.TrackKey(track))
		if !ok || track.BookAlbumID != "" && item.Track.BookAlbumID != track.BookAlbumID {
			item = model.CatalogMetadata{Track: track}
		}
		snapshots = append(snapshots, item)
		if len(snapshots) == 1000 {
			break
		}
	}
	r.rememberMetadata(ctx, snapshots)
}

func (r *Registry) rememberMetadata(ctx context.Context, snapshots []model.CatalogMetadata) {
	if r.metadataStore != nil && len(snapshots) > 0 {
		_ = r.metadataStore.SaveCatalogMetadata(ctx, snapshots)
	}
	for _, item := range snapshots {
		r.metadata.put(item)
	}
}

// RefineChapter 按 RID 补齐脚本缺少的章节资料，只接纳与已核实父书一致的记录。
func (r *Registry) RefineChapter(ctx context.Context, chapter model.Track, music map[string]any) (model.CatalogMetadata, bool) {
	current := model.CatalogMetadata{Track: chapter, MusicInfo: music}
	client, ok := r.adapters[chapter.ProviderID].(*KW)
	if !ok || chapter.BookAlbumID == "" || current.HasCompleteMusicInfo() {
		return model.CatalogMetadata{}, false
	}
	detail, err := client.kwSongInfo(ctx, chapter.ID)
	if err != nil || detail.MusicInfo["albumId"] != chapter.BookAlbumID {
		return model.CatalogMetadata{}, false
	}
	detail.Track.BookAlbumID = chapter.BookAlbumID
	item, _ := model.MergeCatalogMetadata(current, detail)
	track := item.Track
	if !(chapter.Artist == "" && track.Artist != "" || chapter.Album == "" && track.Album != "" ||
		chapter.Duration <= 0 && track.Duration > 0) {
		return model.CatalogMetadata{}, false
	}
	snapshots := []model.CatalogMetadata{item}
	r.rememberMetadata(ctx, snapshots)
	item = snapshots[0]
	item.Track.CanDownload, item.Track.Qualities = chapter.CanDownload, chapter.Qualities
	return item, true
}

func (q *TX) cachedTracks(songs []txSong, limit int) ([]model.Track, error) {
	tracks, err := txTracks(songs, limit)
	if err != nil {
		return tracks, err
	}
	for _, song := range songs {
		if t, ok := txTrack(song); ok {
			music, e := txMusicInfo(song)
			if e == nil {
				q.metadata.put(model.CatalogMetadata{Track: t, MusicInfo: music})
			}
		}
	}
	return tracks, nil
}
func (k *KW) cachedTracks(rows []kwObject, limit int, bookAlbumID string) ([]model.Track, error) {
	tracks := make([]model.Track, 0, min(len(rows), limit))
	seen := map[string]bool{}
	for _, row := range rows {
		item, ok := kwSong(row)
		if !ok || seen[item.Track.ID] {
			continue
		}
		seen[item.Track.ID] = true
		// 章节列表已经验证过父书，随原始 RID 保存身份。
		if bookAlbumID != "" {
			item.Track.BookAlbumID = bookAlbumID
			item.MusicInfo["albumId"] = bookAlbumID
		}
		tracks = append(tracks, item.Track)
		k.metadata.put(item)
		if len(tracks) == limit {
			break
		}
	}
	if len(rows) > 0 && len(tracks) == 0 {
		return nil, kwErrUnavailable
	}
	return tracks, nil
}
func (k *KG) cachedTracks(rows []kgObject, limit int) ([]model.Track, error) {
	tracks, err := kgTracks(rows, limit)
	if err != nil {
		return tracks, err
	}
	for _, row := range rows {
		if t, m, ok := kgSong(row); ok {
			if n, valid := m["songmid"].(int64); !valid || n <= 0 {
				m = nil
			}
			k.metadata.put(model.CatalogMetadata{Track: t, MusicInfo: m})
		}
	}
	return tracks, nil
}
func (m *MG) cachedTracks(rows []mgObject, limit int) ([]model.Track, error) {
	tracks, err := mgSongs(rows, limit)
	if err != nil {
		return tracks, err
	}
	for _, row := range rows {
		if t, ok := mgSong(row); ok {
			m.metadata.put(model.CatalogMetadata{Track: t, MusicInfo: mgMusicInfo(row, t)})
		}
	}
	return tracks, nil
}
