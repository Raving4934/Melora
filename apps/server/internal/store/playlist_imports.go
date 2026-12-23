package store

import (
	"context"
	"database/sql"
	"encoding/json"
	"errors"
	"reflect"
	"slices"
	"strings"
	"time"

	"melora/internal/model"
	"melora/internal/playlistsource"
)

var (
	ErrPlaylistConflict      = errors.New("歌单已变更，请重新读取后再保存")
	ErrInvalidPlaylistImport = errors.New("在线歌单来源或更新记录无效")
)

type playlistMembership struct {
	LastSyncedIDs       []string `json:"lastSyncedIDs"`
	ExcludedImportedIDs []string `json:"excludedImportedIDs"`
	LocallyAddedIDs     []string `json:"locallyAddedIDs"`
}

func membershipOf(p model.UserPlaylist) playlistMembership {
	return playlistMembership{p.LastSyncedIDs, p.ExcludedImportedIDs, p.LocallyAddedIDs}
}

func readPlaylistMembership(raw string, p *model.UserPlaylist) error {
	var membership playlistMembership
	if err := json.Unmarshal([]byte(raw), &membership); err != nil {
		return err
	}
	p.LastSyncedIDs = membership.LastSyncedIDs
	p.ExcludedImportedIDs = membership.ExcludedImportedIDs
	p.LocallyAddedIDs = membership.LocallyAddedIDs
	return nil
}

func writePlaylistImport(ctx context.Context, tx *sql.Tx, p model.UserPlaylist) error {
	raw, err := json.Marshal(membershipOf(p))
	if err != nil {
		return err
	}
	source := p.ImportSource
	_, err = tx.ExecContext(ctx, `
 INSERT INTO user_playlist_imports (playlist_id,source,source_value,source_id,membership,last_synced_at,last_attempt_at,sync_warning)
 VALUES (?,?,?,?,?,?,?,?)
 ON CONFLICT(playlist_id) DO UPDATE SET source=excluded.source,source_value=excluded.source_value,
 source_id=excluded.source_id,membership=excluded.membership,last_synced_at=excluded.last_synced_at,
 last_attempt_at=excluded.last_attempt_at,sync_warning=excluded.sync_warning`,
		p.ID, source.Source, source.Value, source.ID, string(raw), p.LastSyncedAt, p.LastAttemptAt, p.SyncWarning)
	return err
}

func trackIDSet(ids []string) map[string]bool {
	result := make(map[string]bool, len(ids))
	for _, id := range ids {
		result[id] = true
	}
	return result
}

func recordManualPlaylistAdditions(p *model.UserPlaylist, added []model.Track) {
	baseline := trackIDSet(p.LastSyncedIDs)
	excluded := trackIDSet(p.ExcludedImportedIDs)
	local := trackIDSet(p.LocallyAddedIDs)
	for _, track := range added {
		// 恢复仍属原歌单的歌曲时取消排除，继续随来源更新。
		key := model.TrackKey(track)
		if !(baseline[key] && excluded[key]) && !local[key] {
			p.LocallyAddedIDs = append(p.LocallyAddedIDs, key)
			local[key] = true
		}
		delete(excluded, key)
	}
	p.ExcludedImportedIDs = slices.DeleteFunc(p.ExcludedImportedIDs, func(id string) bool { return !excluded[id] })
}

func recordPlaylistRemoval(p *model.UserPlaylist, id string) {
	if slices.Contains(p.LastSyncedIDs, id) && !slices.Contains(p.ExcludedImportedIDs, id) {
		p.ExcludedImportedIDs = append(p.ExcludedImportedIDs, id)
	}
	p.LocallyAddedIDs = slices.DeleteFunc(p.LocallyAddedIDs, func(local string) bool { return local == id })
}

func validPlaylistSource(source *model.PlaylistSource) bool {
	if source == nil || !validPlaylistTrackID(source.Value) {
		return false
	}
	link := playlistsource.Parse(source.Value)
	return link.Platform != "" && link.Platform == source.Source &&
		(source.ID == "" || validPlaylistTrackID(source.ID) && strings.HasPrefix(source.ID, source.Source+":") &&
			(link.ID == "" || source.ID == link.ID))
}

func validatePlaylistImport(p model.UserPlaylist) error {
	if !validPlaylistSource(p.ImportSource) {
		return ErrInvalidPlaylistImport
	}
	if len(p.Tracks) > MaxUserPlaylistTracks || len(p.LastSyncedIDs) > MaxUserPlaylistTracks {
		return ErrUserPlaylistTrackLimit
	}
	tracks := make(map[string]bool, len(p.Tracks))
	for _, track := range p.Tracks {
		key := model.TrackKey(track)
		if !validPlaylistTrackID(key) || tracks[key] {
			return ErrInvalidUserPlaylistTrack
		}
		tracks[key] = true
	}
	for _, ids := range [][]string{p.LastSyncedIDs, p.ExcludedImportedIDs, p.LocallyAddedIDs} {
		seen := make(map[string]bool, len(ids))
		for _, id := range ids {
			if !validPlaylistTrackID(id) || seen[id] {
				return ErrInvalidPlaylistImport
			}
			seen[id] = true
		}
	}
	return nil
}

