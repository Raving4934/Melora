package catalog

import (
	"context"
	"errors"
	"net/http"
	"net/url"
	"strings"
	"testing"

	"melora/internal/netguard"
	"melora/internal/playlistsource"
)

func failPlaylistFetch(t *testing.T) playlistLinkFetcher {
	t.Helper()
	return func(context.Context, string, func(*url.URL) (bool, error)) (netguard.PublicFetchResult, error) {
		t.Fatal("direct or invalid share link reached the network")
		return netguard.PublicFetchResult{}, netguard.ErrRequest
	}
}

func TestPlaylistSourceNormalizesPublicLinksAndIDs(t *testing.T) {
	for _, tc := range []struct{ input, id, canonical string }{
		{"分享「歌单」： https://m.kuwo.cn/newh5app/playlist_detail/42/?from=share。", "kw:playlist_42", "https://www.kuwo.cn/playlist_detail/42"},
		{"https://h5app.kuwo.cn/m/bodian/collection.html?uid=9&source=4&playlistId=82", "kw:playlist_bodian_4_82", "https://h5app.kuwo.cn/m/bodian/collection.html?playlistId=82&source=4"},
		{"https://h5app.kuwo.cn/m/bodian/collection.html?uid=9&source=5&playlistId=82", "kw:playlist_bodian_5_82", "https://h5app.kuwo.cn/m/bodian/collection.html?playlistId=82&source=5"},
		{"(https://y.qq.com/n/yqq/playlist/42.html).", "tx:playlist_42", "https://y.qq.com/n/ryqq/playlist/42"},
		{"https://i2.y.qq.com/n3/other/pages/details/playlist.html?platform=mobile&amp;id=43", "tx:playlist_43", "https://y.qq.com/n/ryqq/playlist/43"},
		{"https://y.qq.com/w/taoge.html?from=share&id=44#qq", "tx:playlist_44", "https://y.qq.com/n/ryqq/playlist/44"},
		{"https://music.163.com/?id=99#/playlist?foo=1&id=0032", "wy:32", "https://music.163.com/playlist?id=32"},
		{"https://music.163.com/#/playlist/55", "wy:55", "https://music.163.com/playlist?id=55"},
		{"https://y.music.163.com/m/playlist?from=share&id=53", "wy:53", "https://music.163.com/playlist?id=53"},
		{"https://www.kugou.com/yy/special/single/42.html", "kg:playlist_42", "https://www.kugou.com/yy/special/single/42.html"},
		{"https://www.kugou.com/songlist/collection_3_509001524_10_0.html", "kg:playlist_collection_3_509001524_10_0", "https://www.kugou.com/yy/special/single/collection_3_509001524_10_0.html"},
		{"https://activity.kugou.com/share/v-a00a45b0/index.html?specialid=0&global_specialid=collection_3_7_12_0", "kg:playlist_collection_3_7_12_0", "https://www.kugou.com/yy/special/single/collection_3_7_12_0.html"},
		{"http://wwwapi.kugou.com/share/zlist.html?uid=9&chain=AbCd_123&sign=tracking", "kg:playlist_chain_AbCd_123", "https://m.kugou.com/share/?chain=AbCd_123"},
		{"https://m.kugou.com/share/?id=AB_CD22&from=wx", "kg:playlist_chain_AB_CD22", "https://m.kugou.com/share/?chain=AB_CD22"},
		{"https://www.kugou.com/share/AB_CD224.html", "kg:playlist_chain_AB_CD224", "https://m.kugou.com/share/?chain=AB_CD224"},
		{"https://music.migu.cn/v3/music/playlist/0061", "mg:playlist:0061", "https://music.migu.cn/v3/music/playlist/0061"},
		{"https://h5.nf.migu.cn/app/v4/p/share/playlist/index.html?channel=x&id=62", "mg:playlist:62", "https://music.migu.cn/v3/music/playlist/62"},
		{"https://music.migu.cn/v5/#/playlist?playlistId=64", "mg:playlist:64", "https://music.migu.cn/v3/music/playlist/64"},
	} {
		id, canonical, err := resolvePlaylistSource(t.Context(), tc.input, failPlaylistFetch(t))
		if err != nil || id != tc.id || canonical != tc.canonical {
			t.Errorf("%q: got %q, %q, %v", tc.input, id, canonical, err)
			continue
		}
		parsed := playlistsource.Parse(canonical)
		platform, _, _ := strings.Cut(tc.id, ":")
		if parsed.Platform != platform || parsed.ID != tc.id || parsed.URL != canonical {
			t.Error("canonical link did not round trip", canonical, parsed.Platform, parsed.ID)
		}
		id, canonical, err = resolvePlaylistSource(t.Context(), tc.id, failPlaylistFetch(t))
		if err != nil || id != tc.id || canonical != tc.canonical {
			t.Error("in-app ID changed canonical identity", tc.id, id, canonical, err)
		}
	}
}

