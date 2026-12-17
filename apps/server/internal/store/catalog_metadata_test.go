package store

import (
	"fmt"
	"melora/internal/model"
	"path/filepath"
	"testing"
	"time"
)

func TestPrivateCatalogMetadataPersistsAndRejectsMediaOrCredentials(t *testing.T) {
	path := filepath.Join(t.TempDir(), "music.db")
	db, err := Open(path)
	if err != nil {
		t.Fatal(err)
	}
	item := model.CatalogMetadata{Track: model.Track{ID: "kg:abc", ProviderID: "kg", Title: "曲目"}, MusicInfo: map[string]any{"source": "kg", "songmid": 1001, "hash": "abc", "typeUrl": map[string]any{}}}
	item.Track.CatalogQualities = []string{"320k"}
	item.Track.Qualities = []string{"master"}
	if err = db.SaveCatalogMetadata(t.Context(), []model.CatalogMetadata{item}); err != nil {
		t.Fatal(err)
	}
	db.Close()
	db, err = Open(path)
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	got, err := db.CatalogMetadata(t.Context(), item.Track.ID)
	if fmt.Sprint(got.Track.CatalogQualities) != "[320k]" || len(got.Track.Qualities) != 0 {
		t.Fatalf("metadata must only persist per-track qualities: %+v", got.Track)
	}
	if err != nil || fmt.Sprint(got.MusicInfo["songmid"]) != "1001" {
		t.Fatal(got, err)
	}
	for _, key := range []string{"url", "cookie", "authorization", "password"} {
		item.MusicInfo[key] = "do-not-store"
		if db.SaveCatalogMetadata(t.Context(), []model.CatalogMetadata{item}) == nil {
			t.Fatalf("stored secret field %s", key)
		}
		delete(item.MusicInfo, key)
	}
	item.MusicInfo["typeUrl"] = map[string]any{"flac": "https://example.org/audio?token=secret"}
	if db.SaveCatalogMetadata(t.Context(), []model.CatalogMetadata{item}) == nil {
		t.Fatal("stored audio URL")
	}
	db.db.Exec("UPDATE catalog_metadata SET updated_at=?", time.Now().Add(-15*24*time.Hour).Unix())
	if _, err = db.CatalogMetadata(t.Context(), item.Track.ID); err == nil {
		t.Fatal("stale persisted metadata used indefinitely")
	}
}

