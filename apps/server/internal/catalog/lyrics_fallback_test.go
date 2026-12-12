package catalog

import (
	"context"
	"errors"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"melora/internal/model"
)

type lyricsStub struct {
	*WY
	candidates []model.Track
	lyrics     map[string]Lyrics
	searchWait time.Duration
	searches   atomic.Int32
	fetches    atomic.Int32
}

func (s *lyricsStub) Search(ctx context.Context, _ string, _ string, _ int) (SearchResult, error) {
	s.searches.Add(1)
	if s.searchWait > 0 {
		timer := time.NewTimer(s.searchWait)
		defer timer.Stop()
		select {
		case <-ctx.Done():
			return SearchResult{}, ctx.Err()
		case <-timer.C:
		}
	}
	return SearchResult{Tracks: s.candidates}, nil
}

func (s *lyricsStub) Lyrics(_ context.Context, id string) (Lyrics, error) {
	s.fetches.Add(1)
	if lyrics, ok := s.lyrics[id]; ok && len(lyrics.Lines) > 0 {
		return lyrics, nil
	}
	return Lyrics{}, ErrNotFound
}

func wantTrack() model.Track {
	return model.Track{ID: "kw:367887397", ProviderID: "kw", Title: "蜗牛", Artist: "周杰伦", Duration: 216}
}

func TestLyricsFallbackUsesMatchedSourceWhenOwnUnavailable(t *testing.T) {
	want := wantTrack()
	own := &lyricsStub{}
	tx := &lyricsStub{
		candidates: []model.Track{{ID: "tx:003k9yEZ0qxF0R", ProviderID: "tx", Title: "蜗牛", Artist: "周杰伦", Duration: 216}},
		lyrics:     map[string]Lyrics{"tx:003k9yEZ0qxF0R": {Lines: []LyricLine{{Time: 0, Text: "该不该搁下重重的壳"}}, Source: "扣扣"}},
	}
	registry := NewRegistry(map[string]Adapter{"kw": own, "tx": tx})

	got, err := registry.LyricsWithFallback(context.Background(), want)
	if err != nil {
		t.Fatal(err)
	}
	if len(got.Lines) != 1 || got.Source != "扣扣" {
		t.Fatalf("fallback lyrics = %+v", got)
	}
	if own.searches.Load() != 0 {
		t.Fatal("own source should not be searched")
	}
	if tx.searches.Load() != 1 || tx.fetches.Load() != 1 {
		t.Fatalf("tx calls search=%d fetch=%d; want 1/1", tx.searches.Load(), tx.fetches.Load())
	}
}

func TestLyricsFallbackRejectsWeakMatches(t *testing.T) {
	want := wantTrack()
	own := &lyricsStub{}
	// 标题仅包含关系且歌手、时长都对不上，不足以认定同一首歌。
	kg := &lyricsStub{
		candidates: []model.Track{{ID: "kg:other", ProviderID: "kg", Title: "蜗牛与黄鹂鸟", Artist: "银霞", Duration: 163}},
		lyrics:     map[string]Lyrics{"kg:other": {Lines: []LyricLine{{Time: 0, Text: "阿门阿前一棵葡萄树"}}}},
	}
	registry := NewRegistry(map[string]Adapter{"kw": own, "kg": kg})

	_, err := registry.LyricsWithFallback(context.Background(), want)
	if !errors.Is(err, ErrNotFound) {
		t.Fatalf("weak match err = %v; want ErrNotFound", err)
	}
	if kg.fetches.Load() != 0 {
		t.Fatal("weak candidate must not be fetched")
	}
}

func TestLyricsFallbackCachesMatches(t *testing.T) {
	want := wantTrack()
	own := &lyricsStub{}
	tx := &lyricsStub{
		candidates: []model.Track{{ID: "tx:1", ProviderID: "tx", Title: "蜗牛 (Live)", Artist: "周杰伦", Duration: 238}},
		lyrics:     map[string]Lyrics{"tx:1": {Lines: []LyricLine{{Time: 0, Text: "line"}}, Source: "扣扣"}},
	}
	registry := NewRegistry(map[string]Adapter{"kw": own, "tx": tx})

	for i := 0; i < 2; i++ {
		if _, err := registry.LyricsWithFallback(context.Background(), want); err != nil {
			t.Fatal(err)
		}
	}
	if tx.searches.Load() != 1 {
		t.Fatalf("tx searched %d times; want 1 (cached)", tx.searches.Load())
	}
}

