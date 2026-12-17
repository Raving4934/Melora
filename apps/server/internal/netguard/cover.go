package netguard

import (
	"net/url"
	"strings"
)

// 封面代理只允许这些固定图片域（含子域）；不接受用户自定义主机。
var coverImageHosts = []string{
	"music.126.net",
	"y.gtimg.cn", "qpic.y.qq.com", "p.qpic.cn", "music-file.y.qq.com",
	"img1.kuwo.cn", "img2.kuwo.cn", "img3.kuwo.cn", "img4.kuwo.cn",
	"kwimg1.kuwo.cn", "kwimg2.kuwo.cn", "kwimg3.kuwo.cn", "kwimg4.kuwo.cn",
	"kwcdn.kuwo.cn", "sycdn.kuwo.cn", "h5s.kuwo.cn",
	"imge.kugou.com", "imgessl.kugou.com", "singerimg.kugou.com", "singerimgss.kugou.com", "kgimg.com",
	"d.musicapp.migu.cn",
}

// CoverImageHosts 返回封面出站策略使用的固定主机集合；调用方不得自行扩展。
func CoverImageHosts() []string { return append([]string(nil), coverImageHosts...) }

// CoverTarget 校验并归一化封面地址：仅允许固定图片域、强制 HTTPS、去掉片段，
// 保留路径与查询串。返回 false 时不发起任何网络请求。
func CoverTarget(raw string) (string, bool) {
	raw = strings.TrimSpace(raw)
	if raw == "" || len(raw) > 2048 {
		return "", false
	}
	u, err := url.Parse(raw)
	if err != nil || u.User != nil || u.Opaque != "" || u.Port() != "" {
		return "", false
	}
	if u.Scheme != "http" && u.Scheme != "https" {
		return "", false
	}
	host := strings.ToLower(u.Hostname())
	if host == "" || strings.HasSuffix(host, ".") || strings.IndexFunc(host, func(r rune) bool { return r < 0x21 || r > 0x7e }) >= 0 {
		return "", false
	}
	allowed := false
	for _, base := range coverImageHosts {
		if host == base || strings.HasSuffix(host, "."+base) {
			allowed = true
			break
		}
	}
	if !allowed {
		return "", false
	}
	u.Scheme = "https"
	u.Host = host
	u.Fragment = ""
	return u.String(), true
}
