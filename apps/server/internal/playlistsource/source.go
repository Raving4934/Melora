// Package playlistsource 解析歌单的公开来源与规范标识，不进行网络请求。
package playlistsource

import (
	"net/url"
	"regexp"
	"strconv"
	"strings"
)

const MaxLinkLength = 8192

var (
	playlistNumber           = regexp.MustCompile(`^[0-9]{1,32}$`)
	playlistShortSlug        = regexp.MustCompile(`^/[A-Za-z0-9_-]{1,64}/?$`)
	playlistKuwoPath         = regexp.MustCompile(`^/(?:(?:new)?h5app/)?playlist(?:_detail)?/([0-9]+)/?$`)
	playlistTencentPath      = regexp.MustCompile(`^/(?:n/(?:yqq|ryqq(?:_v2)?)/)?playlist/([0-9]+)(?:\.html)?/?$`)
	playlistTencentShortHost = regexp.MustCompile(`^c[A-Za-z0-9-]*\.y\.qq\.com$`)
	playlistNeteasePath      = regexp.MustCompile(`^/playlist/([0-9]+)(?:/[^/]+)?/?$`)
	playlistMiguPath         = regexp.MustCompile(`^/v[35]/music/playlist/([0-9]+)/?$`)
	playlistMiguSharePath    = regexp.MustCompile(`^/app/v[0-9]+/p/share/playlist/index\.html$`)
	playlistKugouShortHost   = regexp.MustCompile(`^t[0-9]*\.kugou\.com$`)
	playlistKugouActivity    = regexp.MustCompile(`^/share/v-[A-Za-z0-9]+/index\.html$`)
	playlistKugouDetails     = regexp.MustCompile(`^/(?:yy/|(?:yueku/v[0-9]+/)?)special/single/([A-Za-z0-9_-]{1,120})\.html$`)
	playlistKugouSongList    = regexp.MustCompile(`^/songlist/((?:collection_|gcid_)[A-Za-z0-9_-]{1,112})(?:\.html)?/?$`)
	playlistKugouChain       = regexp.MustCompile(`^[A-Za-z0-9_-]{1,96}$`)
	playlistKugouShare       = regexp.MustCompile(`^/share/([A-Za-z0-9_-]{8,96})\.html$`)
)

type Source struct {
	Platform string
	ID       string
	URL      string
}

// Parse 只解析一个公开歌单 URL，不访问网络。短链接的 ID 和规范 URL 暂为空。
func Parse(raw string) Source {
	if len(raw) > MaxLinkLength || strings.ContainsAny(raw, "\\\t\r\n ") {
		return Source{}
	}
	u, err := url.Parse(raw)
	if err != nil || (u.Scheme != "https" && u.Scheme != "http") || u.User != nil || u.RawPath != "" {
		return Source{}
	}
	host := strings.ToLower(u.Hostname())
	if u.Host != "" && strings.ToLower(u.Host) != host {
		port := "443"
		if u.Scheme == "http" {
			port = "80"
		}
		if strings.ToLower(u.Host) != host+":"+port {
			return Source{}
		}
	}
	query, err := url.ParseQuery(u.RawQuery)
	if err != nil {
		return Source{}
	}
	// 站点的 SPA 路由把参数放在 fragment。只有这些明确的歌单路由接受它。
	hashPath, hashRaw, _ := strings.Cut(u.Fragment, "?")
	hashPath = "/" + strings.TrimPrefix(hashPath, "/")
	path := strings.ToLower(u.Path)
	switch {
	case withinPlaylistDomain(host, "kuwo.cn"):
		if path == "/m/bodian/collection.html" || path == "/bodian/collection.html" {
			return kuwoBodianSource(playlistParam(query, "source"), playlistParam(query, "playlistId"))
		}
		return numericPlaylistSource("kw", playlistMatch(playlistKuwoPath, path))
	case withinPlaylistDomain(host, "y.qq.com"):
		if n := playlistMatch(playlistTencentPath, path); n != "" {
			return numericPlaylistSource("tx", n)
		}
		switch path {
		case "/n/m/detail/taoge/index.html", "/n3/other/pages/details/playlist.html",
			"/musicmac/v6/playlist/detail.html", "/n2/m/share/details/taoge.html",
			"/n/m/share/details/taoge.html", "/share/details/taoge.html", "/w/taoge.html", "/taoge.html":
			return numericPlaylistSource("tx", playlistParam(query, "id"))
		}
		if path == "/base/fcgi-bin/u" && len(query) > 0 && playlistTencentShortHost.MatchString(host) {
			return Source{Platform: "tx"}
		}
	case withinPlaylistDomain(host, "music.163.com"):
		if n := playlistMatch(playlistNeteasePath, path); n != "" {
			return numericPlaylistSource("wy", n)
		}
		if path == "/playlist" || path == "/m/playlist" {
			return numericPlaylistSource("wy", playlistParam(query, "id"))
		}
		if path == "" || path == "/" || path == "/m/" || path == "/m" {
			if n := playlistMatch(playlistNeteasePath, strings.ToLower(hashPath)); n != "" {
				return numericPlaylistSource("wy", n)
			}
			if hashPath == "/playlist" || hashPath == "/playlist/" {
				return numericPlaylistSource("wy", playlistHashParam(hashRaw, "id"))
			}
		}
	case host == "163cn.tv" && playlistShortSlug.MatchString(path):
		return Source{Platform: "wy"}
	case host == "c.migu.cn" && playlistShortSlug.MatchString(path):
		return Source{Platform: "mg"}
	case withinPlaylistDomain(host, "music.migu.cn") || host == "h5.nf.migu.cn":
		if n := playlistMatch(playlistMiguPath, path); n != "" {
			return numericPlaylistSource("mg", n)
		}
		if playlistMiguSharePath.MatchString(path) {
			return numericPlaylistSource("mg", playlistParam(query, "id"))
		}
		if (path == "/" || path == "/v5/" || path == "/v5" || path == "") && (hashPath == "/playlist" || hashPath == "/playlist/") {
			return numericPlaylistSource("mg", playlistHashParam(hashRaw, "playlistId"))
		}
	case withinPlaylistDomain(host, "kugou.com"):
		return parseKugouPlaylistSource(host, u.Path, query)
	}
	return Source{}
}

