package netguard

import (
	"strings"
	"testing"
)

func TestCoverTargetAllowList(t *testing.T) {
	for _, tc := range []struct {
		name string
		raw  string
		want string
		ok   bool
	}{
		{"kuwo exact", "http://img1.kuwo.cn/star/albumcover/120/a.jpg", "https://img1.kuwo.cn/star/albumcover/120/a.jpg", true},
		{"kuwo subdomain", "https://kwimg3.kuwo.cn/star/upload/ecom/x.png?size=300", "https://kwimg3.kuwo.cn/star/upload/ecom/x.png?size=300", true},
		{"netease subdomain", "https://p1.music.126.net/a.jpg", "https://p1.music.126.net/a.jpg", true},
		{"qq host", "https://y.gtimg.cn/music/photo_new/T002R500x500M000x.jpg", "https://y.gtimg.cn/music/photo_new/T002R500x500M000x.jpg", true},
		{"kugou host", "http://imge.kugou.com/a.jpg", "https://imge.kugou.com/a.jpg", true},
		{"fragment stripped", "https://img2.kuwo.cn/a.jpg#frag", "https://img2.kuwo.cn/a.jpg", true},
		{"lookalike suffix", "https://evilmusic.126.net/a.jpg", "", false},
		{"lookalike prefix", "https://music.126.net.evil.example/a.jpg", "", false},
		{"other host", "https://evil.example/a.jpg", "", false},
		{"userinfo", "https://user@img1.kuwo.cn/a.jpg", "", false},
		{"port", "https://img1.kuwo.cn:8443/a.jpg", "", false},
		{"no scheme", "//img1.kuwo.cn/a.jpg", "", false},
		{"relative", "/covers/a.svg", "", false},
		{"javascript", "javascript:alert(1)", "", false},
		{"oversized", "https://img1.kuwo.cn/" + strings.Repeat("a", 2048), "", false},
		{"empty", "", "", false},
	} {
		t.Run(tc.name, func(t *testing.T) {
			got, ok := CoverTarget(tc.raw)
			if ok != tc.ok || got != tc.want {
				t.Fatalf("CoverTarget(%q) = %q,%v want %q,%v", tc.raw, got, ok, tc.want, tc.ok)
			}
		})
	}
}
