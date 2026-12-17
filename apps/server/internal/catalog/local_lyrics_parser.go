package catalog

import (
	"encoding/xml"
	"io"
	"math"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"unicode"
)

// 与网页逐字渲染上限一致，超长行仍保留逐行文字。
const maxLocalWordsPerLine = 512

const enhancedClock = `(\d{1,4}):(\d{1,2})(?:[.:](\d{1,3}))?`

var (
	localLRCClock    = regexp.MustCompile(`^` + enhancedClock + `$`)
	localWordTag     = regexp.MustCompile(`<(?:(?:` + enhancedClock + `)|([+-]?\d+),([+-]?\d+))>`)
	localLRCOffset   = regexp.MustCompile(`(?im)^[ \t]*\[offset[ \t]*:[ \t]*([+-]?\d+)[ \t]*\]`)
	localMillisLine  = regexp.MustCompile(`(?m)^[ \t]*\[\d+,\d+\]`)
	ttmlDeclarations = regexp.MustCompile(`(?i)<!\s*(?:DOCTYPE|ENTITY)\b`)
)

// ParseLocalLyrics 统一读取本地歌词文本，增强轨时间无效时保留可读行。
func ParseLocalLyrics(raw string) []LyricLine {
	empty := []LyricLine{}
	if !validLyric(raw) {
		return empty
	}
	trimmed := strings.TrimLeft(raw, "\ufeff \t\r\n")
	if strings.HasPrefix(trimmed, "<") {
		return parseLocalTTML(trimmed)
	}
	if localMillisLine.MatchString(trimmed) {
		if krcWord.MatchString(trimmed) {
			return parseMillisecondLyrics(trimmed, krcWord, true)
		}
		return parseMillisecondLyrics(trimmed, yrcWord, false)
	}
	if kuwoTimingScale.MatchString(trimmed) {
		if lines := parseKuwoLRCX(trimmed); len(lines) > 0 {
			return lines
		}
	}
	if localWordTag.MatchString(trimmed) {
		return parseEnhancedLRC(trimmed)
	}
	return ParseLRC(raw)
}

func enhancedMillis(minutes, seconds, fraction string) (int64, bool) {
	m, _ := strconv.ParseInt(minutes, 10, 64)
	s, _ := strconv.ParseInt(seconds, 10, 64)
	ms, _ := strconv.ParseInt((fraction + "000")[:3], 10, 64)
	total := m*60000 + s*1000 + ms
	return total, s < 60 && total <= maxLyricMillis
}

type enhancedWord struct {
	text        string
	start, span int64
	relative    bool
}

type enhancedLine struct {
	text       string
	start, raw int64
	words      []enhancedWord
}

func parseEnhancedLRC(raw string) []LyricLine {
	var offset int64
	if tag := localLRCOffset.FindStringSubmatch(raw); tag != nil {
		n, err := strconv.ParseInt(tag[1], 10, 64)
		if err == nil && n >= -maxLyricMillis && n <= maxLyricMillis {
			// 与安卓版的增强歌词一致，正 offset 将歌词提前。
			offset = n
		}
	}

	rows := make([]enhancedLine, 0)
	for _, row := range strings.Split(raw, "\n") {
		row = strings.TrimSpace(row)
		var stamps []int64
		for strings.HasPrefix(row, "[") {
			stamp, rest, ok := strings.Cut(row[1:], "]")
			if !ok {
				break
			}
			row = rest
			if len(stamps) == maxLyricLines-len(rows) {
				continue
			}
			if match := localLRCClock.FindStringSubmatch(stamp); match != nil {
				if ms, ok := enhancedMillis(match[1], match[2], match[3]); ok && ms-offset <= maxLyricMillis {
					stamps = append(stamps, ms)
				}
			}
		}
		if len(stamps) == 0 {
			continue
		}
		text := clean(localWordTag.ReplaceAllString(row, ""), maxLyricRunes)
		if text == "" {
			continue
		}
		words := enhancedWords(row)
		for _, ms := range stamps {
			rows = append(rows, enhancedLine{text, max(ms-offset, 0), ms, words})
		}
		if len(rows) == maxLyricLines {
			break
		}
	}

	sort.SliceStable(rows, func(i, j int) bool { return rows[i].start < rows[j].start })
	lines := make([]LyricLine, 0, len(rows))
	wordsLeft := maxLyricWords
	for i := 0; i < len(rows); {
		// 同一时间的多行不参与末字时间推断。
		j := i + 1
		for j < len(rows) && rows[j].start == rows[i].start {
			j++
		}
		next := int64(-1)
		if j < len(rows) {
			next = rows[j].start
		}
		for _, row := range rows[i:j] {
			var words []LyricWord
			if len(row.words) > 0 && len(row.words) <= wordsLeft {
				words = resolveEnhancedWords(row, offset, next)
				wordsLeft -= len(words)
			}
			lines = append(lines, LyricLine{Time: float64(row.start) / 1000, Text: row.text, Words: words})
		}
		i = j
	}
	return lines
}

