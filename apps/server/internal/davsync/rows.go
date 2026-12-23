package davsync

import (
	"encoding/json"
	"errors"
	"fmt"
	"math"
	"regexp"
	"slices"
	"strconv"
	"strings"
	"unicode"

	"melora/internal/model"
)

const (
	timestampMax = 253402300799999
	safeInteger  = 1<<53 - 1
)

var (
	libraryFields = []string{"favorites", "recents", "favoritePlaylists", "favoriteAlbums", "favoriteArtists", "recentContainers", "playlists"}
	invalidRecord = errors.New("WebDAV 同步记录格式无效")
	tooManyRows   = errors.New("WebDAV 同步记录超出条目限制")
	sizeLimit     = errors.New("WebDAV 同步记录超出大小限制")

	trackID    = regexp.MustCompile(`^[A-Za-z0-9_-]{1,100}$`)
	decimalID  = regexp.MustCompile(`^[1-9][0-9]{0,18}$`)
	kugouHash  = regexp.MustCompile(`^[0-9a-f]{32}$`)
	privateKey = []string{"uri", "localuri", "localpath", "filepath", "relativepath"}
	displayKey = []string{"name", "title", "singer", "artist", "album", "albumname", "description", "desc", "subtitle", "alias"}
	localPaths = []string{"content:", "file:", "android.resource:", "/storage/", "/sdcard/", "/mnt/", "/data/"}
)

type rowID struct {
	field string
	id    string
}

func (key rowID) baselineKey() string {
	encoded, _ := json.Marshal([2]string{key.field, key.id})
	return string(encoded)
}

func isField(field string) bool { return field == "books" || slices.Contains(libraryFields, field) }

func stringValue(value any) string {
	str, _ := value.(string)
	return str
}

func number(value any) (int64, bool) {
	switch v := value.(type) {
	case int:
		return int64(v), true
	case int32:
		return int64(v), true
	case int64:
		return v, true
	case float64:
		if v >= math.MinInt64 && v < float64(math.MaxInt64) && math.Trunc(v) == v {
			return int64(v), true
		}
	case json.Number:
		i, err := v.Int64()
		return i, err == nil
	}
	return 0, false
}

func inRange(value any, minValue, maxValue int64) (int64, bool) {
	n, ok := number(value)
	return n, ok && n >= minValue && n <= maxValue
}

func optionalID(value any) string {
	switch v := value.(type) {
	case string:
		return v
	case json.Number:
		return v.String()
	default:
		n, ok := number(value)
		if !ok {
			return ""
		}
		return strconv.FormatInt(n, 10)
	}
}

func validID(id string) bool { return strings.TrimSpace(id) != "" && utf16Length(id) <= 4096 }

func utf16Length(value string) int {
	n := 0
	for _, r := range value {
		n++
		if r > 0xffff {
			n++
		}
	}
	return n
}

func isChapter(row Row) bool { return row["isBookChapter"] == true }

func bookAlbumID(source, id string) string {
	if source == "kw" {
		return strings.TrimPrefix(strings.TrimPrefix(id, "kw:"), "book_album_")
	}
	return id
}

// Key is the row identity used in Android device files. Invalid identities yield an empty key.
func Key(field string, row Row) string {
	source := optionalID(row["source"])
	name := stringValue(row["name"])
	id := optionalID(row["id"])
	switch field {
	case "favorites", "recents", "songs":
		mid := optionalID(row["songmid"])
		if validID(stringValue(row["source"])) && validID(mid) {
			return source + "_" + mid
		}
	case "favoritePlaylists":
		if validID(name) && validID(id) {
			return source + "_" + id
		}
	case "favoriteAlbums":
		if validID(name) {
			return source + "_" + name + "_" + optionalID(row["artist"])
		}
	case "favoriteArtists":
		if validID(name) {
			return source + "_" + name
		}
	case "recentContainers":
		if validID(name) && validID(id) {
			kind := optionalID(row["kind"])
			return fmt.Sprintf("%d:%s:%d:%s:%s", utf16Length(kind), kind, utf16Length(source), source, id)
		}
	case "playlists":
		if validID(name) && validID(stringValue(row["id"])) {
			return id
		}
	case "books":
		chapter, _ := row["song"].(Row)
		source = stringValue(chapter["source"])
		album := bookAlbumID(source, strings.TrimSpace(optionalID(chapter["albumId"])))
		if isChapter(chapter) && Key("songs", chapter) != "" && validID(album) {
			return fmt.Sprintf("%d:%s:%s", utf16Length(source), source, album)
		}
	}
	return ""
}

