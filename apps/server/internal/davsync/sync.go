package davsync

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"math"
	"slices"
	"strings"
)

type publication struct {
	name string
	body []byte
}

// 酷我历史的线格式仍使用 Android 原始键。同号的两种记录无法占用同一键时使用另一种既有别名。
func recentWireRow(key rowID, row Row, view map[rowID]remoteRow, owned map[rowID]*edit) Row {
	mid := optionalID(row["songmid"])
	id := strings.TrimPrefix(mid, "MUSIC_")
	if key.field != "recents" || row["source"] != "kw" || !decimalID.MatchString(id) {
		return row
	}
	other := rowID{key.field, CanonicalKey(key.field, put(row, "isBookChapter", !isChapter(row)))}
	inUse := func(mid string) bool {
		raw := rowID{key.field, "kw_" + mid}
		if view[other].id == raw.id {
			return true
		}
		entry := owned[raw]
		return entry != nil && groupKey(raw, recentEditRow(entry)) == other
	}
	if !inUse(mid) {
		return row
	}
	alias := "MUSIC_" + id
	if mid == alias {
		alias = id
	}
	if inUse(alias) {
		return nil
	}
	return put(row, "songmid", alias)
}

func planPublication(ctx context.Context, device string, dir directory, current map[rowID]Row, view map[rowID]remoteRow, prior checkout, window window, conflicts map[rowID]bool) (publication, error) {
	owned := make(map[rowID]*edit)
	record := replica{device: device, floor: make(map[string]int64)}
	for _, head := range dir.replicas {
		if head.device == device {
			for _, entry := range head.edits {
				owned[entry.key] = entry
			}
			record.clearedAt, record.floor = head.clearedAt, head.floor
			break
		}
	}
	for _, key := range sortedRows(current) {
		if err := ctx.Err(); err != nil {
			return publication{}, err
		}
		row := current[key]
		if !window.contains(key.field, historyTime(key.field, row)) {
			continue
		}
		previous, exists := view[key]
		if exists {
			var conflict bool
			row, conflict = newerLocal(key.field, row, previous, prior.Rows[key.baselineKey()])
			if conflict {
				conflicts[key] = true
			}
			if row == nil {
				continue
			}
		}
		row = recentWireRow(key, row, view, owned)
		if row == nil {
			conflicts[key] = true
			continue
		}
		if dir.ownSequence == math.MaxInt64 {
			return publication{}, errors.New("本机 WebDAV 记录序号已达上限")
		}
		record.sequence = dir.ownSequence + 1
		raw := rowID{key.field, Key(key.field, row)}
		if key.field == "recents" && previous.row != nil && previous.id != raw.id {
			// 沿用已经观察到的分支时钟。设备文件要求前后正文使用同一个原始键。
			previous.row = put(previous.row, "songmid", row["songmid"])
		}
		entry := plannedEdit(revision{device, record.sequence}, raw, row, previous, owned[raw])
		owned[raw] = entry
		view[key] = remoteRow{id: raw.id, row: row, heads: []*edit{entry}, stamp: fmt.Sprintf("%s:%d", device, record.sequence)}
	}
	if record.sequence == 0 {
		return publication{}, nil
	}
	if _, exists := dir.names[device]; !exists && len(dir.names) >= 128 {
		return publication{}, errors.New("WebDAV 同步目录中的设备过多")
	}
	for _, key := range sortedRows(owned) {
		if entry := owned[key]; window.includes(entry) {
			record.edits = append(record.edits, entry)
		}
	}
	if len(record.edits) > 60_000 {
		return publication{}, tooManyRows
	}
	name, data, err := encodeReplica(record)
	if err != nil {
		return publication{}, err
	}
	dir.names[device] = name
	return publication{name, data}, nil
}

