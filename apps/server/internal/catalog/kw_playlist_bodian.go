package catalog

import (
	"context"
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"time"

	"melora/internal/model"
	"melora/internal/playlistsource"
)

const (
	kwBodianHost     = "bd-api.kuwo.cn"
	kwBodianPageSize = 300
)

func (k *KW) bodianPlaylistData(ctx context.Context, path string, params url.Values) (kwObject, error) {
	var requestID [16]byte
	rand.Read(requestID[:])
	params.Set("reqId", hex.EncodeToString(requestID[:]))
	raw, err := catalogRequest(ctx, k.http, http.MethodGet, "https://"+kwBodianHost+path+"?"+params.Encode(), http.Header{"Plat": {"h5"}, "Accept": {"application/json"}}, nil)
	if err != nil {
		return nil, err
	}
	var response kwObject
	if json.Unmarshal(raw, &response) != nil {
		return nil, kwErrUnavailable
	}
	if err := k.kwBodyLimit(response, kwBodianHost); err != nil {
		return nil, err
	}
	if err := kwStatus(response, "code"); err != nil {
		return nil, err
	}
	return kwChild(response, "data")
}

func (k *KW) bodianPlaylist(ctx context.Context, raw string, offset int) (model.Collection, error) {
	if playlistsource.FromID(raw).ID != raw || offset < 0 || offset%kwBodianPageSize != 0 {
		return model.Collection{}, ErrInput
	}
	source, id, _ := strings.Cut(strings.TrimPrefix(raw, "kw:playlist_bodian_"), "_")
	ctx, cancel := context.WithTimeout(ctx, 9*time.Second)
	defer cancel()

	info, err := k.bodianPlaylistData(ctx, "/api/service/playlist/info/"+id, url.Values{"source": {source}})
	if err != nil {
		return model.Collection{}, err
	}
	title := kwClean(kwText(info, "name"), 200)
	count, valid := kwCount(info, "musicCount")
	private, privatePresent := kwCount(info, "isPrivate")
	if kwText(info, "id") != id || title == "" || !valid || !privatePresent || private != 0 {
		return model.Collection{}, kwErrUnavailable
	}
	out := model.Collection{ID: raw, ProviderID: "kw", Title: title, Category: "歌单", TrackCount: count, Tracks: []model.Track{},
		Artist: kwClean(kwText(info, "creatorName"), 200), Description: kwClean(kwText(info, "description"), 1000),
		CoverURL: kwImage(kwText(info, "pic")), PlayCount: rawPlayCount(info, "playNum")}
	if offset >= count {
		if offset == 0 {
			return out, nil
		}
		return model.Collection{}, ErrInput
	}

	page := offset/kwBodianPageSize + 1
	data, err := k.bodianPlaylistData(ctx, "/api/service/playlist/"+id+"/musicList", url.Values{
		"source": {source}, "pn": {strconv.Itoa(page)}, "rn": {strconv.Itoa(kwBodianPageSize)},
	})
	if err != nil {
		return model.Collection{}, err
	}
	total, valid := kwCount(data, "total")
	gotPage, hasPage := kwCount(data, "pageNum")
	pageSize, hasPageSize := kwCount(data, "pageSize")
	rows, err := kwObjects(data, "list")
	if err != nil || !valid || total != count || !hasPage || gotPage != page ||
		!hasPageSize || pageSize != kwBodianPageSize || len(rows) > min(kwBodianPageSize, count-offset) {
		return model.Collection{}, kwErrUnavailable
	}
	out.Tracks, err = k.cachedTracks(kwVisibleCollectionRows(rows), kwBodianPageSize, "")
	if err != nil {
		return model.Collection{}, err
	}
	// list 可能隐藏部分曲目，续读按原始页宽推进。调用者按总数验证完整性。
	if next := offset + kwBodianPageSize; next < count {
		out.NextOffset = next
	}
	if out.CoverURL == "" && len(out.Tracks) > 0 {
		out.CoverURL = out.Tracks[0].CoverURL
	}
	return out, nil
}
