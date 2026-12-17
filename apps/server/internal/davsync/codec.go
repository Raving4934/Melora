package davsync

import (
	"bytes"
	"compress/gzip"
	"crypto/sha256"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"maps"
	"regexp"
	"strconv"
	"strings"
	"unicode/utf8"
)

const (
	MaxFileBytes       = 16 << 20
	documentTokens     = 500_000
	materializedTokens = 2_000_000
	legacyPrefix       = "00000000-0000-0000-"
	LegacyFilename     = "melora-records-v1.json"
	replicaPrefix      = "melora-records-v2-"
	actorPattern       = `[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}`
	packedAncestor     = "meloraRecordAncestorSongs"
)

var (
	actorName         = regexp.MustCompile("^" + actorPattern + "$")
	recordName        = regexp.MustCompile("^" + replicaPrefix + "(" + actorPattern + `)-([1-9][0-9]{0,18})-([0-9a-f]{64})\.json$`)
	incompleteReplica = errors.New("设备记录尚未完整上传")
)

type recordFile struct {
	device   string
	sequence int64
	digest   string
}

func fileIdentity(name string) (recordFile, bool) {
	found := recordName.FindStringSubmatch(name)
	if found == nil {
		return recordFile{}, false
	}
	sequence, err := strconv.ParseInt(found[2], 10, 64)
	return recordFile{found[1], sequence, found[3]}, err == nil
}

// IsRecordName recognizes Android-compatible device replica names.
func IsRecordName(name string) bool {
	return recordName.MatchString(name)
}

type clock map[string]int64

type revision struct {
	device   string
	sequence int64
}

type edit struct {
	key                 rowID
	clock, ancestor     clock
	before, after       Row
	decision            bool
	rewind              *revision
	deletedPlaybackTime int64
}

type replica struct {
	device    string
	sequence  int64
	clearedAt int64
	floor     map[string]int64
	edits     []*edit
}

func covers(latest, ancestor clock) bool {
	for device, n := range ancestor {
		if latest[device] < n {
			return false
		}
	}
	return true
}

func parseClock(value any) (clock, error) {
	items, ok := value.(Row)
	if !ok || len(items) > 512 {
		return nil, invalidRecord
	}
	parsed := make(clock, len(items))
	for device, item := range items {
		n, ok := number(item)
		if !ok || n < 1 || !actorName.MatchString(device) {
			return nil, invalidRecord
		}
		parsed[device] = n
	}
	return parsed, nil
}

// Check resource limits on Go values before encoding. A matching check on serialized
// input prevents a large array of small values from expanding in memory during decode.
func checkStructure(value any, tokenLimit int) error {
	var visit func(any, int) bool
	visit = func(value any, depth int) bool {
		tokenLimit--
		if depth > 64 || tokenLimit < 0 {
			return false
		}
		switch value := value.(type) {
		case Rows:
			tokenLimit -= len(value)
			for _, list := range value {
				if !visit(list, depth+1) {
					return false
				}
			}
		case Row:
			tokenLimit -= len(value)
			for _, item := range value {
				if !visit(item, depth+1) {
					return false
				}
			}
		case clock:
			tokenLimit -= 2 * len(value)
		case map[string]int64:
			tokenLimit -= 2 * len(value)
		case []any:
			for _, item := range value {
				if !visit(item, depth+1) {
					return false
				}
			}
		case []Row:
			for _, item := range value {
				if !visit(item, depth+1) {
					return false
				}
			}
		case []string:
			tokenLimit -= len(value)
		}
		return tokenLimit >= 0
	}
	if !visit(value, 0) {
		return sizeLimit
	}
	return nil
}

// json.Valid checks syntax. Counting the tokens on the validated bytes keeps memory
// bounded without walking the Go structure after the decoder has already allocated it.
func jsonWithinBudget(data []byte, tokenLimit int) (int, error) {
	if len(data) > MaxFileBytes {
		return 0, sizeLimit
	}
	if !utf8.Valid(data) || !json.Valid(data) {
		return 0, invalidRecord
	}
	used, depth := 0, 0
	for i := 0; i < len(data); i++ {
		switch data[i] {
		case '{', '[':
			used++
			depth++
		case '}', ']':
			depth--
		case ':', ',', ' ', '\r', '\n', '\t':
		case '"':
			used++
			for i++; data[i] != '"'; i++ {
				if data[i] == '\\' {
					i++
				}
			}
		default:
			used++
			for i+1 < len(data) && !strings.ContainsRune(" \r\n\t,]}", rune(data[i+1])) {
				i++
			}
		}
		if used > tokenLimit || depth > 65 {
			return 0, sizeLimit
		}
	}
	return used, nil
}

