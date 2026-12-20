package catalog

import (
	"context"
	"encoding/json"
	"errors"
	"net/http"
	"net/url"
	"regexp"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"

	"melora/internal/model"
)

// KW听书目录只读取公开橱窗与专辑章节；音频直链仍由 LX 音源解析。
// 上游把有声内容和普通单曲混在同一 RID 空间，这里不把它伪装成音乐专辑或新歌。
const (
	kwBookAlbumPageSize  = 100
	kwBookRankPageSize   = 50
	kwBookItemLimit      = 30
	kwBookSectionLimit   = 30
	kwBookTagLimit       = 32
	kwBookVerifyPageSize = 50
	kwBookPageTTL        = 15 * time.Minute
	kwBookOptionsTTL     = 24 * time.Hour
	kwBookUnavailableTTL = 30 * time.Minute
)

var (
	ErrBookAlbumMissing    error = bookAlbumMissingError{}
	ErrBookAlbumRestricted       = errors.New("受版权限制，该专辑仅限酷我音乐客户端收听")
)

type bookAlbumMissingError struct{}

func (bookAlbumMissingError) Error() string { return "酷我已无法提供此专辑" }
func (bookAlbumMissingError) Unwrap() error { return ErrNotFound }

// KW听书当前只保留小说专区；评书与儿童专区不再展示。
var kwBookChannels = []struct {
	ID    string
	Title string
}{
	{"18", "小说"},
}

// KW听书榜单当前展示的分类；顺序固定，内容来自 album/bang/tagList。
var kwBookRankIDs = []string{"13", "20", "1", "14", "15"}

type BookSection struct {
	ID    string             `json:"id"`
	Title string             `json:"title"`
	Items []model.Collection `json:"items"`
}
type BookChannel struct {
	ID       string        `json:"id"`
	Title    string        `json:"title"`
	Sections []BookSection `json:"sections"`
}
type BookRankTag struct {
	ID   string `json:"id"`
	Name string `json:"name"`
}
type BookRankTab struct {
	ID   string        `json:"id"`
	Name string        `json:"name"`
	Tags []BookRankTag `json:"tags"`
}
type BookHome struct {
	Channels []BookChannel `json:"channels"`
	Ranks    []BookRankTab `json:"ranks"`
}

// BookRankResult 是单个子榜的分页专辑列表；TagID 缺省时使用该榜第一个子榜。
type BookRankResult struct {
	Tab      BookRankTab        `json:"tab"`
	TagID    string             `json:"tagId"`
	Page     int                `json:"page"`
	PageSize int                `json:"pageSize"`
	Total    int                `json:"total"`
	Items    []model.Collection `json:"items"`
}

// BookAlbum 在专辑详情上追加章节分页；Collection.Tracks 只放当前页。
type BookAlbum struct {
	model.Collection
	Page     int `json:"page"`
	PageSize int `json:"pageSize"`
	Total    int `json:"total"`
}

// kwGetList 读取 JSON 数组响应；KW专区橱窗不是对象，不能复用 kwGet。
func (k *KW) kwGetList(ctx context.Context, host, path string, params url.Values) ([]kwObject, error) {
	headers := http.Header{"Accept": []string{"application/json"}, "Referer": []string{"https://www.kuwo.cn/"}}
	body, err := catalogRequest(ctx, k.http, http.MethodGet, "https://"+host+path+"?"+params.Encode(), headers, nil)
	if err != nil {
		return nil, catalogIssueError(err)
	}
	var response []kwObject
	if json.Unmarshal(body, &response) != nil || response == nil || len(response) > 64 {
		return nil, kwErrUnavailable
	}
	return response, nil
}

