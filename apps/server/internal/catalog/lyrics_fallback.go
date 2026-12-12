package catalog

import (
	"context"
	"errors"
	"strings"
	"sync"
	"time"
	"unicode"
	"unicode/utf8"

	"melora/internal/model"
)

// 本源歌词受版权限制或临时不可用时，按此顺序尝试其他平台。
// TX/WY/MG 歌词覆盖较稳，KG 作为最后兜底。
var lyricsFallbackOrder = []string{"tx", "wy", "mg", "kg"}

const (
	lyricsFallbackBudget   = 9 * time.Second
	lyricsSourceTimeout    = 4 * time.Second
	lyricsCacheTTL         = 6 * time.Hour
	lyricsNegativeCacheTTL = 30 * time.Second
	lyricsCacheMax         = 256
)

type lyricsCacheEntry struct {
	lyrics  Lyrics
	err     error
	expires time.Time
}

type lyricsFlight struct {
	done        chan struct{}
	lyrics      Lyrics
	err         error
	interrupted bool
}

type lyricsCacheKey struct {
	trackID     string
	bookAlbumID string
}

type lyricsCache struct {
	mu      sync.Mutex
	entries map[lyricsCacheKey]lyricsCacheEntry
	flights map[lyricsCacheKey]*lyricsFlight
}

func cloneLyrics(value Lyrics) Lyrics {
	value.Lines = append([]LyricLine(nil), value.Lines...)
	return value
}

// 缓存命中与加入请求在同一把锁内判断，避免请求完成时再启动一次取词。
func (c *lyricsCache) begin(key lyricsCacheKey) (lyricsCacheEntry, *lyricsFlight, bool) {
	c.mu.Lock()
	defer c.mu.Unlock()
	if entry, ok := c.entries[key]; ok {
		if time.Now().Before(entry.expires) {
			return entry, nil, false
		}
		delete(c.entries, key)
	}
	if c.flights == nil {
		c.flights = make(map[lyricsCacheKey]*lyricsFlight)
	}
	if flight := c.flights[key]; flight != nil {
		return lyricsCacheEntry{}, flight, false
	}
	flight := &lyricsFlight{done: make(chan struct{})}
	c.flights[key] = flight
	return lyricsCacheEntry{}, flight, true
}

func (c *lyricsCache) finish(key lyricsCacheKey, flight *lyricsFlight, lyrics Lyrics, err error, interrupted, cacheable bool) {
	c.mu.Lock()
	defer c.mu.Unlock()
	flight.lyrics, flight.err, flight.interrupted = cloneLyrics(lyrics), err, interrupted
	delete(c.flights, key)
	// 仅短暂缓存实际缺失或已完成的上游失败，避免重复放大请求。
	if cacheable && !interrupted && !errors.Is(err, context.Canceled) && !errors.Is(err, context.DeadlineExceeded) {
		if c.entries == nil {
			c.entries = make(map[lyricsCacheKey]lyricsCacheEntry)
		}
		now := time.Now()
		for key, entry := range c.entries {
			if !now.Before(entry.expires) {
				delete(c.entries, key)
			}
		}
		for len(c.entries) >= lyricsCacheMax {
			var oldestKey lyricsCacheKey
			var oldest time.Time
			for key, entry := range c.entries {
				if oldest.IsZero() || entry.expires.Before(oldest) {
					oldestKey, oldest = key, entry.expires
				}
			}
			delete(c.entries, oldestKey)
		}
		ttl := lyricsCacheTTL
		if err != nil || len(lyrics.Lines) == 0 {
			ttl = lyricsNegativeCacheTTL
		}
		c.entries[key] = lyricsCacheEntry{lyrics: flight.lyrics, err: err, expires: now.Add(ttl)}
	}
	close(flight.done)
}

// LyricsWithFallback 先取本源歌词；缺失或被版权限制时到其他平台按
// 标题/歌手/时长匹配同名曲目再取歌词。匹配低于阈值宁可放弃，不给错歌词。
func (r *Registry) LyricsWithFallback(ctx context.Context, track model.Track) (Lyrics, error) {
	return r.lyricsWithFallback(ctx, track, lyricsFallbackBudget, lyricsSourceTimeout)
}

func (r *Registry) lyricsWithFallback(ctx context.Context, track model.Track, budget, sourceTimeout time.Duration) (Lyrics, error) {
	// 识别为章节后，不能复用之前按音乐匹配得到的歌词。
	key := lyricsCacheKey{trackID: track.ID, bookAlbumID: track.BookAlbumID}
	for ctx.Err() == nil {
		cached, flight, leader := r.lyricsCache.begin(key)
		if flight == nil {
			return cloneLyrics(cached.lyrics), cached.err
		}
		if leader {
			lyrics, err, cacheable := r.fetchLyricsWithFallback(ctx, track, budget, sourceTimeout)
			interruption := ctx.Err()
			if interruption != nil {
				lyrics, err = Lyrics{}, interruption
			}
			r.lyricsCache.finish(key, flight, lyrics, err, interruption != nil, cacheable)
			return lyrics, err
		}
		select {
		case <-ctx.Done():
		case <-flight.done:
			if !flight.interrupted {
				return cloneLyrics(flight.lyrics), flight.err
			}
		}
	}
	return Lyrics{}, ctx.Err()
}

