package catalog

import (
	"context"
	"maps"
	"net/url"
	"regexp"
	"slices"
	"strconv"
	"time"

	"melora/internal/model"
)

const (
	kgSpecialHost = "www2.kugou.kugou.com"
	kgSpecialPath = "/yueku/v9/special/getSpecial"
)

var kgCountLabel = regexp.MustCompile(`^[0-9]{1,12}([.][0-9]{1,4})?[万亿]$`)

type kgSpecialInfo struct {
	tags               []PlaylistCategory
	size, total, bytes int
}

func kgSpecialTags(data kgObject) []PlaylistCategory {
	var tags []PlaylistCategory
	// 热门与普通分组可共享同一筛选 ID，但各自只展示一次。
	appendGroup := func(group string, rows []kgObject, idKey, nameKey string) {
		seen := make(map[int64]bool)
		for _, row := range rows {
			if len(tags) >= maxPlaylistCategories {
				return
			}
			id := kgNumber(row, idKey)
			name := kgText(kgString(row, nameKey), 100)
			if id == 0 || id >= 1e18 || seen[id] || name == "" {
				continue
			}
			seen[id] = true
			tags = append(tags, PlaylistCategory{ID: "kg:category_" + strconv.FormatInt(id, 10), Name: name, Group: group})
		}
	}
	hot := kgObjectAt(data, "hotTag")
	if kgNumber(hot, "status") == 1 {
		// 上游为稀疏的数字下标对象，不能按字符串排序或遇到缺号就停止。
		items := kgObjectAt(hot, "data")
		indices := make([]int, 0, len(items))
		for key := range items {
			if i, err := strconv.Atoi(key); err == nil && i >= 0 {
				indices = append(indices, i)
			}
		}
		slices.Sort(indices)
		rows := make([]kgObject, 0, len(indices))
		for _, i := range indices {
			rows = append(rows, kgObjectAt(items, strconv.Itoa(i)))
		}
		appendGroup("热门", rows, "special_id", "special_name")
	}
	groups := kgObjectAt(data, "tagids")
	for _, key := range slices.Sorted(maps.Keys(groups)) {
		name := kgText(key, 50)
		if name != "" {
			rows, _ := kgRows(kgObjectAt(groups, key)["data"])
			appendGroup(name, rows, "id", "name")
		}
	}
	return tags
}

// 目录响应标为 text/html，不能用通用 JSON 缓存。只缓存校验后的分类和分页信息。
func (k *KG) specialInfo(ctx context.Context, tag, sort string) (kgSpecialInfo, error) {
	return k.specials.load(ctx, tag+":"+sort, func(ctx context.Context) (kgSpecialInfo, error) {
		query := url.Values{"is_smarty": {"1"}}
		if sort != "" {
			query.Set("cdn", "cdn")
			query.Set("t", sort)
			query.Set("c", tag)
		}
		root, err := k.kgGet(ctx, kgSpecialHost, kgSpecialPath, query)
		if err != nil {
			return kgSpecialInfo{}, err
		}
		data := kgObjectAt(root, "data")
		info := kgSpecialInfo{bytes: len(root["data"])}
		if sort == "" || tag != "" {
			info.tags = kgSpecialTags(data)
			if len(info.tags) == 0 {
				return kgSpecialInfo{}, kgRemoteError{}
			}
			// 酷狗对未知分类也会返回全部歌单，不能仅凭回显的 c 判断分类有效。
			if tag != "" && !slices.ContainsFunc(info.tags, func(t PlaylistCategory) bool { return t.ID == "kg:category_"+tag }) {
				return kgSpecialInfo{}, ErrInput
			}
		}
		if sort != "" {
			params := kgObjectAt(data, "params")
			var ok bool
			info.total, ok = kgCount(params, "total")
			info.size, _ = kgCount(params, "pagesize")
			if !ok || info.size < 1 || info.size > 100 || kgString(params, "c") != tag || strconv.FormatInt(kgNumber(params, "t"), 10) != sort {
				return kgSpecialInfo{}, kgRemoteError{}
			}
			info.tags = nil
		}
		return info, nil
	})
}

func (k *KG) PlaylistCategories(ctx context.Context) ([]PlaylistCategory, error) {
	info, err := k.specialInfo(ctx, "", "")
	return slices.Clone(info.tags), err
}

func (k *KG) playlists(ctx context.Context, category string, page int, order string) ([]model.Collection, bool, error) {
	if page < 1 || page > 50 {
		return nil, false, ErrInput
	}
	sort := map[string]string{"recommend": "5", "hot": "6", "new": "7", "hot_collect": "3"}[order]
	if sort == "" {
		return nil, false, ErrInput
	}
	ctx, cancel := context.WithTimeout(ctx, 9*time.Second)
	defer cancel()
	tag := ""
	if category != "" && category != "all" {
		var err error
		tag, err = kgResourceNumber(category, "category")
		if err != nil {
			return nil, false, err
		}
	} else if order == "recommend" {
		// 默认推荐走独立的 HTTPS 目录，分类服务不可用时仍能浏览全部歌单。
		return k.recommendedPlaylists(ctx, page)
	}
	info, err := k.specialInfo(ctx, tag, sort)
	if err != nil {
		return nil, false, err
	}
	if (page-1)*info.size >= info.total {
		return []model.Collection{}, false, nil
	}
	root, err := k.kgGet(ctx, kgSpecialHost, kgSpecialPath, url.Values{
		"is_ajax": {"1"}, "cdn": {"cdn"}, "c": {tag}, "t": {sort}, "p": {strconv.Itoa(page)},
	})
	if err != nil {
		return nil, false, err
	}
	rows, ok := kgRows(root["special_db"])
	// 越界页已提前返回。仍有数据时的空响应必须允许重试，不能把后续页截断。
	if !ok || len(rows) == 0 || len(rows) > info.size {
		return nil, false, kgRemoteError{}
	}
	items, err := kgCollections(rows, "playlist", info.size)
	return items, err == nil && page < 50 && page*info.size < info.total, err
}
