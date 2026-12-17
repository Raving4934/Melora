package store

import (
	"context"
	"crypto/rand"
	"database/sql"
	"encoding/json"
	"maps"
	"slices"
	"strings"
	"time"
	"unicode"

	"melora/internal/davsync"
)

type davPlaylistMatch struct {
	byRemote map[string]string
	byLocal  map[string]string
	byTitle  map[string][]string
}

func newDAVPlaylistMatch(ctx context.Context, tx *sql.Tx) (davPlaylistMatch, error) {
	rows, err := tx.QueryContext(ctx, `
 SELECT p.id,p.title,COALESCE(l.remote_id,'') FROM user_playlists p
 LEFT JOIN dav_playlist_links l ON l.playlist_id=p.id ORDER BY p.id`)
	if err != nil {
		return davPlaylistMatch{}, err
	}
	defer rows.Close()
	out := davPlaylistMatch{
		byRemote: make(map[string]string), byLocal: make(map[string]string), byTitle: make(map[string][]string),
	}
	for rows.Next() {
		var id, title, remote string
		if err := rows.Scan(&id, &title, &remote); err != nil {
			return davPlaylistMatch{}, err
		}
		out.byTitle[title] = append(out.byTitle[title], id)
		out.byLocal[id] = remote
		if remote != "" {
			out.byRemote[remote] = id
		}
	}
	return out, rows.Err()
}

func (m *davPlaylistMatch) link(ctx context.Context, tx *sql.Tx, remote, local string) (bool, error) {
	old, exists := m.byLocal[local]
	if !exists {
		return false, nil // 旧标签页保留的映射可能指向已删除的歌单。
	}
	if old == remote || remote == local {
		return false, nil
	}
	if another := m.byRemote[remote]; old != "" || another != "" && another != local {
		return false, ErrDAVPlaylistLink
	}
	// 两个同名、独立建立的远端歌单有各自的 ID，不能覆盖本地的现有映射。
	if _, isLocal := m.byLocal[remote]; isLocal {
		return false, ErrDAVPlaylistLink
	}
	if _, err := tx.ExecContext(ctx, "INSERT INTO dav_playlist_links(remote_id,playlist_id) VALUES(?,?)",
		remote, local); err != nil {
		return false, err
	}
	m.byRemote[remote], m.byLocal[local] = local, remote
	return true, nil
}

func migrateDAVPlaylistLinks(ctx context.Context, tx *sql.Tx, links map[string]string) (int, error) {
	if len(links) == 0 {
		return 0, nil
	}
	match, err := newDAVPlaylistMatch(ctx, tx)
	if err != nil {
		return 0, err
	}
	changed := 0
	for _, remote := range slices.Sorted(maps.Keys(links)) {
		local := links[remote]
		if !validPlaylistTrackID(remote) || !validPlaylistTrackID(local) || !strings.HasPrefix(local, "local:") {
			return 0, ErrDAVPlaylistLink
		}
		added, err := match.link(ctx, tx, remote, local)
		if err != nil {
			return 0, err
		}
		if added {
			changed++
		}
	}
	return changed, nil
}

func davPlaylistSongs(row davsync.Row) []davsync.Row {
	switch items := row["songs"].(type) {
	case []davsync.Row:
		return items
	case []any:
		rows := make([]davsync.Row, 0, len(items))
		for _, value := range items {
			if song, ok := value.(map[string]any); ok {
				rows = append(rows, song)
			}
		}
		return rows
	default:
		return nil
	}
}

func davTitleAndDescription(row davsync.Row) (string, string, error) {
	title := strings.Map(func(r rune) rune {
		if unicode.IsControl(r) {
			return ' '
		}
		return r
	}, davDisplay(row["name"], 80))
	return playlistText(title, davDisplay(row["description"], 300))
}

func mergeDAVPlaylists(ctx context.Context, tx *sql.Tx, items []davsync.Row) (int, error) {
	if len(items) == 0 {
		return 0, nil
	}
	m, err := newDAVPlaylistMatch(ctx, tx)
	if err != nil {
		return 0, err
	}
	remoteTitles := make(map[string]int)
	for _, row := range items {
		if title, _, err := davTitleAndDescription(row); err == nil {
			remoteTitles[title]++
		}
	}

	changed := 0
	for _, row := range items {
		remote := davID(row["id"])
		if !validPlaylistTrackID(remote) {
			continue
		}
		title, description, err := davTitleAndDescription(row)
		if err != nil {
			continue
		}
		id := m.byRemote[remote]
		if _, exists := m.byLocal[remote]; exists {
			id = remote
		}
		if len(m.byTitle[title]) == 1 && remoteTitles[title] == 1 && id == "" {
			candidate := m.byTitle[title][0]
			if m.byLocal[candidate] == "" {
				id = candidate
			}
		}
		if id == "" {
			if len(m.byLocal) >= MaxUserPlaylists {
				return 0, ErrUserPlaylistLimit
			}
			id = "local:" + rand.Text()
			now := playlistTimestamp("")
			if _, err := tx.ExecContext(ctx, "INSERT INTO user_playlists(id,title,description,created_at,updated_at) VALUES(?,?,?,?,?)",
				id, title, description, now, now); err != nil {
				return 0, err
			}
			m.byLocal[id] = ""
			m.byTitle[title] = append(m.byTitle[title], id)
			changed++
		}
		added, err := m.link(ctx, tx, remote, id)
		if err != nil {
			return 0, err
		}
		if added {
			changed++
		}
		count, err := addDAVPlaylistSongs(ctx, tx, id, davPlaylistSongs(row))
		if err != nil {
			return 0, err
		}
		changed += count
	}
	return changed, nil
}

