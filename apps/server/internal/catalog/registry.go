package catalog

import (
	"context"
	"errors"
	"sort"
	"strings"
	"sync"
	"time"
	"unicode/utf8"

	"melora/internal/model"
)

var PlatformOrder = []string{"wy", "tx", "kw", "kg", "mg"}
var PlatformNames = map[string]string{"wy": "网抑云", "tx": "扣扣", "kw": "酷沃", "kg": "酷购", "mg": "米咕"}

type PartialError struct {
	Sources []string
	// 可选的原始平台失败原因，仅供安全分类；不改变既有 Error/Unwrap/IsPartial 语义。
	Causes map[string]error
}

func (e *PartialError) Error() string { return "部分音乐平台暂不可用" }
func (e *PartialError) Unwrap() error { return ErrUnavailable }

type Registry struct {
	metadata      metadataMemory
	metadataStore MetadataStore
	adapters      map[string]Adapter
	ids           []string
	lyricsCache   lyricsCache
	hotSearch     *sharedCache[string, []string]
}

func NewRegistry(adapters map[string]Adapter) *Registry {
	r := &Registry{adapters: map[string]Adapter{}, hotSearch: newHotSearchCache(time.Now)}
	for _, id := range PlatformOrder {
		if adapter := adapters[id]; adapter != nil {
			r.adapters[id] = adapter
			r.ids = append(r.ids, id)
		}
	}
	return r
}
func (r *Registry) IDs() []string { return append([]string(nil), r.ids...) }
func (r *Registry) Adapter(source string) (Adapter, error) {
	if source == "" {
		source = "wy"
	}
	if a := r.adapters[source]; a != nil {
		return a, nil
	}
	return nil, ErrInput
}
func (r *Registry) selected(source string) ([]string, error) {
	if source == "all" {
		if len(r.ids) == 0 {
			return nil, ErrUnavailable
		}
		return r.IDs(), nil
	}
	if source == "" {
		source = "wy"
	}
	if _, err := r.Adapter(source); err != nil {
		return nil, err
	}
	return []string{source}, nil
}
func (r *Registry) byID(id string) (Adapter, error) {
	source, local, ok := strings.Cut(id, ":")
	if !ok || local == "" || len(id) > 200 || strings.ContainsAny(local, "/\\\x00\r\n") {
		return nil, ErrNotFound
	}
	a, err := r.Adapter(source)
	if err != nil {
		return nil, ErrNotFound
	}
	return a, nil
}

// 榜单和歌单最多并行请求三个目录。
func fanout[T any](ctx context.Context, r *Registry, source string, call func(context.Context, Adapter) (T, error), keepPartial func(T) bool) ([]T, error) {
	ids, err := r.selected(source)
	if err != nil {
		return nil, err
	}
	return fanoutSources(ctx, r, ids, 3, func(ctx context.Context, _ string, a Adapter) (T, error) {
		return call(ctx, a)
	}, keepPartial)
}

