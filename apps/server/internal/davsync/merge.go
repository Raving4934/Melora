package davsync

import (
	"encoding/json"
	"maps"
	"math"
	"slices"
	"strconv"
	"strings"
)

type remoteRow struct {
	id         string
	heads      []*edit
	row        Row
	stamp      string
	conflicted bool
}

func sameJSON(left, right any) bool {
	switch v := left.(type) {
	case nil:
		return right == nil
	case bool:
		r, ok := right.(bool)
		return ok && v == r
	case string:
		r, ok := right.(string)
		return ok && v == r
	case Row:
		r, ok := right.(Row)
		if !ok || len(v) != len(r) || (v == nil) != (r == nil) {
			return false
		}
		for key, val := range v {
			next, ok := r[key]
			if !ok || !sameJSON(val, next) {
				return false
			}
		}
		return true
	}
	if size, ok := sliceLength(left); ok {
		other, ok := sliceLength(right)
		if !ok || size != other {
			return false
		}
		for i := range size {
			if !sameJSON(sliceItem(left, i), sliceItem(right, i)) {
				return false
			}
		}
		return true
	}
	// The same integer can arrive from SQL, the browser, or an Android JSON number.
	// Prefer integral comparison so adjacent int64 values never round to the same timestamp.
	if n, ok := number(left); ok {
		m, ok := number(right)
		return ok && n == m
	}
	l, lok := floatNumber(left)
	r, rok := floatNumber(right)
	return lok && rok && l == r
}

func sliceLength(value any) (int, bool) {
	switch list := value.(type) {
	case []Row:
		return len(list), true
	case []any:
		return len(list), true
	case []string:
		return len(list), true
	}
	return 0, false
}

func sliceItem(value any, index int) any {
	switch list := value.(type) {
	case []Row:
		return list[index]
	case []any:
		return list[index]
	case []string:
		return list[index]
	}
	return nil
}

func floatNumber(value any) (float64, bool) {
	switch n := value.(type) {
	case json.Number:
		f, err := n.Float64()
		return f, err == nil
	case float64:
		return n, true
	}
	return 0, false
}

func joinedClock(edits []*edit) clock {
	result := make(clock)
	for _, edit := range edits {
		for device, n := range edit.clock {
			result[device] = max(result[device], n)
		}
	}
	return result
}

func commonClock(edits []*edit) clock {
	common := maps.Clone(edits[0].clock)
	for _, edit := range edits[1:] {
		for device, rev := range common {
			if n := edit.clock[device]; n < rev {
				if n == 0 {
					delete(common, device)
				} else {
					common[device] = n
				}
			}
		}
	}
	return common
}

func bookChapter(row Row) string {
	song, _ := row["song"].(Row)
	return Key("songs", song)
}

func bookPoint(row Row) int64 {
	if row["completed"] == true {
		return math.MaxInt64
	}
	position, _ := number(row["positionMs"])
	return position
}

func bookSignature(row Row) string {
	value, _ := json.Marshal([]any{bookChapter(row), row["positionMs"], row["completed"], row["updatedAt"]})
	return string(value)
}

func equivalentBook(first, second Row) bool {
	return bookChapter(first) == bookChapter(second) && bookPoint(first) == bookPoint(second)
}

func bookCanAdvance(from, to Row) bool {
	return bookChapter(from) == bookChapter(to) && bookPoint(to) >= bookPoint(from)
}

func mergeBookHeads(edits []*edit) Row {
	first := edits[0].after
	allEqual := true
	latest := first
	for _, edit := range edits[1:] {
		allEqual = allEqual && equivalentBook(first, edit.after)
		if rowTime(edit.after, "updatedAt") >= rowTime(latest, "updatedAt") {
			latest = edit.after
		}
	}
	if allEqual {
		return latest
	}
	common := commonClock(edits)
	var original Row
	haveAnchor := false
	for _, edit := range edits {
		if edit.rewind != nil && edit.rewind.sequence > common[edit.rewind.device] {
			return nil
		}
		if !edit.decision && maps.Equal(edit.ancestor, common) {
			if edit.before == nil || haveAnchor && !sameJSON(edit.before, original) {
				return nil
			}
			original, haveAnchor = edit.before, true
		}
	}
	if !haveAnchor {
		return nil
	}
	furthest := first
	for _, edit := range edits {
		if !bookCanAdvance(original, edit.after) {
			return nil
		}
		if bookPoint(edit.after) >= bookPoint(furthest) {
			furthest = edit.after
		}
	}
	return furthest
}

