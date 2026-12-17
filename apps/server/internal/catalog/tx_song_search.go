package catalog

import (
	"context"
	"encoding/json"
	"errors"
	"net/url"
	"strconv"
	"time"
)

const txSongSearchURL = "https://c.y.qq.com/soso/fcgi-bin/client_search_cp"

type txSongSearchKey struct {
	query string
	page  int
}

type txWebSong struct {
	ID         json.Number `json:"songid"`
	MID        string      `json:"songmid"`
	Name       string      `json:"songname"`
	AlbumID    json.Number `json:"albumid"`
	AlbumMID   string      `json:"albummid"`
	AlbumName  string      `json:"albumname"`
	Singer     []txSinger  `json:"singer"`
	Interval   int         `json:"interval"`
	Published  json.Number `json:"pubtime"`
	MediaMID   string      `json:"media_mid"`
	MediaAlias string      `json:"strMediaMid"`
	Size128    any         `json:"size128"`
	Size320    any         `json:"size320"`
	SizeFLAC   any         `json:"sizeflac"`
	SizeHR     any         `json:"size_hires"`
}

func (web txWebSong) song() txSong {
	song := txSong{ID: web.ID, MID: web.MID, Name: web.Name, Interval: web.Interval, Singer: web.Singer}
	if stamp := txNumber(web.Published); stamp > 0 && stamp < 1<<34 {
		song.Published = json.RawMessage(time.Unix(stamp, 0).UTC().Add(8 * time.Hour).Format("2006"))
	}
	song.Album.ID, song.Album.MID, song.Album.Name = web.AlbumID, web.AlbumMID, web.AlbumName
	song.File.MediaMID = web.MediaMID
	if !txMID(song.File.MediaMID) {
		song.File.MediaMID = web.MediaAlias
	}
	song.File.Size128, song.File.Size320, song.File.SizeFLAC, song.File.SizeHR = web.Size128, web.Size320, web.SizeFLAC, web.SizeHR
	return song
}

func (q *TX) searchSongs(ctx context.Context, query string, page int) (SearchResult, error) {
	result, err := q.search.load(ctx, txSongSearchKey{query: query, page: page}, func(ctx context.Context) (SearchResult, error) {
		ctx, cancel := context.WithTimeout(ctx, 9*time.Second)
		defer cancel()
		web, cancelWeb := context.WithTimeout(ctx, 4*time.Second)
		pageResult, err := q.fetchSongSearchPage(web, query, page)
		cancelWeb()
		var remote txRemoteError
		if ctx.Err() == nil && (errors.Is(err, context.DeadlineExceeded) || errors.As(err, &remote) && remote.transient) {
			// 仅在公开网页目录网络或 5xx 故障时，使用现有的公开目录 RPC。
			return q.searchRPC(ctx, query, "track", page, 0)
		}
		return pageResult, err
	})
	if err != nil {
		if ctx.Err() != nil {
			return txEmptySearch(page), txRemoteError{cause: ctx.Err()}
		}
		return txEmptySearch(page), err
	}
	return result, nil
}

// QQ 网页匿名歌曲目录独立于歌手、专辑和歌单 RPC。单搜和聚合使用相同参数与缓存。
func (q *TX) fetchSongSearchPage(ctx context.Context, query string, page int) (SearchResult, error) {
	out := txEmptySearch(page)
	params := url.Values{
		"w": {query}, "p": {strconv.Itoa(page)}, "n": {strconv.Itoa(txPageSize)},
		"format": {"json"}, "inCharset": {"utf8"}, "outCharset": {"utf-8"},
	}
	headers := txHeaders()
	headers.Set("Cache-Control", "no-store")
	raw, err := q.txRequest(ctx, txSongSearchURL+"?"+params.Encode(), headers)
	if err != nil {
		return out, err
	}
	var body struct {
		Code    *int
		Subcode *int
		Retcode *int
		Data    struct {
			Song struct {
				List    []json.RawMessage `json:"list"`
				Total   *int              `json:"totalnum"`
				Current *int              `json:"curpage"`
			}
		}
	}
	if json.Unmarshal(raw, &body) != nil || body.Code == nil {
		return out, txUnavailable
	}
	if *body.Code != 0 || body.Subcode != nil && *body.Subcode != 0 || body.Retcode != nil && *body.Retcode != 0 {
		return out, txRemoteError{code: "upstream_rejected"}
	}
	data := body.Data.Song
	if data.List == nil || data.Total == nil || *data.Total < 0 || data.Current == nil || *data.Current != page {
		return out, txUnavailable
	}
	songs := make([]txSong, 0, min(len(data.List), txPageSize))
	for _, item := range data.List {
		var row txWebSong
		if json.Unmarshal(item, &row) == nil {
			songs = append(songs, row.song())
		}
	}
	out.Tracks, err = q.cachedTracks(songs, txPageSize)
	if err != nil || len(out.Tracks) == 0 && (len(data.List) > 0 || (page-1)*txPageSize < *data.Total) {
		return txEmptySearch(page), txUnavailable
	}
	out.Total = max(txCount(*data.Total), len(out.Tracks))
	return out, nil
}
