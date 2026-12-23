package store

import (
	"context"
	"database/sql"
	"encoding/json"
	"slices"
	"strings"

	"melora/internal/davsync"
	"melora/internal/model"
)

func davReadPayload[T any](ctx context.Context, tx *sql.Tx, query string, consume func(T)) error {
	rows, err := tx.QueryContext(ctx, query)
	if err != nil {
		return err
	}
	defer rows.Close()
	for rows.Next() {
		var raw string
		if err := rows.Scan(&raw); err != nil {
			return err
		}
		var item T
		if err := json.Unmarshal([]byte(raw), &item); err != nil {
			return err
		}
		consume(item)
	}
	return rows.Err()
}

// DAVSnapshot 以同一 SQLite 快照读取原生资料和浏览器补充的记录，供后台同步一次性使用。
func (s *Store) DAVSnapshot(ctx context.Context) (davsync.Rows, error) {
	tx, err := s.db.BeginTx(ctx, &sql.TxOptions{ReadOnly: true})
	if err != nil {
		return nil, err
	}
	defer tx.Rollback()
	out, err := readDAVExtras(ctx, tx)
	if err != nil {
		return nil, err
	}
	aliases, err := readDAVAliases(ctx, tx)
	if err != nil {
		return nil, err
	}
	out["favorites"] = []davsync.Row{}
	err = davReadPayload(ctx, tx, "SELECT payload FROM favorite_tracks ORDER BY added_at DESC,id", func(track model.Track) {
		if row := davSong(track, aliases[model.TrackKey(track)]); row != nil {
			out["favorites"] = append(out["favorites"], row)
		}
	})
	if err != nil {
		return nil, err
	}
	out["favoritePlaylists"] = []davsync.Row{}
	collections := make(map[string]model.Collection)
	err = davReadPayload(ctx, tx, "SELECT payload FROM favorite_playlists ORDER BY added_at DESC,id", func(item model.Collection) {
		if row := davFavoriteCollection(item); row != nil {
			out["favoritePlaylists"] = append(out["favoritePlaylists"], row)
			collections[item.ID] = item
		}
	})
	if err != nil {
		return nil, err
	}
	out["playlists"], err = snapshotDAVPlaylists(ctx, tx, aliases)
	if err != nil {
		return nil, err
	}
	nativeRecents, nativeContainers, err := snapshotDAVHistory(ctx, tx, collections, aliases)
	if err != nil {
		return nil, err
	}
	out["recents"] = davHistoryWindow("recents", "playedAt", nativeRecents, out["recents"])
	out["recentContainers"] = davHistoryWindow("recentContainers", "updatedAt", nativeContainers, out["recentContainers"])
	if err := tx.Commit(); err != nil {
		return nil, err
	}
	return out, nil
}

func snapshotDAVPlaylists(ctx context.Context, tx *sql.Tx, aliases map[string]string) ([]davsync.Row, error) {
	rows, err := tx.QueryContext(ctx, `
 SELECT p.id,COALESCE(l.remote_id,p.id),p.title,COALESCE(i.source,''),
        COALESCE(i.source_value,''),COALESCE(i.source_id,''),COALESCE(i.membership,'')
 FROM user_playlists p
 LEFT JOIN dav_playlist_links l ON l.playlist_id=p.id
 LEFT JOIN user_playlist_imports i ON i.playlist_id=p.id
 ORDER BY p.created_at DESC,p.id`)
	if err != nil {
		return nil, err
	}
	type playlist struct {
		p        model.UserPlaylist
		remoteID string
	}
	playlists := make([]playlist, 0)
	byID := make(map[string]int)
	for rows.Next() {
		var p model.UserPlaylist
		var source model.PlaylistSource
		var linked, membership string
		if err := rows.Scan(&p.ID, &linked, &p.Title, &source.Source, &source.Value, &source.ID, &membership); err != nil {
			rows.Close()
			return nil, err
		}
		if source.Source != "" {
			p.ImportSource = &source
			if err := readPlaylistMembership(membership, &p); err != nil {
				rows.Close()
				return nil, err
			}
		}
		byID[p.ID] = len(playlists)
		playlists = append(playlists, playlist{p, linked})
	}
	rows.Close()
	if err := rows.Err(); err != nil {
		return nil, err
	}
	// 按顺序读取，每次仅留一张歌单的原始曲目，正文与来源基线一起投影。
	rows, err = tx.QueryContext(ctx, "SELECT playlist_id,payload FROM user_playlist_tracks ORDER BY playlist_id,position")
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	result := make([]davsync.Row, len(playlists))
	project := func(index int, tracks []model.Track) error {
		item := playlists[index]
		item.p.Tracks = tracks
		row, err := projectDAVPlaylist(item.p, item.remoteID, aliases)
		result[index] = row
		return err
	}
	current := -1
	var tracks []model.Track
	for rows.Next() {
		var id, raw string
		var track model.Track
		if err := rows.Scan(&id, &raw); err != nil {
			return nil, err
		}
		if err := json.Unmarshal([]byte(raw), &track); err != nil {
			return nil, err
		}
		index := byID[id]
		if index != current {
			if current != -1 {
				if err := project(current, tracks); err != nil {
					return nil, err
				}
			}
			current = index
			tracks = tracks[:0]
		}
		tracks = append(tracks, track)
	}
	if err := rows.Err(); err != nil {
		return nil, err
	}
	if current != -1 {
		if err := project(current, tracks); err != nil {
			return nil, err
		}
	}
	for i, row := range result {
		if row == nil {
			if err := project(i, nil); err != nil {
				return nil, err
			}
		}
	}
	return result, nil
}

