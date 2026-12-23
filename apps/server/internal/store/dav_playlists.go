package store

import (
	"context"
	"database/sql"
	"maps"
	"reflect"
	"strings"

	"melora/internal/davsync"
	"melora/internal/model"
)

func davPlaylistUID(key string, aliases map[string]string) string {
	id, album := model.SplitTrackKey(key)
	platform, mid, ok := strings.Cut(id, ":")
	if !ok || !davPlatform(platform) || !davPlatformID.MatchString(mid) {
		return ""
	}
	if original := aliases[key]; original != "" {
		mid = original
	} else if album != "" {
		mid = "MUSIC_" + mid
	}
	return platform + "_" + mid
}

func projectDAVPlaylist(p model.UserPlaylist, remoteID string, aliases map[string]string) (davsync.Row, error) {
	row := davsync.Row{"id": remoteID, "name": p.Title}
	assigned := make(map[string]string, len(p.Tracks))
	used := make(map[string]bool, len(p.Tracks))
	// 一个歌单内的章节和单曲须使用不同的安卓编号，成员基线与曲目共用这张映射。
	uidFor := func(key string) (string, error) {
		if uid := assigned[key]; uid != "" {
			return uid, nil
		}
		uid := davPlaylistUID(key, aliases)
		if uid == "" {
			return "", nil
		}
		if used[uid] {
			mid, kuwo := strings.CutPrefix(uid, "kw_")
			alternate := davsync.AlternateKuwoMid(mid)
			if !kuwo || alternate == "" || used["kw_"+alternate] {
				return "", ErrPlaylistConflict
			}
			uid = "kw_" + alternate
		}
		used[uid], assigned[key] = true, uid
		return uid, nil
	}
	// 安卓按原编号跟踪来源曲目。先为来源基线中的歌曲保留编号，
	// 即使这首歌已被排除、只剩同号章节在列表里。
	for _, keys := range [][]string{p.LastSyncedIDs, p.ExcludedImportedIDs} {
		for _, key := range keys {
			if _, album := model.SplitTrackKey(key); album == "" {
				if _, err := uidFor(key); err != nil {
					return nil, err
				}
			}
		}
	}
	songs := make([]davsync.Row, 0, len(p.Tracks))
	for _, track := range p.Tracks {
		song := davSong(track, "")
		if song == nil {
			continue
		}
		uid, err := uidFor(model.TrackKey(track))
		if err != nil {
			return nil, err
		}
		_, song["songmid"], _ = strings.Cut(uid, "_")
		songs = append(songs, song)
	}
	row["songs"] = songs
	if source := p.ImportSource; source != nil {
		row["importSource"] = davsync.Row{"source": source.Source, "value": source.Value}
		for _, field := range []struct {
			name string
			keys []string
		}{
			{"lastSyncedUids", p.LastSyncedIDs}, {"excludedImportedUids", p.ExcludedImportedIDs}, {"locallyAddedUids", p.LocallyAddedIDs},
		} {
			if field.keys == nil {
				continue
			}
			values := make([]string, 0, len(field.keys))
			for _, key := range field.keys {
				uid, err := uidFor(key)
				if err != nil {
					return nil, err
				}
				if uid != "" {
					values = append(values, uid)
				}
			}
			row[field.name] = values
		}
	}
	return row, nil
}

func davPlaylistIDs(raw any, members, aliases map[string]string) []string {
	var uids []string
	switch values := raw.(type) {
	case []string:
		uids = values
	case []any:
		uids = make([]string, 0, len(values))
		for _, value := range values {
			uids = append(uids, davString(value))
		}
	default:
		return nil
	}
	ids := make([]string, 0, len(uids))
	seen := make(map[string]bool, len(uids))
	for _, uid := range uids {
		id := members[uid]
		if id == "" {
			id = aliases[uid]
		}
		if id == "" {
			platform, mid, ok := strings.Cut(uid, "_")
			if !ok || !davPlatform(platform) || !davPlatformID.MatchString(mid) {
				continue
			}
			id = davsync.CanonicalKey("songs", davsync.Row{"source": platform, "songmid": mid})
			if !strings.HasPrefix(id, platform+":") {
				// A removed Android song can have only its legacy ID. Keep it portable
				// even when the row providing its hash is no longer in this record.
				id = platform + ":" + mid
			}
		}
		if !seen[id] {
			ids = append(ids, id)
			seen[id] = true
		}
	}
	return ids
}

