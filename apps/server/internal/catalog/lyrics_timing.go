package catalog

import (
	"bytes"
	"compress/zlib"
	"encoding/base64"
	"html"
	"io"
	"math"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"unicode"
	"unicode/utf8"
)

const (
	maxLyricBytes  = 256 << 10
	maxLyricMillis = 24 * 60 * 60 * 1000
	maxLyricLines  = 3000
	maxLyricWords  = 8192
	maxLyricRunes  = 1000
)

// 歌词时间统一为从曲目开头算起的秒数，保留毫秒精度。
type LyricWord struct {
	Time float64 `json:"time"`
	End  float64 `json:"end"`
	Text string  `json:"text"`
}

type LyricLine struct {
	Time  float64     `json:"time"`
	Text  string      `json:"text"`
	Words []LyricWord `json:"words,omitempty"`
}

type Lyrics struct {
	Lines  []LyricLine `json:"lines"`
	Source string      `json:"source"`
}

var (
	millisecondLine = regexp.MustCompile(`^\[(\d+),\d+\]`)
	yrcWord         = regexp.MustCompile(`\((\d+),(\d+),\d+\)`)
	krcWord         = regexp.MustCompile(`<(\d+),(\d+),\d+>`)
	kuwoWord        = regexp.MustCompile(`<(-?\d+),(-?\d+)(?:,-?\d+)?>`)
	lyricOffset     = regexp.MustCompile(`(?im)^\[offset:\s*(-?\d+)\s*\]`)
	kuwoTimingScale = regexp.MustCompile(`(?im)^\[kuwo:\s*([0-7]+)\s*\]`)
)

func validLyric(raw string) bool {
	return len(raw) <= maxLyricBytes && utf8.ValidString(raw)
}

func lyricOffsetMillis(raw string) int64 {
	if match := lyricOffset.FindStringSubmatch(raw); match != nil {
		if offset, err := strconv.ParseInt(match[1], 10, 64); err == nil && offset >= -maxLyricMillis && offset <= maxLyricMillis {
			return offset
		}
	}
	return 0
}

// YRC 词时间从整首歌算起，KRC 从当前行算起。两种格式均为毫秒。
func parseMillisecondLyrics(raw string, marker *regexp.Regexp, relative bool) []LyricLine {
	if !validLyric(raw) {
		return nil
	}
	offset := lyricOffsetMillis(raw)
	wordsLeft := maxLyricWords
	lines := make([]LyricLine, 0)
	for _, row := range strings.Split(strings.TrimPrefix(raw, "\ufeff"), "\n") {
		row = strings.TrimSpace(row)
		tag := millisecondLine.FindStringSubmatchIndex(row)
		if tag == nil {
			continue
		}
		ms, err := strconv.ParseInt(row[tag[2]:tag[3]], 10, 64)
		if err != nil || ms > maxLyricMillis || ms+offset > maxLyricMillis {
			continue
		}
		wordOrigin := offset
		if relative {
			wordOrigin += ms
		}
		line := parseMarkedLyricLine(max(ms+offset, 0), row[tag[1]:], marker, &wordsLeft, func(start, duration int64) (int64, int64) {
			return wordOrigin + start, wordOrigin + start + duration
		})
		if line.Text != "" {
			lines = append(lines, line)
			if len(lines) == maxLyricLines {
				break
			}
		}
	}
	sortLyricLines(lines)
	return lines
}