// BookHome 聚合固定听书专区橱窗与听书榜单；单个专区失败不拖垮整页。
// 上游请求并发执行，整页最坏等待一次目录超时而不是叠加。
func (k *KW) BookHome(ctx context.Context) (BookHome, error) {
	out := BookHome{Channels: []BookChannel{}, Ranks: []BookRankTab{}}
	channels := make([]BookChannel, len(kwBookChannels))
	found := make([]bool, len(kwBookChannels))
	var ranks []BookRankTab
	var rankErr error
	channelErrors := make([]error, len(kwBookChannels))
	var wg sync.WaitGroup
	for i, channel := range kwBookChannels {
		wg.Add(1)
		go func() {
			defer wg.Done()
			sections, err := cachedBookPage(ctx, k.bookPages, "gallery/"+channel.ID, kwBookPageTTL, func(ctx context.Context) ([]BookSection, error) {
				return k.bookChannelSections(ctx, channel.ID)
			})
			channelErrors[i] = err
			if err != nil || len(sections) == 0 {
				return
			}
			channels[i] = BookChannel{ID: "kw:book_" + channel.ID, Title: channel.Title, Sections: k.bookPages.availableSections(sections)}
			found[i] = true
		}()
	}
	wg.Add(1)
	go func() {
		defer wg.Done()
		ranks, rankErr = k.BookRanks(ctx)
	}()
	wg.Wait()
	for i := range channels {
		if found[i] {
			out.Channels = append(out.Channels, channels[i])
		}
	}
	if ranks != nil {
		out.Ranks = ranks
	}
	if len(out.Channels) == 0 && len(out.Ranks) == 0 {
		for _, cause := range append(channelErrors, rankErr) {
			if _, limited := CatalogRateLimit(cause); limited {
				return out, cause
			}
		}
		return out, kwErrUnavailable
	}
	return out, nil
}

func (k *KW) bookChannelSections(ctx context.Context, channelID string) ([]BookSection, error) {
	rows, err := k.kwGetList(ctx, "mobileinterfaces.kuwo.cn", "/er.s", url.Values{
		"type": {"get_pc_qz_data"}, "f": {"web"}, "id": {channelID}, "prod": {"pc"}, "ver": {"1"},
	})
	if err != nil {
		return nil, err
	}
	sections := []BookSection{}
	seen := map[string]bool{}
	for _, row := range rows {
		title := kwClean(kwText(row, "label"), 100)
		items, err := kwObjects(row, "list")
		if err != nil || title == "" || len(items) == 0 {
			continue
		}
		section := BookSection{Title: title, Items: []model.Collection{}}
		for _, item := range items {
			// 专区混合了多种对象，只有 digest=13 表示有声专辑。
			if kwText(item, "digest") != "13" {
				continue
			}
			collection, ok := kwBookItem(item, "img", "pic")
			if !ok || seen[collection.ID] {
				continue
			}
			seen[collection.ID] = true
			k.rememberBook(collection.ID)
			section.Items = append(section.Items, collection)
			if len(section.Items) == kwBookItemLimit {
				break
			}
		}
		if len(section.Items) == 0 {
			continue
		}
		section.ID = "kw:book_" + channelID + "_" + strconv.Itoa(len(sections)+1)
		sections = append(sections, section)
		if len(sections) == kwBookSectionLimit {
			break
		}
	}
	if len(sections) == 0 {
		return nil, kwErrUnavailable
	}
	return sections, nil
}

// 部分旧专区返回固定分片的 81 端口地址，标准 HTTPS CDN 仍使用相同的封面路径。
var kwLegacyBookCover = regexp.MustCompile(`(?i)^(?:http:)?//img([1-4])\.kwcdn\.kuwo\.cn:81(/star/albumcover/[\w/-]+\.(?:jpe?g|png|webp))$`)

func kwBookCover(row kwObject, keys ...string) string {
	for _, key := range keys {
		raw := kwText(row, key)
		if raw == "" {
			continue
		}
		if m := kwLegacyBookCover.FindStringSubmatch(raw); m != nil {
			raw = "https://img" + m[1] + ".kuwo.cn" + m[2]
		}
		if cover := kwImage(raw); cover != "" {
			return cover
		}
	}
	return ""
}

// BookRanks 读取听书排行榜分类与子榜；只保留固定白名单，顺序稳定。
func (k *KW) BookRanks(ctx context.Context) ([]BookRankTab, error) {
	return cachedBookPage(ctx, k.bookPages, "tabs", kwBookOptionsTTL, k.readBookRanks)
}

