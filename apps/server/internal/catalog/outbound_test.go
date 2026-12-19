package catalog

import (
	"context"
	"errors"
	"fmt"
	"io"
	"net/http"
	"strings"
	"sync"
	"testing"
	"testing/synctest"
	"time"

	"melora/internal/netguard"
)

type fakeClock struct {
	mu sync.Mutex
	t  time.Time
}

func newFakeClock() *fakeClock { return &fakeClock{t: time.Date(2026, 9, 11, 12, 0, 0, 0, time.UTC)} }
func (c *fakeClock) now() time.Time {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.t
}
func (c *fakeClock) advance(d time.Duration) {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.t = c.t.Add(d)
}

type stubBroker struct {
	mu      sync.Mutex
	calls   int
	respond func(netguard.Request) netguard.Response
}

func (s *stubBroker) Do(_ context.Context, request netguard.Request) (netguard.Response, error) {
	s.mu.Lock()
	s.calls++
	s.mu.Unlock()
	return s.respond(request), nil
}
func (s *stubBroker) count() int {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.calls
}

func catalogTestRequest(t *testing.T, raw string) *http.Request {
	t.Helper()
	request, err := http.NewRequest(http.MethodGet, raw, nil)
	if err != nil {
		t.Fatal(err)
	}
	return request
}
func readTestBody(t *testing.T, response *http.Response) string {
	t.Helper()
	defer response.Body.Close()
	body, err := io.ReadAll(response.Body)
	if err != nil {
		t.Fatal(err)
	}
	return string(body)
}

func TestHostLimiterBurstRefillAndCooldown(t *testing.T) {
	clock := newFakeClock()
	limiter := newHostLimiter(clock.now)
	for i := 0; i < int(catalogHostBurst); i++ {
		if limited := limiter.take("search.kuwo.cn", 0); limited != nil {
			t.Fatalf("request %d should fit burst, limit=%+v", i, limited)
		}
	}
	if limited := limiter.take("search.kuwo.cn", 0); limited == nil || limited.Upstream || limited.RetryAfter != 250*time.Millisecond {
		t.Fatalf("burst exhausted should wait for a local token, limit=%+v", limited)
	}
	clock.advance(250 * time.Millisecond)
	if limiter.take("search.kuwo.cn", 0) != nil {
		t.Fatal("token should refill after 250ms at 4/s")
	}
	limiter.block("search.kuwo.cn", 30*time.Second)
	if limited := limiter.take("search.kuwo.cn", 0); limited == nil || !limited.Upstream || limited.RetryAfter != 30*time.Second {
		t.Fatalf("upstream cooldown not enforced, limit=%+v", limited)
	}
	clock.advance(31 * time.Second)
	if limited := limiter.take("search.kuwo.cn", 0); limited != nil {
		t.Fatalf("cooldown should expire, limit=%+v", limited)
	}
}

func TestRetryAfterDelay(t *testing.T) {
	now := time.Date(2026, 9, 11, 12, 0, 0, 0, time.UTC)
	delayFor := func(status int, retryAfter string) (time.Duration, bool) {
		return retryAfterDelay(status, retryAfter, now)
	}
	if _, blocked := delayFor(200, ""); blocked {
		t.Fatal("200 must not cool down")
	}
	if delay, blocked := delayFor(503, ""); blocked {
		t.Fatalf("503 without Retry-After must not invent cooldown: %v", delay)
	}
	if delay, blocked := delayFor(429, ""); !blocked || delay != catalogDefaultCooldown {
		t.Fatalf("429 default cooldown %v", delay)
	}
	if delay, blocked := delayFor(429, "5"); !blocked || delay != 5*time.Second {
		t.Fatalf("seconds Retry-After %v", delay)
	}
	if delay, blocked := delayFor(503, now.Add(20*time.Second).Format(http.TimeFormat)); !blocked || delay <= 19*time.Second || delay > 21*time.Second {
		t.Fatalf("date Retry-After %v", delay)
	}
	if delay, blocked := delayFor(429, "99999"); !blocked || delay != catalogMaxCooldown {
		t.Fatalf("cooldown must cap %v", delay)
	}
	for _, seconds := range []string{"9223372037", "9223372036854775807", "18446744073709551616"} {
		if delay, blocked := delayFor(429, seconds); !blocked || delay != catalogMaxCooldown {
			t.Fatalf("overflowing Retry-After %s escaped cap: blocked=%v delay=%v", seconds, blocked, delay)
		}
	}
	if delay, blocked := delayFor(429, "600"); !blocked || delay != catalogMaxCooldown {
		t.Fatalf("exact cap boundary %v", delay)
	}
	if delay, blocked := delayFor(429, "garbage"); !blocked || delay != catalogDefaultCooldown {
		t.Fatalf("malformed header fallback %v", delay)
	}
}

