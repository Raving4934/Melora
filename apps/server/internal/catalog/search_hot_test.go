package catalog

import (
	"context"
	"io"
	"net/http"
	"reflect"
	"slices"
	"strings"
	"sync/atomic"
	"testing"
	"testing/synctest"
	"time"
)

type hotWordFixture struct {
	registryStub
	fetch func(context.Context) ([]string, error)
}

func (f *hotWordFixture) hotTerms(ctx context.Context) ([]string, error) { return f.fetch(ctx) }

func TestHotSearchUsesEnabledSourcesAndKeepsRankOrder(t *testing.T) {
	responses := map[string]string{
		"music.163.com":     `{"code":200,"result":{"hots":[{"first":"Ａ Song"},{"first":"  网易第二首  "},{"first":"网易第三首"}]}}`,
		"u.y.qq.com":        `{"code":0,"hotkey":{"code":0,"data":{"vec_hotkey":[{"query":"a-song"},{"query":"QQ第二首"},{"query":"QQ第三首"}]}}}`,
		"jadeite.migu.cn":   `{"code":"000000","data":{"hotwords":[{"hotwordList":[{"resourceType":"song","word":"活动","url":"https://invalid.example/activity"},{"resourceType":"album","word":"专辑"},{"resourceType":"song","word":"咪咕第一首","url":"mgmusic://song?id=1"},{"resourceType":"song","word":"咪咕第二首"}]}]}}`,
		"gateway.kugou.com": `{"errcode":0,"data":{"list":[{"keywords":[{"keyword":"酷狗"}]},{"keywords":[{"keyword":"其它分组"}]}]}}`,
	}
	var calls atomic.Int32
	doer := txTestDoer(func(r *http.Request) (*http.Response, error) {
		deadline, ok := r.Context().Deadline()
		if r.URL.Scheme != "https" || r.Method != "GET" || !ok || time.Until(deadline) > 3*time.Second || r.Header.Get("Cache-Control") != "no-store" {
			t.Error("unexpected public metadata request")
		}
		calls.Add(1)
		if r.URL.Host == "hotword.kuwo.cn" {
			return nil, ErrUnavailable
		}
		body, ok := responses[r.URL.Host]
		if !ok {
			t.Error("unexpected provider", r.URL.Host)
			return nil, ErrUnavailable
		}
		return &http.Response{StatusCode: http.StatusOK, Body: io.NopCloser(strings.NewReader(body))}, nil
	})
	r := NewAllRegistry(NewWY(doer))
	words, err := r.HotSearchFor(t.Context(), "all", []string{"wy", "kw", "tx", "mg"})
	unavailable, partial := IsPartial(err)
	expected := []HotWord{{"Ａ Song", "wy"}, {"咪咕第一首", "mg"}, {"网易第二首", "wy"}, {"QQ第二首", "tx"}, {"咪咕第二首", "mg"}, {"网易第三首", "wy"}}
	if !partial || !slices.Equal(unavailable, []string{"kw"}) || !reflect.DeepEqual(words, expected) || calls.Load() != 4 {
		t.Fatalf("got %#v partial %v calls %d", words, unavailable, calls.Load())
	}
	words, err = r.HotSearchFor(t.Context(), "kg", []string{"wy"})
	if err != nil || len(words) != 0 || calls.Load() != 4 {
		t.Fatal("disabled hot search made upstream request", words, err)
	}
	words, err = r.HotSearchFor(t.Context(), "kg", nil)
	if err != nil || !slices.Equal(words, []HotWord{{"酷狗", "kg"}}) || calls.Load() != 5 {
		t.Fatal(words, err)
	}
}

func TestHotSearchOnlyCachesValidatedTermsAndSharesConcurrentRequests(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		var calls atomic.Int32
		release := make(chan struct{})
		fixture := &hotWordFixture{fetch: func(context.Context) ([]string, error) {
			switch calls.Add(1) {
			case 1:
				return []string{"   "}, nil
			case 2:
				<-release
				return []string{"第一条"}, nil
			default:
				return []string{"过期后的新热词"}, nil
			}
		}}
		r := NewRegistry(map[string]Adapter{"tx": fixture})
		if words, err := r.HotSearchFor(t.Context(), "tx", nil); len(words) != 0 || err == nil {
			t.Fatal("empty hot words considered a successful cache entry", words, err)
		}
		result := make(chan []HotWord, 2)
		for _, source := range []string{"all", "tx"} {
			go func() {
				words, _ := r.HotSearchFor(t.Context(), source, []string{"tx", "tx"})
				result <- words
			}()
		}
		synctest.Wait()
		close(release)
		first, second := <-result, <-result
		if !slices.Equal(first, []HotWord{{"第一条", "tx"}}) || !slices.Equal(first, second) || calls.Load() != 2 {
			t.Fatal(first, second, calls.Load())
		}
		words, err := r.HotSearchFor(t.Context(), "tx", nil)
		if err != nil || !slices.Equal(words, first) || calls.Load() != 2 {
			t.Fatal(words, err, calls.Load())
		}
		time.Sleep(5 * time.Minute)
		words, err = r.HotSearchFor(t.Context(), "tx", nil)
		if err != nil || !slices.Equal(words, []HotWord{{"过期后的新热词", "tx"}}) || calls.Load() != 3 {
			t.Fatal(words, err, calls.Load())
		}
	})
}