func parse[T any](data []byte, limit int) (T, int, error) {
	var value T
	used, err := jsonWithinBudget(data, limit)
	if err != nil {
		return value, 0, err
	}
	decoder := json.NewDecoder(bytes.NewReader(data))
	decoder.UseNumber()
	if err = decoder.Decode(&value); err != nil {
		return value, 0, invalidRecord
	}
	return value, used, nil
}

func decompress(data string) ([]any, int, error) {
	raw, err := base64.StdEncoding.DecodeString(data)
	if err != nil {
		return nil, 0, invalidRecord
	}
	reader, err := gzip.NewReader(bytes.NewReader(raw))
	if err != nil {
		return nil, 0, invalidRecord
	}
	defer reader.Close()
	decoded, err := io.ReadAll(io.LimitReader(reader, MaxFileBytes+1))
	if err != nil {
		return nil, 0, invalidRecord
	}
	return parse[[]any](decoded, materializedTokens)
}

func expandAncestor(before, after Row, version int64) (Row, error) {
	var entries []any
	if version == 2 {
		references, ok := rowSongs(before)
		if !ok {
			return nil, invalidRecord
		}
		if len(references) == 0 {
			return before, nil
		}
		raw, exists := references[0][packedAncestor]
		if !exists {
			return before, nil
		}
		songs, _, err := parse[[]Row]([]byte(stringValue(raw)), documentTokens)
		if err != nil {
			return nil, err
		}
		if len(references) != len(songs) {
			return nil, invalidRecord
		}
		for i, reference := range references {
			if Key("songs", reference) != Key("songs", songs[i]) {
				return nil, invalidRecord
			}
		}
		expanded := maps.Clone(before)
		expanded["songs"] = songs
		return expanded, nil
	}
	if version == 3 {
		var err error
		entries, _, err = parse[[]any]([]byte(stringValue(before["songs"])), materializedTokens)
		if err != nil {
			return nil, err
		}
	} else {
		entries, _ = before["songs"].([]any)
	}
	if entries == nil || len(entries) > 50_000 {
		return nil, invalidRecord
	}
	current, _ := rowSongs(after)
	songs := make([]Row, 0, len(entries))
	for _, entry := range entries {
		if song, ok := entry.(Row); ok {
			songs = append(songs, song)
			continue
		}
		n, ok := inRange(entry, 0, int64(len(current)-1))
		if !ok {
			return nil, invalidRecord
		}
		songs = append(songs, current[n])
	}
	expanded := maps.Clone(before)
	expanded["songs"] = songs
	return expanded, nil
}

func parseEdit(value any, name recordFile, version int64) (*edit, error) {
	tuple, ok := value.([]any)
	if !ok || len(tuple) != 9 {
		return nil, invalidRecord
	}
	record := edit{key: rowID{stringValue(tuple[0]), stringValue(tuple[1])}}
	decision, ok := tuple[6].(bool)
	if !ok || !isField(record.key.field) || !validID(record.key.id) {
		return nil, invalidRecord
	}
	record.decision = decision
	var err error
	record.clock, err = parseClock(tuple[2])
	if err != nil {
		return nil, err
	}
	record.ancestor, err = parseClock(tuple[3])
	if err != nil || !covers(record.clock, record.ancestor) ||
		record.clock[name.device] <= record.ancestor[name.device] || record.clock[name.device] > name.sequence {
		return nil, invalidRecord
	}
	if tuple[4] != nil {
		record.before, ok = tuple[4].(Row)
		if !ok {
			return nil, invalidRecord
		}
	}
	if tuple[5] != nil {
		record.after, ok = tuple[5].(Row)
		if !ok {
			return nil, invalidRecord
		}
	}
	if record.before != nil && record.key.field == "playlists" {
		record.before, err = expandAncestor(record.before, record.after, version)
		if err != nil {
			return nil, err
		}
	}
	if tuple[7] != nil {
		stamp, ok := tuple[7].([]any)
		if !ok || len(stamp) != 2 || record.key.field != "books" || record.after == nil {
			return nil, invalidRecord
		}
		origin := stringValue(stamp[0])
		sequence, ok := inRange(stamp[1], 1, record.clock[origin])
		if !ok {
			return nil, invalidRecord
		}
		record.rewind = &revision{origin, sequence}
	}
	record.deletedPlaybackTime, ok = inRange(tuple[8], 0, timestampMax)
	if stamp, _ := history(record.key.field); !ok || record.deletedPlaybackTime > 0 && (stamp == "" || record.after != nil) {
		return nil, invalidRecord
	}
	return &record, nil
}