func TestGuardedClientCacheExpiresAtOriginalTTL(t *testing.T) {
	clock := newFakeClock()
	stub := &stubBroker{respond: func(netguard.Request) netguard.Response { return mergeTestResponse() }}
	client := &guardedClient{broker: stub, limits: newHostLimiter(clock.now), cache: newResponseCache(clock.now)}
	for _, step := range []struct {
		advance time.Duration
		calls   int
	}{{0, 1}, {catalogCacheTTL - time.Second, 1}, {time.Second, 2}} {
		clock.advance(step.advance)
		request := catalogTestRequest(t, mergeTestURL)
		response, err := client.Do(request)
		checkMergeSuccess(t, mergeTestResult{response, err}, request)
		if count := stub.count(); count != step.calls {
			t.Fatalf("upstream calls = %d, want %d", count, step.calls)
		}
	}
}

func TestGuardedClientCachesOnlyValidJSONSuccesses(t *testing.T) {
	for _, test := range []struct {
		name, mime, body string
		status           int
		calls            int
	}{
		{"json", "application/json; charset=utf-8", `{"ok":true}`, 200, 1},
		{"html", "text/html", `{"ok":true}`, 200, 2},
		{"malformed", "application/json", `{"ok":`, 200, 2},
		{"bad UTF-8", "application/json", "\"" + string([]byte{0xff}) + "\"", 200, 2},
		{"empty", "application/json", "", 200, 2},
		{"failure", "application/json", `{"ok":false}`, 502, 2},
	} {
		t.Run(test.name, func(t *testing.T) {
			stub := &stubBroker{respond: func(netguard.Request) netguard.Response {
				return netguard.Response{StatusCode: test.status, Headers: map[string]string{"Content-Type": test.mime}, Body: []byte(test.body)}
			}}
			client := guardedMergeClient(stub.Do)
			for range 2 {
				response, err := client.Do(catalogTestRequest(t, mergeTestURL))
				if err != nil || response.StatusCode != test.status {
					t.Fatalf("status %d should pass through, response=%v err=%v", test.status, response, err)
				}
				if got := readTestBody(t, response); got != test.body {
					t.Fatalf("body %q, want %q", got, test.body)
				}
			}
			if count := stub.count(); count != test.calls {
				t.Fatalf("upstream calls = %d, want %d", count, test.calls)
			}
		})
	}
}

