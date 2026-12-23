package store

import (
	"context"
	"database/sql"
	"encoding/json"
	"strings"

	"melora/internal/davsync"
	"melora/internal/model"
)

// v5 用原曲目编号和父书区分章节。迁移与 schema 版本更新在同一个事务中完成。
func migrateTrackKeys(ctx context.Context, tx *sql.Tx) error {
	for _, table := range []struct {
		name, key, playlist, kind, parent string
	}{
		{"favorite_tracks", "id", "''", "''", "''"},
		{"play_history", "id", "''", "kind", "context_id"},
		{"user_playlist_tracks", "track_id", "playlist_id", "''", "''"},
	} {
		rows, err := tx.QueryContext(ctx, "SELECT rowid,"+table.key+",payload,"+table.playlist+","+table.kind+","+table.parent+
			" FROM "+table.name+" WHERE "+table.key+" GLOB 'kw:*' AND instr("+table.key+",'@')=0")
		if err != nil {
			return err
		}
		changes, err := readTrackKeyChanges(rows)
		if err != nil {
			return err
		}
		members := make(map[string]map[string]string)
		for _, entry := range changes {
			if _, err := tx.ExecContext(ctx, "UPDATE "+table.name+" SET "+table.key+"=?,payload=? WHERE rowid=?",
				entry.next, entry.payload, entry.rowID); err != nil {
				return err
			}
			if table.name == "play_history" {
				if _, err := tx.ExecContext(ctx, "UPDATE play_outcome_events SET track_id=? WHERE track_id=?", entry.next, entry.old); err != nil {
					return err
				}
			}
			if entry.playlist != "" {
				if members[entry.playlist] == nil {
					members[entry.playlist] = make(map[string]string)
				}
				members[entry.playlist][entry.old] = entry.next
			}
		}
		for playlist, keys := range members {
			if err := migratePlaylistMembership(ctx, tx, playlist, keys); err != nil {
				return err
			}
		}
	}
	if err := migrateDAVAliases(ctx, tx); err != nil {
		return err
	}
	return migrateDAVRecentKeys(ctx, tx)
}

type migratedTrackKey struct {
	rowID                        int64
	old, next, playlist, payload string
}

func readTrackKeyChanges(rows *sql.Rows) ([]migratedTrackKey, error) {
	defer rows.Close()
	var changes []migratedTrackKey
	for rows.Next() {
		var change migratedTrackKey
		var kind, contextID string
		if err := rows.Scan(&change.rowID, &change.old, &change.payload, &change.playlist, &kind, &contextID); err != nil {
			return nil, err
		}
		var track model.Track
		if err := json.Unmarshal([]byte(change.payload), &track); err != nil || track.ID != change.old {
			// 无法核实身份的旧记录原样保留。
			continue
		}
		normalized := historyTrack(track, kind, contextID)
		change.next = model.TrackKey(normalized)
		if change.next == change.old {
			continue
		}
		if normalized.BookAlbumID != track.BookAlbumID {
			var payload map[string]json.RawMessage
			if err := json.Unmarshal([]byte(change.payload), &payload); err != nil {
				return nil, err
			}
			album, err := json.Marshal(normalized.BookAlbumID)
			if err != nil {
				return nil, err
			}
			payload["bookAlbumId"] = album
			raw, err := json.Marshal(payload)
			if err != nil {
				return nil, err
			}
			change.payload = string(raw)
		}
		changes = append(changes, change)
	}
	return changes, rows.Err()
}

func migratePlaylistMembership(ctx context.Context, tx *sql.Tx, playlist string, keys map[string]string) error {
	var raw string
	err := tx.QueryRowContext(ctx, "SELECT membership FROM user_playlist_imports WHERE playlist_id=?", playlist).Scan(&raw)
	if err == sql.ErrNoRows {
		return nil
	}
	if err != nil {
		return err
	}
	var state playlistMembership
	if err := json.Unmarshal([]byte(raw), &state); err != nil {
		return err
	}
	// 对已不存在的成员，旧基线只有裸编号，无法推断它原来是否为章节。
	for _, ids := range []*[]string{&state.LastSyncedIDs, &state.ExcludedImportedIDs, &state.LocallyAddedIDs} {
		for i, id := range *ids {
			if key := keys[id]; key != "" {
				(*ids)[i] = key
			}
		}
		*ids = distinctPlaylistIDs(*ids)
	}
	saved, err := json.Marshal(state)
	if err != nil {
		return err
	}
	_, err = tx.ExecContext(ctx, "UPDATE user_playlist_imports SET membership=? WHERE playlist_id=?", string(saved), playlist)
	return err
}

func migrateDAVAliases(ctx context.Context, tx *sql.Tx) error {
	rows, err := tx.QueryContext(ctx, "SELECT track_id,song_mid,book_album FROM dav_song_aliases WHERE book_album<>'' AND instr(track_id,'@')=0")
	if err != nil {
		return err
	}
	type alias struct{ old, key, mid string }
	var changes []alias
	for rows.Next() {
		var old, mid, album string
		if err := rows.Scan(&old, &mid, &album); err != nil {
			rows.Close()
			return err
		}
		if key := model.TrackKey(model.Track{ID: old, BookAlbumID: album}); key != old {
			changes = append(changes, alias{old, key, mid})
		}
	}
	rows.Close()
	if err := rows.Err(); err != nil {
		return err
	}
	for _, entry := range changes {
		if _, err := tx.ExecContext(ctx, "INSERT INTO dav_song_aliases(track_id,song_mid) VALUES(?,?) ON CONFLICT(track_id) DO NOTHING", entry.key, entry.mid); err != nil {
			return err
		}
		if _, err := tx.ExecContext(ctx, "DELETE FROM dav_song_aliases WHERE track_id=?", entry.old); err != nil {
			return err
		}
	}
	return nil
}

func migrateDAVRecentKeys(ctx context.Context, tx *sql.Tx) error {
	rows, err := tx.QueryContext(ctx, `SELECT item_key,event_time,payload FROM dav_extra_records
 WHERE field='recents' AND (item_key GLOB 'kw:*' OR item_key GLOB 'book:kw:*') AND instr(item_key,'@')=0`)
	if err != nil {
		return err
	}
	type recent struct {
		old, key, payload string
		stamp             int64
	}
	var changes []recent
	for rows.Next() {
		var entry recent
		if err := rows.Scan(&entry.old, &entry.stamp, &entry.payload); err != nil {
			rows.Close()
			return err
		}
		var row davsync.Row
		if err := json.Unmarshal([]byte(entry.payload), &row); err != nil {
			continue
		}
		entry.key = davsync.CanonicalKey("recents", row)
		if entry.key != entry.old && (strings.HasPrefix(entry.key, "book:kw:") || strings.HasPrefix(entry.key, "track:kw:")) {
			changes = append(changes, entry)
		}
	}
	rows.Close()
	if err := rows.Err(); err != nil {
		return err
	}
	for _, entry := range changes {
		if _, err := tx.ExecContext(ctx, `INSERT INTO dav_extra_records(field,item_key,event_time,payload) VALUES('recents',?,?,?)
 ON CONFLICT(field,item_key) DO UPDATE SET event_time=excluded.event_time,payload=excluded.payload
 WHERE excluded.event_time > dav_extra_records.event_time`, entry.key, entry.stamp, entry.payload); err != nil {
			return err
		}
		if _, err := tx.ExecContext(ctx, "DELETE FROM dav_extra_records WHERE field='recents' AND item_key=?", entry.old); err != nil {
			return err
		}
	}
	return nil
}
