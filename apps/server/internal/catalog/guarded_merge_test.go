package catalog

import (
	"context"
	"errors"
	"io"
	"net/http"
	"strings"
	"sync/atomic"
	"testing"
	"testing/synctest"

	"melora/internal/netguard"
)

const (
	mergeTestURL  = "https://search.kuwo.cn/r.s?all=shared"
	mergeTestBody = `{"result":"ok"}`
)

type mergeTestBroker func(context.Context, netguard.Request) (netguard.Response, error)

func (broker mergeTestBroker) Do(ctx context.Context, request netguard.Request) (netguard.Response, error) {
	return broker(ctx, request)
}

func guardedMergeClient(broker mergeTestBroker) *guardedClient {
	clock := newFakeClock()
	return &guardedClient{broker: broker, limits: newHostLimiter(clock.now), cache: newResponseCache(clock.now)}
}

func mergeTestResponse() netguard.Response {
	return netguard.Response{
		StatusCode: http.StatusOK, StatusMessage: "OK",
		Headers: map[string]string{"Content-Type": "application/json", "X-Test-Merge": "original"},
		Body:    []byte(mergeTestBody),
	}
}

type mergeTestResult struct {
	response *http.Response
	err      error
}

func beginGuardedRequest(client *guardedClient, request *http.Request) <-chan mergeTestResult {
	done := make(chan mergeTestResult, 1)
	go func() {
		response, err := client.Do(request)
		done <- mergeTestResult{response, err}
	}()
	return done
}

func checkMergeSuccess(t *testing.T, finished mergeTestResult, request *http.Request) {
	t.Helper()
	response := finished.response
	if finished.err != nil || response == nil {
		t.Fatalf("expected successful catalog response, err=%v", finished.err)
	}
	if response.Request != request {
		t.Fatal("shared response does not belong to this caller's request")
	}
	if response.StatusCode != http.StatusOK || response.Header.Get("X-Test-Merge") != "original" {
		t.Fatalf("status %d, headers %v", response.StatusCode, response.Header)
	}
	if body := readTestBody(t, response); body != mergeTestBody {
		t.Fatalf("body %q, want %q", body, mergeTestBody)
	}
}

func checkMergeCanceled(t *testing.T, done <-chan mergeTestResult) {
	t.Helper()
	select {
	case result := <-done:
		if result.response != nil || !errors.Is(result.err, context.Canceled) {
			t.Errorf("canceled caller got response=%v, err=%v", result.response != nil, result.err)
		}
	default:
		t.Error("canceled caller is still waiting for the upstream")
	}
}

func TestGuardedClientMergesConcurrentPublicRequests(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		var calls atomic.Int32
		release := make(chan struct{})
		client := guardedMergeClient(func(context.Context, netguard.Request) (netguard.Response, error) {
			calls.Add(1)
			<-release
			return mergeTestResponse(), nil
		})
		// 多于单个主机的突发配额，确认合并发生在令牌桶之前。
		const requestCount = 16
		requests := make([]*http.Request, requestCount)
		results := make([]<-chan mergeTestResult, requestCount)
		for i := range requests {
			requests[i] = catalogTestRequest(t, mergeTestURL)
			results[i] = beginGuardedRequest(client, requests[i])
		}
		synctest.Wait()
		inProgressCalls := calls.Load()
		close(release)
		if inProgressCalls != 1 {
			t.Fatalf("%d same requests used %d upstream calls, want one", requestCount, inProgressCalls)
		}
		for i, done := range results {
			finished := <-done
			checkMergeSuccess(t, finished, requests[i])
			if i == 0 {
				finished.response.Header["X-Test-Merge"][0] = "mutated"
			}
		}
		cachedRequest := catalogTestRequest(t, mergeTestURL)
		response, err := client.Do(cachedRequest)
		checkMergeSuccess(t, mergeTestResult{response, err}, cachedRequest)
		if count := calls.Load(); count != 1 {
			t.Fatalf("upstream called %d times including cache hit", count)
		}
	})
}

