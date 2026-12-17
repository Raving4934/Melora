package catalog

import (
	"context"
	"strconv"
	"strings"
	"time"

	"melora/internal/model"
)

// 不把缺失、错误的时间戳当作发行年份。
func releaseYear(raw string) int {
	raw = strings.Trim(strings.TrimSpace(raw), `"`)
	if len(raw) == 13 {
		stamp, err := strconv.ParseInt(raw, 10, 64)
		if err != nil {
			return 0
		}
		raw = time.UnixMilli(stamp).UTC().Add(8 * time.Hour).Format("2006")
	}
	if len(raw) < 4 || (len(raw) > 4 && len(raw) != 8 && !strings.ContainsRune("-/.", rune(raw[4]))) {
		return 0
	}
	year, err := strconv.Atoi(raw[:4])
	if err != nil || year < 1800 || year > time.Now().Year()+1 {
		return 0
	}
	return year
}

func sameLocalArtist(artist, candidate string) bool {
	if strings.EqualFold(strings.TrimSpace(artist), strings.TrimSpace(candidate)) {
		return true
	}
	// 分隔符拆分多位歌手，不能把短名字或相同姓氏当作同一人。
	split := func(s string) []string {
		return strings.FieldsFunc(s, func(r rune) bool { return strings.ContainsRune("/,、&;，", r) })
	}
	for _, a := range split(artist) {
		for _, b := range split(candidate) {
			if strings.TrimSpace(a) != "" && strings.EqualFold(strings.TrimSpace(a), strings.TrimSpace(b)) {
				return true
			}
		}
	}
	return false
}

// 只发送歌曲名和歌手；文件标识、路径和所在目录均留在本机。
func (r *Registry) LocalMatch(ctx context.Context, want model.Track) (model.Track, bool) {
	if artist, title, ok := strings.Cut(want.Title, " - "); ok && (want.Artist == "" || sameLocalArtist(want.Artist, artist)) {
		want.Title = strings.TrimSpace(title)
		if want.Artist == "" {
			want.Artist = strings.TrimSpace(artist)
		}
	}
	if strings.TrimSpace(want.Title) == "" {
		return model.Track{}, false
	}
	query := strings.TrimSpace(want.Title + " " + want.Artist)
	found, _ := r.SearchFor(ctx, "all", query, "track", 1)
	return localMatch(want, found.Tracks)
}

func localMatch(want model.Track, tracks []model.Track) (model.Track, bool) {
	var best model.Track
	title := exactLyricsIdentity(want.Title)
	score := -1
	ambiguous := false
	for _, t := range tracks {
		if t.ID == "" || t.Artist == "" || title == "" || exactLyricsIdentity(t.Title) != title {
			continue
		}
		if want.Artist != "" && !sameLocalArtist(want.Artist, t.Artist) {
			continue
		}
		delta := want.Duration - t.Duration
		if delta < 0 {
			delta = -delta
		}
		timed := want.Duration > 0 && t.Duration > 0
		if (timed && delta > 5) || (want.Artist == "" && (!timed || delta > 2)) {
			continue
		}
		if want.Artist == "" && best.ID != "" && !sameLocalArtist(best.Artist, t.Artist) {
			ambiguous = true
		}
		priority := 0
		if timed {
			priority = 20 - 2*delta
		}
		if t.Album != "" {
			priority++
			if exactLyricsIdentity(want.Album) == exactLyricsIdentity(t.Album) {
				priority += 8
			}
		}
		if t.Year > 0 {
			priority++
		}
		if t.CoverURL != "" {
			priority++
		}
		if priority > score {
			best = t
			score = priority
		}
	}
	return best, score >= 0 && !ambiguous
}