func enhancedWords(raw string) []enhancedWord {
	tags := localWordTag.FindAllStringSubmatchIndex(raw, maxLocalWordsPerLine+1)
	if len(tags) == 0 || len(tags) > maxLocalWordsPerLine || strings.TrimSpace(raw[:tags[0][0]]) != "" {
		return nil
	}
	words := make([]enhancedWord, 0, len(tags))
	for i, tag := range tags {
		end := len(raw)
		if i+1 < len(tags) {
			end = tags[i+1][0]
		}
		word := enhancedWord{text: localLyricText(raw[tag[1]:end]), relative: tag[8] != -1}
		if word.relative {
			var startErr, spanErr error
			word.start, startErr = strconv.ParseInt(raw[tag[8]:tag[9]], 10, 64)
			word.span, spanErr = strconv.ParseInt(raw[tag[10]:tag[11]], 10, 64)
			if startErr != nil || spanErr != nil || word.start < 0 || word.start > maxLyricMillis ||
				word.span < 0 || word.span > maxLyricMillis {
				return nil
			}
		} else {
			fraction := ""
			if tag[6] != -1 {
				fraction = raw[tag[6]:tag[7]]
			}
			var ok bool
			word.start, ok = enhancedMillis(raw[tag[2]:tag[3]], raw[tag[4]:tag[5]], fraction)
			if !ok {
				return nil
			}
		}
		words = append(words, word)
	}
	return words
}

func resolveEnhancedWords(line enhancedLine, offset, next int64) []LyricWord {
	starts := make([]int64, len(line.words))
	for i, seed := range line.words {
		start := seed.start - offset
		if seed.relative {
			start += line.raw
		}
		starts[i] = max(start, 0)
		if starts[i] > maxLyricMillis || (i > 0 && starts[i] < starts[i-1]) {
			return nil
		}
	}

	words := make([]LyricWord, 0, len(line.words))
	for i, seed := range line.words {
		if seed.text == "" {
			continue // 末尾无文字的标记只用于上一词的结束时间。
		}
		start, end := starts[i], next
		if seed.relative {
			end = max(line.raw+seed.start+seed.span-offset, 0)
		} else {
			if i+1 < len(starts) && starts[i+1] > start {
				end = starts[i+1]
			}
			if end <= start {
				return nil
			}
		}
		if end < start || end > maxLyricMillis {
			return nil
		}
		words = append(words, LyricWord{Time: float64(start) / 1000, End: float64(end) / 1000, Text: seed.text})
	}
	return alignLyricWords(line.text, words)
}

func localLyricText(raw string) string {
	return strings.Map(func(r rune) rune {
		if unicode.IsControl(r) && r != '\n' {
			return ' '
		}
		return r
	}, raw)
}

// parseLocalTTML 读取 Android 保真标签中的媒体时间和可见正文。
func parseLocalTTML(raw string) []LyricLine {
	empty := []LyricLine{}
	if ttmlDeclarations.MatchString(raw) {
		return empty
	}
	reader := xml.NewDecoder(strings.NewReader(raw))
	lines := []LyricLine{}
	depth, body, wordsLeft := 0, 0, maxLyricWords
	seenRoot, lineTiming := false, false
	for {
		token, err := reader.Token()
		if err == io.EOF {
			break
		}
		if err != nil {
			return empty
		}
		switch tag := token.(type) {
		case xml.StartElement:
			depth++
			if depth == 1 {
				if seenRoot || tag.Name.Local != "tt" {
					return empty
				}
				seenRoot = true
				lineTiming = strings.EqualFold(ttmlAttribute(tag, "timing"), "Line")
			}
			if depth > 64 {
				return empty
			}
			if tag.Name.Local == "body" && depth == 2 {
				body = depth
			}
			if body != 0 && tag.Name.Local == "p" {
				line, err := readLocalTTMLLine(reader, tag, lineTiming, wordsLeft)
				if err != nil {
					return empty
				}
				depth--
				if line.Text != "" && len(lines) < maxLyricLines {
					lines = append(lines, line)
					wordsLeft -= len(line.Words)
				}
			}
		case xml.EndElement:
			if depth == body {
				body = 0
			}
			depth--
		case xml.CharData:
			if depth == 0 && strings.TrimSpace(string(tag)) != "" {
				return empty
			}
		}
	}
	if depth != 0 {
		return empty
	}
	sortLyricLines(lines)
	return lines
}

