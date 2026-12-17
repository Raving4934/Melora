package store

import (
	"encoding/json"
	"fmt"
	"regexp"
	"strconv"
	"strings"
	"unicode"

	"melora/internal/davsync"
	"melora/internal/model"
	"melora/internal/netguard"
)

const davMaxTimestamp = 253402300799999

var (
	davPlatformID = regexp.MustCompile(`^[A-Za-z0-9_-]{1,100}$`)
	davNumberID   = regexp.MustCompile(`^[1-9][0-9]{0,18}$`)
	davKugouHash  = regexp.MustCompile(`^[0-9a-f]{32}$`)
	davTimePart   = regexp.MustCompile(`^[0-9]{1,4}$`)
)

func davPlatform(source string) bool {
	switch source {
	case "kw", "kg", "wy", "tx", "mg":
		return true
	default:
		return false
	}
}

func davInt(value any) int64 {
	switch n := value.(type) {
	case int:
		return int64(n)
	case int64:
		return n
	case float64:
		if n >= -float64(davMaxTimestamp) && n <= float64(davMaxTimestamp) && n == float64(int64(n)) {
			return int64(n)
		}
	case json.Number:
		if n, err := n.Int64(); err == nil {
			return n
		}
	}
	return 0
}

func davTimestamp(value any) int64 {
	n := davInt(value)
	if n > 0 && n <= davMaxTimestamp {
		return n
	}
	return 0
}

func davString(value any) string {
	if s, ok := value.(string); ok {
		return s
	}
	return ""
}

func davID(value any) string {
	if s, ok := value.(string); ok {
		return strings.TrimSpace(s)
	}
	if n := davInt(value); n != 0 {
		return strconv.FormatInt(n, 10)
	}
	return ""
}

func davDisplay(value any, limit int) string {
	s := strings.TrimSpace(davString(value))
	n := 0
	var out strings.Builder
	for _, r := range s {
		if unicode.IsControl(r) && r != '\r' && r != '\n' && r != '\t' {
			continue
		}
		out.WriteRune(r)
		n++
		if n == limit {
			break
		}
	}
	return out.String()
}

func davCover(value any) string {
	raw := strings.TrimSpace(davString(value))
	if strings.HasPrefix(raw, "//") {
		raw = "https:" + raw
	}
	cover, _ := netguard.CoverTarget(raw)
	return cover
}

func davBookAlbumID(id string) string {
	id = strings.TrimPrefix(strings.TrimPrefix(id, "kw:"), "book_album_")
	if davNumberID.MatchString(id) {
		return id
	}
	return ""
}

type davSongAlias struct {
	mid, album string
}

func davTrack(row davsync.Row) (model.Track, davSongAlias, bool) {
	source, mid := davString(row["source"]), davID(row["songmid"])
	key := davsync.CanonicalKey("songs", row)
	id, canonical := strings.CutPrefix(key, source+":")
	if !canonical || !davPlatform(source) || !davPlatformID.MatchString(mid) {
		return model.Track{}, davSongAlias{}, false
	}
	albumID := ""
	if row["isBookChapter"] == true {
		albumID = davBookAlbumID(davID(row["albumId"]))
		if source != "kw" || albumID == "" || !davNumberID.MatchString(id) {
			return model.Track{}, davSongAlias{}, false
		}
	}
	title := davDisplay(row["name"], 500)
	if title == "" {
		title = id
	}
	duration := 0
	parts := strings.Split(davString(row["interval"]), ":")
	if len(parts) == 2 || len(parts) == 3 {
		for _, part := range parts {
			if !davTimePart.MatchString(part) {
				duration = 0
				break
			}
			n, _ := strconv.Atoi(part)
			duration = duration*60 + n
		}
	}
	year := davInt(row["year"])
	if year < 1900 || year > 2100 {
		year = 0
	}
	track := model.Track{
		ID: key, ProviderID: source, Title: title, Year: int(year),
		Artist: davDisplay(row["singer"], 500), Album: davDisplay(row["albumName"], 500),
		CoverURL: davCover(row["img"]), Duration: min(duration, 86400), Qualities: []string{},
		BookAlbumID: albumID,
	}
	return track, davSongAlias{mid: mid, album: albumID}, true
}