func addDAVPlaylistSongs(ctx context.Context, tx *sql.Tx, id string, songs []davsync.Row) (int, error) {
	if len(songs) == 0 {
		return 0, nil
	}
	playlist, err := readUserPlaylist(ctx, tx, id)
	if err != nil {
		return 0, err
	}
	members := make(map[string]bool, len(playlist.Tracks))
	for _, track := range playlist.Tracks {
		members[track.ID] = true
	}
	position := 0
	err = tx.QueryRowContext(ctx, "SELECT COALESCE(MAX(position),-1)+1 FROM user_playlist_tracks WHERE playlist_id=?", id).
		Scan(&position)
	if err != nil {
		return 0, err
	}
	added := 0
	for _, row := range songs {
		track, _, ok := davTrack(row)
		if !ok {
			continue
		}
		if err := rememberDAVSong(ctx, tx, row); err != nil {
			return 0, err
		}
		if members[track.ID] {
			continue
		}
		if len(members) >= MaxUserPlaylistTracks {
			return 0, ErrUserPlaylistTrackLimit
		}
		payload, err := json.Marshal(track)
		if err != nil {
			return 0, err
		}
		if _, err := tx.ExecContext(ctx, "INSERT INTO user_playlist_tracks(playlist_id,track_id,payload,position) VALUES(?,?,?,?)",
			id, track.ID, string(payload), position); err != nil {
			return 0, err
		}
		members[track.ID] = true
		position++
		added++
	}
	if added == 0 {
		return 0, nil
	}
	_, err = tx.ExecContext(ctx, "UPDATE user_playlists SET updated_at=? WHERE id=?", playlistTimestamp(playlist.UpdatedAt), id)
	return added, err
}

func mergeDAVFavorites(ctx context.Context, tx *sql.Tx, rows davsync.Rows) (int, error) {
	add := func(query, id string, value any) (int, error) {
		raw, err := json.Marshal(value)
		if err != nil {
			return 0, err
		}
		result, err := tx.ExecContext(ctx, query, id, string(raw), time.Now().UnixNano())
		if err != nil {
			return 0, err
		}
		count, err := result.RowsAffected()
		return int(count), err
	}
	changed := 0
	for _, row := range rows["favorites"] {
		track, _, ok := davTrack(row)
		if !ok {
			continue
		}
		if err := rememberDAVSong(ctx, tx, row); err != nil {
			return 0, err
		}
		count, err := add("INSERT INTO favorite_tracks(id,payload,added_at) VALUES(?,?,?) ON CONFLICT(id) DO NOTHING",
			track.ID, track)
		if err != nil {
			return 0, err
		}
		changed += count
	}
	for _, row := range rows["favoritePlaylists"] {
		item, ok := davNativeCollection(row)
		if !ok {
			continue
		}
		count, err := add("INSERT INTO favorite_playlists(id,payload,added_at) VALUES(?,?,?) ON CONFLICT(id) DO NOTHING",
			item.ID, item)
		if err != nil {
			return 0, err
		}
		changed += count
	}
	return changed, nil
}

// MergeDAVRecords 应用本轮新观察到的记录。缺项和旧记录不覆盖既有收藏、歌单名称与排序。
func (s *Store) MergeDAVRecords(ctx context.Context, incoming davsync.Rows) (int, error) {
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return 0, err
	}
	defer tx.Rollback()
	favorites, err := mergeDAVFavorites(ctx, tx, incoming)
	if err != nil {
		return 0, err
	}
	playlists, err := mergeDAVPlaylists(ctx, tx, incoming["playlists"])
	if err != nil {
		return 0, err
	}
	extras, err := mergeDAVExtras(ctx, tx, incoming)
	if err != nil {
		return 0, err
	}
	if err := tx.Commit(); err != nil {
		return 0, err
	}
	return favorites + playlists + extras, nil
}