func reviewHeads(field string, edits []*edit) (Row, bool) {
	first := edits[0].after
	allEqual, deleted := true, first == nil
	for _, edit := range edits[1:] {
		allEqual = allEqual && sameJSON(edit.after, first)
		deleted = deleted || edit.after == nil
	}
	if allEqual {
		return first, false
	}
	if deleted {
		return nil, true
	}
	switch field {
	case "books":
		row := mergeBookHeads(edits)
		return row, row == nil
	case "playlists":
		return nil, true // 分叉的曲序和绑定由安卓处理。
	case "favorites", "recents":
		for _, edit := range edits[1:] {
			if isChapter(edit.after) != isChapter(first) {
				return nil, true
			}
		}
	}
	latest := first
	for _, edit := range edits[1:] {
		if historyTime(field, edit.after) >= historyTime(field, latest) {
			latest = edit.after
		}
	}
	return latest, false
}

func groupKey(raw rowID, row Row) rowID {
	if row != nil {
		return rowID{raw.field, CanonicalKey(raw.field, row)}
	}
	source, identity, split := strings.Cut(raw.id, "_")
	if split && platform(source) {
		switch raw.field {
		case "favorites", "recents":
			return groupKey(raw, Row{"source": source, "songmid": identity})
		case "favoritePlaylists":
			return groupKey(raw, Row{"source": source, "id": identity, "name": raw.id})
		}
	}
	return raw
}

type markedEdit struct {
	entry *edit
	mark  string
}

type window struct {
	cleared int64
	floors  map[string]int64
}

func (w window) contains(field string, timestamp int64) bool {
	stamp, _ := history(field)
	return stamp == "" || timestamp >= w.floors[field] && (w.cleared == 0 || timestamp > w.cleared)
}

func (w window) includes(entry *edit) bool {
	timestamp := entry.deletedPlaybackTime
	if entry.after != nil {
		timestamp = historyTime(entry.key.field, entry.after)
	}
	return w.contains(entry.key.field, timestamp)
}

func editRow(entry *edit) Row {
	if entry.after != nil {
		return entry.after
	}
	return entry.before
}

func trackWireField(field string) bool {
	return field == "recents" || field == "favorites"
}

func groupTrackVersions(raw rowID, versions []markedEdit) [][]markedEdit {
	if len(versions) < 2 || !trackWireField(raw.field) || !strings.HasPrefix(raw.id, "kw_") {
		return [][]markedEdit{versions}
	}
	// 保留 Android 的原始键与编辑时钟，在合并时按曲目及父书区分内容。
	byTrack := make(map[rowID][]markedEdit)
	for _, version := range versions {
		row := editRow(version.entry)
		if row == nil && raw.field == "recents" && version.entry.deletedPlaybackTime > 0 {
			// 旧设备的删除决议只有原始键和播放时间。优先依据已经观察到的同一条记录认出其类型。
			for _, other := range versions {
				candidate := editRow(other.entry)
				if historyTime(raw.field, candidate) != version.entry.deletedPlaybackTime {
					continue
				}
				if row == nil || covers(version.entry.clock, other.entry.clock) {
					row = candidate
				}
				if !isChapter(candidate) && covers(version.entry.clock, other.entry.clock) {
					break
				}
			}
		}
		key := groupKey(raw, row)
		byTrack[key] = append(byTrack[key], version)
	}
	groups := make([][]markedEdit, 0, len(byTrack))
	for _, key := range sortedRows(byTrack) {
		groups = append(groups, byTrack[key])
	}
	return groups
}

func replayAfterAliasDeletion(key rowID, play, deleted remoteRow) bool {
	if key.field != "recents" || play.row == nil || play.conflicted || deleted.row != nil || deleted.conflicted {
		return false
	}
	timestamp := historyTime(key.field, play.row)
	for _, head := range deleted.heads {
		if head.deletedPlaybackTime == 0 || timestamp <= head.deletedPlaybackTime {
			return false
		}
	}
	observed := joinedClock(deleted.heads)
	return slices.ContainsFunc(play.heads, func(head *edit) bool {
		return covers(head.clock, observed) && !covers(observed, head.clock)
	})
}