func davSong(track model.Track, fallbackAlbum string, alias davSongAlias) davsync.Row {
	source := track.ProviderID
	raw, hasSource := strings.CutPrefix(track.ID, source+":")
	if !hasSource || !davPlatform(source) || !davPlatformID.MatchString(raw) {
		return nil
	}
	if source == "kg" && !davKugouHash.MatchString(strings.ToLower(raw)) {
		return nil
	}
	mid := raw
	if alias.mid != "" {
		mid = alias.mid
	}
	duration := min(max(track.Duration, 0), 86400)
	row := davsync.Row{
		"source": source, "songmid": mid, "name": davDisplay(track.Title, 500),
		"singer": davDisplay(track.Artist, 500), "albumName": davDisplay(track.Album, 500),
		"img": davCover(track.CoverURL), "interval": fmt.Sprintf("%02d:%02d", duration/60, duration%60),
	}
	if track.Year >= 1900 && track.Year <= 2100 {
		row["year"] = track.Year
	}
	switch source {
	case "kw":
		for _, album := range [...]string{fallbackAlbum, track.BookAlbumID, alias.album} {
			if book := davBookAlbumID(album); book != "" {
				row["albumId"], row["isBookChapter"] = book, true
				break
			}
		}
	case "kg":
		row["hash"] = strings.ToLower(raw)
	case "mg":
		row["copyrightId"] = raw
	}
	return row
}

func davPlaylistPrefix(source string) string {
	switch source {
	case "wy":
		return "wy:"
	case "mg":
		return "mg:playlist:"
	default:
		return source + ":playlist_"
	}
}

func davAndroidPlaylistID(source, id string) string {
	if !davPlatform(source) {
		return ""
	}
	if strings.HasPrefix(id, "kw:book_album_") {
		if album := davBookAlbumID(id); source == "kw" && album != "" {
			return "book_album_" + album
		}
		return ""
	}
	raw, ok := strings.CutPrefix(id, davPlaylistPrefix(source))
	if !ok || !davNumberID.MatchString(raw) {
		return ""
	}
	switch source {
	case "kg":
		return "id_" + raw
	case "kw":
		return "digest-8__" + raw
	default:
		return raw
	}
}

func davNativeCollection(row davsync.Row) (model.Collection, bool) {
	id := davsync.CanonicalKey("favoritePlaylists", row)
	source := davString(row["source"])
	if !davPlatform(source) || !strings.HasPrefix(id, source+":") {
		return model.Collection{}, false
	}
	category := "歌单"
	if strings.HasPrefix(id, "kw:book_album_") {
		category = "有声专辑"
	}
	title := davDisplay(row["name"], 500)
	if title == "" {
		title = id
	}
	return model.Collection{
		ID: id, ProviderID: source, Title: title, Category: category,
		CoverURL: davCover(row["img"]), Description: davDisplay(row["description"], 500),
		Artist: davCollectionArtist(row), TrackCount: int(min(max(davInt(row["total"]), 0), 1000000)),
	}, true
}

func davCollectionArtist(row davsync.Row) string {
	if artist := davDisplay(row["artist"], 500); artist != "" {
		return artist
	}
	return davDisplay(row["author"], 500)
}

func davFavoriteCollection(row model.Collection) davsync.Row {
	id := davAndroidPlaylistID(row.ProviderID, row.ID)
	if id == "" {
		return nil
	}
	title := davDisplay(row.Title, 500)
	if title == "" {
		return nil
	}
	value := davsync.Row{
		"id": id, "source": row.ProviderID, "name": title, "artist": davDisplay(row.Artist, 500),
		"img": davCover(row.CoverURL), "description": davDisplay(row.Description, 500), "total": min(max(row.TrackCount, 0), 1000000),
	}
	if strings.HasPrefix(id, "book_album_") {
		value["kind"] = "book"
	}
	return value
}