// AlternateKuwoMid 返回 Android 已支持的同一酷我编号的另一种表示。
func AlternateKuwoMid(mid string) string {
	id := strings.TrimPrefix(mid, "MUSIC_")
	if !decimalID.MatchString(id) {
		return ""
	}
	if mid == id {
		return "MUSIC_" + id
	}
	return id
}

func platform(source string) bool {
	switch source {
	case "kw", "kg", "mg", "tx", "wy":
		return true
	}
	return false
}

// CanonicalKey groups provider aliases that point to the same record on Web.
func CanonicalKey(field string, row Row) string {
	source := strings.TrimSpace(stringValue(row["source"]))
	if !platform(source) {
		return Key(field, row)
	}
	switch field {
	case "favorites", "recents", "songs":
		id := strings.TrimSpace(optionalID(row["songmid"]))
		switch source {
		case "kw":
			id = strings.TrimPrefix(id, "MUSIC_")
		case "kg":
			if hash := strings.TrimSpace(stringValue(row["hash"])); hash != "" {
				id = hash
			}
			id = strings.ToLower(id)
			if !kugouHash.MatchString(id) {
				return Key(field, row)
			}
		case "mg":
			if cid := strings.TrimSpace(optionalID(row["copyrightId"])); cid != "" {
				id = cid
			}
		}
		if trackID.MatchString(id) {
			track := model.Track{ID: source + ":" + id}
			if source == "kw" && isChapter(row) {
				track.BookAlbumID = bookAlbumID(source, optionalID(row["albumId"]))
			}
			key := model.TrackKey(track)
			if field == "recents" && source == "kw" {
				// 保留历史同步标记的类型前缀，并区分不同父专辑的章节。
				if key != track.ID {
					return "book:" + key
				}
				return "track:" + key
			}
			return key
		}
	case "favoritePlaylists":
		id := strings.TrimPrefix(optionalID(row["id"]), source+":")
		if row["kind"] == "book" || strings.HasPrefix(id, "book_album_") {
			id = bookAlbumID(source, id)
			if source == "kw" && decimalID.MatchString(id) {
				return "kw:book_album_" + id
			}
			return Key(field, row)
		}
		id = strings.TrimPrefix(strings.TrimPrefix(id, "playlist_"), "playlist:")
		switch source {
		case "kg":
			id = strings.TrimPrefix(id, "id_")
		case "kw":
			id = strings.TrimPrefix(id, "digest-8__")
		}
		if decimalID.MatchString(id) {
			switch source {
			case "wy":
				return "wy:" + id
			case "mg":
				return "mg:playlist:" + id
			default:
				return source + ":playlist_" + id
			}
		}
	}
	return Key(field, row)
}

func history(field string) (stamp string, limit int) {
	switch field {
	case "recents":
		return "playedAt", 100
	case "recentContainers":
		return "updatedAt", 30
	}
	return "", 0
}

func rowTime(row Row, key string) int64 {
	timestamp, _ := inRange(row[key], 0, timestampMax)
	return timestamp
}

func historyTime(field string, row Row) int64 {
	stamp, _ := history(field)
	return rowTime(row, stamp)
}

func rowSongs(row Row) ([]Row, bool) {
	switch songs := row["songs"].(type) {
	case []Row:
		return songs, songs != nil
	case []any:
		result := make([]Row, len(songs))
		for i, item := range songs {
			var ok bool
			if result[i], ok = item.(Row); !ok {
				return nil, false
			}
		}
		return result, true
	default:
		return nil, false
	}
}

func portable(value any, key string) bool {
	switch item := value.(type) {
	case string:
		if slices.Contains(displayKey, strings.ToLower(key)) {
			return true
		}
		path := strings.ToLower(strings.TrimLeftFunc(item, func(c rune) bool {
			return unicode.IsSpace(c) || c == '\ufeff'
		}))
		for _, prefix := range localPaths {
			if strings.HasPrefix(path, prefix) {
				return false
			}
		}
	case Row:
		for k, v := range item {
			if slices.Contains(privateKey, strings.ToLower(k)) || !portable(v, k) {
				return false
			}
		}
	case []any:
		for _, v := range item {
			if !portable(v, key) {
				return false
			}
		}
	case []Row:
		for _, v := range item {
			if !portable(v, key) {
				return false
			}
		}
	case []string:
		for _, v := range item {
			if !portable(v, key) {
				return false
			}
		}
	}
	return true
}