func validateEdits(edits []*edit) error {
	var old, current rowBudget
	for _, entry := range edits {
		if entry.before != nil {
			id, err := validateRow(entry.key.field, entry.before, &old)
			if err != nil {
				return err
			}
			if id != entry.key.id {
				return invalidRecord
			}
		}
		if entry.after != nil {
			id, err := validateRow(entry.key.field, entry.after, &current)
			if err != nil {
				return err
			}
			if id != entry.key.id {
				return invalidRecord
			}
		}
	}
	return nil
}

func decodeReplica(name string, data []byte) (replica, int, error) {
	file, ok := fileIdentity(name)
	if !ok {
		return replica{}, 0, invalidRecord
	}
	if len(data) > MaxFileBytes {
		return replica{}, 0, sizeLimit
	}
	if fmt.Sprintf("%x", sha256.Sum256(data)) != file.digest {
		if !json.Valid(data) {
			return replica{}, 0, incompleteReplica
		}
		return replica{}, 0, errors.New("WebDAV 同步记录校验失败")
	}
	node, tokens, err := parse[Row](data, documentTokens)
	if err != nil {
		return replica{}, 0, err
	}
	version, ok := number(node["version"])
	if !ok || version < 2 || version > 4 {
		return replica{}, 0, errors.New("设备记录版本不受支持，请升级乐屿后再同步")
	}
	sequence, ok := number(node["sequence"])
	if !ok || sequence != file.sequence || node["device"] != file.device {
		return replica{}, 0, invalidRecord
	}
	clearedAt, ok := inRange(node["clearedAt"], 0, timestampMax)
	floors, floorsOK := node["historyFloor"].(Row)
	if !ok || !floorsOK {
		return replica{}, 0, invalidRecord
	}
	out := replica{device: file.device, sequence: sequence, clearedAt: clearedAt, floor: make(map[string]int64)}
	for field, value := range floors {
		timestamp, ok := inRange(value, 1, timestampMax)
		stamp, _ := history(field)
		if !ok || stamp == "" {
			return replica{}, 0, invalidRecord
		}
		out.floor[field] = timestamp
	}
	rows, _ := node["edits"].([]any)
	if version == 4 {
		var count int
		rows, count, err = decompress(stringValue(node["edits"]))
		if err != nil {
			return replica{}, 0, err
		}
		tokens += count
	}
	if rows == nil {
		return replica{}, 0, invalidRecord
	}
	if len(rows) > 60_000 {
		return replica{}, 0, tooManyRows
	}
	keys := make(map[rowID]bool, len(rows))
	out.edits = make([]*edit, 0, len(rows))
	for _, row := range rows {
		entry, err := parseEdit(row, file, version)
		if err != nil {
			return replica{}, 0, err
		}
		if keys[entry.key] {
			return replica{}, 0, invalidRecord
		}
		keys[entry.key] = true
		out.edits = append(out.edits, entry)
	}
	if err := validateEdits(out.edits); err != nil {
		return replica{}, 0, err
	}
	return out, tokens, nil
}