// 聚合按平台注册顺序合并。搜索同时启动已选平台，各自使用完整的上游请求预算。
func fanoutSources[T any](ctx context.Context, r *Registry, ids []string, parallel int, call func(context.Context, string, Adapter) (T, error), keepPartial func(T) bool) ([]T, error) {
	ctx, cancel := context.WithTimeout(ctx, 11*time.Second)
	defer cancel()
	results := make([]T, len(ids))
	failures := make([]error, len(ids))
	sem := make(chan struct{}, parallel)
	var wg sync.WaitGroup
	for i, id := range ids {
		wg.Add(1)
		go func() {
			defer wg.Done()
			select {
			case sem <- struct{}{}:
				defer func() { <-sem }()
			case <-ctx.Done():
				failures[i] = ctx.Err()
				return
			}
			results[i], failures[i] = call(ctx, id, r.adapters[id])
		}()
	}
	wg.Wait()
	good := []T{}
	failed := []string{}
	causes := map[string]error{}
	for i, result := range results {
		if failures[i] != nil {
			failed = append(failed, ids[i])
			causes[ids[i]] = failures[i]
		}
		if failures[i] == nil || keepPartial != nil && keepPartial(result) {
			good = append(good, result)
		}
	}
	if len(failed) == 0 {
		return good, nil
	}
	if len(good) == 0 {
		if len(ids) == 1 {
			return nil, failures[0]
		}
		return nil, ErrUnavailable
	}
	return good, &PartialError{Sources: failed, Causes: causes}
}
func combine[T any](parts [][]T) []T {
	out := []T{}
	for _, part := range parts {
		out = append(out, part...)
	}
	return out
}
func (r *Registry) ChartsFor(ctx context.Context, source string) ([]model.Collection, error) {
	parts, err := fanout(ctx, r, source, func(ctx context.Context, a Adapter) ([]model.Collection, error) { return a.Charts(ctx) }, nil)
	return combine(parts), err
}
func (r *Registry) PlaylistsFor(ctx context.Context, source, category string, page int, order string) ([]model.Collection, bool, error) {
	if page < 1 || page > 50 || len(category) > 256 || !utf8.ValidString(category) {
		return nil, false, ErrInput
	}
	switch order {
	case "":
	case "hot", "new", "recommend", "hot_collect":
		sorted, ok := r.adapters[source].(interface {
			playlists(context.Context, string, int, string) ([]model.Collection, bool, error)
		})
		if !ok {
			return nil, false, ErrUnsupported
		}
		return sorted.playlists(ctx, category, page, order)
	default:
		return nil, false, ErrInput
	}
	// 分类 ID 属于具体平台。全部平台仅聚合全部歌单，并统一该分类的名字。
	if source == "all" {
		if category != "" && category != "all" && category != "全部" {
			return nil, false, ErrInput
		}
		category = "all"
	}
	type result struct {
		items []model.Collection
		more  bool
	}
	pages, err := fanout(ctx, r, source, func(ctx context.Context, a Adapter) (result, error) {
		items, more, err := a.Playlists(ctx, category, page)
		return result{items, more}, err
	}, func(part result) bool { return len(part.items) > 0 })
	items := []model.Collection{}
	more := false
	for _, part := range pages {
		items = append(items, part.items...)
		more = more || part.more
	}
	return items, more && page < 50, err
}
func (r *Registry) CategoriesFor(ctx context.Context, source string) ([]PlaylistCategory, error) {
	if source == "all" {
		return []PlaylistCategory{}, nil
	}
	a, err := r.Adapter(source)
	if err != nil {
		return nil, err
	}
	return a.PlaylistCategories(ctx)
}
func (r *Registry) SearchFor(ctx context.Context, source, query, kind string, page int) (SearchResult, error) {
	return r.searchFor(ctx, source, query, kind, page, true)
}

// SearchForTrackMatch 复用目录歌曲搜索和缓存，仅省略同曲匹配用不到的图片补查。
func (r *Registry) SearchForTrackMatch(ctx context.Context, source, query string) ([]model.Track, error) {
	result, err := r.searchFor(ctx, source, query, "track", 1, false)
	return result.Tracks, err
}

func (r *Registry) searchFor(ctx context.Context, source, query, kind string, page int, includeCovers bool) (SearchResult, error) {
	out := SearchResult{Tracks: []model.Track{}, Playlists: []model.Collection{}, Artists: []SearchArtist{}, Albums: []SearchAlbum{}, Page: page, PageSize: PageSize}
	if kind == "" {
		kind = "track"
	}
	if page < 1 || page > 50 || !utf8.ValidString(query) || utf8.RuneCountInString(query) > 200 {
		return out, ErrInput
	}
	switch kind {
	case "track", "playlist", "artist", "album", "book":
	default:
		return out, ErrInput
	}
	// 有声书目前只有KW目录支持；all 直接落到KW，不向其它平台发起无效搜索。
	if kind == "book" && (source == "" || source == "all") {
		source = "kw"
	}
	ids, err := r.selected(source)
	if err != nil {
		return out, err
	}
	out.PageSize = PageSize * len(ids)
	query = strings.TrimSpace(query)
	if query == "" {
		return out, nil
	}
	results, err := fanoutSources(ctx, r, ids, len(ids), func(ctx context.Context, _ string, a Adapter) (SearchResult, error) {
		if wy, ok := a.(*WY); ok && !includeCovers {
			return wy.search(ctx, query, kind, page, false)
		}
		return a.Search(ctx, query, kind, page)
	}, nil)
	if len(results) > 0 {
		out.PageSize = 0
	}
	for _, part := range results {
		size := part.PageSize
		if size <= 0 {
			size = PageSize
		}
		size = min(size, 100)
		out.PageSize += size
		out.Tracks = append(out.Tracks, part.Tracks...)
		out.Playlists = append(out.Playlists, part.Playlists...)
		out.Artists = append(out.Artists, part.Artists...)
		out.Albums = append(out.Albums, part.Albums...)
		total := min(max(part.Total, 0), 1000000)
		out.Total += total
		// 各平台的页码独立推进。集合中仍有一个平台未结束，就能翻到下一页。
		out.HasMore = out.HasMore || page < 50 && page*size < total
	}
	// 每个平台第一页的首曲轮流出现，避免首屏全是WY而看起来没有聚合。
	if source == "all" {
		out.Tracks = interleaveResults(results, func(p SearchResult) []model.Track { return p.Tracks })
		out.Playlists = interleaveResults(results, func(p SearchResult) []model.Collection { return p.Playlists })
		out.Artists = interleaveResults(results, func(p SearchResult) []SearchArtist { return p.Artists })
		out.Albums = interleaveResults(results, func(p SearchResult) []SearchAlbum { return p.Albums })
	}
	r.rememberTracks(ctx, out.Tracks)
	return out, err
}
func (r *Registry) NewTracksFor(ctx context.Context, source, area string) ([]model.Track, error) {
	if source == "all" {
		source = "wy"
	} // 发现页不把其它目录伪装成新歌。
	a, err := r.Adapter(source)
	if err != nil {
		return nil, err
	}
	if d, ok := a.(DiscoveryAdapter); ok {
		tracks, err := d.NewTracks(ctx, area)
		if err == nil {
			r.rememberTracks(ctx, tracks)
		}
		return tracks, err
	}
	return nil, ErrUnsupported
}