func withinPlaylistDomain(host, base string) bool {
	return host == base || strings.HasSuffix(host, "."+base)
}

func playlistMatch(pattern *regexp.Regexp, value string) string {
	match := pattern.FindStringSubmatch(value)
	if len(match) == 2 {
		return match[1]
	}
	return ""
}

func playlistParam(values url.Values, name string) string {
	var matching []string
	for key, entries := range values {
		if strings.EqualFold(key, name) {
			matching = append(matching, entries...)
		}
	}
	if len(matching) == 1 {
		return matching[0]
	}
	return ""
}

func playlistHashParam(query, name string) string {
	values, err := url.ParseQuery(query)
	if err != nil {
		return ""
	}
	return playlistParam(values, name)
}

// FromID 解析目录适配器的歌单 ID 及其规范链接。
func FromID(id string) Source {
	platform, local, _ := strings.Cut(id, ":")
	switch platform {
	case "wy":
		return numericPlaylistSource(platform, local)
	case "kw":
		if rest, ok := strings.CutPrefix(local, "playlist_bodian_"); ok {
			source, n, _ := strings.Cut(rest, "_")
			return kuwoBodianSource(source, n)
		}
	case "kg":
		if local, ok := strings.CutPrefix(local, "playlist_"); ok {
			if ValidKugouGlobalID(local) {
				return KugouGlobal(local)
			}
			if chain, ok := strings.CutPrefix(local, "chain_"); ok {
				return kugouChainSource(chain)
			}
		}
	case "mg":
		if n, ok := strings.CutPrefix(local, "playlist:"); ok {
			return numericPlaylistSource(platform, n)
		}
	}
	if n, ok := strings.CutPrefix(local, "playlist_"); ok {
		return numericPlaylistSource(platform, n)
	}
	return Source{}
}

func numericPlaylistSource(platform, n string) Source {
	if !playlistNumber.MatchString(n) {
		return Source{}
	}
	// 咪咕的歌单 ID 原样传给上游；其它平台接受数字 ID，删除多余前导零。
	if platform != "mg" {
		n = strings.TrimLeft(n, "0")
	}
	if n == "" {
		return Source{}
	}
	id := platform + ":playlist_" + n
	var link string
	switch platform {
	case "kw":
		if len(n) > 18 {
			return Source{}
		}
		link = "https://www.kuwo.cn/playlist_detail/" + n
	case "kg":
		if len(n) > 18 {
			return Source{}
		}
		link = "https://www.kugou.com/yy/special/single/" + n + ".html"
	case "tx":
		if _, err := strconv.ParseInt(n, 10, 64); err != nil {
			return Source{}
		}
		link = "https://y.qq.com/n/ryqq/playlist/" + n
	case "wy":
		if len(n) > 16 {
			return Source{}
		}
		id = "wy:" + n
		link = "https://music.163.com/playlist?id=" + n
	case "mg":
		if strings.Trim(n, "0") == "" {
			return Source{}
		}
		id = "mg:playlist:" + n
		link = "https://music.migu.cn/v3/music/playlist/" + n
	default:
		return Source{}
	}
	return Source{platform, id, link}
}