func readView(dir directory) (map[rowID]remoteRow, window) {
	historyWindow := window{dir.legacyClear, make(map[string]int64)}
	candidates := make(map[rowID][]markedEdit)
	for _, record := range dir.replicas {
		historyWindow.cleared = max(historyWindow.cleared, record.clearedAt)
		for field, floor := range record.floor {
			historyWindow.floors[field] = max(historyWindow.floors[field], floor)
		}
		for _, entry := range record.edits {
			mark := record.device + ":" + strconv.FormatInt(entry.clock[record.device], 10)
			candidates[entry.key] = append(candidates[entry.key], markedEdit{entry, mark})
		}
	}
	visible := make(map[rowID]remoteRow)
	for _, raw := range sortedRows(candidates) {
		versions := candidates[raw]
		inside := make([]markedEdit, 0, len(versions))
		for _, version := range versions {
			if historyWindow.includes(version.entry) {
				inside = append(inside, version)
			}
		}
		for _, group := range groupTrackVersions(raw, inside) {
			if len(group) == 0 {
				continue
			}
			var heads []*edit
			var marks []string
			for _, candidate := range group {
				dominated := slices.ContainsFunc(group, func(other markedEdit) bool {
					return other.entry != candidate.entry &&
						covers(other.entry.clock, candidate.entry.clock) &&
						!covers(candidate.entry.clock, other.entry.clock)
				})
				if !dominated {
					heads, marks = append(heads, candidate.entry), append(marks, candidate.mark)
				}
			}
			row, conflict := reviewHeads(raw.field, heads)
			known := row
			if known == nil {
				if trackWireField(raw.field) && strings.HasPrefix(raw.id, "kw_") {
					// 同组的正文仍可帮助识别只有原始键的删除标记。旧编辑的前后类型可能不同。
					for _, candidate := range group {
						if known = editRow(candidate.entry); known != nil {
							break
						}
					}
				} else {
					for _, entry := range heads {
						if known = entry.before; known != nil {
							break
						}
					}
					for _, entry := range heads {
						if known == nil {
							known = entry.after
						}
					}
				}
			}
			key := groupKey(raw, known)
			next := remoteRow{id: raw.id, heads: heads, row: row, stamp: strings.Join(marks, "/"), conflicted: conflict}
			prior, exists := visible[key]
			switch {
			case !exists || replayAfterAliasDeletion(key, next, prior):
				visible[key] = next
			case replayAfterAliasDeletion(key, prior, next):
				// 播放发生在已确认的删除之后，即使这次使用另一种原始编号也应保留。
			case prior.row == nil || next.row == nil || prior.conflicted || next.conflicted:
				prior.row, prior.conflicted = nil, true
				visible[key] = prior
			case historyTime(key.field, next.row) > historyTime(key.field, prior.row):
				visible[key] = next
			}
		}
	}
	for field, rows := range dir.legacy {
		for _, row := range rows {
			id := Key(field, row)
			key := groupKey(rowID{field, id}, row)
			timestamp := historyTime(field, row)
			if _, exists := visible[key]; exists || !historyWindow.contains(field, timestamp) {
				continue
			}
			if field == "books" {
				timestamp = rowTime(row, "updatedAt")
			}
			visible[key] = remoteRow{id: id, row: row, stamp: "legacy:" + strconv.FormatInt(timestamp, 10)}
		}
	}
	return visible, historyWindow
}

func sortedRows[T any](items map[rowID]T) []rowID {
	keys := slices.Collect(maps.Keys(items))
	slices.SortFunc(keys, func(a, b rowID) int {
		if a.field == b.field {
			return strings.Compare(a.id, b.id)
		}
		return strings.Compare(a.field, b.field)
	})
	return keys
}

func localView(rows Rows, remote map[rowID]remoteRow) map[rowID]Row {
	localCounts := make(map[string]int)
	for _, row := range rows["playlists"] {
		localCounts[stringValue(row["name"])]++
	}
	remoteNames := make(map[string]rowID)
	for key, record := range remote {
		if key.field == "playlists" && record.row != nil && PlaylistBinding(record.row) == nil {
			name := stringValue(record.row["name"])
			if _, exists := remoteNames[name]; exists {
				remoteNames[name] = rowID{}
			} else {
				remoteNames[name] = key
			}
		}
	}
	local := make(map[rowID]Row)
	for field, rows := range rows {
		for _, row := range rows {
			key := rowID{field, CanonicalKey(field, row)}
			if _, exists := remote[key]; !exists && field == "playlists" && PlaylistBinding(row) == nil {
				name := stringValue(row["name"])
				if other := remoteNames[name]; localCounts[name] == 1 && other.id != "" {
					key = other
				}
			}
			prior := local[key]
			if prior == nil || historyTime(field, row) > historyTime(field, prior) {
				local[key] = row
			}
		}
	}
	return local
}

func seenMembers(prior []string, playlists ...Row) map[string]bool {
	seen := make(map[string]bool, len(prior))
	for _, id := range prior {
		seen[id] = true
	}
	for _, row := range playlists {
		songs, _ := rowSongs(row)
		for _, song := range songs {
			seen[CanonicalKey("songs", song)] = true
		}
	}
	return seen
}

func newSongs(playlist Row, seen map[string]bool) []Row {
	songs, _ := rowSongs(playlist)
	var result []Row
	for _, song := range songs {
		id := CanonicalKey("songs", song)
		if !seen[id] {
			result = append(result, song)
			seen[id] = true
		}
	}
	return result
}