func TestGuardedClientCacheEvictsLeastRecentlyUsed(t *testing.T) {
	for _, test := range []struct {
		name     string
		body     []byte
		capacity int
	}{
		{"entries", []byte(`{}`), catalogCacheMaxEntries},
		{"bytes", []byte(`"` + strings.Repeat("x", netguard.MaxResponseBytes-2) + `"`), catalogCacheMaxBytes / netguard.MaxResponseBytes},
	} {
		t.Run(test.name, func(t *testing.T) {
			clock := newFakeClock()
			stub := &stubBroker{respond: func(netguard.Request) netguard.Response {
				return netguard.Response{StatusCode: http.StatusOK, Headers: map[string]string{"Content-Type": "application/json"}, Body: test.body}
			}}
			client := &guardedClient{broker: stub, limits: newHostLimiter(clock.now), cache: newResponseCache(clock.now)}
			requestPage := func(page int) {
				// 模拟连续浏览，补一个令牌，所有条目仍处于同一 TTL 窗口。
				clock.advance(250 * time.Millisecond)
				response, err := client.Do(catalogTestRequest(t, fmt.Sprintf("%s&pn=%d", mergeTestURL, page)))
				if err != nil || response.StatusCode != http.StatusOK {
					t.Fatalf("page %d: response=%v err=%v", page, response, err)
				}
				response.Body.Close()
			}
			for page := range test.capacity {
				requestPage(page)
			}
			requestPage(0)
			requestPage(test.capacity)
			requestPage(0)
			requestPage(test.capacity - 1)
			if calls := stub.count(); calls != test.capacity+1 {
				t.Fatalf("hot entries should survive eviction, got %d total calls", calls)
			}
			requestPage(1)
			if calls := stub.count(); calls != test.capacity+2 {
				t.Fatalf("least-recently-used entry should have been evicted, got %d total calls", calls)
			}
		})
	}
}

func TestGuardedClientCacheKeysSeparateURLAndHeaderVariants(t *testing.T) {
	stub := &stubBroker{respond: func(netguard.Request) netguard.Response { return mergeTestResponse() }}
	client := guardedMergeClient(stub.Do)
	base := catalogTestRequest(t, mergeTestURL+"&pn=1")
	base.Header.Set("Accept", "application/json")
	base.Header.Set("Referer", "https://www.kuwo.cn/")
	base.Header.Set("User-Agent", netguard.DefaultUserAgent)
	variants := []*http.Request{base}
	page2 := base.Clone(t.Context())
	page2.URL.RawQuery = "all=shared&pn=2"
	variants = append(variants, page2)
	for name, value := range map[string]string{
		"Accept": "text/json", "Referer": "https://www.kuwo.cn/bang/", "User-Agent": "test-browser",
	} {
		variant := base.Clone(t.Context())
		variant.Header.Set(name, value)
		variants = append(variants, variant)
	}
	for range 2 {
		for _, request := range variants {
			response, err := client.Do(request)
			checkMergeSuccess(t, mergeTestResult{response, err}, request)
		}
	}
	if count := stub.count(); count != len(variants) {
		t.Fatalf("distinct variants = %d, upstream calls = %d", len(variants), count)
	}
}

func TestGuardedClientCachesRepeatedRequests(t *testing.T) {
	clock := newFakeClock()
	stub := &stubBroker{respond: func(netguard.Request) netguard.Response {
		return netguard.Response{StatusCode: 200, StatusMessage: "OK", Headers: map[string]string{"Content-Type": "application/json"}, Body: []byte(`{"result":"ok"}`)}
	}}
	client := &guardedClient{broker: stub, limits: newHostLimiter(clock.now), cache: newResponseCache(clock.now)}
	first, err := client.Do(catalogTestRequest(t, "https://search.kuwo.cn/r.s?all=x"))
	if err != nil {
		t.Fatal(err)
	}
	if body := readTestBody(t, first); body != `{"result":"ok"}` {
		t.Fatalf("body %q", body)
	}
	second, err := client.Do(catalogTestRequest(t, "https://search.kuwo.cn/r.s?all=x"))
	if err != nil {
		t.Fatal(err)
	}
	if body := readTestBody(t, second); body != `{"result":"ok"}` || stub.count() != 1 {
		t.Fatalf("second request served from cache? calls=%d body=%q", stub.count(), body)
	}
	if _, err := client.Do(catalogTestRequest(t, "https://search.kuwo.cn/r.s?all=y")); err != nil {
		t.Fatal(err)
	}
	if stub.count() != 2 {
		t.Fatalf("different query must hit upstream, calls=%d", stub.count())
	}
}