func (k *KW) readBookRanks(ctx context.Context) ([]BookRankTab, error) {
	response, err := k.kwGet(ctx, "wapi.kuwo.cn", "/openapi/v1/album/bang/tagList", nil)
	if err != nil {
		return nil, err
	}
	if err = kwCheckError(response); err != nil {
		return nil, err
	}
	if err = kwStatus(response, "code"); err != nil {
		return nil, err
	}
	ranks := kwBookRanks(response)
	if len(ranks) == 0 {
		return nil, kwErrUnavailable
	}
	return ranks, nil
}

// kwBookRanks 只解析白名单内的榜，并跳过 isShow=0 的子榜和重复子榜。
func kwBookRanks(response kwObject) []BookRankTab {
	data, err := kwChild(response, "data")
	if err != nil {
		return nil
	}
	rows, err := kwObjects(data, "list")
	if err != nil {
		return nil
	}
	index := map[string]kwObject{}
	for _, row := range rows {
		if id, ok := kwRemoteID(kwText(row, "id")); ok {
			index[id] = row
		}
	}
	out := []BookRankTab{}
	for _, id := range kwBookRankIDs {
		row, ok := index[id]
		if !ok {
			continue
		}
		name := kwClean(kwText(row, "name"), 100)
		if name == "" {
			continue
		}
		tags := []BookRankTag{}
		seen := map[string]bool{}
		tagRows, err := kwObjects(row, "tagList")
		if err != nil {
			continue
		}
		for _, tag := range tagRows {
			tagID, ok := kwRemoteID(kwText(tag, "id"))
			if !ok || seen[tagID] {
				continue
			}
			tagName := kwClean(kwText(tag, "name"), 100)
			if tagName == "" {
				continue
			}
			if show, ok := kwCount(tag, "isShow"); ok && show == 0 {
				continue
			}
			seen[tagID] = true
			tags = append(tags, BookRankTag{ID: tagID, Name: tagName})
			if len(tags) == kwBookTagLimit {
				break
			}
		}
		if len(tags) == 0 {
			continue
		}
		out = append(out, BookRankTab{ID: id, Name: name, Tags: tags})
	}
	return out
}

// kwBookPageConsistent 严格核对固定页大小接口的原始行数。非末页必须填满，
// 末页必须等于剩余条目数；超过末页时只接受空列表。
func kwBookPageConsistent(total, offset, pageSize, rawCount int) bool {
	if total < 0 || offset < 0 || pageSize <= 0 || rawCount < 0 {
		return false
	}
	if offset >= total {
		return rawCount == 0
	}
	expected := min(pageSize, total-offset)
	return rawCount == expected
}