func readDAVPlaylist(ctx context.Context, tx *sql.Tx, row davsync.Row, aliases map[string]string) (model.UserPlaylist, error) {
	result := model.UserPlaylist{ImportSource: davsync.PlaylistBinding(row)}
	songs := davPlaylistSongs(row)
	result.Tracks = make([]model.Track, 0, len(songs))
	ids := make(map[string]bool, len(songs))
	members := make(map[string]string, len(songs))
	for _, song := range songs {
		track, _, ok := davTrack(song)
		if !ok {
			continue
		}
		if err := rememberDAVSong(ctx, tx, song); err != nil {
			return model.UserPlaylist{}, err
		}
		key := model.TrackKey(track)
		members[davsync.Key("songs", song)] = key
		if !ids[key] {
			result.Tracks = append(result.Tracks, track)
			ids[key] = true
		}
	}
	if result.ImportSource != nil {
		result.LastSyncedIDs = davPlaylistIDs(row["lastSyncedUids"], members, aliases)
		result.ExcludedImportedIDs = davPlaylistIDs(row["excludedImportedUids"], members, aliases)
		result.LocallyAddedIDs = davPlaylistIDs(row["locallyAddedUids"], members, aliases)
		// 旧版 Android 只保存来源基线。缺字段时按与 Android 相同的差集迁移，
		// 显式的空数组则表示用户没有排除或手动添加任何歌曲。
		if row["excludedImportedUids"] == nil {
			for _, id := range result.LastSyncedIDs {
				if !ids[id] {
					result.ExcludedImportedIDs = append(result.ExcludedImportedIDs, id)
				}
			}
		}
		if row["locallyAddedUids"] == nil {
			baseline := trackIDSet(result.LastSyncedIDs)
			for _, track := range result.Tracks {
				if key := model.TrackKey(track); !baseline[key] {
					result.LocallyAddedIDs = append(result.LocallyAddedIDs, key)
				}
			}
		}
		if err := validatePlaylistImport(result); err != nil {
			return model.UserPlaylist{}, err
		}
	}
	return result, nil
}

func davPlaylistAliases(aliases map[string]string) map[string]string {
	ids := make(map[string]string, len(aliases))
	for id := range aliases {
		if uid := davPlaylistUID(id, aliases); uid != "" {
			if previous, exists := ids[uid]; exists && previous != id {
				// 原始别名有歧义时，当前歌单正文才可区分其含义。
				ids[uid] = ""
			} else {
				ids[uid] = id
			}
		}
	}
	return ids
}

