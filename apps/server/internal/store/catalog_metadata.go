package store

import (
	"bytes"
	"context"
	"database/sql"
	"encoding/json"
	"errors"
	"strings"
	"time"

	"melora/internal/model"
)

var errCatalogMetadata = errors.New("目录元数据缓存无效")
var metadataFields = map[string]bool{}

const (
	catalogMetadataTTL      = 14 * 24 * time.Hour
	catalogMetadataMaxBytes = 32 << 10
)

func init() {
	for _, field := range strings.Fields("id songmid songId songid name songname songName singer artist source albumId albumMid albummid albumid albumNumericId albumName duration interval strMediaMid img types _types typeUrl hash _interval copyrightId rid musicId MUSICRID musicrid musicrId") {
		metadataFields[field] = true
	}
}
func encodeCatalogMetadata(item model.CatalogMetadata) ([]byte, error) {
	if item.Track.ID == "" || len(item.Track.ID) > 200 || !strings.HasPrefix(item.Track.ID, item.Track.ProviderID+":") || item.Track.Title == "" {
		return nil, errCatalogMetadata
	}
	switch item.Track.ProviderID {
	case "wy", "tx", "kw", "kg", "mg":
	default:
		return nil, errCatalogMetadata
	}
	if item.MusicInfo != nil {
		if item.MusicInfo["source"] != item.Track.ProviderID {
			return nil, errCatalogMetadata
		}
		for key := range item.MusicInfo {
			if !metadataFields[key] {
				return nil, errCatalogMetadata
			}
		}
		if urls, exists := item.MusicInfo["typeUrl"]; exists {
			raw, e := json.Marshal(urls)
			if e != nil || string(raw) != "{}" {
				return nil, errCatalogMetadata
			}
		}
	}
	item.Track.CanDownload = false
	item.Track.Qualities = []string{}
	raw, err := json.Marshal(item)
	if err != nil || len(raw) > catalogMetadataMaxBytes {
		return nil, errCatalogMetadata
	}
	return raw, nil
}
func (s *Store) CatalogMetadata(ctx context.Context, id string) (model.CatalogMetadata, error) {
	var raw string
	err := s.db.QueryRowContext(ctx, "SELECT payload FROM catalog_metadata WHERE id=? AND updated_at>=?", id, time.Now().Add(-catalogMetadataTTL).Unix()).Scan(&raw)
	if err != nil {
		return model.CatalogMetadata{}, err
	}
	return decodeCatalogMetadata(id, raw)
}

func decodeCatalogMetadata(id, raw string) (model.CatalogMetadata, error) {
	var item model.CatalogMetadata
	if len(raw) > catalogMetadataMaxBytes {
		return item, errCatalogMetadata
	}
	dec := json.NewDecoder(bytes.NewBufferString(raw))
	dec.UseNumber()
	if dec.Decode(&item) != nil || item.Track.ID != id && model.TrackKey(item.Track) != id {
		return model.CatalogMetadata{}, errCatalogMetadata
	}
	if _, err := encodeCatalogMetadata(item); err != nil {
		return model.CatalogMetadata{}, err
	}
	return item, nil
}

type storedCatalogMetadata struct {
	item      model.CatalogMetadata
	payload   string
	updatedAt int64
}

func recentCatalogMetadata(ctx context.Context, tx *sql.Tx, ids []any, cutoff int64) (map[string]storedCatalogMetadata, error) {
	current := make(map[string]storedCatalogMetadata, len(ids))
	if len(ids) == 0 {
		return current, nil
	}
	query := "SELECT id,payload,updated_at FROM catalog_metadata WHERE id IN (" + strings.Repeat("?,", len(ids)-1) + "?) AND updated_at>=?"
	rows, err := tx.QueryContext(ctx, query, append(ids, cutoff)...)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	for rows.Next() {
		var id string
		var record storedCatalogMetadata
		if err := rows.Scan(&id, &record.payload, &record.updatedAt); err != nil {
			return nil, err
		}
		if item, err := decodeCatalogMetadata(id, record.payload); err == nil {
			record.item = item
			current[id] = record
		}
	}
	return current, rows.Err()
}

func (s *Store) SaveCatalogMetadata(ctx context.Context, items []model.CatalogMetadata) error {
	if len(items) > 1000 {
		return errCatalogMetadata
	}
	if len(items) == 0 {
		return nil
	}
	now := time.Now()
	cutoff := now.Add(-catalogMetadataTTL).Unix()
	prepared := make([]storedCatalogMetadata, 0, len(items))
	ids := make([]any, 0, len(items)+1)
	for _, item := range items {
		raw, err := encodeCatalogMetadata(item)
		if err != nil {
			return err
		}
		prepared = append(prepared, storedCatalogMetadata{item, string(raw), now.Unix()})
		if key := model.TrackKey(item.Track); key != item.Track.ID {
			ids = append(ids, key)
		}
		if item.Track.ProviderID == "kw" || !item.HasCompleteMusicInfo() {
			ids = append(ids, item.Track.ID)
		}
	}
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	current, err := recentCatalogMetadata(ctx, tx, ids, cutoff)
	if err != nil {
		return err
	}
	args := make([]any, 0, len(items)*3)
	merge := func(id string, next storedCatalogMetadata) storedCatalogMetadata {
		if prior, ok := current[id]; ok {
			merged, keepAge := model.MergeCatalogMetadata(prior.item, next.item)
			if keepAge {
				next.updatedAt = prior.updatedAt
			}
			if raw, err := encodeCatalogMetadata(merged); err == nil {
				next.item, next.payload = merged, string(raw)
			}
		}
		current[id] = next
		args = append(args, id, next.payload, next.updatedAt)
		return next
	}
	for i, next := range prepared {
		id := next.item.Track.ID
		// 保留旧客户端按 RID 查询的语义，强类型查询只使用已核实的父书。
		legacy := merge(id, next)
		if key := model.TrackKey(next.item.Track); key != id {
			if model.TrackKey(legacy.item.Track) == key {
				next = legacy
			}
			prepared[i] = merge(key, next)
		} else {
			prepared[i] = legacy
		}
	}
	values := strings.Repeat("(?,?,?),", len(args)/3-1) + "(?,?,?)"
	if _, err = tx.ExecContext(ctx, `INSERT INTO catalog_metadata(id,payload,updated_at) VALUES`+values+`
 ON CONFLICT(id) DO UPDATE SET payload=excluded.payload, updated_at=excluded.updated_at`, args...); err != nil {
		return err
	}
	if _, err = tx.ExecContext(ctx, `DELETE FROM catalog_metadata WHERE id IN (SELECT id FROM catalog_metadata ORDER BY updated_at DESC,id DESC LIMIT -1 OFFSET 4000) OR updated_at<?`, cutoff); err != nil {
		return err
	}
	if err = tx.Commit(); err != nil {
		return err
	}
	// 让调用方的内存缓存与实际落盘的身份一致。
	for i := range items {
		items[i] = prepared[i].item
	}
	return nil
}