func kuwoBodianSource(source, n string) Source {
	if source != "4" && source != "5" || !playlistNumber.MatchString(n) {
		return Source{}
	}
	id := strings.TrimLeft(n, "0")
	if id == "" || len(id) > 18 {
		return Source{}
	}
	return Source{"kw", "kw:playlist_bodian_" + source + "_" + id,
		"https://h5app.kuwo.cn/m/bodian/collection.html?playlistId=" + id + "&source=" + source}
}

func parseKugouPlaylistSource(host, path string, query url.Values) Source {
	if playlistKugouShortHost.MatchString(host) && playlistShortSlug.MatchString(path) {
		return Source{Platform: "kg"}
	}
	if host == "activity.kugou.com" && playlistKugouActivity.MatchString(path) {
		if global := playlistParam(query, "global_specialid"); ValidKugouGlobalID(global) {
			return KugouGlobal(global)
		}
		return numericPlaylistSource("kg", playlistParam(query, "specialid"))
	}
	if host == "wwwapi.kugou.com" && path == "/share/zlist.html" {
		// 旧链接可由短码取得新鲜的公开分页参数。
		if chain := kugouChainSource(playlistParam(query, "chain")); chain.ID != "" {
			return chain
		}
		if global := playlistParam(query, "global_collection_id"); ValidKugouGlobalID(global) {
			return KugouGlobal(global)
		}
		return Source{}
	}
	detail := playlistMatch(playlistKugouDetails, path)
	songList := playlistMatch(playlistKugouSongList, path)
	share := playlistMatch(playlistKugouShare, path)
	isShare := path == "/share" || path == "/share/" || path == "/share/index.php"
	isTransfer := path == "/schain/transfer"
	if detail == "" && songList == "" && share == "" && !isShare && !isTransfer {
		return Source{}
	}
	if global := playlistParam(query, "global_collection_id"); ValidKugouGlobalID(global) {
		return KugouGlobal(global)
	}
	if ValidKugouGlobalID(detail) {
		return KugouGlobal(detail)
	}
	if ValidKugouGlobalID(songList) {
		return KugouGlobal(songList)
	}
	if detail != "" {
		if playlistParam(query, "encryp") != "1" {
			if src := numericPlaylistSource("kg", detail); src.ID != "" {
				return src
			}
		}
		if host == "pc.service.kugou.com" || playlistParam(query, "encryp") == "1" {
			return Source{Platform: "kg"}
		}
	}
	if strings.HasPrefix(songList, "gcid_") {
		// 部分公开页面可直接从嵌入的歌单信息取得身份，解析失败保留原歌单状态。
		return Source{Platform: "kg"}
	}
	if isShare || isTransfer || share != "" {
		chain := playlistParam(query, "chain")
		if chain == "" && isShare {
			chain = playlistParam(query, "id")
		}
		if chain == "" {
			chain = share
		}
		return kugouChainSource(chain)
	}
	return Source{}
}

func KugouGlobal(id string) Source {
	return Source{"kg", "kg:playlist_" + id, "https://www.kugou.com/yy/special/single/" + id + ".html"}
}

func kugouChainSource(id string) Source {
	if !ValidKugouChain(id) {
		return Source{}
	}
	return Source{"kg", "kg:playlist_chain_" + id, "https://m.kugou.com/share/?chain=" + id}
}

// 部分搜索结果只有全局歌单 gid。用公开详情核对其对应的 specialid。
func ValidKugouGlobalID(raw string) bool {
	parts := strings.Split(raw, "_")
	if len(raw) > 96 || len(parts) != 5 || parts[0] != "collection" {
		return false
	}
	for _, part := range parts[1:] {
		if part == "" || len(part) > 20 {
			return false
		}
		for _, c := range part {
			if c < '0' || c > '9' {
				return false
			}
		}
	}
	return true
}

// ValidKugouChain 判断可用于公开分享目录的链 ID。
func ValidKugouChain(id string) bool { return playlistKugouChain.MatchString(id) }
