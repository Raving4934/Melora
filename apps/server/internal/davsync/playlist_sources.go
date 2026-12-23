package davsync

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"slices"
	"strings"

	"melora/internal/model"
	"melora/internal/playlistsource"
)

// PlaylistBinding recovers the platform and any statically known ID without
// visiting the link. Keep the exact Android link for the next portable snapshot.
func PlaylistBinding(row Row) *model.PlaylistSource {
	source, ok := row["importSource"].(Row)
	if !ok {
		return nil
	}
	value := stringValue(source["value"])
	link := playlistsource.Parse(value)
	if link.Platform == "" || link.Platform != stringValue(source["source"]) {
		return nil
	}
	return &model.PlaylistSource{Source: link.Platform, Value: value, ID: link.ID}
}

func SamePlaylistBinding(a, b *model.PlaylistSource) bool {
	return a != nil && b != nil && a.Source == b.Source &&
		(a.Value == b.Value || a.ID != "" && a.ID == b.ID)
}

func playlistChapterAlbum(song Row) string {
	if isChapter(song) {
		return bookAlbumID(stringValue(song["source"]), optionalID(song["albumId"]))
	}
	return ""
}

func playlistMediaConflict(a, b Row) bool {
	ours, _ := rowSongs(a)
	theirs, _ := rowSongs(b)
	byWire := make(map[string]string, len(ours))
	ourTracks := make(map[string]bool, len(ours))
	theirTracks := make(map[string]bool, len(theirs))
	for _, song := range ours {
		key := CanonicalKey("songs", song)
		byWire[Key("songs", song)], ourTracks[key] = key, true
	}
	for _, song := range theirs {
		theirTracks[CanonicalKey("songs", song)] = true
	}
	for _, song := range theirs {
		key := CanonicalKey("songs", song)
		old, reused := byWire[Key("songs", song)]
		// 允许同号的两个实体共存。只有旧编号被单独改成另一种内容时才保留冲突。
		if reused && old != key && !ourTracks[key] && !theirTracks[old] {
			return true
		}
	}
	return false
}

func appendPlaylistWireSongs(original, additions []Row) ([]Row, bool) {
	used := make(map[string]bool, len(original)+len(additions))
	songs := slices.Grow(slices.Clone(original), len(additions))
	for _, song := range original {
		used[Key("songs", song)] = true
	}
	for _, song := range additions {
		id := Key("songs", song)
		if used[id] {
			mid, kuwo := strings.CutPrefix(id, "kw_")
			alternate := AlternateKuwoMid(mid)
			if !kuwo || alternate == "" || used["kw_"+alternate] {
				return nil, false
			}
			song = put(song, "songmid", alternate)
			id = "kw_" + alternate
		}
		used[id] = true
		songs = append(songs, song)
	}
	return songs, true
}

// ImportedPlaylistSignature covers the portable fields that can replace
// existing membership. A local title or on-device song is outside this state.
func ImportedPlaylistSignature(row Row) string {
	source := PlaylistBinding(row)
	if source == nil {
		return ""
	}
	identity := source.Value
	if source.ID != "" {
		identity = source.ID
	}
	songs, _ := rowSongs(row)
	members := make([][2]string, len(songs))
	aliases := make(map[string]string, len(songs))
	counts := make(map[string]int, len(songs))
	for i, song := range songs {
		id, _ := model.SplitTrackKey(CanonicalKey("songs", song))
		members[i] = [2]string{id, playlistChapterAlbum(song)}
		counts[id]++
	}
	for i, song := range songs {
		id := members[i][0]
		if counts[id] > 1 {
			// 同号成员的来源基线和手动加入状态也须分开。旧单成员签名保留版本兼容。
			id = CanonicalKey("songs", song)
		}
		aliases[Key("songs", song)] = id
	}
	data := []any{source.Source, identity, members}
	for _, field := range []string{"lastSyncedUids", "excludedImportedUids", "locallyAddedUids"} {
		var values []string
		if n, ok := sliceLength(row[field]); ok {
			values = make([]string, 0, n)
			for i := 0; i < n; i++ {
				uid := stringValue(sliceItem(row[field], i))
				if id := aliases[uid]; id != "" {
					uid = id
				}
				values = append(values, uid)
			}
			slices.Sort(values)
		}
		if field != "lastSyncedUids" && len(values) == 0 {
			values = nil
		}
		data = append(data, values)
	}
	raw, _ := json.Marshal(data)
	digest := sha256.Sum256(raw)
	return hex.EncodeToString(digest[:])
}