func parseMarkedLyricLine(ms int64, raw string, marker *regexp.Regexp, wordsLeft *int, timing func(int64, int64) (int64, int64)) LyricLine {
	parts := marker.FindAllStringSubmatchIndex(raw, -1)
	line := LyricLine{Time: float64(ms) / 1000}
	if len(parts) == 0 {
		line.Text = clean(lyricFragment(raw), maxLyricRunes)
		return line
	}
	var plain strings.Builder
	prefix := lyricFragment(raw[:parts[0][0]])
	plain.WriteString(prefix)
	valid := strings.TrimSpace(prefix) == "" && len(parts) <= *wordsLeft
	var words []LyricWord
	var previous int64
	for i, match := range parts {
		textEnd := len(raw)
		if i+1 < len(parts) {
			textEnd = parts[i+1][0]
		}
		text := lyricFragment(raw[match[1]:textEnd])
		plain.WriteString(text)
		if !valid || text == "" {
			continue
		}
		a, aErr := strconv.ParseInt(raw[match[2]:match[3]], 10, 64)
		b, bErr := strconv.ParseInt(raw[match[4]:match[5]], 10, 64)
		if aErr != nil || bErr != nil || a < -maxLyricMillis || a > maxLyricMillis || b < -maxLyricMillis || b > maxLyricMillis {
			valid = false
			continue
		}
		start, end := timing(a, b)
		start, end = max(start, 0), max(end, 0)
		if start < previous || end < start || end > maxLyricMillis {
			valid = false
			continue
		}
		previous = start
		words = append(words, LyricWord{Time: float64(start) / 1000, End: float64(end) / 1000, Text: text})
	}
	line.Text = clean(plain.String(), maxLyricRunes)
	if !valid || line.Text == "" {
		return line
	}

	line.Words = alignLyricWords(line.Text, words)
	*wordsLeft -= len(line.Words)
	return line
}

func alignLyricWords(text string, words []LyricWord) []LyricWord {
	// 按整行裁剪后的文字同步裁剪逐字段，空格、标点及字序均与整行一致。
	var aligned []LyricWord
	remaining := text
	for _, word := range words {
		if remaining == text {
			word.Text = strings.TrimLeftFunc(word.Text, unicode.IsSpace)
		}
		word.Text = word.Text[:min(len(word.Text), len(remaining))]
		if !strings.HasPrefix(remaining, word.Text) {
			return nil
		}
		if word.Text != "" {
			aligned = append(aligned, word)
			remaining = remaining[len(word.Text):]
		}
		if remaining == "" {
			break
		}
	}
	if remaining != "" {
		return nil
	}
	return aligned
}

func lyricFragment(raw string) string {
	return strings.Map(func(r rune) rune {
		if unicode.IsControl(r) {
			return ' '
		}
		return r
	}, html.UnescapeString(raw))
}

func sortLyricLines(lines []LyricLine) {
	sort.SliceStable(lines, func(i, j int) bool { return lines[i].Time < lines[j].Time })
}

func lrcSeconds(stamp string) (float64, bool) {
	minutes, seconds, ok := strings.Cut(stamp, ":")
	if !ok {
		return 0, false
	}
	m, minuteErr := strconv.Atoi(minutes)
	s, secondErr := strconv.ParseFloat(seconds, 64)
	return float64(m)*60 + s, minuteErr == nil && secondErr == nil && m >= 0 && m <= 1440 && s >= 0 && s < 60
}

func ParseLRC(raw string) []LyricLine {
	lines := []LyricLine{}
	if !validLyric(raw) {
		return lines
	}
	for _, row := range strings.Split(strings.TrimPrefix(raw, "\ufeff"), "\n") {
		var stamps []float64
		for strings.HasPrefix(row, "[") {
			stamp, rest, ok := strings.Cut(row[1:], "]")
			if !ok {
				break
			}
			row = rest
			if seconds, valid := lrcSeconds(stamp); valid {
				stamps = append(stamps, seconds)
			}
		}
		text := clean(row, maxLyricRunes)
		if text == "" {
			continue
		}
		for _, stamp := range stamps {
			lines = append(lines, LyricLine{Time: stamp, Text: text})
			if len(lines) == maxLyricLines {
				sortLyricLines(lines)
				return lines
			}
		}
	}
	sortLyricLines(lines)
	return lines
}