func TestGuardedClientCancelDoesNotAffectOtherWaiters(t *testing.T) {
	for _, scenario := range []struct {
		name  string
		index int
	}{{"leader", 0}, {"follower", 1}} {
		t.Run(scenario.name, func(t *testing.T) {
			synctest.Test(t, func(t *testing.T) {
				var calls, canceled atomic.Int32
				release := make(chan struct{})
				client := guardedMergeClient(func(ctx context.Context, _ netguard.Request) (netguard.Response, error) {
					calls.Add(1)
					select {
					case <-ctx.Done():
						canceled.Add(1)
						return netguard.Response{}, ctx.Err()
					case <-release:
						return mergeTestResponse(), nil
					}
				})
				requests := make([]*http.Request, 2)
				waiters := make([]<-chan mergeTestResult, 2)
				cancels := make([]context.CancelFunc, 2)
				for i := range requests {
					ctx, cancel := context.WithCancel(t.Context())
					cancels[i] = cancel
					defer cancel()
					requests[i] = catalogTestRequest(t, mergeTestURL).WithContext(ctx)
					waiters[i] = beginGuardedRequest(client, requests[i])
					synctest.Wait()
				}
				cancels[scenario.index]()
				synctest.Wait()
				checkMergeCanceled(t, waiters[scenario.index])
				if started, stopped := calls.Load(), canceled.Load(); started != 1 || stopped != 0 {
					t.Errorf("remaining waiter should keep the only upstream call alive, started=%d stopped=%d", started, stopped)
				}
				close(release)
				remaining := 1 - scenario.index
				checkMergeSuccess(t, <-waiters[remaining], requests[remaining])
			})
		})
	}
}

func TestGuardedClientCancelsUpstreamWhenAllWaitersLeave(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		var calls, canceled atomic.Int32
		release := make(chan struct{})
		client := guardedMergeClient(func(ctx context.Context, _ netguard.Request) (netguard.Response, error) {
			calls.Add(1)
			select {
			case <-ctx.Done():
				canceled.Add(1)
				return netguard.Response{}, ctx.Err()
			case <-release:
				return mergeTestResponse(), nil
			}
		})
		ctx1, cancel1 := context.WithCancel(t.Context())
		ctx2, cancel2 := context.WithCancel(t.Context())
		defer cancel1()
		defer cancel2()
		first := beginGuardedRequest(client, catalogTestRequest(t, mergeTestURL).WithContext(ctx1))
		second := beginGuardedRequest(client, catalogTestRequest(t, mergeTestURL).WithContext(ctx2))
		synctest.Wait()
		cancel1()
		cancel2()
		synctest.Wait()
		checkMergeCanceled(t, first)
		checkMergeCanceled(t, second)
		started, stopped := calls.Load(), canceled.Load()
		close(release)
		if started != 1 || stopped != 1 {
			t.Fatalf("final cancellation should stop the shared upstream, started=%d stopped=%d", started, stopped)
		}
		retry := catalogTestRequest(t, mergeTestURL)
		response, err := client.Do(retry)
		checkMergeSuccess(t, mergeTestResult{response, err}, retry)
		if count := calls.Load(); count != 2 {
			t.Fatalf("retry should start another upstream call, got %d total", count)
		}
	})
}

func TestGuardedClientAbandonedFlightCannotReplaceNewResult(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		var calls atomic.Int32
		releaseOld, releaseNew := make(chan struct{}), make(chan struct{})
		client := guardedMergeClient(func(ctx context.Context, _ netguard.Request) (netguard.Response, error) {
			if calls.Add(1) == 1 {
				<-ctx.Done()
				<-releaseOld
				stale := mergeTestResponse()
				stale.Body = []byte(`{"result":"abandoned"}`)
				return stale, nil
			}
			<-releaseNew
			return mergeTestResponse(), nil
		})
		oldContext, cancel := context.WithCancel(t.Context())
		defer cancel()
		old := beginGuardedRequest(client, catalogTestRequest(t, mergeTestURL).WithContext(oldContext))
		synctest.Wait()
		cancel()
		synctest.Wait()
		checkMergeCanceled(t, old)
		firstRequest := catalogTestRequest(t, mergeTestURL)
		first := beginGuardedRequest(client, firstRequest)
		synctest.Wait()
		close(releaseOld)
		synctest.Wait()
		secondRequest := catalogTestRequest(t, mergeTestURL)
		second := beginGuardedRequest(client, secondRequest)
		synctest.Wait()
		close(releaseNew)
		checkMergeSuccess(t, <-first, firstRequest)
		checkMergeSuccess(t, <-second, secondRequest)
		cachedRequest := catalogTestRequest(t, mergeTestURL)
		response, err := client.Do(cachedRequest)
		checkMergeSuccess(t, mergeTestResult{response, err}, cachedRequest)
		if count := calls.Load(); count != 2 {
			t.Fatalf("the old flight must not replace or detach the new flight, got %d calls", count)
		}
	})
}