// BookHome 当前只读取KW听书目录；平台缺失时返回能力不支持而不是伪造空橱窗。
func (r *Registry) BookHome(ctx context.Context) (BookHome, error) {
	a, err := r.Adapter("kw")
	if err != nil {
		return BookHome{}, ErrUnsupported
	}
	books, ok := a.(BookAdapter)
	if !ok {
		return BookHome{}, ErrUnsupported
	}
	return books.BookHome(ctx)
}

// IsBookAlbumID 判断集合 ID 是否属于听书专辑命名空间；当前仅 KW 提供听书目录。
func IsBookAlbumID(id string) bool {
	return strings.HasPrefix(id, "kw:book_album_")
}

func (r *Registry) BookAlbum(ctx context.Context, id string, page int) (BookAlbum, error) {
	a, e := r.byID(id)
	if e != nil {
		return BookAlbum{}, e
	}
	books, ok := a.(BookAdapter)
	if !ok {
		return BookAlbum{}, ErrUnsupported
	}
	item, err := books.BookAlbum(ctx, id, page)
	if err == nil {
		r.rememberTracks(ctx, item.Tracks)
	}
	return item, err
}

func (r *Registry) BookRank(ctx context.Context, tabID, tagID string, page int) (BookRankResult, error) {
	a, err := r.Adapter("kw")
	if err != nil {
		return BookRankResult{}, ErrUnsupported
	}
	books, ok := a.(BookAdapter)
	if !ok {
		return BookRankResult{}, ErrUnsupported
	}
	return books.BookRank(ctx, tabID, tagID, page)
}

func (r *Registry) BookLibraryCategories(ctx context.Context) ([]BookRankTag, error) {
	if books, ok := r.adapters["kw"].(bookLibraryAdapter); ok {
		return books.BookLibraryCategories(ctx)
	}
	return nil, ErrUnsupported
}

func (r *Registry) BookLibrarySorts(ctx context.Context, category string) ([]BookRankTag, error) {
	if books, ok := r.adapters["kw"].(bookLibraryAdapter); ok {
		return books.BookLibrarySorts(ctx, category)
	}
	return nil, ErrUnsupported
}

func (r *Registry) BookLibraryAlbums(ctx context.Context, category, order string, page int) (BookLibraryPage, error) {
	if books, ok := r.adapters["kw"].(bookLibraryAdapter); ok {
		return books.BookLibraryAlbums(ctx, category, order, page)
	}
	return BookLibraryPage{}, ErrUnsupported
}

// 只凭已验证目录或 RID 详情中的父书匹配章节，绝不把客户端传入的
// 专辑号直接附加到同号歌曲上。旧目录缓存仍可按裸 RID 命中。
func (r *Registry) chapterMetadata(ctx context.Context, id, album string) (model.CatalogMetadata, error) {
	if old, ok := r.cachedMetadata(ctx, id, true); ok && old.Track.BookAlbumID == album && len(old.MusicInfo) > 0 {
		return old, nil
	}
	k, ok := r.adapters["kw"].(*KW)
	if !ok {
		return model.CatalogMetadata{}, ErrNotFound
	}
	item, err := k.kwSongInfo(ctx, id)
	if err != nil {
		return model.CatalogMetadata{}, err
	}
	if item.MusicInfo["albumId"] != album {
		return model.CatalogMetadata{}, ErrNotFound
	}
	item.Track.BookAlbumID = album
	r.rememberMetadata(ctx, []model.CatalogMetadata{item})
	return item, nil
}