// SavePlaylistImport 创建来源歌单，或原子保存与预览版本相符的歌单和来源基线。
func (s *Store) SavePlaylistImport(ctx context.Context, p model.UserPlaylist) (model.UserPlaylist, error) {
	title, description, err := playlistText(p.Title, p.Description)
	if err != nil {
		return model.UserPlaylist{}, err
	}
	p.Title, p.Description = title, description
	if err := validatePlaylistImport(p); err != nil {
		return model.UserPlaylist{}, err
	}
	if p.ID != "" {
		return s.changeUserPlaylist(ctx, p.ID, func(tx *sql.Tx, current *model.UserPlaylist) (bool, error) {
			if current.UpdatedAt != p.UpdatedAt {
				return false, ErrPlaylistConflict
			}
			// 本机音频标签的修改独立于歌单编辑，提交来源更新时沿用已写入的本机信息。
			local := make(map[string]model.Track)
			for _, track := range current.Tracks {
				if track.ProviderID == "local" {
					local[track.ID] = track
				}
			}
			if len(local) > 0 {
				p.Tracks = slices.Clone(p.Tracks)
				for i, track := range p.Tracks {
					if latest, ok := local[track.ID]; ok {
						p.Tracks[i] = latest
					}
				}
			}
			changedTracks := !slices.EqualFunc(current.Tracks, p.Tracks, func(first, second model.Track) bool {
				return reflect.DeepEqual(first, second)
			})
			if changedTracks {
				if err := replaceUserPlaylistTracks(ctx, tx, current.ID, p.Tracks); err != nil {
					return false, err
				}
			}
			changed := changedTracks || current.Title != p.Title || current.Description != p.Description ||
				!reflect.DeepEqual(current.ImportSource, p.ImportSource) || !reflect.DeepEqual(membershipOf(*current), membershipOf(p))
			p.CreatedAt = current.CreatedAt
			*current = p
			return changed, writePlaylistImport(ctx, tx, p)
		})
	}
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return model.UserPlaylist{}, err
	}
	defer tx.Rollback()
	header, err := createUserPlaylist(ctx, tx, title, description)
	if err != nil {
		return model.UserPlaylist{}, err
	}
	p.ID, p.CreatedAt, p.UpdatedAt = header.ID, header.CreatedAt, header.UpdatedAt
	if err := writeUserPlaylistTracks(ctx, tx, p.ID, 0, p.Tracks); err != nil {
		return model.UserPlaylist{}, err
	}
	if err := writePlaylistImport(ctx, tx, p); err != nil {
		return model.UserPlaylist{}, err
	}
	if err := tx.Commit(); err != nil {
		return model.UserPlaylist{}, err
	}
	playlistSummary(&p)
	return p, nil
}

func (s *Store) PlaylistAutoUpdate(ctx context.Context) (bool, error) {
	var enabled bool
	err := s.db.QueryRowContext(ctx, "SELECT enabled FROM playlist_auto_update WHERE id=1").Scan(&enabled)
	return enabled, err
}

func (s *Store) SetPlaylistAutoUpdate(ctx context.Context, enabled bool) error {
	_, err := s.db.ExecContext(ctx, "UPDATE playlist_auto_update SET enabled=? WHERE id=1", enabled)
	return err
}

// RecordPlaylistAttempt 更新当前歌单的检查状态。检查结束时歌单若已变更，丢弃过时回执。
func (s *Store) RecordPlaylistAttempt(ctx context.Context, id, expectedUpdatedAt, at, warning string) error {
	if _, err := time.Parse(time.RFC3339Nano, at); err != nil {
		return ErrInvalidPlaylistImport
	}
	result, err := s.db.ExecContext(ctx, `
 UPDATE user_playlist_imports SET last_attempt_at=?,sync_warning=? WHERE playlist_id=?
 AND (last_attempt_at='' OR julianday(last_attempt_at)<=julianday(?))
 AND EXISTS (SELECT 1 FROM user_playlists WHERE id=? AND updated_at=?)`,
		at, warning, id, at, id, expectedUpdatedAt)
	if err != nil {
		return err
	}
	n, err := result.RowsAffected()
	if err == nil && n == 0 {
		return ErrPlaylistConflict
	}
	return err
}