func TestGuardedClientHonorsRetryAfterCooldown(t *testing.T) {
	clock := newFakeClock()
	stub := &stubBroker{respond: func(netguard.Request) netguard.Response {
		return netguard.Response{StatusCode: http.StatusTooManyRequests, Headers: map[string]string{"Retry-After": "30"}, Body: []byte("{}")}
	}}
	client := &guardedClient{broker: stub, limits: newHostLimiter(clock.now), cache: newResponseCache(clock.now)}
	first, err := client.Do(catalogTestRequest(t, "https://search.kuwo.cn/r.s?all=x"))
	if err != nil || first.StatusCode != http.StatusTooManyRequests {
		t.Fatalf("first 429 should reach caller: %v %+v", err, first)
	}
	first.Body.Close()
	clock.advance(7 * time.Second)
	_, err = client.Do(catalogTestRequest(t, "https://search.kuwo.cn/r.s?all=x"))
	var limited *RateLimitError
	if !errors.Is(err, ErrUnavailable) || !errors.As(err, &limited) ||
		!limited.Upstream || limited.RetryAfter != 23*time.Second {
		t.Fatalf("cooldown error %v", err)
	}
	if stub.count() != 1 {
		t.Fatalf("cooldown must not reach upstream, calls=%d", stub.count())
	}
	clock.advance(24 * time.Second)
	if _, err := client.Do(catalogTestRequest(t, "https://search.kuwo.cn/r.s?all=x")); err != nil {
		t.Fatal(err)
	}
	if stub.count() != 2 {
		t.Fatalf("cooldown should expire, calls=%d", stub.count())
	}
}

func TestGuardedClientLocalBurstLimitStopsUpstreamStorm(t *testing.T) {
	clock := newFakeClock()
	stub := &stubBroker{respond: func(netguard.Request) netguard.Response {
		return netguard.Response{StatusCode: 200, Headers: map[string]string{"Content-Type": "application/json"}, Body: []byte(`{}`)}
	}}
	client := &guardedClient{broker: stub, limits: newHostLimiter(clock.now), cache: newResponseCache(clock.now)}
	for i := 0; i < int(catalogHostBurst); i++ {
		if _, err := client.Do(catalogTestRequest(t, "https://search.kuwo.cn/r.s?all="+string(rune('a'+i)))); err != nil {
			t.Fatalf("request %d inside burst failed: %v", i, err)
		}
	}
	_, err := client.Do(catalogTestRequest(t, "https://search.kuwo.cn/r.s?all=z"))
	if !errors.Is(err, ErrUnavailable) {
		t.Fatalf("burst limit must fail safely, got %v", err)
	}
	if stub.count() != int(catalogHostBurst) {
		t.Fatalf("rate limited request reached upstream, calls=%d", stub.count())
	}
}

const rateLimitedAlbumURL = "https://wapi.kuwo.cn/api/www/album/albumInfo?albumId=1"

func tokenStarvedAlbumClient(t *testing.T, now func() time.Time) (*guardedClient, *stubBroker) {
	t.Helper()
	broker := &stubBroker{respond: func(netguard.Request) netguard.Response { return mergeTestResponse() }}
	client := &guardedClient{broker: broker, limits: newHostLimiter(now), cache: newResponseCache(now)}
	for range int(catalogHostBurst) {
		if limited := client.limits.take("wapi.kuwo.cn", 0); limited != nil {
			t.Fatalf("could not exhaust initial bucket: %+v", limited)
		}
	}
	return client, broker
}

func TestGuardedClientAlbumShortWaitOnlyAppliesToAlbumEndpoint(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		client, broker := tokenStarvedAlbumClient(t, time.Now)
		start := time.Now()
		tags := catalogTestRequest(t, "https://wapi.kuwo.cn/openapi/v1/album/bang/tagList")
		_, err := client.Do(tags)
		var limited *RateLimitError
		if !errors.As(err, &limited) || limited.Upstream || limited.RetryAfter != 250*time.Millisecond ||
			time.Since(start) != 0 || broker.count() != 0 {
			t.Fatalf("other endpoint must return the local limit immediately: %+v", limited)
		}

		album := catalogTestRequest(t, rateLimitedAlbumURL)
		response, err := client.Do(album)
		checkMergeSuccess(t, mergeTestResult{response, err}, album)
		if elapsed := time.Since(start); elapsed != 250*time.Millisecond || broker.count() != 1 {
			t.Fatalf("album wait=%v, upstream calls=%d", elapsed, broker.count())
		}
	})
}