func TestCatalogMetadataUpsertHandlesFullBatchAndRepeatedID(t *testing.T) {
	db, err := Open(filepath.Join(t.TempDir(), "music.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	items := make([]model.CatalogMetadata, 1000)
	for i := range items {
		items[i].Track = model.Track{ID: fmt.Sprintf("wy:%d", i), ProviderID: "wy", Title: "原始标题"}
	}
	items[999].Track = items[0].Track
	items[999].Track.Title = "更新后的标题"
	if err := db.SaveCatalogMetadata(t.Context(), items); err != nil {
		t.Fatal(err)
	}
	got, err := db.CatalogMetadata(t.Context(), items[0].Track.ID)
	if err != nil || got.Track.Title != items[999].Track.Title {
		t.Fatalf("last value for repeated ID did not win: %+v, %v", got, err)
	}
	var count int
	if err := db.db.QueryRow("SELECT COUNT(*) FROM catalog_metadata").Scan(&count); err != nil || count != 999 {
		t.Fatalf("batch row count = %d, %v", count, err)
	}
}

func TestKuwoChapterRetainsIdentityWhenSparseMusicRowHasNoAlbum(t *testing.T) {
	ctx := t.Context()
	path := filepath.Join(t.TempDir(), "music.db")
	db, err := Open(path)
	if err != nil {
		t.Fatal(err)
	}
	chapter := model.CatalogMetadata{
		Track: model.Track{ID: "kw:17", ProviderID: "kw", BookAlbumID: "5",
			Title: "第一章", Artist: "演播者", Album: "有声书", Duration: 830},
		MusicInfo: map[string]any{"source": "kw", "songmid": "17", "albumId": "5", "name": "第一章"},
	}
	if err := db.SaveCatalogMetadata(ctx, []model.CatalogMetadata{chapter}); err != nil {
		db.Close()
		t.Fatal(err)
	}
	music := []model.CatalogMetadata{{Track: model.Track{ID: "kw:17", ProviderID: "kw", Title: "同号歌曲"}}}
	if err := db.SaveCatalogMetadata(ctx, music); err != nil {
		db.Close()
		t.Fatal(err)
	}
	if err := db.Close(); err != nil {
		t.Fatal(err)
	}
	db, err = Open(path)
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	check := func(got model.CatalogMetadata) {
		t.Helper()
		if got.Track.BookAlbumID != "5" || got.Track.Title != "第一章" || got.Track.Duration != 830 ||
			got.MusicInfo["albumId"] != "5" || got.MusicInfo["name"] != "第一章" {
			t.Errorf("章节资料被无专辑证明的歌曲覆盖: %+v", got)
		}
	}
	check(music[0]) // 写入返回的合并结果也用于内存缓存。
	saved, err := db.CatalogMetadata(ctx, chapter.Track.ID)
	if err != nil {
		t.Fatal(err)
	}
	check(saved)
}

func TestCatalogMetadataTrackOnlyWritePreservesFreshLXFieldsAndTheirExpiry(t *testing.T) {
	db, err := Open(filepath.Join(t.TempDir(), "music.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	complete := model.CatalogMetadata{
		Track:     model.Track{ID: "kg:abc", ProviderID: "kg", Title: "曲目"},
		MusicInfo: map[string]any{"source": "kg", "songmid": 1001},
	}
	if err := db.SaveCatalogMetadata(t.Context(), []model.CatalogMetadata{complete}); err != nil {
		t.Fatal(err)
	}
	trackOnly := model.CatalogMetadata{Track: complete.Track}
	trackOnly.Track.Title = "新的展示歌名"
	freshTimestamp := time.Now().Add(-time.Hour).Unix()
	for _, tc := range []struct {
		savedAt        int64
		keepsMusicInfo bool
	}{{freshTimestamp, true}, {time.Now().Add(-catalogMetadataTTL - time.Hour).Unix(), false}} {
		if _, err := db.db.Exec("UPDATE catalog_metadata SET updated_at=?", tc.savedAt); err != nil {
			t.Fatal(err)
		}
		if err := db.SaveCatalogMetadata(t.Context(), []model.CatalogMetadata{trackOnly}); err != nil {
			t.Fatal(err)
		}
		item, err := db.CatalogMetadata(t.Context(), complete.Track.ID)
		if err != nil || item.Track.Title != trackOnly.Track.Title || (len(item.MusicInfo) > 0) != tc.keepsMusicInfo {
			t.Fatalf("keepsMusicInfo=%t: %+v (%v)", tc.keepsMusicInfo, item, err)
		}
		if tc.keepsMusicInfo {
			var timestamp int64
			if err := db.db.QueryRow("SELECT updated_at FROM catalog_metadata WHERE id=?", complete.Track.ID).Scan(&timestamp); err != nil || timestamp != freshTimestamp {
				t.Fatalf("track-only write changed the LX snapshot's expiry: %d (%v)", timestamp, err)
			}
		}
	}
}

func TestKuwoCatalogMetadataCombinesOnlyMatchingAlbumRows(t *testing.T) {
	db, err := Open(filepath.Join(t.TempDir(), "music.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	const id = "kw:1001"
	// 旧搜索在专辑名缺失时也会写成完整条目。
	old := model.CatalogMetadata{
		Track:     model.Track{ID: id, ProviderID: "kw", Title: "第001集", Artist: "播音员", Duration: 1500},
		MusicInfo: map[string]any{"source": "kw", "songmid": "1001", "albumId": "123"},
	}
	if err := db.SaveCatalogMetadata(t.Context(), []model.CatalogMetadata{old}); err != nil {
		t.Fatal(err)
	}
	freshTimestamp := time.Now().Add(-time.Hour).Unix()
	if _, err := db.db.Exec("UPDATE catalog_metadata SET updated_at=?", freshTimestamp); err != nil {
		t.Fatal(err)
	}
	next := model.CatalogMetadata{
		Track:     model.Track{ID: id, ProviderID: "kw", Title: "第001集"},
		MusicInfo: map[string]any{"source": "kw", "songmid": "1001", "albumId": "456"},
		Partial:   true,
	}
	same := next
	same.Track.Album = "原专辑"
	same.MusicInfo = map[string]any{"source": "kw", "songmid": "1001", "albumId": "123", "albumName": "原专辑"}
	if err := db.SaveCatalogMetadata(t.Context(), []model.CatalogMetadata{same}); err != nil {
		t.Fatal(err)
	}
	got, err := db.CatalogMetadata(t.Context(), id)
	if err != nil || got.Track.Artist != "播音员" || got.Track.Duration != 1500 || got.MusicInfo["interval"] != "25:00" || got.Partial {
		t.Fatalf("same album was not merged: %+v, %v", got, err)
	}
	var timestamp int64
	if err := db.db.QueryRow("SELECT updated_at FROM catalog_metadata WHERE id=?", id).Scan(&timestamp); err != nil || timestamp != freshTimestamp {
		t.Fatalf("merged row extended playback data freshness: %d, %v", timestamp, err)
	}
	if _, err := db.db.Exec("UPDATE catalog_metadata SET updated_at=?", time.Now().Add(-catalogMetadataTTL-time.Hour).Unix()); err != nil {
		t.Fatal(err)
	}
	if err := db.SaveCatalogMetadata(t.Context(), []model.CatalogMetadata{old, next}); err != nil {
		t.Fatal(err)
	}
	got, err = db.CatalogMetadata(t.Context(), id)
	if err != nil || got.MusicInfo["albumId"] != "456" || got.Track.Artist != "" || got.Track.Duration != 0 {
		t.Fatalf("different albums were combined: %+v, %v", got, err)
	}
}