// mergeDAVPlaylistAppends handles the initial or legacy exchange. An existing
// import's authoritative membership is updated only from an observed common version.
func mergeDAVPlaylistAppends(ctx context.Context, tx *sql.Tx, p *model.UserPlaylist, remote model.UserPlaylist) (int, error) {
	bind := p.ImportSource == nil && remote.ImportSource != nil
	if bind {
		p.ImportSource = remote.ImportSource
		p.LastSyncedIDs = remote.LastSyncedIDs
		p.ExcludedImportedIDs = remote.ExcludedImportedIDs
		p.LocallyAddedIDs = remote.LocallyAddedIDs
	}
	excluded := trackIDSet(p.ExcludedImportedIDs)
	tracks := make([]model.Track, 0, len(remote.Tracks))
	for _, track := range remote.Tracks {
		if !excluded[model.TrackKey(track)] {
			tracks = append(tracks, track)
		}
	}
	added, err := appendUserPlaylistTracks(ctx, tx, p, tracks)
	if err != nil {
		return 0, err
	}
	count := len(added)
	if bind {
		// The existing local list is retained when binding for the first time.
		// An exclusion cannot simultaneously apply to one of those retained songs.
		for _, track := range p.Tracks {
			delete(excluded, model.TrackKey(track))
		}
		var kept []string
		for _, id := range p.ExcludedImportedIDs {
			if excluded[id] {
				kept = append(kept, id)
			}
		}
		p.ExcludedImportedIDs = kept
		if err := writePlaylistImport(ctx, tx, *p); err != nil {
			return 0, err
		}
		count++
	} else if p.ImportSource != nil && len(added) > 0 {
		// Legacy/undiverged additive updates may include a song from the bound source.
		// Its original role is unknown until the common version is established.
		recordManualPlaylistAdditions(p, added)
		if err := writePlaylistImport(ctx, tx, *p); err != nil {
			return 0, err
		}
	}
	if count > 0 {
		return count, touchUserPlaylist(ctx, tx, p)
	}
	return 0, nil
}

// RestoreImportedPlaylist restores an Android backup row without fetching the
// original playlist. Separate backups with the same name keep their identities.
func (s *Store) RestoreImportedPlaylist(ctx context.Context, row davsync.Row) (model.UserPlaylist, error) {
	portable := maps.Clone(row)
	delete(portable, "description")
	if len(davPlaylistSongs(row)) > MaxUserPlaylistTracks {
		return model.UserPlaylist{}, ErrUserPlaylistTrackLimit
	}
	if err := davsync.Validate(davsync.Rows{"playlists": {portable}}); err != nil {
		return model.UserPlaylist{}, ErrInvalidPlaylistImport
	}
	origin := davsync.PlaylistBinding(row)
	if origin == nil {
		return model.UserPlaylist{}, ErrInvalidPlaylistImport
	}
	title, description, err := davTitleAndDescription(row)
	if err != nil {
		return model.UserPlaylist{}, err
	}
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return model.UserPlaylist{}, err
	}
	defer tx.Rollback()
	match, err := newDAVPlaylistMatch(ctx, tx)
	if err != nil {
		return model.UserPlaylist{}, err
	}
	remoteID := davID(row["id"])
	if !validPlaylistTrackID(remoteID) {
		return model.UserPlaylist{}, ErrInvalidPlaylistImport
	}
	id := match.localID(remoteID)
	var p model.UserPlaylist
	if id == "" {
		p, err = createUserPlaylist(ctx, tx, title, description)
	} else {
		p, err = readUserPlaylist(ctx, tx, id)
	}
	if err != nil {
		return model.UserPlaylist{}, err
	}
	if p.ImportSource != nil && !davsync.SamePlaylistBinding(p.ImportSource, origin) {
		return model.UserPlaylist{}, ErrPlaylistConflict
	}
	if id == "" {
		if err := match.add(ctx, tx, remoteID, p); err != nil {
			return model.UserPlaylist{}, err
		}
	}
	aliases, err := readDAVAliases(ctx, tx)
	if err != nil {
		return model.UserPlaylist{}, err
	}
	incoming, err := readDAVPlaylist(ctx, tx, row, davPlaylistAliases(aliases))
	if err != nil {
		return model.UserPlaylist{}, err
	}
	if _, err := mergeDAVPlaylistAppends(ctx, tx, &p, incoming); err != nil {
		return model.UserPlaylist{}, err
	}
	if err := tx.Commit(); err != nil {
		return model.UserPlaylist{}, err
	}
	playlistSummary(&p)
	return p, nil
}