func TestGuardedClientAlbumShortWaitStopsAfterOneAdmissionAttempt(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		// 模拟等待结束时令牌仍未能拿到。
		clock := newFakeClock()
		client, broker := tokenStarvedAlbumClient(t, clock.now)
		start := time.Now()
		_, err := client.Do(catalogTestRequest(t, rateLimitedAlbumURL))
		var limited *RateLimitError
		if !errors.As(err, &limited) || limited.Upstream || limited.RetryAfter != 250*time.Millisecond ||
			time.Since(start) != 250*time.Millisecond || broker.count() != 0 {
			t.Fatalf("expected one bounded admission wait, got %+v and %d upstream calls", limited, broker.count())
		}
	})
}

func TestGuardedClientAlbumShortWaitCanBeCancelled(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		client, broker := tokenStarvedAlbumClient(t, time.Now)
		ctx, cancel := context.WithCancel(t.Context())
		defer cancel()
		start := time.Now()
		request := catalogTestRequest(t, rateLimitedAlbumURL).WithContext(ctx)
		pending := beginGuardedRequest(client, request)
		synctest.Wait()
		cancel()
		synctest.Wait()
		checkMergeCanceled(t, pending)
		if time.Since(start) != 0 || broker.count() != 0 {
			t.Fatal("cancelled wait consumed time or reached upstream")
		}
	})
}

func TestGuardedClientAlbumDoesNotWaitThroughUpstreamCooldown(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		client, broker := tokenStarvedAlbumClient(t, time.Now)
		client.limits.block("wapi.kuwo.cn", 100*time.Millisecond)
		start := time.Now()
		_, err := client.Do(catalogTestRequest(t, rateLimitedAlbumURL))
		var limited *RateLimitError
		if !errors.As(err, &limited) || !limited.Upstream || limited.RetryAfter != 100*time.Millisecond ||
			time.Since(start) != 0 || broker.count() != 0 {
			t.Fatalf("upstream cooldown must reject the album immediately: %+v", limited)
		}
	})
}

func TestGuardedClientRejectsBeforeBroker(t *testing.T) {
	stub := &stubBroker{respond: func(netguard.Request) netguard.Response {
		t.Error("rejected request reached broker")
		return netguard.Response{}
	}}
	client := &guardedClient{broker: stub, limits: newHostLimiter(nil), cache: newResponseCache(nil)}
	requests := []*http.Request{
		catalogTestRequest(t, "http://search.kuwo.cn/r.s"),
		catalogTestRequest(t, "http://"+kgSpecialHost+"/other"),
		catalogTestRequest(t, "http://"+kgSpecialHost+":80"+kgSpecialPath),
		catalogTestRequest(t, "https://evil.example/r.s"),
	}
	private := catalogTestRequest(t, "http://"+kgSpecialHost+kgSpecialPath)
	private.Header.Set("Cookie", "session=private")
	requests = append(requests, private)
	post, _ := http.NewRequest(http.MethodPost, "https://search.kuwo.cn/r.s", nil)
	requests = append(requests, post)
	for _, request := range requests {
		if response, err := client.Do(request); !errors.Is(err, ErrUnavailable) || response != nil {
			t.Fatalf("request %s must be rejected, got %v", request.URL, err)
		}
	}
	if stub.count() != 0 {
		t.Fatalf("broker should not be called, calls=%d", stub.count())
	}
}

