package catalog

import (
	"context"
	"encoding/json"
	"errors"
	"math"
	"melora/internal/model"
	"strconv"
	"strings"
)

// 同一平台的列表和详情可能以数字或字符串返回文件字节数。
func positiveSize(value any) bool {
	switch n := value.(type) {
	case float64:
		return n > 0 && n < 1<<63 && n == math.Trunc(n)
	case int:
		return n > 0
	case int64:
		return n > 0
	case json.Number:
		size, err := n.Int64()
		return err == nil && size > 0
	case string:
		size, err := strconv.ParseUint(strings.TrimSpace(n), 10, 63)
		return err == nil && size > 0
	}
	return false
}

// Adapter 只读取固定平台的公开元数据；播放地址仍交给受限LX源。
// 各平台ID必须带平台前缀，榜单与歌单ID需要区分其资源类型。
type Adapter interface {
	Search(context.Context, string, string, int) (SearchResult, error)
	Charts(context.Context) ([]model.Collection, error)
	Chart(context.Context, string, int) (model.Collection, error)
	Playlists(context.Context, string, int) (items []model.Collection, hasMore bool, err error)
	Playlist(context.Context, string, int) (model.Collection, error)
	PlaylistCategories(context.Context) ([]PlaylistCategory, error)
	Track(context.Context, string) (model.Track, error)
	MusicInfo(context.Context, string) (map[string]any, error)
	Lyrics(context.Context, string) (Lyrics, error)
}

type DiscoveryAdapter interface {
	NewTracks(context.Context, string) ([]model.Track, error)
}

// BookAdapter 是可选的听书目录能力（当前仅KW）：专区橱窗、排行榜与有声专辑章节。
// 与 Adapter 相同，只读取公开元数据，不解析媒体地址、不声明播放授权。
type BookAdapter interface {
	BookHome(context.Context) (BookHome, error)
	BookRanks(context.Context) ([]BookRankTab, error)
	BookRank(context.Context, string, string, int) (BookRankResult, error)
	BookAlbum(context.Context, string, int) (BookAlbum, error)
}

var ErrUnsupported = errors.New("此平台暂不支持该目录能力")

func (c *WY) Chart(ctx context.Context, id string, offset int) (model.Collection, error) {
	return c.Playlist(ctx, id, offset)
}

var _ Adapter = (*WY)(nil)
