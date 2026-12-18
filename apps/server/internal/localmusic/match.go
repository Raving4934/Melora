package localmusic

import (
	"cmp"
	"regexp"
	"strings"
	"unicode"

	"golang.org/x/text/unicode/norm"

	"melora/internal/model"
)

const matchDurationTolerance = 5 // Track.Duration 以秒为单位。

type songKey struct {
	title    string
	versions uint16
}

type songIdentity struct {
	key    songKey
	artist string
	album  string
}

// 版本分类对齐 Android SourceResolver。保留具体的现场、混音等后缀文字。
var songVersionMarkers = []*regexp.Regexp{
	regexp.MustCompile(`(?:\blive\b(?:版)?|现场(?:版)?|演唱会(?:版)?)`),
	regexp.MustCompile(`(?:\bremix\b(?:版)?|混音(?:版)?)`),
	regexp.MustCompile(`\bdj\b(?:版)?`),
	regexp.MustCompile(`(?:\binstrumental\b|off[ -]?vocal|伴奏(?:版)?|纯音乐)`),
	regexp.MustCompile(`(?:\bcover\b|翻唱(?:版)?)`),
	regexp.MustCompile(`(?:sped[ -]?up|speed[ -]?up|加速(?:版)?)`),
	regexp.MustCompile(`(?:\bslowed\b|慢速(?:版)?|降速(?:版)?)`),
	regexp.MustCompile(`(?:\bremaster(?:ed)?\b|重制(?:版)?)`),
	regexp.MustCompile(`(?:\bre[ -]?recorded\b|重录(?:版)?)`),
	regexp.MustCompile(`(?:\bacoustic\b|\bunplugged\b|不插电(?:版)?)`),
	regexp.MustCompile(`(?:a[ -]?cappella|清唱(?:版)?)`),
	regexp.MustCompile(`(?:\bradio[ -]?edit\b|电台剪辑版)`),
	regexp.MustCompile(`(?:\bdemo\b|小样)`),
	regexp.MustCompile(`(?:\balternate[ -]?take\b|另一录音版本)`),
	regexp.MustCompile(`(?:和声版|\(和声)`),
}

var songBrackets = strings.NewReplacer("[", "(", "]", ")", "【", "(", "】", ")")

func songTextKey(text string) string {
	return strings.Map(func(r rune) rune {
		if unicode.IsSpace(r) || unicode.IsPunct(r) {
			return -1
		}
		return r
	}, text)
}

func identifySong(track model.Track) songIdentity {
	title := strings.TrimSpace(songBrackets.Replace(strings.ToLower(norm.NFKC.String(track.Title))))
	album := strings.ToLower(norm.NFKC.String(track.Album))
	artist := songTextKey(strings.ToLower(norm.NFKC.String(track.Artist)))
	switch artist {
	case "未知", "未知歌手", "未知艺术家", "群星", "佚名", "unknown", "unknownartist", "variousartists", "va", "null":
		artist = ""
	}
	var versions uint16
	text := title + " " + album
	for i, marker := range songVersionMarkers {
		if marker.MatchString(text) {
			versions |= 1 << i
		}
	}
	// 只有通用版本标记可以用版本类别替代，例如（现场版）和 (Live)。
	// (Live at …) 或 (某人 Remix) 等细分标注继续参与标题匹配。
	for strings.HasSuffix(title, ")") {
		start := strings.LastIndexByte(title, '(')
		if start < 0 {
			break
		}
		label := strings.TrimSpace(title[start+1 : len(title)-1])
		generic := false
		for _, marker := range songVersionMarkers {
			match := marker.FindStringIndex(label)
			if match != nil && match[0] == 0 && match[1] == len(label) {
				generic = true
				break
			}
		}
		if !generic {
			break
		}
		title = strings.TrimSpace(title[:start])
	}
	return songIdentity{key: songKey{title: songTextKey(title), versions: versions}, artist: artist, album: songTextKey(album)}
}