// BookRank 读取单个子榜的专辑分页。tagID 缺省取该榜第一个子榜。
func (k *KW) BookRank(ctx context.Context, tabID, tagID string, page int) (BookRankResult, error) {
	out := BookRankResult{Page: page, PageSize: kwBookRankPageSize}
	tab, ok := kwRemoteID(tabID)
	if !ok {
		return out, ErrNotFound
	}
	if page < 1 || page > kwMaxPage {
		return out, ErrInput
	}
	ranks, err := k.BookRanks(ctx)
	if err != nil {
		return out, err
	}
	var meta *BookRankTab
	for i := range ranks {
		if ranks[i].ID == tab {
			meta = &ranks[i]
			break
		}
	}
	if meta == nil {
		return out, ErrNotFound
	}
	tag := meta.Tags[0].ID
	if tagID != "" {
		if tag, ok = kwRemoteID(tagID); !ok {
			return out, ErrNotFound
		}
		match := false
		for _, item := range meta.Tags {
			if item.ID == tag {
				match = true
				break
			}
		}
		if !match {
			return out, ErrNotFound
		}
	}
	return cachedBookPage(ctx, k.bookPages, "rank/"+tab+"/"+tag+"/"+strconv.Itoa(page), kwBookPageTTL, func(ctx context.Context) (BookRankResult, error) {
		return k.readBookRank(ctx, *meta, tag, page)
	})
}
func (k *KW) readBookRank(ctx context.Context, meta BookRankTab, tag string, page int) (BookRankResult, error) {
	out := BookRankResult{Page: page, PageSize: kwBookRankPageSize}
	tab := meta.ID
	response, err := k.kwGet(ctx, "wapi.kuwo.cn", "/openapi/v1/album/bang/dataList", url.Values{
		"tabId": {tab}, "tagId": {tag}, "pn": {strconv.Itoa(page)}, "rn": {strconv.Itoa(kwBookRankPageSize)},
	})
	if err != nil {
		return out, err
	}
	if err = kwCheckError(response); err != nil {
		return out, err
	}
	if err = kwStatus(response, "code"); err != nil {
		return out, err
	}
	data, err := kwChild(response, "data")
	if err != nil {
		return out, err
	}
	total, ok := kwCount(data, "total")
	if !ok {
		return out, kwErrUnavailable
	}
	rows, err := kwObjects(data, "list")
	if err != nil {
		return out, err
	}
	// 榜单声明每页 50 项；上游给更多时按异常响应拒绝，不静默截断。
	if len(rows) > kwBookRankPageSize {
		return out, kwErrUnavailable
	}
	if !kwBookPageConsistent(total, (page-1)*kwBookRankPageSize, kwBookRankPageSize, len(rows)) || !kwPageMatches(data, page, "pn") {
		return out, kwErrUnavailable
	}
	items := []model.Collection{}
	seen := map[string]bool{}
	for _, row := range rows {
		item, ok := kwBookItem(row, "pic", "img")
		if !ok || seen[item.ID] {
			continue
		}
		seen[item.ID] = true
		k.rememberBook(item.ID)
		items = append(items, item)
	}
	if len(rows) > 0 && len(items) == 0 {
		return out, kwErrUnavailable
	}
	out.Tab = meta
	out.TagID = tag
	out.Total = total
	out.Items = items
	return out, nil
}

func kwBookItem(row kwObject, coverKeys ...string) (model.Collection, bool) {
	id, ok := kwRemoteID(kwText(row, "id", "albumid"))
	if !ok {
		return model.Collection{}, false
	}
	title := kwClean(kwText(row, "name"), 200)
	if title == "" {
		return model.Collection{}, false
	}
	item := model.Collection{
		ID: "kw:book_album_" + id, ProviderID: "kw", Title: title,
		Artist:      kwClean(kwText(row, "artist"), 200),
		Description: kwClean(kwText(row, "desc"), 500),
		CoverURL:    kwBookCover(row, coverKeys...),
		Category:    "有声专辑",
	}
	if n, ok := kwCount(row, "musicnum"); ok {
		item.TrackCount = n
	}
	if n, err := strconv.ParseInt(kwText(row, "listencnt"), 10, 64); err == nil && n >= 0 {
		item.PlayCount = &n
	}
	return item, true
}

