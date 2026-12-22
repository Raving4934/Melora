package store

import (
	"context"
	"database/sql"
	"encoding/json"
	"errors"
	"maps"
	"slices"
	"strings"

	"melora/internal/davsync"
)

const davSchema = `
 CREATE TABLE IF NOT EXISTS dav_extra_records (
   field TEXT NOT NULL, item_key TEXT NOT NULL, event_time INTEGER NOT NULL, payload TEXT NOT NULL,
   UNIQUE(field,item_key)
 );
 CREATE TABLE IF NOT EXISTS dav_playlist_links (
   remote_id TEXT PRIMARY KEY,
   playlist_id TEXT NOT NULL UNIQUE REFERENCES user_playlists(id) ON DELETE CASCADE
 );
 CREATE TABLE IF NOT EXISTS dav_song_aliases (
   track_id TEXT PRIMARY KEY, song_mid TEXT NOT NULL, book_album TEXT NOT NULL DEFAULT ''
 );
`

// 重开数据库时重新归类旧版共用 kw: 键的历史记录。旧格式的较早副本不能覆盖新记录。
const migrateDAVRecentKeys = `
 INSERT INTO dav_extra_records(field,item_key,event_time,payload)
 SELECT field, CASE json_type(payload,'$.isBookChapter') WHEN 'true' THEN 'book:' ELSE 'track:' END || item_key,
        event_time,payload
 FROM dav_extra_records WHERE field='recents' AND item_key GLOB 'kw:*'
 ON CONFLICT(field,item_key) DO UPDATE SET event_time=excluded.event_time,payload=excluded.payload
 WHERE excluded.event_time > dav_extra_records.event_time;
 DELETE FROM dav_extra_records WHERE field='recents' AND item_key GLOB 'kw:*';
`

var (
	ErrDAVInputField   = errors.New("浏览器仅能提交需要补充的记录")
	ErrDAVPlaylistLink = errors.New("自建歌单的同步关联冲突")
)

// 补充记录以前仅存在浏览器。SQLite 保存其便携格式，客户端可以直接显示已合并的数据。
var davExtraFields = map[string]int{
	"favoriteAlbums":   50_000,
	"favoriteArtists":  50_000,
	"recents":          100,
	"recentContainers": 30,
	"books":            10_000,
}

type davQueryer interface {
	QueryContext(context.Context, string, ...any) (*sql.Rows, error)
}

func readDAVExtras(ctx context.Context, db davQueryer) (davsync.Rows, error) {
	rows, err := db.QueryContext(ctx, "SELECT field,payload FROM dav_extra_records ORDER BY field,event_time DESC,rowid DESC")
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	result := make(davsync.Rows, len(davExtraFields))
	for field := range davExtraFields {
		result[field] = []davsync.Row{}
	}
	for rows.Next() {
		var field, raw string
		if err := rows.Scan(&field, &raw); err != nil {
			return nil, err
		}
		if _, exists := davExtraFields[field]; !exists {
			continue
		}
		var item davsync.Row
		if err := json.Unmarshal([]byte(raw), &item); err != nil {
			return nil, err
		}
		result[field] = append(result[field], item)
	}
	return result, rows.Err()
}

func (s *Store) DAVExtras(ctx context.Context) (davsync.Rows, error) {
	return readDAVExtras(ctx, s.db)
}

func readDAVPlaylistLinks(ctx context.Context, db davQueryer) (map[string]string, error) {
	rows, err := db.QueryContext(ctx, "SELECT remote_id,playlist_id FROM dav_playlist_links ORDER BY remote_id")
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	result := make(map[string]string)
	for rows.Next() {
		var remote, local string
		if err := rows.Scan(&remote, &local); err != nil {
			return nil, err
		}
		result[remote] = local
	}
	return result, rows.Err()
}

func (s *Store) DAVPlaylistLinks(ctx context.Context) (map[string]string, error) {
	return readDAVPlaylistLinks(ctx, s.db)
}

func readDAVAliases(ctx context.Context, db davQueryer) (map[string]string, error) {
	rows, err := db.QueryContext(ctx, "SELECT track_id,song_mid FROM dav_song_aliases")
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	result := make(map[string]string)
	for rows.Next() {
		var id, mid string
		if err := rows.Scan(&id, &mid); err != nil {
			return nil, err
		}
		result[id] = mid
	}
	return result, rows.Err()
}

func rememberDAVSong(ctx context.Context, tx *sql.Tx, row davsync.Row) error {
	track, mid, ok := davTrack(row)
	if !ok || mid == strings.TrimPrefix(track.ID, track.ProviderID+":") && track.BookAlbumID == "" {
		return nil
	}
	// 为同一曲目保留首个安卓编号，避免服务端的规范编号分裂远端收藏。
	// 旧版本也读取 book_album，继续保存该字段供降级使用。
	_, err := tx.ExecContext(ctx, "INSERT INTO dav_song_aliases(track_id,song_mid,book_album) VALUES(?,?,?) ON CONFLICT(track_id) DO NOTHING",
		track.ID, mid, track.BookAlbumID)
	return err
}