// HasTimedWords 判断歌词是否含有解析成功的逐字时间。
func HasTimedWords(lines []LyricLine) bool {
	for _, line := range lines {
		if len(line.Words) > 0 {
			return true
		}
	}
	return false
}

func inflateLyric(data []byte) ([]byte, error) {
	reader, err := zlib.NewReader(bytes.NewReader(data))
	if err != nil {
		return nil, ErrUnavailable
	}
	defer reader.Close()
	result, err := io.ReadAll(io.LimitReader(reader, maxLyricBytes+1))
	if err != nil || len(result) > maxLyricBytes {
		return nil, ErrUnavailable
	}
	return result, nil
}

// 酷狗公开歌词的 krc1 容器使用固定掩码和 zlib。该格式与音频地址无关。
func decodeKRC(data []byte) (string, error) {
	if len(data) <= 4 || !bytes.HasPrefix(data, []byte("krc1")) {
		return "", ErrUnavailable
	}
	mask := [...]byte{0x40, 0x47, 0x61, 0x77, 0x5e, 0x32, 0x74, 0x47, 0x51, 0x36, 0x31, 0x2d, 0xce, 0xd2, 0x6e, 0x69}
	encoded := data[4:]
	for i := range encoded {
		encoded[i] ^= mask[i%len(mask)]
	}
	result, err := inflateLyric(encoded)
	if err != nil || !utf8.Valid(result) {
		return "", ErrUnavailable
	}
	return string(result), nil
}

// 酷我公开 LRCX 响应由 TP 头、zlib 内容和 Base64 文本组成。
func decodeKuwoLRCX(body []byte) (string, error) {
	header, data, ok := bytes.Cut(body, []byte("\r\n\r\n"))
	if !ok || len(header) > 512 || !bytes.EqualFold(header, []byte("tp=content\r\nlrcx=1")) {
		return "", ErrUnavailable
	}
	inflated, err := inflateLyric(data)
	if err != nil {
		return "", err
	}
	encoded, err := base64.StdEncoding.DecodeString(string(inflated))
	if err != nil {
		return "", ErrUnavailable
	}
	const mask = "yeelion"
	for i := range encoded {
		encoded[i] ^= mask[i%len(mask)]
	}
	if !utf8.Valid(encoded) {
		return "", ErrUnavailable
	}
	return string(encoded), nil
}

func parseKuwoLRCX(raw string) []LyricLine {
	if !validLyric(raw) {
		return nil
	}
	raw = strings.TrimPrefix(raw, "\ufeff")
	tag := kuwoTimingScale.FindStringSubmatch(raw)
	if tag == nil {
		return nil
	}
	scale, err := strconv.ParseInt(tag[1], 8, 32)
	if err != nil || scale < 10 || scale%10 == 0 {
		return nil
	}
	offset := lyricOffsetMillis(raw)
	wordsLeft := maxLyricWords
	lines := make([]LyricLine, 0)
	for _, row := range strings.Split(raw, "\n") {
		row := strings.TrimSpace(row)
		stamp, text, ok := strings.Cut(strings.TrimPrefix(row, "["), "]")
		if !ok || !strings.HasPrefix(row, "[") {
			continue
		}
		seconds, ok := lrcSeconds(stamp)
		if !ok {
			continue
		}
		ms := int64(math.Round(seconds*1000)) + offset
		if ms > maxLyricMillis {
			continue
		}
		line := parseMarkedLyricLine(max(ms, 0), text, kuwoWord, &wordsLeft, func(a, b int64) (int64, int64) {
			start := int64(math.Abs(float64((a + b) / (2 * (scale / 10)))))
			duration := int64(math.Abs(float64((a - b) / (2 * (scale % 10)))))
			return ms + start, ms + start + duration
		})
		if line.Text != "" {
			lines = append(lines, line)
			if len(lines) == maxLyricLines {
				break
			}
		}
	}
	sortLyricLines(lines)
	return lines
}