// MatchIndexStatus 异步预热首次扫描，仅在等待首份索引时提示客户端轮询。
func (l *Library) MatchIndexStatus() (ready, scanning bool) {
	l.mu.Lock()
	defer l.mu.Unlock()
	if l.ctx.Err() != nil {
		return false, false
	}
	if l.latest == nil {
		l.startScanLocked()
	}
	return l.complete != nil, l.complete == nil && l.latest.changed != nil
}

// MatchSong 读取已发布的完整快照，无需探测文件。打开音频时仍须验证文件身份。
func (l *Library) MatchSong(want model.Track) (Track, bool) {
	identity := identifySong(want)
	if identity.key.title == "" {
		return Track{}, false
	}
	l.mu.Lock()
	defer l.mu.Unlock()
	if l.ctx.Err() != nil || l.complete == nil {
		return Track{}, false
	}
	var best Track
	bestRank, bestDelta := 0, 0
	var bestVersionAlbum string
	ambiguous := false
	for _, id := range l.complete.songs[identity.key] {
		item := l.complete.entries[id]
		rank, delta := matchSongRank(identity, want.Duration, item)
		if rank == 0 || rank < bestRank {
			continue
		}
		if rank > bestRank {
			best, bestRank, bestDelta, ambiguous = item.track, rank, delta, false
			bestVersionAlbum = item.song.album
			continue
		}
		if rank <= 2 {
			// 歌手缺失时不能用音质或微小的时长差距猜是哪位歌手的录音。
			ambiguous = true
		} else if betterAudio(item.track, best, delta, bestDelta) {
			best, bestDelta = item.track, delta
		}
		if identity.key.versions != 0 && item.song.album != "" {
			// 原曲未注明专辑，且几个现场等版本各有不同的专辑，仅凭规格无法消除歧义。
			if bestVersionAlbum != "" && bestVersionAlbum != item.song.album {
				ambiguous = true
			}
			bestVersionAlbum = item.song.album
		}
	}
	if bestRank == 0 || ambiguous {
		return Track{}, false
	}
	return best, true
}

func matchSongRank(want songIdentity, duration int, item entry) (rank, delta int) {
	local := item.song
	knownArtists := want.artist != "" && local.artist != ""
	if knownArtists && want.artist != local.artist {
		return 0, 0
	}
	knownAlbums := want.album != "" && local.album != ""
	albumMatch := knownAlbums && want.album == local.album
	if knownAlbums && !albumMatch && (!knownArtists || want.key.versions != 0) {
		return 0, 0
	}
	timed := duration > 0 && item.track.Duration > 0
	if timed {
		delta = max(duration, item.track.Duration) - min(duration, item.track.Duration)
		if delta > matchDurationTolerance {
			return 0, 0
		}
	}
	switch {
	case knownArtists && timed && albumMatch && want.key.versions != 0:
		return 5, delta
	case knownArtists && timed:
		return 4, delta
	case knownArtists && albumMatch:
		return 3, 0
	case timed && albumMatch:
		return 2, delta
	case timed && (want.artist != "" || local.artist != ""):
		return 1, delta
	default:
		return 0, 0
	}
}

func audioRank(spec *model.AudioSpec) [4]int {
	if spec == nil {
		return [4]int{}
	}
	switch spec.Codec {
	case "flac", "wav", "pcm", "alac", "ape":
		return [4]int{2, spec.BitDepth, spec.SampleRate, spec.BitrateKbps}
	case "mp3", "aac", "opus", "vorbis":
		return [4]int{1, 0, spec.BitrateKbps, spec.SampleRate}
	default:
		return [4]int{}
	}
}

func betterAudio(a, b Track, delta, bestDelta int) bool {
	left, right := audioRank(a.AudioSpec), audioRank(b.AudioSpec)
	for i, n := range left {
		if compared := cmp.Compare(n, right[i]); compared != 0 {
			return compared > 0
		}
	}
	if delta != bestDelta {
		return delta < bestDelta
	}
	return a.ID < b.ID
}