func readLocalTTMLLine(reader *xml.Decoder, paragraph xml.StartElement, lineTiming bool, wordsLeft int) (LyricLine, error) {
	if ttmlSidecar(paragraph) {
		return LyricLine{}, reader.Skip()
	}
	begin := ttmlAttribute(paragraph, "begin")
	start, hasBegin := localTTMLTime(begin)
	var plain, wordText strings.Builder
	var words []LyricWord
	depth, wordDepth := 0, 0
	wordStart, wordEnd, timeValid := 0., 0., false
	valid := !lineTiming
	saveWord := func() {
		if wordText.Len() == 0 {
			return
		}
		valid = valid && timeValid && len(words) < min(wordsLeft, maxLocalWordsPerLine) &&
			(len(words) == 0 || words[len(words)-1].Time <= wordStart)
		if valid {
			words = append(words, LyricWord{Time: wordStart, End: wordEnd, Text: wordText.String()})
		}
		wordText.Reset()
	}
	for {
		token, err := reader.Token()
		if err != nil {
			return LyricLine{}, err
		}
		switch tag := token.(type) {
		case xml.StartElement:
			if ttmlSidecar(tag) {
				if err := reader.Skip(); err != nil {
					return LyricLine{}, err
				}
				continue
			}
			depth++
			if depth > 64 {
				return LyricLine{}, ErrUnavailable
			}
			if wordDepth == 0 && tag.Name.Local == "span" && ttmlAttribute(tag, "begin") != "" {
				saveWord()
				var startOK, endOK bool
				wordStart, startOK = localTTMLTime(ttmlAttribute(tag, "begin"))
				wordEnd, endOK = localTTMLTime(ttmlAttribute(tag, "end"))
				if !endOK && ttmlAttribute(tag, "end") == "" {
					if duration, ok := localTTMLTime(ttmlAttribute(tag, "dur")); ok {
						wordEnd, endOK = math.Round((wordStart+duration)*1000)/1000, true
					}
				}
				timeValid = startOK && endOK && wordEnd >= wordStart && wordEnd <= float64(maxLyricMillis)/1000
				wordDepth = depth
			}
			if tag.Name.Local == "br" {
				plain.WriteByte('\n')
				if wordDepth > 0 || wordText.Len() > 0 {
					wordText.WriteByte('\n')
				}
			}
		case xml.CharData:
			chunk := localLyricText(string(tag))
			plain.WriteString(chunk)
			if wordDepth > 0 || (wordText.Len() > 0 && strings.TrimSpace(chunk) == "") {
				wordText.WriteString(chunk)
			}
		case xml.EndElement:
			if depth == 0 {
				saveWord()
				text := clean(plain.String(), maxLyricRunes)
				if !hasBegin && len(words) > 0 && begin == "" {
					start, hasBegin = words[0].Time, true
				}
				if !hasBegin {
					return LyricLine{}, nil
				}
				if !valid {
					words = nil
				}
				return LyricLine{Time: start, Text: text, Words: alignLyricWords(text, words)}, nil
			}
			if depth == wordDepth {
				wordDepth = 0
			}
			depth--
		}
	}
}

func ttmlAttribute(tag xml.StartElement, name string) string {
	for _, field := range tag.Attr {
		if field.Name.Local == name {
			return field.Value
		}
	}
	return ""
}

func ttmlSidecar(tag xml.StartElement) bool {
	for _, role := range strings.Fields(strings.ReplaceAll(ttmlAttribute(tag, "role"), ",", " ")) {
		switch role {
		case "x-translation", "x-roman":
			return true
		}
	}
	return false
}

func localTTMLTime(value string) (float64, bool) {
	value = strings.TrimSpace(value)
	var seconds float64
	switch {
	case strings.Contains(value, ":"):
		fields := strings.Split(value, ":")
		if len(fields) > 3 {
			return 0, false
		}
		for _, field := range fields {
			n, err := strconv.ParseFloat(field, 64)
			if err != nil || n < 0 {
				return 0, false
			}
			seconds = seconds*60 + n
		}
	default:
		factor := 1.
		switch {
		case strings.HasSuffix(value, "ms"):
			value, factor = strings.TrimSuffix(value, "ms"), .001
		case strings.HasSuffix(value, "m"):
			value, factor = strings.TrimSuffix(value, "m"), 60
		case strings.HasSuffix(value, "h"):
			value, factor = strings.TrimSuffix(value, "h"), 3600
		default:
			value = strings.TrimSuffix(value, "s")
		}
		n, err := strconv.ParseFloat(value, 64)
		if err != nil {
			return 0, false
		}
		seconds = n * factor
	}
	return math.Round(seconds*1000) / 1000, seconds >= 0 && seconds <= float64(maxLyricMillis)/1000
}