func compactAncestor(entry *edit, version int64) (Row, error) {
	if version == 2 || entry.before == nil || entry.key.field != "playlists" {
		return entry.before, nil
	}
	after, _ := rowSongs(entry.after)
	indexes := make(map[string]int, len(after))
	for i, song := range after {
		indexes[Key("songs", song)] = i
	}
	before, _ := rowSongs(entry.before)
	references := make([]any, 0, len(before))
	for _, song := range before {
		index, exists := indexes[Key("songs", song)]
		if exists && sameJSON(after[index], song) {
			references = append(references, index)
		} else {
			references = append(references, song)
		}
	}
	compact := maps.Clone(entry.before)
	compact["songs"] = references
	if version == 3 {
		text, err := marshal(references, documentTokens)
		if err != nil {
			return nil, err
		}
		compact["songs"] = string(text)
	}
	return compact, nil
}

func marshal(value any, limit int) ([]byte, error) {
	if err := checkStructure(value, limit); err != nil {
		return nil, err
	}
	data, err := json.Marshal(value)
	if err != nil {
		return nil, invalidRecord
	}
	if len(data) > MaxFileBytes {
		return nil, sizeLimit
	}
	return data, nil
}

func encodeVersion(record replica, version int64) ([]byte, error) {
	rows := make([]any, 0, len(record.edits))
	for _, entry := range record.edits {
		before, err := compactAncestor(entry, version)
		if err != nil {
			return nil, err
		}
		var rewind any
		if entry.rewind != nil {
			rewind = []any{entry.rewind.device, entry.rewind.sequence}
		}
		rows = append(rows, []any{entry.key.field, entry.key.id, entry.clock, entry.ancestor, before, entry.after, entry.decision, rewind, entry.deletedPlaybackTime})
	}
	var edits any = rows
	if version == 4 {
		raw, err := marshal(rows, materializedTokens)
		if err != nil {
			return nil, err
		}
		var compressed bytes.Buffer
		writer := gzip.NewWriter(&compressed)
		_, err = writer.Write(raw)
		if closeErr := writer.Close(); err != nil || closeErr != nil {
			return nil, errors.Join(err, closeErr)
		}
		edits = base64.StdEncoding.EncodeToString(compressed.Bytes())
	}
	return marshal(Row{
		"version":      version,
		"device":       record.device,
		"sequence":     record.sequence,
		"clearedAt":    record.clearedAt,
		"historyFloor": record.floor,
		"edits":        edits,
	}, documentTokens)
}

func encodeReplica(record replica) (string, []byte, error) {
	if err := validateEdits(record.edits); err != nil {
		return "", nil, err
	}
	// 并发分支可能分别携带已离线的设备历史。合并后的时钟也必须能由现有客户端读取。
	for _, entry := range record.edits {
		if len(entry.clock) > 512 || len(entry.ancestor) > 512 {
			return "", nil, tooManyRows
		}
	}
	for _, version := range []int64{2, 3, 4} {
		data, err := encodeVersion(record, version)
		if err == nil {
			name := fmt.Sprintf("%s%s-%d-%x.json", replicaPrefix, record.device, record.sequence, sha256.Sum256(data))
			return name, data, nil
		}
		if !errors.Is(err, sizeLimit) {
			return "", nil, err
		}
	}
	return "", nil, sizeLimit
}

func decodeLegacy(data []byte) (Rows, int64, error) {
	node, _, err := parse[Row](data, documentTokens)
	if err != nil {
		return nil, 0, err
	}
	if version, ok := number(node["version"]); !ok || version != 1 {
		return nil, 0, errors.New("旧同步记录版本不受支持")
	}
	library, _ := node["library"].(Row)
	fields := make(Rows)
	for _, field := range append(slicesLibraryFields(), "books") {
		source := library[field]
		if field == "books" {
			source = node[field]
		}
		list, ok := source.([]any)
		if !ok {
			return nil, 0, invalidRecord
		}
		fields[field] = make([]Row, 0, len(list))
		for _, item := range list {
			row, ok := item.(Row)
			if !ok {
				return nil, 0, invalidRecord
			}
			fields[field] = append(fields[field], row)
		}
	}
	if err := Validate(fields); err != nil {
		return nil, 0, err
	}
	var cleared int64
	if raw, exists := library["historyClearedAt"]; exists {
		var ok bool
		if cleared, ok = inRange(raw, 0, timestampMax); !ok {
			return nil, 0, invalidRecord
		}
	}
	return fields, cleared, nil
}

func slicesLibraryFields() []string { return append([]string(nil), libraryFields...) }