func collectIncoming(view map[rowID]remoteRow, current map[rowID]Row, prior checkout, conflicts map[rowID]bool) (Rows, []ImportedPlaylistUpdate, map[string]seenRow) {
	incoming := make(Rows)
	var updates []ImportedPlaylistUpdate
	observed := make(map[string]seenRow, len(view))
	for _, key := range sortedRows(view) {
		remote, local := view[key], current[key]
		encodedKey := key.baselineKey()
		previous := prior.Rows[encodedKey]
		state := seenRow{Stamp: remote.stamp}
		paired := false
		if key.field == "playlists" && SamePlaylistBinding(PlaylistBinding(local), PlaylistBinding(remote.row)) {
			currentSignature := ImportedPlaylistSignature(local)
			nextSignature := ImportedPlaylistSignature(remote.row)
			switch {
			case currentSignature == nextSignature:
				paired = true
				state.Playlist = currentSignature
			case previous.Playlist != "":
				paired = true
				state.Playlist = previous.Playlist
				if previous.Stamp != remote.stamp {
					if currentSignature == previous.Playlist && !playlistMediaConflict(local, remote.row) {
						updates = append(updates, ImportedPlaylistUpdate{Expected: currentSignature, Next: remote.row})
						state.Playlist = nextSignature
					} else {
						conflicts[key] = true
						state.Stamp = previous.Stamp
					}
				}
			}
		}
		var pulled Row
		if !paired {
			var conflict bool
			pulled, conflict = newerRemote(key.field, remote, local, previous)
			if conflict {
				conflicts[key] = true
			}
			if pulled != nil {
				incoming[key.field] = append(incoming[key.field], pulled)
				if key.field == "playlists" && local == nil {
					state.Playlist = ImportedPlaylistSignature(pulled)
				}
			}
			if key.field == "playlists" && remote.conflicted {
				state.Stamp, state.Playlist = previous.Stamp, previous.Playlist
			}
		}
		if key.field == "playlists" && remote.row != nil {
			members := seenMembers(previous.Members, local, remote.row)
			state.Members = make([]string, 0, len(members))
			for member := range members {
				state.Members = append(state.Members, member)
			}
			slices.Sort(state.Members)
		}
		if key.field == "books" {
			checkpoint := pulled
			if checkpoint == nil {
				checkpoint = local
			}
			if checkpoint != nil {
				state.LocalBook = bookSignature(checkpoint)
			}
			state.Conflict = conflicts[key]
		}
		observed[encodedKey] = state
	}
	for _, field := range []string{"recents", "recentContainers"} {
		rows := incoming[field]
		if len(rows) > 0 {
			_, limit := history(field)
			slices.SortStableFunc(rows, func(first, second Row) int {
				a, b := historyTime(field, first), historyTime(field, second)
				if a > b {
					return -1
				}
				if a < b {
					return 1
				}
				return 0
			})
			incoming[field] = rows[:min(len(rows), limit)]
		}
	}
	return incoming, updates, observed
}

// Sync merges portable local rows with the Android records directory and returns
// additions and updates to apply. Store the returned baseline together with those
// rows only after applying them successfully. The caller owns per-device serialization.
func Sync(ctx context.Context, files, legacy Files, deviceID string, local Rows, baseline json.RawMessage) (Result, error) {
	if files == nil || !actorName.MatchString(deviceID) || strings.HasPrefix(deviceID, legacyPrefix) {
		return Result{}, errors.New("本机 WebDAV 同步设备标识无效")
	}
	if err := ctx.Err(); err != nil {
		return Result{}, err
	}
	if err := Validate(local); err != nil {
		return Result{}, err
	}
	prior, err := loadBaseline(baseline)
	if err != nil {
		return Result{}, err
	}
	dir, err := readHeads(ctx, files, legacy, deviceID, prior.Files)
	if err != nil {
		return Result{}, err
	}
	view, window := readView(dir)
	current := localView(local, view)
	conflicts := make(map[rowID]bool)
	for key, row := range view {
		if row.conflicted {
			conflicts[key] = true
		}
	}
	publish, err := planPublication(ctx, deviceID, dir, current, view, prior, window, conflicts)
	if err != nil {
		return Result{}, err
	}
	incoming, updates, observed := collectIncoming(view, current, prior, conflicts)
	next, err := json.Marshal(checkout{Version: 1, Files: dir.names, Rows: observed})
	if err != nil {
		return Result{}, err
	}
	if _, err := jsonWithinBudget(next, materializedTokens); err != nil {
		return Result{}, err
	}
	if err := ctx.Err(); err != nil {
		return Result{}, err
	}
	if publish.name != "" {
		if err := files.Write(ctx, publish.name, publish.body); err != nil {
			return Result{}, err
		}
		data, err := files.Read(ctx, publish.name)
		if err != nil {
			return Result{}, err
		}
		if !bytes.Equal(data, publish.body) {
			return Result{}, errors.New("WebDAV 服务器未完整保存设备记录，请重试")
		}
	}
	if err := ctx.Err(); err != nil {
		return Result{}, err
	}
	return Result{Incoming: incoming, PlaylistUpdates: updates, Baseline: next, Changed: publish.name != "", Conflicts: len(conflicts)}, nil
}