func TestGuardedClientOnlySharesAnonymousBodylessRequests(t *testing.T) {
	for _, test := range []struct {
		name   string
		mutate func(*http.Request)
	}{
		{"cookie", func(r *http.Request) { r.Header.Set("Cookie", "session=fixture") }},
		{"authorization", func(r *http.Request) { r.Header.Set("Authorization", "Bearer fixture") }},
		{"unkeyed header", func(r *http.Request) { r.Header.Set("Accept-Language", "zh-CN") }},
		{"duplicate header", func(r *http.Request) {
			r.Header.Set("Referer", "https://www.kuwo.cn/")
			r.Header["referer"] = []string{"https://www.kuwo.cn/bang/"}
		}},
		{"body", func(r *http.Request) { r.Body = io.NopCloser(strings.NewReader("fixture")) }},
	} {
		t.Run(test.name, func(t *testing.T) {
			synctest.Test(t, func(t *testing.T) {
				const privateBody = `{"result":"unshared"}`
				var calls atomic.Int32
				release := make(chan struct{})
				client := guardedMergeClient(func(context.Context, netguard.Request) (netguard.Response, error) {
					result := mergeTestResponse()
					if calls.Add(1) != 1 {
						<-release
						result.Body = []byte(privateBody)
					}
					return result, nil
				})
				public := catalogTestRequest(t, mergeTestURL)
				response, err := client.Do(public)
				checkMergeSuccess(t, mergeTestResult{response, err}, public)
				privateRequest := func() *http.Request {
					request := catalogTestRequest(t, mergeTestURL)
					test.mutate(request)
					return request
				}
				first := beginGuardedRequest(client, privateRequest())
				second := beginGuardedRequest(client, privateRequest())
				synctest.Wait()
				started := calls.Load()
				close(release)
				if started != 3 {
					t.Fatalf("one public and two private requests should make three upstream calls, got %d", started)
				}
				retry, retryErr := client.Do(privateRequest())
				for _, result := range []mergeTestResult{<-first, <-second, {retry, retryErr}} {
					if result.err != nil || result.response == nil {
						t.Fatalf("unshared request failed: %v", result.err)
					}
					if body := readTestBody(t, result.response); body != privateBody {
						t.Fatalf("unshared request returned body %q, want %q", body, privateBody)
					}
				}
				response, err = client.Do(public)
				checkMergeSuccess(t, mergeTestResult{response, err}, public)
				if count := calls.Load(); count != 4 {
					t.Fatalf("only the public response should be cached, got %d total calls", count)
				}
			})
		})
	}
}

func TestGuardedClientSharedUpstreamFailuresDoNotCache(t *testing.T) {
	for _, status := range []int{0, http.StatusBadGateway} {
		name := "transport"
		if status != 0 {
			name = "bad gateway"
		}
		t.Run(name, func(t *testing.T) {
			synctest.Test(t, func(t *testing.T) {
				var calls atomic.Int32
				release := make(chan struct{})
				failure := errors.New("upstream unavailable")
				client := guardedMergeClient(func(context.Context, netguard.Request) (netguard.Response, error) {
					if calls.Add(1) == 1 {
						<-release
						if status == 0 {
							return netguard.Response{}, failure
						}
						bad := mergeTestResponse()
						bad.StatusCode, bad.StatusMessage = status, http.StatusText(status)
						return bad, nil
					}
					return mergeTestResponse(), nil
				})
				first := beginGuardedRequest(client, catalogTestRequest(t, mergeTestURL))
				second := beginGuardedRequest(client, catalogTestRequest(t, mergeTestURL))
				synctest.Wait()
				close(release)
				for _, done := range []<-chan mergeTestResult{first, second} {
					result := <-done
					if status == 0 {
						if result.response != nil || !errors.Is(result.err, failure) {
							t.Fatalf("expected shared upstream error, got response=%v err=%v", result.response != nil, result.err)
						}
					} else {
						if result.err != nil || result.response == nil || result.response.StatusCode != status {
							t.Fatalf("expected shared HTTP %d, got %+v", status, result)
						}
						result.response.Body.Close()
					}
				}
				retry := catalogTestRequest(t, mergeTestURL)
				response, err := client.Do(retry)
				checkMergeSuccess(t, mergeTestResult{response, err}, retry)
				if count := calls.Load(); count != 2 {
					t.Fatalf("expected one failed call and one retry, got %d total calls", count)
				}
			})
		})
	}
}