func replaceDAVPlaylist(ctx context.Context, tx *sql.Tx, p *model.UserPlaylist, remote model.UserPlaylist) error {
	online := make(map[string]model.Track, len(p.Tracks))
	for _, t := range p.Tracks {
		online[model.TrackKey(t)] = t
	}
	incoming := make(map[string]bool, len(remote.Tracks))
	for i, t := range remote.Tracks {
		key := model.TrackKey(t)
		incoming[key] = true
		if prior, ok := online[key]; ok {
			remote.Tracks[i].CanDownload = prior.CanDownload
			remote.Tracks[i].CatalogQualities = prior.CatalogQualities
			remote.Tracks[i].Qualities = prior.Qualities
		}
	}
	// Keep the relative order of local-only tracks when applying the shared sequence.
	tracks := make([]model.Track, 0, len(remote.Tracks))
	next := 0
	for _, track := range p.Tracks {
		if !incoming[model.TrackKey(track)] && davSong(track, "") == nil {
			tracks = append(tracks, track)
		} else if next < len(remote.Tracks) {
			tracks = append(tracks, remote.Tracks[next])
			next++
		}
	}
	tracks = append(tracks, remote.Tracks[next:]...)
	if len(tracks) > MaxUserPlaylistTracks {
		return ErrUserPlaylistTrackLimit
	}
	if !reflect.DeepEqual(p.Tracks, tracks) {
		if err := replaceUserPlaylistTracks(ctx, tx, p.ID, tracks); err != nil {
			return err
		}
		p.Tracks = tracks
	}
	p.ImportSource = remote.ImportSource
	p.LastSyncedIDs = remote.LastSyncedIDs
	p.ExcludedImportedIDs = remote.ExcludedImportedIDs
	// Preserve device-only additions as well as the remote metadata.
	for _, id := range p.LocallyAddedIDs {
		if !incoming[id] {
			if track, ok := online[id]; ok && davSong(track, "") == nil {
				remote.LocallyAddedIDs = append(remote.LocallyAddedIDs, id)
			}
		}
	}
	p.LocallyAddedIDs = distinctPlaylistIDs(remote.LocallyAddedIDs)
	if err := writePlaylistImport(ctx, tx, *p); err != nil {
		return err
	}
	return touchUserPlaylist(ctx, tx, p)
}

func distinctPlaylistIDs(items []string) []string {
	seen := make(map[string]bool, len(items))
	result := items[:0]
	for _, item := range items {
		if !seen[item] {
			result = append(result, item)
			seen[item] = true
		}
	}
	return result
}

func mergeDAVPlaylistUpdates(ctx context.Context, tx *sql.Tx, updates []davsync.ImportedPlaylistUpdate) (int, error) {
	if len(updates) == 0 {
		return 0, nil
	}
	match, err := newDAVPlaylistMatch(ctx, tx)
	if err != nil {
		return 0, err
	}
	aliases, err := readDAVAliases(ctx, tx)
	if err != nil {
		return 0, err
	}
	ids := davPlaylistAliases(aliases)
	for _, update := range updates {
		remoteID := davID(update.Next["id"])
		id := match.localID(remoteID)
		if id == "" {
			return 0, ErrPlaylistConflict
		}
		current, err := readUserPlaylist(ctx, tx, id)
		if err != nil {
			return 0, err
		}
		projected, err := projectDAVPlaylist(current, remoteID, aliases)
		if err != nil {
			return 0, err
		}
		source := davsync.PlaylistBinding(update.Next)
		if update.Expected == "" || !davsync.SamePlaylistBinding(current.ImportSource, source) ||
			davsync.ImportedPlaylistSignature(projected) != update.Expected {
			return 0, ErrPlaylistConflict
		}
		remote, err := readDAVPlaylist(ctx, tx, update.Next, ids)
		if err != nil {
			return 0, err
		}
		if len(remote.Tracks) != len(davPlaylistSongs(update.Next)) {
			// Replacing a list with an incomplete projection would remove tracks.
			return 0, ErrInvalidPlaylistImport
		}
		if err := replaceDAVPlaylist(ctx, tx, &current, remote); err != nil {
			return 0, err
		}
	}
	return len(updates), nil
}