func TestLyricsFallbackHonorsTotalBudget(t *testing.T) {
	want := wantTrack()
	own := &lyricsStub{}
	tx := &lyricsStub{searchWait: 200 * time.Millisecond}
	wy := &lyricsStub{searchWait: 200 * time.Millisecond}
	mg := &lyricsStub{searchWait: 200 * time.Millisecond}
	registry := NewRegistry(map[string]Adapter{"kw": own, "tx": tx, "wy": wy, "mg": mg})

	started := time.Now()
	_, err := registry.lyricsWithFallback(context.Background(), want, 100*time.Millisecond, 90*time.Millisecond)
	elapsed := time.Since(started)
	if !errors.Is(err, ErrNotFound) {
		t.Fatalf("fallback error = %v; want ErrNotFound", err)
	}
	if elapsed > 160*time.Millisecond {
		t.Fatalf("fallback exceeded total budget: %v", elapsed)
	}
	if tx.searches.Load() != 1 || wy.searches.Load() != 1 || mg.searches.Load() != 0 {
		t.Fatalf("unexpected fallback calls tx=%d wy=%d mg=%d", tx.searches.Load(), wy.searches.Load(), mg.searches.Load())
	}
}

func TestLyricsFallbackCoalescesConcurrentRequests(t *testing.T) {
	want := wantTrack()
	own := &lyricsStub{}
	tx := &lyricsStub{
		searchWait: 50 * time.Millisecond,
		candidates: []model.Track{{ID: "tx:1", ProviderID: "tx", Title: "蜗牛", Artist: "周杰伦", Duration: 216}},
		lyrics:     map[string]Lyrics{"tx:1": {Lines: []LyricLine{{Time: 0, Text: "line"}}, Source: "扣扣"}},
	}
	registry := NewRegistry(map[string]Adapter{"kw": own, "tx": tx})

	const callers = 8
	start := make(chan struct{})
	errs := make(chan error, callers)
	var wg sync.WaitGroup
	for range callers {
		wg.Add(1)
		go func() {
			defer wg.Done()
			<-start
			lyrics, err := registry.LyricsWithFallback(context.Background(), want)
			if err == nil && len(lyrics.Lines) != 1 {
				err = errors.New("missing coalesced lyrics")
			}
			errs <- err
		}()
	}
	close(start)
	wg.Wait()
	close(errs)
	for err := range errs {
		if err != nil {
			t.Fatal(err)
		}
	}
	if own.fetches.Load() != 1 || tx.searches.Load() != 1 || tx.fetches.Load() != 1 {
		t.Fatalf("duplicate upstream work own=%d search=%d lyrics=%d", own.fetches.Load(), tx.searches.Load(), tx.fetches.Load())
	}
}

type lyricsSearchGate struct {
	*lyricsStub
	started chan struct{}
}

func (g *lyricsSearchGate) Search(ctx context.Context, _ string, _ string, _ int) (SearchResult, error) {
	if g.searches.Add(1) == 1 {
		close(g.started)
		<-ctx.Done()
		return SearchResult{}, ctx.Err()
	}
	return SearchResult{Tracks: g.candidates}, nil
}

type lyricsWaitContext struct {
	context.Context
	waiting chan struct{}
	once    sync.Once
}

func (c *lyricsWaitContext) Done() <-chan struct{} {
	c.once.Do(func() { close(c.waiting) })
	return c.Context.Done()
}