// BookAlbum 读取有声专辑的章节分页，并缓存已经确认的章节播放参数。
// 已核验书目复用分类。陌生链接须用长音频检索确认该专辑确实属于有声目录，
// 防止伪造 ID 或历史链接把普通音乐专辑标记成有声专辑。
func (k *KW) BookAlbum(ctx context.Context, raw string, page int) (BookAlbum, error) {
	out := BookAlbum{Page: page, PageSize: kwBookAlbumPageSize}
	rid, err := kwParseID(raw, "book_album_")
	if err != nil {
		return out, err
	}
	if page < 1 || page > kwMaxPage {
		return out, ErrInput
	}
	if err = ctx.Err(); err != nil {
		return out, err
	}
	if err = k.bookPages.albumUnavailable(raw); err != nil {
		return out, err
	}
	return cachedBookPage(ctx, k.bookPages, "album/"+rid+"/"+strconv.Itoa(page), kwBookPageTTL, func(ctx context.Context) (BookAlbum, error) {
		return k.readBookAlbum(ctx, raw, rid, page)
	})
}
func (k *KW) readBookAlbum(ctx context.Context, raw, rid string, page int) (BookAlbum, error) {
	out := BookAlbum{Page: page, PageSize: kwBookAlbumPageSize}
	response, err := k.kwGet(ctx, "wapi.kuwo.cn", "/api/www/album/albumInfo", url.Values{
		"albumId": {rid}, "pn": {strconv.Itoa(page)}, "rn": {strconv.Itoa(kwBookAlbumPageSize)}, "httpsStatus": {"1"},
	})
	if err != nil {
		return out, err
	}
	if err = kwBookAlbumUnavailable(response, rid); err != nil {
		// 酷我对超出末页的请求也会返回「没有此专辑」。
		if err == ErrBookAlbumMissing && page != 1 {
			return out, ErrNotFound
		}
		k.bookPages.rememberUnavailable(raw, err)
		return out, err
	}
	if err = kwCheckError(response); err != nil {
		return out, err
	}
	if err = kwStatus(response, "code"); err != nil {
		return out, err
	}
	data, err := kwChild(response, "data")
	if err != nil {
		return out, err
	}
	actual, ok := kwRemoteID(kwText(data, "albumid", "albumId"))
	if !ok || actual != rid {
		return out, ErrNotFound
	}
	title := kwClean(kwText(data, "album"), 200)
	if title == "" {
		return out, kwErrUnavailable
	}
	total, ok := kwCount(data, "total")
	if !ok {
		return out, kwErrUnavailable
	}
	rows, err := kwObjects(data, "musicList")
	if err != nil {
		return out, err
	}
	// 章节同样声明每页 100 条；多余行或与 total/page 不一致的响应按异常拒绝。
	if len(rows) > kwBookAlbumPageSize {
		return out, kwErrUnavailable
	}
	if !kwBookPageConsistent(total, (page-1)*kwBookAlbumPageSize, kwBookAlbumPageSize, len(rows)) || !kwPageMatches(data, page, "pn", "PN") {
		return out, kwErrUnavailable
	}
	if _, err := k.books.load(ctx, raw, func(ctx context.Context) (bool, error) {
		err := k.kwBookAlbumClassified(ctx, rid, title)
		return err == nil, err
	}); err != nil {
		return out, err
	}
	tracks, err := k.cachedTracks(rows, kwBookAlbumPageSize, rid)
	if err != nil {
		return out, err
	}
	out.Collection = model.Collection{
		ID: raw, ProviderID: "kw", Title: title,
		Artist:      kwClean(kwText(data, "artist"), 200),
		Description: kwClean(kwText(data, "albuminfo"), 2000),
		CoverURL:    kwBookCover(data, "pic", "albumpic", "img"),
		TrackCount:  total,
		PlayCount:   rawPlayCount(data, "playCnt", "playcnt", "playnum"),
		Category:    "有声专辑",
		Tracks:      tracks,
	}
	out.Total = total
	return out, nil
}

func kwBookAlbumUnavailable(response kwObject, rid string) error {
	code, message := kwText(response, "code"), kwText(response, "msg")
	var reason error
	switch {
	case code == "-1" && message == "没有此专辑":
		reason = ErrBookAlbumMissing
	case code == "2001" && strings.Contains(message, "版权") && strings.Contains(message, "仅限") && strings.Contains(message, "酷我"):
		reason = ErrBookAlbumRestricted
	default:
		return nil
	}
	// 版权限制响应也可能返回 musicList。若提供了专辑 ID，必须与请求相符。
	data, _ := kwChild(response, "data")
	if id := kwText(data, "albumid", "albumId"); id != "" {
		if actual, valid := kwRemoteID(id); !valid || actual != rid {
			return nil
		}
	}
	return reason
}

// 仅接受平台返回的有声专区、听书榜单及长音频检索结果。用户输入的书名、ID 和历史记录不能授予此标记。
func (k *KW) rememberBook(id string) {
	k.books.mu.Lock()
	defer k.books.mu.Unlock()
	k.books.values.put(id, true, 1)
}

