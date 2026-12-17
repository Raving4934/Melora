package catalog

import (
	"context"
	"errors"
	"fmt"
	"net/http"
	"slices"
	"sync/atomic"
	"testing"
	"testing/synctest"
	"time"

	"melora/internal/netguard"
)

func txCheckGuestSearch(t *testing.T, r *http.Request) {
	t.Helper()
	if r.Method != http.MethodGet || r.URL.Scheme != "https" || r.URL.Host != "c.y.qq.com" || r.URL.Path != "/soso/fcgi-bin/client_search_cp" {
		t.Fatalf("unexpected QQ guest search request %s %q", r.Method, r.URL.Path)
	}
	if r.URL.Query().Get("format") != "json" || r.URL.Query().Get("n") != "24" ||
		r.Header.Get("Referer") != "https://y.qq.com/" || r.Header.Get("Cookie") != "" || r.Header.Get("Authorization") != "" {
		t.Fatal("invalid public search contract")
	}
	if deadline, ok := r.Context().Deadline(); !ok || time.Until(deadline) > 9*time.Second {
		t.Fatal("unbounded public search")
	}
}

func txGuestSong(mid string, id int64) map[string]any {
	return map[string]any{
		"songid": id, "songmid": mid, "songname": "<em>公开</em>搜索",
		"albumid": 8220, "albummid": txTestAlbumMID, "albumname": "测试专辑",
		"singer":   []txSinger{{Name: "测试歌手", MID: txTestSingerMID}},
		"interval": 180, "pubtime": 1609459200, "strMediaMid": txTestMediaMID,
		"size128": 1400, "sizeflac": "2400",
		"songurl": "https://invalid.example/audio.mp3", // 公开目录附带地址不进入响应或 LX 参数。
	}
}

func txGuestSearchResponse(page, total int, rows ...any) *http.Response {
	if rows == nil {
		rows = []any{}
	}
	return txTestResponse(map[string]any{"code": 0, "data": map[string]any{"song": map[string]any{
		"curpage": page, "totalnum": total, "list": rows,
	}}})
}

func TestTXGuestSearchPageBoundariesAndMetadata(t *testing.T) {
	ctx := t.Context()
	calls := 0
	q := NewTX(txTestDoer(func(r *http.Request) (*http.Response, error) {
		txCheckGuestSearch(t, r)
		calls++
		if r.URL.Query().Get("w") != "歌 & 名" {
			t.Fatal("search did not preserve encoded query")
		}
		switch r.URL.Query().Get("p") {
		case "1":
			rows := []any{false, txGuestSong("bad", 1), txGuestSong(txTestMID, 2), txGuestSong(txTestMID, 2)}
			for i := 3; i <= 25; i++ {
				rows = append(rows, txGuestSong(fmt.Sprintf("%014d", i), int64(i)))
			}
			return txGuestSearchResponse(1, 25, rows...), nil
		case "2":
			return txGuestSearchResponse(2, 25, txGuestSong("00000000000026", 26)), nil
		case "3":
			return txGuestSearchResponse(3, 25), nil
		default:
			t.Fatal("unexpected pagination")
			return nil, nil
		}
	}))
	r := NewRegistry(map[string]Adapter{"tx": q})
	for _, test := range []struct {
		page, size int
		more       bool
	}{{1, 24, true}, {2, 1, false}, {3, 0, false}} {
		result, err := r.SearchFor(ctx, "tx", " 歌 & 名 ", "track", test.page)
		if err != nil || result.PageSize != txPageSize || result.Page != test.page || result.Total != 25 || result.HasMore != test.more || len(result.Tracks) != test.size {
			t.Fatalf("page %d: %+v %v", test.page, result, err)
		}
		if test.page == 1 {
			got := result.Tracks[0]
			if got.ID != "tx:"+txTestMID || got.ProviderID != "tx" || got.Title != "公开搜索" || got.Album != "测试专辑" || got.Artist != "测试歌手" || got.Year != 2021 || got.CoverURL != txCover(txTestAlbumMID, false) ||
				!slices.Equal(got.CatalogQualities, []string{"128k", "flac"}) || got.CanDownload {
				t.Fatalf("lost music metadata: %+v", got)
			}
			info, err := r.MusicInfo(ctx, got.ID)
			if err != nil || info["strMediaMid"] != txTestMediaMID || fmt.Sprint(info["songId"]) != "2" || info["typeUrl"] == nil {
				t.Fatalf("lost verified TX ID: %v %v", info, err)
			}
		}
	}
	if calls != 3 {
		t.Fatalf("expected one request per page, got %d", calls)
	}
}

