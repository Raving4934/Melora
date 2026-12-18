package catalog

import (
	"fmt"
	"io"
	"net/http"
	"strconv"
	"strings"
	"testing"
)

func TestKGLegacyShareListsPublicPages(t *testing.T) {
	const raw = "kg:playlist_chain_share100"
	calls := 0
	k := NewKG(doerFunc(func(r *http.Request) (*http.Response, error) {
		calls++
		params := r.URL.Query()
		if r.URL.Scheme != "https" || r.Header.Get("Cookie") != "" || params.Get("chain") != "share100" {
			t.Fatal("unexpected public request", r.URL.Host, r.URL.Path)
		}
		switch r.URL.Host + r.URL.Path {
		case "m.kugou.com/schain/transfer":
			return kgTestResponse(map[string]any{"status": 1, "errcode": 0, "info": map[string]any{"uid": 123, "listid": 4, "sign": "fixture-sign", "type": "0"}}), nil
		case "m3ws.kugou.com/zlist/list":
			page, _ := strconv.Atoi(params.Get("page"))
			if page != calls/2 || params.Get("pagesize") != "100" || params.Get("sign") != "fixture-sign" {
				t.Fatal("incorrect legacy page parameters", page)
			}
			rows := []any{}
			for i := (page-1)*100 + 1; i <= min(page*100, 103); i++ {
				rows = append(rows, map[string]any{"hash": kgTestHash(i), "name": "歌手 - 歌曲", "timelen": 231000, "size": 2 << 20})
			}
			return kgTestResponse(map[string]any{"status": 1, "errcode": 0,
				"info": []any{map[string]any{"name": "公开旧歌单", "count": 103}}, "list": map[string]any{
					"info": rows, "count": 103, "userid": 123, "listid": 4, "page": page, "pagesize": 100,
				},
			}), nil
		default:
			t.Fatal("unexpected request", r.URL.Host, r.URL.Path)
			return nil, ErrUnavailable
		}
	}))
	for i, want := range []struct{ count, next int }{{100, 100}, {3, 0}} {
		item, err := k.Playlist(t.Context(), raw, i*100)
		if err != nil || item.ID != raw || len(item.Tracks) != want.count || item.NextOffset != want.next ||
			item.Tracks[0].Duration != 231 || item.Tracks[0].Artist != "歌手" || item.Incomplete {
			t.Fatalf("incorrect page %d: records=%d offset=%d partial=%t err=%v", i+1, len(item.Tracks), item.NextOffset, item.Incomplete, err)
		}
	}
}

func TestKGPublicPageOnlyPlaylistIsMarkedIncomplete(t *testing.T) {
	const gid = "collection_3_90333_7_0"
	const id = "kg:playlist_" + gid
	k := NewKG(doerFunc(func(r *http.Request) (*http.Response, error) {
		if r.URL.Host != "www.kugou.com" || r.URL.Path != "/yy/special/single/"+gid+".html" {
			t.Fatal("public page attempted to use unverifiable numeric playlist ID")
		}
		body := fmt.Sprintf(`<script>var data=[{"songname":"歌曲","hash":%q,"global_collection_id":%q,"timelength":143000}];
			var specialInfo = {"id":0,"global_collection_id":%q,"name":"仅有公开预览的歌单"};</script>`,
			kgTestHash(1), gid, gid)
		return &http.Response{StatusCode: 200, Body: io.NopCloser(strings.NewReader(body))}, nil
	}))
	item, err := k.Playlist(t.Context(), id, 0)
	if err != nil || item.ID != id || !item.Incomplete || len(item.Tracks) != 1 || item.Tracks[0].Duration != 143 {
		t.Fatalf("public page without authoritative membership was not preserved as partial: %+v %v", item, err)
	}
}