func (r *Registry) Track(ctx context.Context, id string) (model.Track, error) {
	a, e := r.byID(id)
	if e != nil {
		return model.Track{}, e
	}
	if cached, ok := r.cachedMetadata(ctx, id, false); ok {
		return cached.Track, nil
	}
	if raw, album := model.SplitTrackKey(id); album != "" {
		item, err := r.chapterMetadata(ctx, raw, album)
		return item.Track, err
	}
	track, err := a.Track(ctx, id)
	if err == nil {
		r.rememberTracks(ctx, []model.Track{track})
	}
	return track, err
}
func (r *Registry) MusicInfo(ctx context.Context, id string) (map[string]any, error) {
	a, e := r.byID(id)
	if e != nil {
		return nil, e
	}
	item, hasTrack := r.cachedMetadata(ctx, id, true)
	if hasTrack && len(item.MusicInfo) > 0 {
		return item.MusicInfo, nil
	}
	if raw, album := model.SplitTrackKey(id); album != "" {
		chapter, err := r.chapterMetadata(ctx, raw, album)
		return chapter.MusicInfo, err
	}
	music, err := a.MusicInfo(ctx, id)
	if err != nil {
		return music, err
	}
	if !hasTrack {
		item, hasTrack = adapterMetadata(a, id)
	}
	if !hasTrack {
		// 独立 Adapter 可以只实现公开接口，此时还需单独获取显示元数据。
		item.Track, err = a.Track(ctx, id)
		if err != nil {
			return music, nil
		}
	}
	item.MusicInfo = music
	r.rememberMetadata(ctx, []model.CatalogMetadata{item})
	return music, nil
}
func (r *Registry) Playlist(ctx context.Context, id string, offset int) (model.Collection, error) {
	return r.collection(ctx, id, offset, Adapter.Playlist)
}

func (r *Registry) Chart(ctx context.Context, id string, offset int) (model.Collection, error) {
	return r.collection(ctx, id, offset, Adapter.Chart)
}

func (r *Registry) ChartPreview(ctx context.Context, id string) (model.Collection, error) {
	return r.collection(ctx, id, 0, func(adapter Adapter, ctx context.Context, id string, offset int) (model.Collection, error) {
		if kw, ok := adapter.(*KW); ok {
			return kw.chart(ctx, id, offset, kwChartOffsetStep)
		}
		return adapter.Chart(ctx, id, offset)
	})
}

func (r *Registry) collection(ctx context.Context, id string, offset int, read func(Adapter, context.Context, string, int) (model.Collection, error)) (model.Collection, error) {
	a, err := r.byID(id)
	if err != nil {
		return model.Collection{}, err
	}
	if offset > 0 {
		ctx = context.WithValue(ctx, continuationKey{}, true)
	}
	item, err := read(a, ctx, id, offset)
	if err == nil {
		r.rememberTracks(ctx, item.Tracks)
	}
	return item, err
}
func (r *Registry) Lyrics(ctx context.Context, id string) (Lyrics, error) {
	a, e := r.byID(id)
	if e != nil {
		return Lyrics{}, e
	}
	return a.Lyrics(ctx, id)
}
func (r *Registry) Charts(ctx context.Context) ([]model.Collection, error) {
	return r.ChartsFor(ctx, "wy")
}
func (r *Registry) Playlists(ctx context.Context, category string, page int) ([]model.Collection, bool, error) {
	return r.PlaylistsFor(ctx, "wy", category, page, "")
}
func (r *Registry) Search(ctx context.Context, query, kind string, page int) (SearchResult, error) {
	return r.SearchFor(ctx, "wy", query, kind, page)
}
func (r *Registry) NewTracks(ctx context.Context, area string) ([]model.Track, error) {
	return r.NewTracksFor(ctx, "wy", area)
}
func (r *Registry) PlaylistCategories(ctx context.Context) ([]PlaylistCategory, error) {
	return r.CategoriesFor(ctx, "wy")
}
func IsPartial(err error) ([]string, bool) {
	var partial *PartialError
	if !errors.As(err, &partial) {
		return nil, false
	}
	ids := append([]string(nil), partial.Sources...)
	sort.Strings(ids)
	return ids, true
}

func interleaveResults[T any](parts []SearchResult, items func(SearchResult) []T) []T {
	out := []T{}
	for row := 0; ; row++ {
		found := false
		for _, part := range parts {
			list := items(part)
			if row < len(list) {
				out = append(out, list[row])
				found = true
			}
		}
		if !found {
			return out
		}
	}
}