func snapshotDAVHistory(ctx context.Context, tx *sql.Tx, collections map[string]model.Collection, aliases map[string]string) ([]davsync.Row, []davsync.Row, error) {
	rows, err := tx.QueryContext(ctx, "SELECT payload,played_at,kind,context_id FROM play_history ORDER BY played_at DESC,id")
	if err != nil {
		return nil, nil, err
	}
	defer rows.Close()
	recents, containers := make([]davsync.Row, 0), make([]davsync.Row, 0)
	for rows.Next() {
		var entry model.HistoryEntry
		var raw string
		if err := rows.Scan(&raw, &entry.PlayedAt, &entry.Kind, &entry.ContextID); err != nil {
			return nil, nil, err
		}
		if err := json.Unmarshal([]byte(raw), &entry.Track); err != nil {
			return nil, nil, err
		}
		if entry.PlayedAt > 1_000_000_000_000_000 {
			entry.PlayedAt /= 1_000_000
		}
		entry.PlayedAt = davTimestamp(entry.PlayedAt)
		if song := davSong(entry.Track, aliases[model.TrackKey(entry.Track)]); song != nil {
			song["playedAt"] = entry.PlayedAt
			recents = append(recents, song)
		}
		if item := davRecentContainer(entry, collections[entry.ContextID]); item != nil {
			containers = append(containers, item)
		}
	}
	return recents, containers, rows.Err()
}

func davRecentContainer(entry model.HistoryEntry, collection model.Collection) davsync.Row {
	contextID := entry.ContextID
	track := entry.Track
	source, raw, _ := strings.Cut(contextID, ":")
	if !davPlatform(source) {
		source = track.ProviderID
		raw = contextID
	}
	if !davPlatform(source) || contextID == "" {
		return nil
	}
	kind, id, title := "playlist", "", collection.Title
	switch {
	case entry.Kind == model.HistoryKindAudiobook:
		kind, id = "book", davAndroidPlaylistID(source, contextID)
		if title == "" {
			title = track.Album
		}
	case strings.HasPrefix(raw, "chart_") || strings.HasPrefix(raw, "chart:"):
		kind, id = "board", strings.TrimPrefix(strings.TrimPrefix(raw, "chart_"), "chart:")
	case strings.HasPrefix(contextID, "album:"):
		kind, id, title = "album", contextID, track.Album
	case strings.HasPrefix(contextID, "artist:"):
		kind, id, title = "artist", contextID, track.Artist
	case contextID == "daily-recommendations":
		kind, id, title = "daily", contextID, "每日推荐"
	case contextID == "guess-recommendations":
		kind, id, title = "guess", contextID, "猜你喜欢"
	case strings.HasPrefix(contextID, "new-tracks-"):
		kind, id, title = "new", contextID, "新歌推荐"
	default:
		id = davAndroidPlaylistID(source, contextID)
	}
	if title = davDisplay(title, 500); title == "" || id == "" || !validPlaylistTrackID(id) {
		return nil
	}
	cover := collection.CoverURL
	if cover == "" {
		cover = track.CoverURL
	}
	return davsync.Row{
		"id": id, "source": source, "name": title, "artist": davDisplay(track.Artist, 500),
		"img": davCover(cover), "description": "", "total": 0, "kind": kind,
		"updatedAt": entry.PlayedAt, "queueId": contextID,
	}
}

func davHistoryWindow(field, stampField string, native, extra []davsync.Row) []davsync.Row {
	result := make([]davsync.Row, 0, len(native)+len(extra))
	places := make(map[string]int)
	for _, set := range [...][]davsync.Row{native, extra} {
		for _, row := range set {
			key := davsync.CanonicalKey(field, row)
			if key == "" {
				continue
			}
			if index, found := places[key]; found {
				if davTimestamp(row[stampField]) > davTimestamp(result[index][stampField]) {
					result[index] = row
				}
			} else {
				places[key] = len(result)
				result = append(result, row)
			}
		}
	}
	slices.SortStableFunc(result, func(a, b davsync.Row) int {
		if left, right := davTimestamp(a[stampField]), davTimestamp(b[stampField]); left != right {
			if left > right {
				return -1
			}
			return 1
		}
		return 0
	})
	return result[:min(len(result), davExtraFields[field])]
}