func davExtraRow(field string, row davsync.Row) (davsync.Row, int64, bool) {
	switch field {
	case "recents":
		track, mid, ok := davTrack(row)
		if !ok {
			return nil, 0, false
		}
		song := davSong(track, "", mid)
		stamp := davTimestamp(row["playedAt"])
		song["playedAt"] = stamp
		return song, stamp, true
	case "books":
		raw, _ := row["song"].(map[string]any)
		track, mid, ok := davTrack(raw)
		if !ok || track.BookAlbumID == "" {
			return nil, 0, false
		}
		dur := min(max(davInt(row["durationMs"]), 0), 86_400_000)
		cap := dur
		if dur == 0 {
			cap = 86_400_000
		}
		position := min(max(davInt(row["positionMs"]), 0), cap)
		completed, _ := row["completed"].(bool)
		if completed {
			position = 0
		}
		stamp := davTimestamp(row["updatedAt"])
		return davsync.Row{
			"song": davSong(track, "", mid), "positionMs": position, "durationMs": dur,
			"completed": completed, "updatedAt": stamp,
		}, stamp, true
	case "favoriteArtists", "favoriteAlbums", "recentContainers":
		source, name := davDisplay(row["source"], 24), davDisplay(row["name"], 500)
		if source == "" || source == "local" || name == "" {
			return nil, 0, false
		}
		entry := davsync.Row{
			"source": source, "name": name, "artist": davCollectionArtist(row), "img": davCover(row["img"]),
		}
		if album := davID(row["albumId"]); len(album) <= 300 && validPlaylistTrackID(album) {
			entry["albumId"] = album
		}
		if field != "recentContainers" {
			if artist := davID(row["artistId"]); field == "favoriteArtists" && len(artist) <= 200 && validPlaylistTrackID(artist) {
				entry["artistId"] = artist
			}
			if count := davInt(row["trackCount"]); count > 0 {
				entry["trackCount"] = min(count, 1_000_000_000)
			}
			return entry, 0, true
		}
		id := davID(row["id"])
		if !validPlaylistTrackID(id) {
			return nil, 0, false
		}
		stamp := davTimestamp(row["updatedAt"])
		entry["id"], entry["updatedAt"] = id, stamp
		entry["kind"], entry["queueId"] = davDisplay(row["kind"], 32), davDisplay(row["queueId"], 500)
		entry["description"], entry["total"] = davDisplay(row["description"], 500), min(max(davInt(row["total"]), 0), 1000000)
		return entry, stamp, true
	default:
		return nil, 0, false
	}
}

func mergeDAVExtras(ctx context.Context, tx *sql.Tx, incoming davsync.Rows) (int, error) {
	changed := 0
	for _, field := range slices.Sorted(maps.Keys(davExtraFields)) {
		items := incoming[field]
		if len(items) == 0 {
			continue
		}
		for _, raw := range items {
			row, stamp, ok := davExtraRow(field, raw)
			if !ok {
				continue
			}
			key := davsync.CanonicalKey(field, row)
			if key == "" {
				continue
			}
			payload, err := json.Marshal(row)
			if err != nil {
				return 0, err
			}
			res, err := tx.ExecContext(ctx, `INSERT INTO dav_extra_records(field,item_key,event_time,payload) VALUES(?,?,?,?)
 ON CONFLICT(field,item_key) DO UPDATE SET event_time=excluded.event_time,payload=excluded.payload
 WHERE excluded.event_time > dav_extra_records.event_time`, field, key, stamp, string(payload))
			if err != nil {
				return 0, err
			}
			applied, err := res.RowsAffected()
			if err != nil {
				return 0, err
			}
			changed += int(applied)
			if field == "recents" {
				if err := rememberDAVSong(ctx, tx, raw); err != nil {
					return 0, err
				}
			}
		}
		if _, err := tx.ExecContext(ctx, `DELETE FROM dav_extra_records WHERE rowid IN (
 SELECT rowid FROM dav_extra_records WHERE field=? ORDER BY event_time DESC,rowid DESC LIMIT -1 OFFSET ?)`,
			field, davExtraFields[field]); err != nil {
			return 0, err
		}
	}
	return changed, nil
}

func removeDAVExtras(ctx context.Context, tx *sql.Tx, removed davsync.Rows) (int, error) {
	changed := 0
	for field, items := range removed {
		if field != "favoriteAlbums" && field != "favoriteArtists" {
			return 0, ErrDAVInputField
		}
		for _, raw := range items {
			row, _, ok := davExtraRow(field, raw)
			if !ok {
				continue
			}
			key := davsync.CanonicalKey(field, row)
			result, err := tx.ExecContext(ctx, "DELETE FROM dav_extra_records WHERE field=? AND item_key=?", field, key)
			if err != nil {
				return 0, err
			}
			count, err := result.RowsAffected()
			if err != nil {
				return 0, err
			}
			changed += int(count)
		}
	}
	return changed, nil
}

// MergeDAVInput 导入浏览器中已有的补充记录。
func (s *Store) MergeDAVInput(ctx context.Context, rows davsync.Rows, links map[string]string, originals []davsync.Row, removed davsync.Rows) (int, error) {
	for field := range rows {
		if _, ok := davExtraFields[field]; !ok {
			return 0, ErrDAVInputField
		}
	}
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return 0, err
	}
	defer tx.Rollback()

	changed, err := mergeDAVExtras(ctx, tx, rows)
	if err != nil {
		return 0, err
	}
	n, err := removeDAVExtras(ctx, tx, removed)
	if err != nil {
		return 0, err
	}
	changed += n
	n, err = migrateDAVPlaylistLinks(ctx, tx, links)
	if err != nil {
		return 0, err
	}
	changed += n
	for _, row := range originals {
		if err := rememberDAVSong(ctx, tx, row); err != nil {
			return 0, err
		}
	}
	if err := tx.Commit(); err != nil {
		return 0, err
	}
	return changed, nil
}

func clearDAVHistory(ctx context.Context, tx *sql.Tx) error {
	_, err := tx.ExecContext(ctx, "DELETE FROM dav_extra_records WHERE field IN ('recents','recentContainers')")
	return err
}