func TestTXGuestSearchRefreshesAfterUpstreamRejection(t *testing.T) {
	var calls atomic.Int32
	q := NewTX(txTestDoer(func(r *http.Request) (*http.Response, error) {
		txCheckGuestSearch(t, r)
		if calls.Add(1) == 1 {
			return txTestResponse(map[string]any{"code": 1, "data": map[string]any{"private": "do-not-expose"}}), nil
		}
		return txGuestSearchResponse(1, 1, txGuestSong(txTestMID, 97773)), nil
	}))
	reg := NewRegistry(map[string]Adapter{"tx": q, "wy": &registryStub{prefix: "wy"}})
	result, err := reg.SearchFor(t.Context(), "all", "同一词", "track", 1)
	failed, partial := IsPartial(err)
	if !partial || !slices.Equal(failed, []string{"tx"}) || len(result.Tracks) != 1 || result.Tracks[0].ProviderID != "wy" {
		t.Fatalf("QQ failure lost NetEase result: %+v %v", result, err)
	}
	single, err := reg.SearchFor(t.Context(), "tx", "同一词", "track", 1)
	if err != nil || len(single.Tracks) != 1 || single.Tracks[0].ID != "tx:"+txTestMID {
		t.Fatalf("successful retry was unavailable: %+v %v", single, err)
	}
	result, err = reg.SearchFor(t.Context(), "all", "同一词", "track", 1)
	if err != nil || len(result.Tracks) != 2 || result.Tracks[1].ProviderID != "tx" || calls.Load() != 2 {
		t.Fatalf("aggregate search didn't reuse the successful result: %+v %v", result, err)
	}
}

func TestTXGuestSearchRejectsContradictoryResults(t *testing.T) {
	tests := []struct {
		name string
		resp *http.Response
	}{
		{"missing status", txTestResponse(map[string]any{})},
		{"mismatched page", txGuestSearchResponse(2, 24, txGuestSong(txTestMID, 1))},
		{"empty inside current total", txGuestSearchResponse(1, 24)},
		{"malformed result rows", txGuestSearchResponse(1, 1, false)},
	}
	for _, tc := range tests {
		t.Run(tc.name, func(t *testing.T) {
			calls := 0
			q := NewTX(txTestDoer(func(r *http.Request) (*http.Response, error) {
				txCheckGuestSearch(t, r)
				calls++
				return tc.resp, nil
			}))
			result, err := q.Search(t.Context(), "测试", "track", 1)
			if err == nil || !errors.Is(err, ErrUnavailable) || len(result.Tracks) != 0 || calls != 1 {
				t.Fatalf("invalid response yielded %+v %v after %d requests", result, err, calls)
			}
		})
	}
}