func put(row Row, key string, value any) Row {
	next := maps.Clone(row)
	next[key] = value
	return next
}

func newerLocal(field string, local Row, remote remoteRow, prior seenRow) (Row, bool) {
	row := remote.row
	if remote.conflicted || len(remote.heads) == 0 {
		return nil, false
	}
	stamp, _ := history(field)
	timestamp := historyTime(field, local)
	if row == nil {
		var removed int64
		var before Row
		for _, head := range remote.heads {
			removed = max(removed, head.deletedPlaybackTime)
			if before == nil {
				before = head.before
			}
		}
		if stamp == "" || removed == 0 || timestamp <= removed {
			return nil, false
		}
		if before != nil {
			if field == "recents" && isChapter(before) != isChapter(local) {
				return nil, false
			}
			return put(before, stamp, timestamp), false
		}
		if Key(field, local) == remote.id {
			return local, false
		}
		return nil, false
	}
	switch field {
	case "playlists":
		localSource, remoteSource := PlaylistBinding(local), PlaylistBinding(row)
		sameSource := SamePlaylistBinding(localSource, remoteSource)
		if localSource != nil && remoteSource != nil && !sameSource {
			return nil, true
		}
		if prior.Playlist != "" && sameSource {
			signature := ImportedPlaylistSignature(local)
			if signature == prior.Playlist || signature == ImportedPlaylistSignature(row) {
				return nil, false
			}
			if prior.Stamp != remote.stamp || playlistMediaConflict(local, row) {
				return nil, true
			}
			// The branch was observed at the same complete source snapshot.
			// Preserve the remote ID and title, as with an ordinary DAV append.
			next := put(local, "id", row["id"])
			next["name"] = row["name"]
			return next, false
		}
		if prior.Members != nil {
			additions := newSongs(local, seenMembers(prior.Members, row))
			if len(additions) != 0 {
				original, _ := rowSongs(row)
				merged, ok := appendPlaylistWireSongs(original, additions)
				if !ok {
					return nil, true
				}
				return put(row, "songs", merged), false
			}
		}
	case "books":
		if rowTime(local, "updatedAt") <= rowTime(row, "updatedAt") || equivalentBook(row, local) {
			return nil, false
		}
		if bookCanAdvance(row, local) || prior.Stamp == remote.stamp && prior.LocalBook != "" && prior.LocalBook != bookSignature(local) {
			return local, false
		}
		return nil, true
	default:
		if stamp != "" && timestamp > historyTime(field, row) {
			if field == "recents" && isChapter(row) != isChapter(local) {
				return nil, true
			}
			return put(row, stamp, timestamp), false
		}
	}
	return nil, false
}

func newerRemote(field string, remote remoteRow, local Row, prior seenRow) (Row, bool) {
	row := remote.row
	if row == nil || remote.conflicted {
		return nil, false
	}
	if prior.Stamp == remote.stamp {
		return nil, field == "books" && prior.Conflict && local != nil && !equivalentBook(row, local)
	}
	if local == nil {
		return row, false
	}
	switch field {
	case "playlists":
		songs := newSongs(row, seenMembers(prior.Members, local))
		if len(songs) != 0 || PlaylistBinding(local) == nil && PlaylistBinding(row) != nil {
			return put(row, "songs", songs), false
		}
		return nil, false
	case "books":
		if rowTime(row, "updatedAt") <= rowTime(local, "updatedAt") || equivalentBook(row, local) {
			return nil, false
		}
		if bookCanAdvance(local, row) || prior.LocalBook == bookSignature(local) {
			return row, false
		}
		return nil, true
	default:
		if stamp, _ := history(field); stamp == "" || historyTime(field, row) <= historyTime(field, local) {
			return nil, false
		}
		if field == "recents" && isChapter(row) != isChapter(local) {
			return nil, true
		}
		return row, false
	}
}

func plannedEdit(owner revision, key rowID, value Row, prior remoteRow, previous *edit) *edit {
	observed := joinedClock(prior.heads)
	clock := maps.Clone(observed)
	clock[owner.device] = owner.sequence
	ancestor, before := observed, prior.row
	if len(prior.heads) == 0 {
		before = nil
	}
	sameBranch := previous != nil && maps.Equal(previous.clock, observed)
	if sameBranch {
		ancestor, before = previous.ancestor, previous.before
	}
	var rewind *revision
	if key.field == "books" && prior.row != nil && bookChapter(prior.row) == bookChapter(value) {
		if bookPoint(value) < bookPoint(prior.row) {
			rewind = &owner
		} else if sameBranch {
			rewind = previous.rewind
		}
	}
	return &edit{key: key, clock: clock, ancestor: ancestor, before: before, after: value, rewind: rewind}
}