// 布尔值表示结果可进缓存。预算耗尽时仍返回本源结果，但允许新请求重新取词。
func (r *Registry) fetchLyricsWithFallback(ctx context.Context, track model.Track, budget, sourceTimeout time.Duration) (Lyrics, error, bool) {
	fallbackCtx, cancelFallback := context.WithTimeout(ctx, budget)
	defer cancelFallback()
	own, ownErr := r.Lyrics(fallbackCtx, track.ID)
	if ownErr == nil && len(own.Lines) > 0 || track.BookAlbumID != "" {
		return own, ownErr, fallbackCtx.Err() == nil
	}
	query := strings.TrimSpace(track.Title + " " + track.Artist)
	if query == "" {
		return own, ownErr, fallbackCtx.Err() == nil
	}
	cacheable := true
	for _, source := range lyricsFallbackOrder {
		if fallbackCtx.Err() != nil {
			break
		}
		if source == track.ProviderID || r.adapters[source] == nil {
			continue
		}
		sourceCtx, cancelSource := context.WithTimeout(fallbackCtx, sourceTimeout)
		result, err := r.fallbackLyrics(sourceCtx, source, track, query)
		if sourceCtx.Err() != nil || errors.Is(err, context.Canceled) || errors.Is(err, context.DeadlineExceeded) {
			cacheable = false
		}
		cancelSource()
		if err == nil && len(result.Lines) > 0 {
			return result, nil, true
		}
	}
	return own, ownErr, cacheable && fallbackCtx.Err() == nil
}

func (r *Registry) fallbackLyrics(ctx context.Context, source string, want model.Track, query string) (Lyrics, error) {
	adapter := r.adapters[source]
	found, err := adapter.Search(ctx, query, "track", 1)
	if err != nil {
		return Lyrics{}, err
	}
	if len(found.Tracks) == 0 {
		return Lyrics{}, ErrNotFound
	}
	var best model.Track
	bestScore := 0
	for _, candidate := range found.Tracks {
		if score := lyricsMatchScore(want, candidate); score > bestScore {
			best, bestScore = candidate, score
		}
	}
	if bestScore < 6 {
		return Lyrics{}, ErrNotFound
	}
	out, err := adapter.Lyrics(ctx, best.ID)
	if err != nil {
		return Lyrics{}, err
	}
	if len(out.Lines) == 0 {
		return Lyrics{}, ErrNotFound
	}
	return out, nil
}

// lyricsMatchScore 以标题为主、歌手与时长加权；阈值由调用方把控。
func lyricsMatchScore(want, candidate model.Track) int {
	wantTitle := normalizeLyricsTitle(want.Title)
	candidateTitle := normalizeLyricsTitle(candidate.Title)
	if wantTitle == "" || candidateTitle == "" {
		return -1
	}
	score := 0
	switch {
	case wantTitle == candidateTitle:
		score += 5
	case strings.Contains(candidateTitle, wantTitle) || strings.Contains(wantTitle, candidateTitle):
		score += 3
	default:
		return -1
	}
	if lyricsArtistOverlap(want.Artist, candidate.Artist) {
		score += 3
	}
	if want.Duration > 0 && candidate.Duration > 0 {
		delta := want.Duration - candidate.Duration
		if delta < 0 {
			delta = -delta
		}
		switch {
		case delta <= 3:
			score += 3
		case delta <= 10:
			score += 1
		default:
			score--
		}
	}
	return score
}

// normalizeLyricsTitle 去掉括号版本后缀与标点空白，只留可比较的主标题。
func normalizeLyricsTitle(raw string) string {
	raw = strings.ToLower(strings.TrimSpace(raw))
	var b strings.Builder
	depth := 0
	for _, r := range raw {
		switch r {
		case '(', '（', '[', '【':
			depth++
		case ')', '）', ']', '】':
			if depth > 0 {
				depth--
			}
		default:
			if depth > 0 {
				continue
			}
			if unicode.IsLetter(r) || unicode.IsNumber(r) {
				b.WriteRune(r)
			}
		}
	}
	return b.String()
}

func lyricsArtistOverlap(want, candidate string) bool {
	want = strings.ToLower(strings.TrimSpace(want))
	candidate = strings.ToLower(candidate)
	if want == "" || candidate == "" {
		return false
	}
	for _, token := range strings.FieldsFunc(want, func(r rune) bool {
		return r == '/' || r == ',' || r == '、' || r == '&' || r == ';' || r == ' ' || r == '，'
	}) {
		if utf8.RuneCountInString(token) >= 2 && strings.Contains(candidate, token) {
			return true
		}
	}
	return false
}