func TestPlaylistSourceRejectsNonPlaylistOrAmbiguousURLs(t *testing.T) {
	for _, input := range []string{
		"wy:chart_42", "tx:chart_42", "kg:playlist_chain_../../x",
		"file:///etc/passwd", "https://music.163.com.localhost/playlist?id=42",
		"https://127.0.0.1/playlist?id=42", "https://[::1]/playlist?id=42",
		"https://music.163.com:444/playlist?id=42", "https://music.163.com:/playlist?id=42",
		"https://untrusted@music.163.com/playlist?id=42", "https://music.163.com./playlist?id=42",
		"https://y.qq.com/n/ryqq/songDetail/42?id=42", "https://music.163.com/song?id=42#/playlist?id=43",
		"https://music.migu.cn/v3/music/song/42", "https://www.kugou.com/share/song.html?id=42",
		"https://music.163.com/playlist?id=42&ID=43",
		"https://h5app.kuwo.cn/m/bodian/collection.html?playlistId=123&source=7",
		"https://c6.y.qq.com/base/fcgi-bin/u", "https://163cn.tv/a/a",
		"https://music.163.com/playlist?id=42 https://music.163.com/playlist?id=43",
		strings.Repeat("x", playlistsource.MaxLinkLength+1),
	} {
		if _, _, err := resolvePlaylistSource(t.Context(), input, failPlaylistFetch(t)); !errors.Is(err, ErrInput) {
			t.Errorf("unexpected acceptance: got %v for %.80q", err, input)
		}
	}
	if got := playlistsource.Parse("分享内容 https://music.163.com/playlist?id=42").Platform; got != "" {
		t.Error("backup URL validation recognized a whole share text", got)
	}
	id, _, err := resolvePlaylistSource(t.Context(), "https://music.163.com/playlist?id=42 https://y.music.163.com/m/playlist?id=42", failPlaylistFetch(t))
	if id != "wy:42" || err != nil {
		t.Error("same playlist duplicated in share text", id, err)
	}
}

func TestPlaylistSourceShortLinksOnlyFollowKnownSamePlatformRoutes(t *testing.T) {
	for _, tc := range []struct{ original, target, id string }{
		{"https://163cn.tv/NcShort", "https://music.163.com/#/playlist?id=55", "wy:55"},
		{"https://c6.y.qq.com/base/fcgi-bin/u?abc=def", "https://i.y.qq.com/n/m/detail/taoge/index.html?id=56", "tx:playlist_56"},
		{"https://t1.kugou.com/kgsong", "https://m.kugou.com/share/?chain=AbCd_123", "kg:playlist_chain_AbCd_123"},
		{"https://t1.kugou.com/kglegacy", "http://wwwapi.kugou.com/share/zlist.html?uid=9&chain=AbCd_456", "kg:playlist_chain_AbCd_456"},
		{"https://c.migu.cn/A1bc", "https://music.migu.cn/v5/#/playlist?playlistId=57", "mg:playlist:57"},
	} {
		t.Run(tc.id, func(t *testing.T) {
			fetch := func(_ context.Context, raw string, policy func(*url.URL) (bool, error)) (netguard.PublicFetchResult, error) {
				if raw != tc.original {
					t.Errorf("unexpected short request: %q", raw)
				}
				original, _ := url.Parse(raw)
				if follow, err := policy(original); !follow || err != nil {
					t.Fatalf("short link could not be followed: %v", err)
				}
				for _, dest := range []string{
					"https://outside.test/playlist/42",
					"https://127.0.0.1",
					"https://music.163.com/song?id=42",
					"https://y.qq.com/album/42",
					"https://" + original.Host + ".outside.test" + original.RequestURI(),
					"https://" + original.Host + ":8080" + original.RequestURI(),
				} {
					next, _ := url.Parse(dest)
					if _, err := policy(next); !errors.Is(err, netguard.ErrPolicy) {
						t.Errorf("blocked destination recognized: %s %v", dest, err)
					}
				}
				next, _ := url.Parse(tc.target)
				if follow, err := policy(next); follow || err != nil {
					t.Fatalf("canonical target should finish without a request: %v", err)
				}
				return netguard.PublicFetchResult{FinalURL: tc.target, StatusCode: http.StatusFound}, nil
			}
			id, canonical, err := resolvePlaylistSource(t.Context(), tc.original, fetch)
			if err != nil || id != tc.id || canonical == "" {
				t.Errorf("unexpected short URL result: %q %q %v", id, canonical, err)
			}
		})
	}
}

func TestPlaylistSourceKugouEncryptedPageReadsJSONWithoutChangingIdentity(t *testing.T) {
	const link = "https://www.kugou.com/yy/special/single/Abc123.html?encryp=1"
	fetch := func(_ context.Context, _ string, _ func(*url.URL) (bool, error)) (netguard.PublicFetchResult, error) {
		return netguard.PublicFetchResult{FinalURL: link, StatusCode: http.StatusOK,
			Body: []byte(`<script>var specialInfo = {"name":"标题包含 }; 和引号 \"","id":42,"global_collection_id":"collection_3_7_12_0"};</script>`)}, nil
	}
	id, canonical, err := resolvePlaylistSource(t.Context(), link, fetch)
	if id != "kg:playlist_collection_3_7_12_0" || canonical != "https://www.kugou.com/yy/special/single/collection_3_7_12_0.html" || err != nil {
		t.Fatal(id, canonical, err)
	}
}
