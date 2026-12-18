package catalog

import (
	"context"
	"encoding/json"
	"net/http"
	"net/url"
	"regexp"
	"strconv"
	"strings"

	"melora/internal/model"
	"melora/internal/playlistsource"
)

var kugouEmbeddedTracks = regexp.MustCompile(`(?:^|[>\s;])var\s+data\s*=\s*\[`)

func (k *KG) kgGlobalPlaylist(ctx context.Context, raw, global string, offset int) (model.Collection, error) {
	page, err := catalogRequest(ctx, k.http, http.MethodGet, playlistsource.KugouGlobal(global).URL, http.Header{"Accept": {"text/html"}}, nil)
	if err != nil {
		return model.Collection{}, err
	}
	body := string(page)
	info := kugouEmbeddedPlaylistInfo(body)
	title := kgText(kgString(info, "name"), 200)
	if kgString(info, "global_collection_id") != global || title == "" {
		return model.Collection{}, ErrNotFound
	}
	out := model.Collection{ID: raw, ProviderID: "kg", Title: title, Category: "歌单",
		Artist: kgText(kgString(info, "nickname"), 200), Description: kgText(kgString(info, "intro"), 1000),
		CoverURL: kgCover(kgString(info, "image", "pic")), PlayCount: rawPlayCount(info, "heat")}
	n := strconv.FormatInt(kgNumber(info, "id"), 10)
	if playlistsource.FromID("kg:playlist_"+n).ID != "" {
		// HTML 提供全局 ID 与数字 ID 的关系。曲目与页数继续用公开目录查询。
		return k.kgCollectionTracks(ctx, out, "special", "specialid", n, offset)
	}
	if offset != 0 {
		return model.Collection{}, ErrInput
	}
	markers := kugouEmbeddedTracks.FindStringIndex(body)
	if markers == nil {
		return model.Collection{}, kgRemoteError{}
	}
	var rows []kgObject
	if json.NewDecoder(strings.NewReader(body[markers[1]-1:])).Decode(&rows) != nil {
		return model.Collection{}, kgRemoteError{}
	}
	// 个人公开歌单网页仅显示部分曲目。即使拿到全部可见歌曲，仍不能推断有歌曲被移除。
	for _, row := range rows {
		if gid := kgString(row, "global_collection_id"); gid != global {
			return model.Collection{}, kgRemoteError{}
		}
		ms := kgNumber(row, "timelength", "duration")
		row["duration"] = json.RawMessage(strconv.FormatInt(ms/1000, 10))
	}
	out.Tracks, err = k.cachedTracks(rows, kgDetailPageSize)
	out.TrackCount = len(rows)
	out.Incomplete = true
	return out, err
}

func (k *KG) kgChainPlaylist(ctx context.Context, raw, chain string, offset int) (model.Collection, error) {
	if !playlistsource.ValidKugouChain(chain) {
		return model.Collection{}, ErrInput
	}
	page := offset/kgDetailPageSize + 1
	params := url.Values{"chain": {chain}, "su": {"1"}, "page": {strconv.Itoa(page)}, "pagesize": {strconv.Itoa(kgDetailPageSize)}}
	root, err := k.kgGet(ctx, "m.kugou.com", "/schain/transfer", params)
	if err != nil {
		return model.Collection{}, err
	}
	info := kgObjectAt(root, "info")
	if root["list"] == nil || string(root["list"]) == "null" {
		if kgNumber(info, "uid") != 0 && kgNumber(info, "listid") != 0 && kgString(info, "sign") != "" {
			return k.kgLegacySharedPlaylist(ctx, raw, params, info, offset)
		}
		for _, global := range []string{kgString(root, "global_collection_id"), kgString(info, "global_specialid", "global_collection_id")} {
			if playlistsource.ValidKugouGlobalID(global) {
				return k.kgGlobalPlaylist(ctx, raw, global, offset)
			}
		}
		return model.Collection{}, kgRemoteError{}
	}
	total, valid := kgCount(root, "total")
	if !valid {
		total, valid = kgCount(info, "count")
	}
	rows, ok := kgRows(root["list"])
	if !ok || !valid || len(rows) != min(kgDetailPageSize, max(0, total-offset)) {
		return model.Collection{}, kgRemoteError{}
	}
	if got, present := kgCount(root, "page"); present && got != page {
		return model.Collection{}, kgRemoteError{}
	}
	return k.kgSharedPage(raw, info, rows, total, offset)
}

func (k *KG) kgLegacySharedPlaylist(ctx context.Context, raw string, params url.Values, share kgObject, offset int) (model.Collection, error) {
	uid, listID := kgNumber(share, "uid"), kgNumber(share, "listid")
	// 旧分享链返回该公开链接的查询参数，仅传给固定的同平台 HTTPS 端点。
	for _, key := range []string{"chl", "uid", "token", "listid", "sharetime", "_t", "sign", "type", "from", "global_collection_id", "share_type"} {
		if value := kgString(share, key); value != "" {
			params.Set(key, value)
		} else if value, valid := kgInteger(share, key); valid {
			params.Set(key, strconv.FormatInt(value, 10))
		}
	}
	root, err := k.kgGet(ctx, "m3ws.kugou.com", "/zlist/list", params)
	if err != nil {
		return model.Collection{}, err
	}
	var info kgObject
	if rows, ok := kgRows(root["info"]); ok && len(rows) == 1 {
		info = rows[0]
	} else {
		info = kgObjectAt(kgObjectAt(root, "info"), "0")
	}
	list := kgObjectAt(root, "list")
	rows, ok := kgRows(list["info"])
	total, valid := kgCount(info, "count")
	listCount, hasCount := kgCount(list, "count")
	gotPage, hasPage := kgCount(list, "page")
	size, hasSize := kgCount(list, "pagesize")
	if !valid || !hasCount || total != listCount || !hasPage || strconv.Itoa(gotPage) != params.Get("page") ||
		!hasSize || size != kgDetailPageSize || !ok || len(rows) != min(kgDetailPageSize, max(0, total-offset)) ||
		kgNumber(list, "userid") != uid || kgNumber(list, "listid") != listID {
		return model.Collection{}, kgRemoteError{}
	}
	for _, row := range rows {
		row["filename"] = row["name"]
		row["filesize"] = row["size"]
		row["duration"] = json.RawMessage(strconv.FormatInt(kgNumber(row, "timelen")/1000, 10))
	}
	return k.kgSharedPage(raw, info, rows, total, offset)
}

func (k *KG) kgSharedPage(raw string, info kgObject, rows []kgObject, total, offset int) (model.Collection, error) {
	title := kgText(kgString(info, "name", "specialname"), 200)
	if title == "" {
		return model.Collection{}, kgRemoteError{}
	}
	tracks, err := k.cachedTracks(rows, kgDetailPageSize)
	if err != nil {
		return model.Collection{}, err
	}
	out := model.Collection{ID: raw, ProviderID: "kg", Title: title, Category: "歌单", Tracks: tracks, TrackCount: total,
		Artist:      kgText(kgString(info, "list_create_username", "username", "nickname"), 200),
		Description: kgText(kgString(info, "intro"), 1000), CoverURL: kgCover(kgString(info, "pic", "img", "imgurl"))}
	if next := offset + len(rows); next < total {
		out.NextOffset = next
	}
	return out, nil
}
