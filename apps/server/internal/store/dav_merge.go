package store

import (
	"context"
	"database/sql"
	"encoding/json"
	"maps"
	"slices"
	"strings"
	"time"
	"unicode"

	"melora/internal/davsync"
	"melora/internal/model"
)

type davPlaylistMatch struct {
	byRemote map[string]string
	byLocal  map[string]string
	byTitle  map[string][]string
	bound    map[string]bool
}

func newDAVPlaylistMatch(ctx context.Context, tx *sql.Tx) (davPlaylistMatch, error) {
	rows, err := tx.QueryContext(ctx, `
 SELECT p.id,p.title,COALESCE(l.remote_id,''),i.playlist_id IS NOT NULL FROM user_playlists p
 LEFT JOIN dav_playlist_links l ON l.playlist_id=p.id
 LEFT JOIN user_playlist_imports i ON i.playlist_id=p.id ORDER BY p.id`)
	if err != nil {
		return davPlaylistMatch{}, err
	}
	defer rows.Close()
	out := davPlaylistMatch{
		byRemote: make(map[string]string), byLocal: make(map[string]string), byTitle: make(map[string][]string),
		bound: make(map[string]bool),
	}
	for rows.Next() {
		var id, title, remote string
		var bound bool
		if err := rows.Scan(&id, &title, &remote, &bound); err != nil {
			return davPlaylistMatch{}, err
		}
		out.byTitle[title] = append(out.byTitle[title], id)
		out.byLocal[id] = remote
		out.bound[id] = bound
		if remote != "" {
			out.byRemote[remote] = id
		}
	}
	return out, rows.Err()
}

func (m *davPlaylistMatch) localID(remoteID string) string {
	if _, exists := m.byLocal[remoteID]; exists {
		return remoteID
	}
	return m.byRemote[remoteID]
}

func (m *davPlaylistMatch) add(ctx context.Context, tx *sql.Tx, remoteID string, p model.UserPlaylist) error {
	m.byLocal[p.ID] = ""
	m.byTitle[p.Title] = append(m.byTitle[p.Title], p.ID)
	_, err := m.link(ctx, tx, remoteID, p.ID)
	return err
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
	davAliases, err := readDAVAliases(ctx, tx)
	if err != nil {
		return 0, err
	}
	aliases := davPlaylistAliases(davAliases)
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
		source := davsync.PlaylistBinding(row)
		id := m.localID(remote)
		if source == nil && len(m.byTitle[title]) == 1 && remoteTitles[title] == 1 && id == "" {
			candidate := m.byTitle[title][0]
			if m.byLocal[candidate] == "" && !m.bound[candidate] {
				id = candidate
			}
		}
		var p model.UserPlaylist
		if id == "" {
			p, err = createUserPlaylist(ctx, tx, title, description)
			if err != nil {
				return 0, err
			}
			if err := m.add(ctx, tx, remote, p); err != nil {
				return 0, err
			}
			changed++
		} else {
			p, err = readUserPlaylist(ctx, tx, id)
			if err != nil {
				return 0, err
			}
			if p.ImportSource != nil && source != nil && !davsync.SamePlaylistBinding(p.ImportSource, source) {
				continue
			}
			added, err := m.link(ctx, tx, remote, id)
			if err != nil {
				return 0, err
			}
			if added {
				changed++
			}
		}
		incoming, err := readDAVPlaylist(ctx, tx, row, aliases)
		if err != nil {
			return 0, err
		}
		count, err := mergeDAVPlaylistAppends(ctx, tx, &p, incoming)
		if err != nil {
			return 0, err
		}
		changed += count
		m.bound[p.ID] = p.ImportSource != nil
	}
	return changed, nil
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
			model.TrackKey(track), track)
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

// MergeDAVRecords 应用本轮新观察到的记录。已绑定来源的完整歌单更新须与同步前的快照相符。
func (s *Store) MergeDAVRecords(ctx context.Context, incoming davsync.Rows, updates ...davsync.ImportedPlaylistUpdate) (int, error) {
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
	updated, err := mergeDAVPlaylistUpdates(ctx, tx, updates)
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
	return favorites + playlists + updated + extras, nil
}
