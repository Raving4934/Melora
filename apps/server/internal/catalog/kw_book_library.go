package catalog

import (
	"context"
	"encoding/json"
	"net/http"
	"net/url"
	"regexp"
	"strconv"

	"melora/internal/model"
)

const (
	kwBookLibraryHost     = "tingshu.kuwo.cn"
	kwBookLibraryPath     = "/v2/api/search/filter/kw/"
	kwBookLibraryPageSize = 20
)

var (
	kwLibraryCategory = regexp.MustCompile(`^(0|[1-9][0-9]{0,9})$`)
	kwLibrarySort     = regexp.MustCompile(`^[A-Za-z][A-Za-z0-9_-]{0,31}$`)
)

type BookLibraryPage struct {
	Items    []model.Collection `json:"items"`
	Page     int                `json:"page"`
	PageSize int                `json:"pageSize"`
	Total    int                `json:"total"`
	HasMore  bool               `json:"hasMore"`
}

type bookLibraryAdapter interface {
	BookLibraryCategories(context.Context) ([]BookRankTag, error)
	BookLibrarySorts(context.Context, string) ([]BookRankTag, error)
	BookLibraryAlbums(context.Context, string, string, int) (BookLibraryPage, error)
}

var _ bookLibraryAdapter = (*KW)(nil)

func (k *KW) kwLibraryRead(ctx context.Context, path string, params url.Values) (json.RawMessage, error) {
	if params == nil {
		params = url.Values{}
	}
	params.Set("categoryId", "2")
	params.Set("appType", "1")
	params.Set("loginUid", "0")
	params.Set("loginSid", "0")
	response, err := k.kwGet(ctx, kwBookLibraryHost, kwBookLibraryPath+path, params)
	if err != nil {
		return nil, err
	}
	if code, _ := kwCount(response, "code"); code == http.StatusTooManyRequests {
		// 酷沃也会通过 HTTP 200 的业务码限流，后续其它书库页服从同一目录主机冷却。
		if client, ok := k.http.(*guardedClient); ok {
			client.limits.block(kwBookLibraryHost, catalogDefaultCooldown)
		}
		return nil, &RateLimitError{RetryAfter: catalogDefaultCooldown, Upstream: true}
	}
	if err := kwStatus(response, "code"); err != nil {
		return nil, err
	}
	return response["data"], nil
}

func kwLibraryText(row kwObject, key string, limit int) string {
	var value string
	if json.Unmarshal(row[key], &value) != nil || value == "null" {
		return ""
	}
	return kwClean(value, limit)
}

func kwLibraryOptions(data json.RawMessage, categories bool) ([]BookRankTag, error) {
	var rows []kwObject
	if json.Unmarshal(data, &rows) != nil || len(rows) == 0 || len(rows) > 4096 {
		return nil, kwErrUnavailable
	}
	options := make([]BookRankTag, 0, len(rows)+1)
	seen := make(map[string]bool, len(rows)+1)
	if categories {
		options = append(options, BookRankTag{ID: "0", Name: "全部"})
		seen["0"] = true
	}
	initial := len(options)
	for _, row := range rows {
		var id string
		var valid bool
		if categories {
			count, ok := kwDecimal(kwText(row, "id"))
			id = strconv.FormatInt(count, 10)
			valid = ok && kwLibraryCategory.MatchString(id)
		} else {
			id = kwLibraryText(row, "tag", 64)
			valid = kwLibrarySort.MatchString(id)
		}
		name := kwLibraryText(row, "name", 200)
		if !valid || name == "" {
			return nil, kwErrUnavailable
		}
		if !seen[id] {
			seen[id] = true
			options = append(options, BookRankTag{ID: id, Name: name})
		}
	}
	if len(options) == initial {
		return nil, kwErrUnavailable
	}
	return options, nil
}

func (k *KW) BookLibraryCategories(ctx context.Context) ([]BookRankTag, error) {
	return cachedBookPage(ctx, k.bookPages, "library/categories", kwBookOptionsTTL, func(ctx context.Context) ([]BookRankTag, error) {
		data, err := k.kwLibraryRead(ctx, "classify", nil)
		if err != nil {
			return nil, err
		}
		return kwLibraryOptions(data, true)
	})
}