func TestCatalogRequestPreservesRateLimitAndFlattensOthers(t *testing.T) {
	limited := kwTestDoer(func(*http.Request) (*http.Response, error) {
		return nil, &RateLimitError{RetryAfter: 250 * time.Millisecond}
	})
	_, err := catalogRequest(t.Context(), limited, http.MethodGet, "https://search.kuwo.cn/r.s", nil, nil)
	var coded interface{ CatalogIssueCode() string }
	if !errors.Is(err, ErrUnavailable) || !errors.As(err, &coded) || coded.CatalogIssueCode() != "rate_limited" {
		t.Fatalf("rate limit code lost: %v", err)
	}
	generic := kwTestDoer(func(*http.Request) (*http.Response, error) { return nil, errors.New("boom") })
	if _, err := catalogRequest(t.Context(), generic, http.MethodGet, "https://search.kuwo.cn/r.s", nil, nil); err != ErrUnavailable {
		t.Fatalf("generic transport error must flatten to ErrUnavailable, got %v", err)
	}
}

func TestCatalogRequestClassifiesUpstreamRateLimits(t *testing.T) {
	for _, tc := range []struct {
		name       string
		status     int
		retryAfter string
		wait       time.Duration
		limited    bool
	}{
		{"429 fallback", 429, "", 60 * time.Second, true},
		{"429 explicit", 429, "4", 4 * time.Second, true},
		{"503 Retry-After", 503, "11", 11 * time.Second, true},
		{"503 immediate", 503, "0", 0, true},
		{"503 generic", 503, "", 0, false},
		{"503 invalid Retry-After", 503, "bad", 0, false},
		{"403 generic", 403, "4", 0, false},
	} {
		t.Run(tc.name, func(t *testing.T) {
			transport := kwTestDoer(func(*http.Request) (*http.Response, error) {
				headers := make(http.Header)
				if tc.retryAfter != "" {
					headers.Set("Retry-After", tc.retryAfter)
				}
				return &http.Response{StatusCode: tc.status, Header: headers, Body: http.NoBody}, nil
			})
			_, err := catalogRequest(t.Context(), transport, http.MethodGet, "https://search.kuwo.cn/r.s", nil, nil)
			if !tc.limited {
				if err != ErrUnavailable {
					t.Fatalf("got %v, want ErrUnavailable", err)
				}
				return
			}
			var limited *RateLimitError
			if !errors.As(err, &limited) || !limited.Upstream || limited.RetryAfter != tc.wait {
				t.Fatalf("got %+v, want upstream rate limit for %v", limited, tc.wait)
			}
		})
	}
}

func TestSearchAdaptersPreserveRateLimitCode(t *testing.T) {
	limit := func(*http.Request) (*http.Response, error) {
		return nil, &RateLimitError{RetryAfter: 250 * time.Millisecond}
	}
	if _, err := NewKW(kwTestDoer(limit)).Search(t.Context(), "测试", "track", 1); catalogIssueCode(err) != "rate_limited" {
		t.Fatalf("KW lost rate_limited: %v", err)
	}
	if _, err := NewKG(kgTestDoer(limit)).Search(t.Context(), "测试", "track", 1); catalogIssueCode(err) != "rate_limited" {
		t.Fatalf("KG lost rate_limited: %v", err)
	}
	if _, err := NewTX(txTestDoer(limit)).Search(t.Context(), "测试", "track", 1); catalogIssueCode(err) != "rate_limited" {
		t.Fatalf("TX lost rate_limited: %v", err)
	}
}

func TestCollectionContinuationWaitsOnlyForLocalToken(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		client, broker := tokenStarvedAlbumClient(t, time.Now)
		start := time.Now()
		r := catalogTestRequest(t, "https://wapi.kuwo.cn/api/pc/bang/list")
		r = r.WithContext(context.WithValue(r.Context(), continuationKey{}, true))
		resp, err := client.Do(r)
		checkMergeSuccess(t, mergeTestResult{resp, err}, r)
		if time.Since(start) != 2*catalogTokenWait || broker.count() != 1 {
			t.Fatalf("wait=%v upstream calls=%d", time.Since(start), broker.count())
		}
	})
}