type rowBudget struct {
	library int
	books   int
}

func validateRow(field string, row Row, budget *rowBudget) (string, error) {
	id := Key(field, row)
	if id == "" || row["source"] == "local" || !portable(row, "") {
		return "", invalidRecord
	}
	if _, exists := row["playedAt"]; exists && field != "recents" {
		return "", invalidRecord
	}
	if stamp, _ := history(field); stamp != "" {
		if entry, exists := row[stamp]; exists {
			if _, valid := inRange(entry, 0, timestampMax); !valid {
				return "", invalidRecord
			}
		}
	}
	if field == "books" {
		budget.books++
		chapter, _ := row["song"].(Row)
		if _, hasPlayed := chapter["playedAt"]; hasPlayed || chapter["source"] == "local" || len(row) != 5 {
			return "", invalidRecord
		}
		_, position := inRange(row["positionMs"], 0, safeInteger)
		_, duration := inRange(row["durationMs"], 0, safeInteger)
		_, time := inRange(row["updatedAt"], 0, timestampMax)
		_, completed := row["completed"].(bool)
		if !position || !duration || !time || !completed {
			return "", invalidRecord
		}
	} else {
		budget.library++
	}
	if field == "playlists" {
		// 安卓会重新投影自建歌单并逐字段比对，额外的 Web 字段会使整份设备文件失效。
		for key := range row {
			switch key {
			case "id", "name", "songs", "importSource", "lastSyncedUids", "excludedImportedUids", "locallyAddedUids":
			default:
				return "", invalidRecord
			}
		}
		songs, ok := rowSongs(row)
		if !ok {
			return "", invalidRecord
		}
		for _, song := range songs {
			if _, err := validateRow("songs", song, budget); err != nil {
				return "", err
			}
		}
		keys := make(map[string]bool, len(songs))
		for _, song := range songs {
			uid := Key("songs", song)
			if keys[uid] {
				return "", invalidRecord
			}
			keys[uid] = true
		}
		if raw, ok := row["importSource"]; ok {
			source, _ := raw.(Row)
			if len(source) != 2 || !validID(stringValue(source["source"])) || !validID(stringValue(source["value"])) {
				return "", invalidRecord
			}
		}
		for _, key := range []string{"lastSyncedUids", "excludedImportedUids", "locallyAddedUids"} {
			raw, exists := row[key]
			if !exists {
				continue
			}
			if row["importSource"] == nil {
				return "", invalidRecord
			}
			var values []string
			switch entries := raw.(type) {
			case []string:
				values = entries
			case []any:
				for _, entry := range entries {
					value, ok := entry.(string)
					if !ok {
						return "", invalidRecord
					}
					values = append(values, value)
				}
			default:
				return "", invalidRecord
			}
			if key == "lastSyncedUids" && len(values) > 10_000 {
				return "", tooManyRows
			}
			seen := make(map[string]bool, len(values))
			for _, value := range values {
				if len(value) > 1024 || value == "" || seen[value] || strings.HasPrefix(value, "local_") ||
					strings.IndexFunc(value, func(r rune) bool { return unicode.IsSpace(r) || unicode.IsControl(r) }) >= 0 {
					return "", invalidRecord
				}
				seen[value] = true
			}
			budget.library += len(values)
		}
	}
	if budget.library > 50_000 || budget.books > 10_000 {
		return "", tooManyRows
	}
	return id, nil
}

// Validate checks record identities, timestamps and portable data before persisting client rows.
func Validate(rows Rows) error {
	if err := checkStructure(rows, materializedTokens); err != nil {
		return err
	}
	budget := rowBudget{}
	for field, list := range rows {
		if !isField(field) {
			return invalidRecord
		}
		for _, row := range list {
			if _, err := validateRow(field, row, &budget); err != nil {
				return err
			}
		}
	}
	return nil
}
