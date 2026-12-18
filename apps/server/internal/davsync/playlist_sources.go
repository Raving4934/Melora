package davsync

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"slices"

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
	albums := make(map[string]string, len(ours))
	for _, song := range ours {
		albums[CanonicalKey("songs", song)] = playlistChapterAlbum(song)
	}
	for _, song := range theirs {
		if album, exists := albums[CanonicalKey("songs", song)]; exists && album != playlistChapterAlbum(song) {
			return true
		}
	}
	return false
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
	for i, song := range songs {
		id := CanonicalKey("songs", song)
		members[i] = [2]string{id, playlistChapterAlbum(song)}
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