func TestMusicBurstLeavesOneSlotForChapters(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		broker := &stubBroker{respond: func(netguard.Request) netguard.Response { return mergeTestResponse() }}
		client := &guardedClient{broker: broker, limits: newHostLimiter(time.Now), cache: newResponseCache(time.Now)}
		const charts = "https://wapi.kuwo.cn/api/pc/bang/list?pn="
		for page := 1; page < int(catalogHostBurst); page++ {
			r := catalogTestRequest(t, fmt.Sprintf("%s%d", charts, page))
			res, err := client.Do(r)
			checkMergeSuccess(t, mergeTestResult{res, err}, r)
		}
		start := time.Now()
		music := catalogTestRequest(t, charts+"12")
		pending := beginGuardedRequest(client, music)
		synctest.Wait()
		album := catalogTestRequest(t, rateLimitedAlbumURL)
		res, err := client.Do(album)
		checkMergeSuccess(t, mergeTestResult{res, err}, album)
		if time.Since(start) != 0 || broker.count() != int(catalogHostBurst) {
			t.Fatal("music consumed the last chapter slot")
		}
		checkMergeSuccess(t, <-pending, music)
		if time.Since(start) != 2*catalogTokenWait || broker.count() != int(catalogHostBurst)+1 {
			t.Fatal("music did not wait for refill within the original host budget")
		}
	})
}

func TestChartDirectoryCooldownStopsUncachedChapterButKeepsCachedChapter(t *testing.T) {
	clock := newFakeClock()
	broker := &stubBroker{respond: func(req netguard.Request) netguard.Response {
		if strings.Contains(req.URL, "/bang/") {
			return netguard.Response{StatusCode: 429}
		}
		return mergeTestResponse()
	}}
	client := &guardedClient{broker: broker, limits: newHostLimiter(clock.now), cache: newResponseCache(clock.now)}
	album := catalogTestRequest(t, rateLimitedAlbumURL)
	res, err := client.Do(album)
	checkMergeSuccess(t, mergeTestResult{res, err}, album)
	res, err = client.Do(catalogTestRequest(t, "https://wapi.kuwo.cn/api/pc/bang/list"))
	if err != nil || res.StatusCode != 429 {
		t.Fatalf("chart limit missing: %v", err)
	}
	res.Body.Close()
	clock.advance(10 * time.Second)
	res, err = client.Do(album)
	checkMergeSuccess(t, mergeTestResult{res, err}, album)
	_, err = client.Do(catalogTestRequest(t, rateLimitedAlbumURL+"&pn=2"))
	var limit *RateLimitError
	if !errors.As(err, &limit) || !limit.Upstream || limit.RetryAfter != 50*time.Second || broker.count() != 2 {
		t.Fatalf("unexpected chapter request in cooldown: %v, calls=%d", err, broker.count())
	}
}

func TestKWChartTrackCooldownDoesNotBlockChapters(t *testing.T) {
	for _, response := range []netguard.Response{
		{StatusCode: http.StatusTooManyRequests},
		{StatusCode: http.StatusOK, Body: []byte(kwChartEncode([]byte(`{"code":429}`)))},
	} {
		clock := newFakeClock()
		broker := &stubBroker{respond: func(req netguard.Request) netguard.Response {
			if strings.HasPrefix(req.URL, "https://wbd.kuwo.cn/") {
				return response
			}
			return mergeTestResponse()
		}}
		client := &guardedClient{broker: broker, limits: newHostLimiter(clock.now), cache: newResponseCache(clock.now)}
		kw := NewKW(client)
		for _, id := range []string{"kw:chart_93", "kw:chart_16"} {
			_, err := kw.Chart(t.Context(), id, 0)
			var limit *RateLimitError
			if !errors.As(err, &limit) || !limit.Upstream || limit.RetryAfter != catalogDefaultCooldown {
				t.Fatalf("lost WBD cooldown: %v", err)
			}
		}
		album := catalogTestRequest(t, rateLimitedAlbumURL)
		res, err := client.Do(album)
		checkMergeSuccess(t, mergeTestResult{res, err}, album)
		if broker.count() != 2 {
			t.Fatalf("expected one chart request and one chapter request, got %d", broker.count())
		}
	}
}
