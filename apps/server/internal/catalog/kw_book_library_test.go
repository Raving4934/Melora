package catalog

import (
	"context"
	"errors"
	"net/http"
	"sync/atomic"
	"testing"
	"testing/synctest"
	"time"

	"melora/internal/netguard"
)

const bookLibraryPageBody = `{"code":200,"data":{"total":1,"data":[{"albumId":1,"albumName":"书名"}]}}`

func TestKWBookLibraryCoalescesAndRetainsOnlySamePage(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		var calls atomic.Int32
		started, release := make(chan struct{}), make(chan struct{})
		client := NewKW(kwTestDoer(func(r *http.Request) (*http.Response, error) {
			if calls.Add(1) == 1 {
				close(started)
			}
			<-release
			return kwTestResponse(map[string]any{
				"code": 200, "data": map[string]any{"total": 1, "data": []map[string]any{{"albumId": 1, "albumName": "书名"}}},
			}), nil
		}))
		type result struct {
			page BookLibraryPage
			err  error
		}
		read := func(ctx context.Context, category, order string) <-chan result {
			done := make(chan result, 1)
			go func() {
				page, err := client.BookLibraryAlbums(ctx, category, order, 1)
				done <- result{page, err}
			}()
			return done
		}
		ctx, cancel := context.WithCancel(t.Context())
		defer cancel()
		disconnected := read(ctx, "", "")
		<-started
		waiting := read(t.Context(), "0", "tsScore")
		synctest.Wait()
		cancel()
		if got := <-disconnected; !errors.Is(got.err, context.Canceled) {
			t.Fatalf("cancelled client: %v", got.err)
		}
		close(release)
		got := <-waiting
		if got.err != nil || len(got.page.Items) != 1 || calls.Load() != 1 {
			t.Fatalf("coalesced read %+v calls=%d", got, calls.Load())
		}
		got.page.Items[0].Title = "edited by consuming handler"
		fresh := <-read(t.Context(), "", "")
		if fresh.err != nil || fresh.page.Items[0].Title != "书名" || calls.Load() != 1 {
			t.Fatal("cached metadata was mutated or read twice")
		}
		time.Sleep(kwBookPageTTL)
		if refreshed := <-read(t.Context(), "", ""); refreshed.err != nil || calls.Load() != 2 {
			t.Fatal("freshness window did not expire")
		}
	})
}

func TestKWBookLibraryHonorsUpstreamBusinessCooldown(t *testing.T) {
	clock := newFakeClock()
	limited := false
	broker := &stubBroker{respond: func(request netguard.Request) netguard.Response {
		if request.Headers["Cache-Control"] != "" {
			t.Error("local cache directive leaked to the provider")
		}
		body := bookLibraryPageBody
		if limited {
			body = `{"code":"429"}`
		}
		return netguard.Response{StatusCode: 200, Headers: map[string]string{"content-type": "application/json"}, Body: []byte(body)}
	}}
	httpClient := &guardedClient{broker: broker, limits: newHostLimiter(clock.now), cache: newResponseCache(clock.now)}
	client := NewKW(httpClient)
	client.bookPages = newKWBookPages(clock.now)
	if _, err := client.BookLibraryAlbums(t.Context(), "0", "tsScore", 1); err != nil {
		t.Fatal(err)
	}
	limited = true
	clock.advance(kwBookPageTTL)
	if page, err := client.BookLibraryAlbums(t.Context(), "0", "tsScore", 1); err != nil || len(page.Items) != 1 {
		t.Fatalf("same validated page should remain visible during upstream limit: %+v %v", page, err)
	}
	_, err := client.BookLibrarySorts(t.Context(), "1550")
	if retry, ok := CatalogRateLimit(err); !ok || retry != catalogDefaultCooldown || broker.count() != 2 {
		t.Fatalf("library rate limit did not prevent another upstream call: retry=%v calls=%d", retry, broker.count())
	}
	if _, err = client.BookLibraryAlbums(t.Context(), "0", "tsScore", 2); err == nil {
		t.Fatal("first page was reused for another page")
	}
	limited = false
	clock.advance(catalogDefaultCooldown)
	if _, err := client.BookLibraryAlbums(t.Context(), "0", "tsScore", 1); err != nil || broker.count() != 3 {
		t.Fatalf("stale hit must not extend page lifetime after cooldown: %d %v", broker.count(), err)
	}
}

func TestKWBookLibraryValidatesEchoAndFiltersAllBlockedRows(t *testing.T) {
	client := NewKW(nil)
	page, err := client.kwLibraryAlbumPage([]byte(`{"total":2,"data":[{"isBlock":1},{"online":0}]}`), 1)
	if err != nil || page.Items == nil || len(page.Items) != 0 || page.HasMore || page.Total != 2 {
		t.Fatalf("all blocked items should produce an empty page, got %+v %v", page, err)
	}
	for _, raw := range []string{
		`{"total":1,"pn":2,"data":[{"albumId":1,"albumName":"错误页"}]}`,
		`{"total":1,"rn":10,"data":[{"albumId":1,"albumName":"错误页长"}]}`,
		`{"total":1,"data":[{"albumId":1,"albumName":"null"}]}`,
	} {
		if _, err := client.kwLibraryAlbumPage([]byte(raw), 1); !errors.Is(err, ErrUnavailable) {
			t.Fatal("invalid library page accepted", raw)
		}
	}
}