func TestTXSearchPublicRPCFallback(t *testing.T) {
	tests := []struct {
		name        string
		status      int
		transport   error
		rateLimited bool
		fallback    bool
	}{
		{name: "website network error", transport: netguard.ErrRequest, fallback: true},
		{name: "website upstream 500", status: 500, fallback: true},
		{name: "website upstream 403", status: 403},
		{name: "website upstream 404", status: 404},
		{name: "website upstream cooldown", status: 503, rateLimited: true},
		{name: "website upstream 429", status: 429},
		{name: "valid empty search", status: 200},
	}
	for _, tc := range tests {
		t.Run(tc.name, func(t *testing.T) {
			webCalls, rpcCalls := 0, 0
			q := NewTX(txTestDoer(func(r *http.Request) (*http.Response, error) {
				if r.URL.Path == "/soso/fcgi-bin/client_search_cp" {
					txCheckGuestSearch(t, r)
					webCalls++
					if tc.transport != nil {
						return nil, tc.transport
					}
					response := txGuestSearchResponse(1, 0)
					response.StatusCode = tc.status
					if tc.rateLimited {
						response.Header.Set("Retry-After", "45")
					}
					return response, nil
				}
				got := txTestReadRPC(t, r)
				rpcCalls++
				if got.Req.Method != "DoSearchForQQMusicMobile" || got.Req.Param["query"] != "同词" || got.Req.Param["page_num"] != float64(1) {
					t.Fatal("fallback altered the search identity or page")
				}
				return txTestResponse(txTestEnvelope(map[string]any{
					"body": map[string]any{"item_song": []any{txTestSong(txTestMID, 2)}},
					"meta": map[string]any{"sum": 1},
				})), nil
			}))
			got, err := q.Search(t.Context(), "同词", "track", 1)
			if webCalls != 1 {
				t.Fatal("unexpected number of website requests", webCalls)
			}
			if tc.fallback {
				if rpcCalls != 1 || err != nil || len(got.Tracks) != 1 || got.Tracks[0].ID != "tx:"+txTestMID {
					t.Fatal("transient search failure lost valid public RPC results", err, got)
				}
			} else if rpcCalls != 0 || (tc.status == 200) != (err == nil) || len(got.Tracks) != 0 {
				t.Fatal("invalid fallback on rejection or genuine empty result", err, got)
			}
		})
	}
}

func TestTXSearchRPCUsesOnlyRemainingTime(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		start := time.Now()
		calls := 0
		q := NewTX(txTestDoer(func(r *http.Request) (*http.Response, error) {
			calls++
			deadline, _ := r.Context().Deadline()
			if calls == 1 {
				if deadline.Sub(start) != 4*time.Second {
					t.Fatal("website exceeded its share of the search budget")
				}
			} else if deadline.Sub(start) != 9*time.Second {
				t.Fatal("fallback received a fresh search budget")
			}
			<-r.Context().Done()
			return nil, r.Context().Err()
		}))
		if _, err := q.Search(t.Context(), "同词", "track", 1); err == nil || calls != 2 || time.Since(start) != 9*time.Second {
			t.Fatalf("search took %v and used %d attempts, err=%v", time.Since(start), calls, err)
		}
	})
}

type searchTimeoutFixture struct {
	registryStub
}

func (f *searchTimeoutFixture) Search(ctx context.Context, _, _ string, _ int) (SearchResult, error) {
	<-ctx.Done()
	return SearchResult{}, ctx.Err()
}

func TestAggregatedSearchStartsEveryProviderBeforeWaiting(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		adapters := map[string]Adapter{}
		for _, id := range []string{"wy", "kw", "kg", "mg"} {
			adapters[id] = &searchTimeoutFixture{registryStub{prefix: id}}
		}
		var invoked time.Time
		adapters["tx"] = NewTX(txTestDoer(func(r *http.Request) (*http.Response, error) {
			invoked = time.Now()
			return txGuestSearchResponse(1, 1, txGuestSong(txTestMID, 1)), nil
		}))
		start := time.Now()
		result, err := NewRegistry(adapters).SearchFor(t.Context(), "all", "测试", "track", 1)
		failed, partial := IsPartial(err)
		if !invoked.Equal(start) || !partial || !slices.Equal(failed, []string{"kg", "kw", "mg", "wy"}) ||
			len(result.Tracks) != 1 || result.Tracks[0].ProviderID != "tx" {
			t.Fatalf("QQ delayed by other platforms: start=%v called=%v result=%v error=%v", start, invoked, result, err)
		}
	})
}