func (k *KW) BookLibrarySorts(ctx context.Context, category string) ([]BookRankTag, error) {
	if category == "" {
		category = "0"
	}
	if !kwLibraryCategory.MatchString(category) {
		return nil, ErrInput
	}
	return cachedBookPage(ctx, k.bookPages, "library/sorts/"+category, kwBookOptionsTTL, func(ctx context.Context) ([]BookRankTag, error) {
		data, err := k.kwLibraryRead(ctx, "list", url.Values{"classifyId": {category}})
		if err != nil {
			return nil, err
		}
		var options kwObject
		if json.Unmarshal(data, &options) != nil {
			return nil, kwErrUnavailable
		}
		return kwLibraryOptions(options["sortFilter"], false)
	})
}

func (k *KW) BookLibraryAlbums(ctx context.Context, category, order string, page int) (BookLibraryPage, error) {
	if category == "" {
		category = "0"
	}
	if order == "" {
		order = "tsScore"
	}
	if !kwLibraryCategory.MatchString(category) || !kwLibrarySort.MatchString(order) || !kwPageValid(page) {
		return BookLibraryPage{}, ErrInput
	}
	pageID := strconv.Itoa(page)
	return cachedBookPage(ctx, k.bookPages, "library/albums/"+category+"/"+order+"/"+pageID, kwBookPageTTL, func(ctx context.Context) (BookLibraryPage, error) {
		data, err := k.kwLibraryRead(ctx, "albums", url.Values{
			"classifyId": {category}, "filterType": {""}, "sortType": {order},
			"rn": {strconv.Itoa(kwBookLibraryPageSize)}, "pn": {pageID},
		})
		if err != nil {
			return BookLibraryPage{}, err
		}
		return k.kwLibraryAlbumPage(data, page)
	})
}

func (k *KW) kwLibraryAlbumPage(data json.RawMessage, page int) (BookLibraryPage, error) {
	var payload kwObject
	if json.Unmarshal(data, &payload) != nil {
		return BookLibraryPage{}, kwErrUnavailable
	}
	var rows []json.RawMessage
	total, valid := kwCount(payload, "total")
	offset := (page - 1) * kwBookLibraryPageSize
	if !valid || json.Unmarshal(payload["data"], &rows) != nil || rows == nil ||
		!kwBookPageConsistent(total, offset, kwBookLibraryPageSize, len(rows)) ||
		!kwPageMatches(payload, page, "pn") || !kwPageMatches(payload, kwBookLibraryPageSize, "rn") {
		return BookLibraryPage{}, kwErrUnavailable
	}
	items := make([]model.Collection, 0, len(rows))
	seen := make(map[string]bool, len(rows))
	visible := 0
	for _, record := range rows {
		var row kwObject
		if json.Unmarshal(record, &row) != nil {
			visible++
			continue
		}
		blocked, _ := kwCount(row, "isBlock")
		online, known := kwCount(row, "online")
		if blocked > 0 || known && online == 0 {
			continue
		}
		visible++
		rid, ok := kwRemoteID(kwText(row, "albumId"))
		title := kwLibraryText(row, "albumName", 200)
		if !ok || title == "" || seen[rid] {
			continue
		}
		seen[rid] = true
		cover := kwBookCover(row, "coverImg")
		if cover == "" {
			cover = kwPicture(kwText(row, "coverImg"), "https://img1.kuwo.cn/star/albumcover/")
		}
		count, _ := kwCount(row, "songTotal")
		item := model.Collection{
			ID: "kw:book_album_" + rid, ProviderID: "kw", Category: "有声专辑", Title: title,
			Artist: kwLibraryText(row, "artistName", 200), Description: kwLibraryText(row, "title", 1000),
			CoverURL: cover, TrackCount: count, PlayCount: rawPlayCount(row, "playCnt"),
		}
		k.rememberBook(item.ID)
		items = append(items, item)
	}
	if visible > 0 && len(items) == 0 {
		return BookLibraryPage{}, kwErrUnavailable
	}
	return BookLibraryPage{
		Items: items, Page: page, PageSize: kwBookLibraryPageSize, Total: total,
		HasMore: page < kwMaxPage && offset+len(rows) < total,
	}, nil
}