// kwBookAlbumClassified 用长音频过滤检索同名专辑。搜完整段仍没有同一 ID 才能确认不存在。
func (k *KW) kwBookAlbumClassified(ctx context.Context, rid, title string) error {
	seen := map[string]struct{}{}
	var expectedTotal int
	incomplete := false
	for page := range kwMaxPage {
		response, err := k.kwSearchPage(ctx, title, "album", page, kwBookVerifyPageSize, true)
		if err != nil {
			return err
		}
		total, ok := kwCount(response, "total", "TOTAL")
		rows, err := kwObjects(response, "albumlist")
		offset := page * kwBookVerifyPageSize
		if err != nil || !ok || page > 0 && total != expectedTotal || !kwPageMatches(response, page, "pn", "PN") ||
			!kwBookPageConsistent(total, offset, kwBookVerifyPageSize, len(rows)) {
			return kwErrUnavailable
		}
		expectedTotal = total
		for _, row := range rows {
			id, valid := kwRemoteID(kwText(row, "albumid", "id"))
			if _, repeated := seen[id]; !valid || repeated {
				incomplete = true
				continue
			}
			if id == rid {
				return nil
			}
			seen[id] = struct{}{}
		}
		if offset+len(rows) >= total {
			if incomplete {
				return kwErrUnavailable
			}
			return ErrNotFound
		}
	}
	return kwErrUnavailable
}

// 仅复用已通过分页和类型校验的公开书目。缓存保存不可变的 JSON，
// 防止 API 写入播放能力或调用者修改切片时污染其他设备。
type kwBookSnapshot struct {
	freshUntil time.Time
	data       []byte
}
type kwBookPages struct {
	*sharedCache[string, kwBookSnapshot]
	unavailable *boundedLRU[string, error]
}

func newKWBookPages(now func() time.Time) *kwBookPages {
	return &kwBookPages{
		sharedCache: newSharedCache[string](now, 48*time.Hour, 128, 8<<20, func(v kwBookSnapshot) int { return len(v.data) }),
		unavailable: newBoundedLRU[string, error](now, kwBookUnavailableTTL, 1024, 1024),
	}
}

func (c *kwBookPages) albumUnavailable(id string) error {
	c.mu.Lock()
	defer c.mu.Unlock()
	err, _ := c.unavailable.get(id)
	return err
}

func (c *kwBookPages) rememberUnavailable(id string, err error) {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.unavailable.put(id, err, 1)
}

// 橱窗经过反序列化后才过滤。保留缓存中的原始书目和顺序，以便限制解除后恢复展示。
func (c *kwBookPages) availableSections(sections []BookSection) []BookSection {
	c.mu.Lock()
	defer c.mu.Unlock()
	for i := range sections {
		sections[i].Items = slices.DeleteFunc(sections[i].Items, func(item model.Collection) bool {
			_, unavailable := c.unavailable.get(item.ID)
			return unavailable
		})
	}
	return slices.DeleteFunc(sections, func(section BookSection) bool { return len(section.Items) == 0 })
}

func cachedBookPage[T any](ctx context.Context, c *kwBookPages, key string, ttl time.Duration, fetch func(context.Context) (T, error)) (T, error) {
	now := c.values.now
	snapshot, err := c.loadIfFresh(ctx, key, func(v kwBookSnapshot) bool {
		return now().Before(v.freshUntil)
	}, func(ctx context.Context, saved kwBookSnapshot) (kwBookSnapshot, error) {
		value, err := fetch(ctx)
		if err != nil {
			if _, limited := CatalogRateLimit(err); limited && now().Before(saved.freshUntil.Add(kwBookOptionsTTL)) {
				// 返回旧值且保留错误，让缓存知道这次读取没有续期。
				return saved, err
			}
			return kwBookSnapshot{}, err
		}
		data, err := json.Marshal(value)
		return kwBookSnapshot{freshUntil: now().Add(ttl), data: data}, err
	})
	var result T
	if len(snapshot.data) == 0 {
		return result, err
	}
	return result, json.Unmarshal(snapshot.data, &result)
}
