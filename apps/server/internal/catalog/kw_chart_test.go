package catalog

import (
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"net/url"
	"os"
	"strconv"
	"strings"
	"testing"
	"time"
)

func TestKWChartAndroidRequest(t *testing.T) {
	// 由 Android 随包 SDK 生成的第 1 页请求。
	u, err := url.Parse((kwChartPageKey{"93", 0}).url(time.UnixMilli(1797525778403)))
	if err != nil || u.Query().Get("sign") != "665D0E8045DA7CD936BDF54844A4A19F" {
		t.Fatal("different Android chart request")
	}
}

func TestKWLiveChartPages(t *testing.T) {
	if os.Getenv("MELORA_KUWO_LIVE") != "1" {
		t.Skip("set MELORA_KUWO_LIVE=1 to check chart pages")
	}
	k := NewKW(GuardedClient())
	const id = "kw:chart_93"
	preview, err := k.chart(t.Context(), id, 0, kwChartOffsetStep)
	if err != nil || len(preview.Tracks) == 0 {
		t.Fatalf("preview: %v", err)
	}
	seen := map[string]bool{}
	for offset := 0; ; {
		chart, err := k.Chart(t.Context(), id, offset)
		if err != nil || len(chart.Tracks) == 0 || chart.TrackCount != preview.TrackCount {
			t.Fatalf("offset %d: %v", offset, err)
		}
		if offset == 0 && chart.Tracks[0].ID != preview.Tracks[0].ID {
			t.Fatal("preview mismatch")
		}
		for _, track := range chart.Tracks {
			if seen[track.ID] {
				t.Fatalf("repeated song across pages: %s", track.ID)
			}
			seen[track.ID] = true
			kwRequireNoAuthorization(t, track)
		}
		t.Logf("chart %s offset=%d tracks=%d total=%d next=%d first=%s last=%s", id, offset, len(chart.Tracks), chart.TrackCount, chart.NextOffset, chart.Tracks[0].ID, chart.Tracks[len(chart.Tracks)-1].ID)
		if chart.NextOffset == 0 {
			break
		}
		if chart.NextOffset <= offset || chart.NextOffset >= chart.TrackCount || chart.NextOffset > 1200 {
			t.Fatal("unexpected cursor")
		}
		offset = chart.NextOffset
	}
}

func kwTestChartResponse(value any) *http.Response {
	raw, err := json.Marshal(value)
	if err != nil {
		panic(err)
	}
	data := kwChartEncode(raw)
	return &http.Response{StatusCode: 200, Body: io.NopCloser(strings.NewReader(data)), ContentLength: int64(len(data))}
}

func TestKWChartRejectsInvalidPagesBeforeCaching(t *testing.T) {
	for _, bad := range []string{"", "%xx", "AAAA", "AAAAAAAAAAAAAAAAAAAAAA==", kwChartEncode([]byte("not json")), kwChartEncode([]byte(`{"code":200,"data":{"total":0,"pn":1,"musiclist":[]}}`))} {
		calls := 0
		kw := kwTestClient(t, func(r *http.Request) *http.Response {
			if r.URL.Host != kwChartHost {
				return kwTestResponse(map[string]any{"child": []any{}})
			}
			calls++
			if calls == 1 {
				return &http.Response{StatusCode: 200, Body: io.NopCloser(strings.NewReader(bad))}
			}
			return kwTestChartResponse(map[string]any{"code": 200, "data": map[string]any{"total": 1, "name": "飙升榜", "musiclist": []any{kwTestSong("19")}}})
		})
		if _, err := kw.Chart(t.Context(), "kw:chart_93", 0); !errors.Is(err, ErrUnavailable) {
			t.Fatalf("invalid page: %v", err)
		}
		chart, err := kw.Chart(t.Context(), "kw:chart_93", 0)
		if err != nil || len(chart.Tracks) != 1 || chart.Title != "飙升榜" || calls != 2 {
			t.Fatalf("invalid page cached: %v", err)
		}
	}
}

func TestKWChartRejectsDifferentTotalsAcrossPages(t *testing.T) {
	calls := 0
	kw := kwTestClient(t, func(r *http.Request) *http.Response {
		calls++
		rows := make([]any, 100)
		for i := range rows {
			rows[i] = kwTestSong(strconv.Itoa(i + 1))
		}
		return kwTestChartResponse(map[string]any{"code": 200, "data": map[string]any{"total": 200 + calls, "musiclist": rows}})
	})
	if _, err := kw.Chart(t.Context(), "kw:chart_93", 0); !errors.Is(err, ErrUnavailable) || calls != 2 {
		t.Fatalf("inconsistent total: %v, calls %d", err, calls)
	}
}