func TestLyricsFallbackWaitingRequestContinuesAfterFirstRequestCancels(t *testing.T) {
	want := wantTrack()
	tx := &lyricsSearchGate{
		lyricsStub: &lyricsStub{
			candidates: []model.Track{{ID: "tx:1", ProviderID: "tx", Title: want.Title, Artist: want.Artist, Duration: want.Duration}},
			lyrics:     map[string]Lyrics{"tx:1": {Lines: []LyricLine{{Text: "继续等待的客户端仍可取词"}}}},
		},
		started: make(chan struct{}),
	}
	registry := NewRegistry(map[string]Adapter{"kw": &lyricsStub{}, "tx": tx})
	bounded, stop := context.WithTimeout(t.Context(), 3*time.Second)
	defer stop()
	leader, cancel := context.WithCancel(bounded)
	defer cancel()
	first := make(chan error, 1)
	go func() {
		_, err := registry.LyricsWithFallback(leader, want)
		first <- err
	}()
	select {
	case <-tx.started:
	case <-bounded.Done():
		t.Fatal("the first request did not enter cross-platform search")
	}
	waiter := &lyricsWaitContext{Context: bounded, waiting: make(chan struct{})}
	second := make(chan error, 1)
	go func() {
		got, err := registry.LyricsWithFallback(waiter, want)
		if err == nil && len(got.Lines) != 1 {
			err = errors.New("missing lyrics")
		}
		second <- err
	}()
	select {
	case <-waiter.waiting:
	case <-bounded.Done():
		t.Fatal("the second request did not join")
	}
	cancel()
	if err := <-second; err != nil || tx.searches.Load() != 2 || tx.fetches.Load() != 1 {
		t.Fatalf("waiting request lost its lyrics: searches=%d lyrics=%d err=%v", tx.searches.Load(), tx.fetches.Load(), err)
	}
	if err := <-first; !errors.Is(err, context.Canceled) {
		t.Fatalf("cancelled requester received %v", err)
	}
}

func TestLyricsFallbackNegativeCacheAvoidsRepeatedMisses(t *testing.T) {
	want := wantTrack()
	own := &lyricsStub{}
	tx := &lyricsStub{}
	registry := NewRegistry(map[string]Adapter{"kw": own, "tx": tx})

	for range 2 {
		if _, err := registry.LyricsWithFallback(context.Background(), want); !errors.Is(err, ErrNotFound) {
			t.Fatalf("fallback error = %v; want ErrNotFound", err)
		}
	}
	if own.fetches.Load() != 1 || tx.searches.Load() != 1 {
		t.Fatalf("negative result was not cached: own=%d search=%d", own.fetches.Load(), tx.searches.Load())
	}
}

func TestLyricsFallbackTimeoutDoesNotCacheMissingLyrics(t *testing.T) {
	for _, tc := range []struct {
		name                  string
		budget, sourceTimeout time.Duration
	}{
		{"source budget", time.Second, 20 * time.Millisecond},
		{"total budget", 20 * time.Millisecond, time.Second},
	} {
		t.Run(tc.name, func(t *testing.T) {
			want := wantTrack()
			candidate := want
			candidate.ID, candidate.ProviderID = "tx:1", "tx"
			tx := &lyricsSearchGate{
				lyricsStub: &lyricsStub{
					candidates: []model.Track{candidate},
					lyrics:     map[string]Lyrics{candidate.ID: {Lines: []LyricLine{{Text: "恢复后可取词"}}}},
				},
				started: make(chan struct{}),
			}
			registry := NewRegistry(map[string]Adapter{"kw": &lyricsStub{}, "tx": tx})
			_, err := registry.lyricsWithFallback(t.Context(), want, tc.budget, tc.sourceTimeout)
			if !errors.Is(err, ErrNotFound) {
				t.Fatalf("timeout response = %v; want fallback to the original error", err)
			}
			got, err := registry.LyricsWithFallback(t.Context(), want)
			if err != nil || len(got.Lines) != 1 || tx.searches.Load() != 2 || tx.fetches.Load() != 1 {
				t.Fatalf("upstream recovered but lyrics were unavailable: got=%+v err=%v searches=%d fetches=%d", got, err, tx.searches.Load(), tx.fetches.Load())
			}
		})
	}
}

func TestLyricsMatchScore(t *testing.T) {
	want := wantTrack()
	cases := []struct {
		name      string
		candidate model.Track
		ok        bool
	}{
		{"完全一致", model.Track{Title: "蜗牛", Artist: "周杰伦", Duration: 216}, true},
		{"版本后缀但歌手时长一致", model.Track{Title: "蜗牛 (Live)", Artist: "周杰伦", Duration: 238}, true},
		{"标题一致但翻唱不同歌手同时长", model.Track{Title: "蜗牛", Artist: "其他歌手", Duration: 216}, true},
		{"仅标题包含", model.Track{Title: "蜗牛与黄鹂鸟", Artist: "银霞", Duration: 163}, false},
		{"标题无关", model.Track{Title: "稻香", Artist: "周杰伦", Duration: 223}, false},
	}
	for _, tc := range cases {
		if got := lyricsMatchScore(want, tc.candidate); (got >= 6) != tc.ok {
			t.Fatalf("%s: score=%d ok=%v", tc.name, got, tc.ok)
		}
	}
}
