package api

import (
	"context"
	"errors"
	"reflect"
	"regexp"
	"slices"
	"strings"

	"melora/internal/model"
	"melora/internal/store"
)

var errEmptyPlaylist = errors.New("原歌单为空、私密或不可访问，未保存任何更改。")
var errWrongPlaylist = errors.New("歌单来源发生变化，请重新检查链接。")

type playlistPage func(context.Context, string, int) (model.Collection, error)

// 只有平台身份、总数、原始游标及有效成员数全部吻合，才能据此删除旧成员。
func readImportPages(ctx context.Context, read playlistPage, source model.PlaylistSource) (model.Collection, bool, error) {
	var result model.Collection
	seen := make(map[string]bool)
	offset := 0
	partial := false
	for page := 0; ; page++ {
		item, err := read(ctx, source.ID, offset)
		if ctx.Err() != nil {
			return model.Collection{}, false, ctx.Err()
		}
		if err != nil {
			if len(seen) == 0 {
				return model.Collection{}, false, err
			}
			partial = true
			break
		}
		partial = partial || item.Incomplete
		if item.ID != source.ID || item.ProviderID != source.Source {
			return model.Collection{}, false, errWrongPlaylist
		}
		if page == 0 {
			result = item
			result.Tracks = nil
		} else if item.TrackCount != result.TrackCount {
			partial = true
			break
		}
		for _, t := range item.Tracks {
			if len(seen) == store.MaxUserPlaylistTracks {
				partial = true
				break
			}
			if t.ProviderID != source.Source || !strings.HasPrefix(t.ID, source.Source+":") || len(t.ID) <= len(source.Source)+1 ||
				t.BookAlbumID != "" || strings.HasPrefix(t.ID, "kw:book_") || strings.TrimSpace(t.Title) == "" || seen[t.ID] {
				partial = true
				continue
			}
			seen[t.ID] = true
			result.Tracks = append(result.Tracks, t)
		}
		next := item.NextOffset
		if next == 0 {
			partial = partial || offset+len(item.Tracks) != result.TrackCount || len(seen) != result.TrackCount
			break
		}
		if next <= offset || next >= result.TrackCount || len(seen) >= store.MaxUserPlaylistTracks || page >= 499 {
			partial = true
			break
		}
		if next-offset != len(item.Tracks) {
			partial = true
		}
		offset = next
	}
	if len(seen) == 0 {
		return model.Collection{}, false, errEmptyPlaylist
	}
	return result, partial, nil
}

func songSet(ids []string) map[string]bool {
	set := make(map[string]bool, len(ids))
	for _, id := range ids {
		set[id] = true
	}
	return set
}

func playlistLabel(raw string, limit int) string {
	chars := []rune(strings.Join(strings.Fields(raw), " "))
	return string(chars[:min(len(chars), limit)])
}

// 酷我会为同一张封面轮换图片主机，地址分片变化不应导致整个歌单被重写。
var kuwoCoverHost = regexp.MustCompile(`^https://img[1-4]\.kuwo\.cn/`)

// 与 Android 共用成员语义。用户的添加和排除独立于最近一次来源快照。
func mergePlaylist(old model.UserPlaylist, source model.PlaylistSource, remote model.Collection, partial bool) (model.UserPlaylist, error) {
	// 旧备份可能只含尚未确认目标的短链。首次建立稳定标识时保留已有成员。
	unverified := old.ImportSource != nil && old.ImportSource.ID == "" && len(old.Tracks) > 0
	partial = partial || unverified
	p := old
	p.ImportSource = &source
	if p.ID == "" {
		p.Title = playlistLabel(remote.Title, 80)
		if p.Title == "" {
			p.Title = "在线歌单"
		}
		p.Description = playlistLabel(remote.Description, 300)
	}
	baseline, excluded, added := songSet(old.LastSyncedIDs), songSet(old.ExcludedImportedIDs), songSet(old.LocallyAddedIDs)
	details := make(map[string]model.Track, len(remote.Tracks))
	for _, t := range remote.Tracks {
		details[t.ID] = t
	}
	for _, t := range old.Tracks {
		current, ok := details[t.ID]
		if !ok {
			continue
		}
		if t.BookAlbumID != "" {
			partial = true
			delete(details, t.ID)
		} else if source.Source == "kw" && t.CoverURL != current.CoverURL &&
			kuwoCoverHost.MatchString(t.CoverURL) && kuwoCoverHost.MatchString(current.CoverURL) &&
			kuwoCoverHost.ReplaceAllString(t.CoverURL, "") == kuwoCoverHost.ReplaceAllString(current.CoverURL, "") {
			current.CoverURL = t.CoverURL
			details[t.ID] = current
		}
	}
	p.SyncWarning = ""
	p.LastSyncedIDs = nil
	p.LocallyAddedIDs = nil
	p.Tracks = nil
	if partial {
		p.SyncWarning = "来源未读全，仅补充已读取的歌曲并更新信息，保留已有歌曲和顺序。"
		if unverified {
			p.SyncWarning = "首次确认分享链接的来源，仅补充歌曲，保留已有歌曲和顺序。"
		}
		p.LastSyncedIDs = slices.Clone(old.LastSyncedIDs)
	}
	members := songSet(p.LastSyncedIDs)
	used := make(map[string]bool)
	appendTrack := func(t model.Track) {
		if !used[t.ID] && !excluded[t.ID] {
			p.Tracks = append(p.Tracks, t)
			used[t.ID] = true
		}
	}
	for _, t := range remote.Tracks {
		t, ok := details[t.ID]
		if !ok {
			continue
		}
		if !members[t.ID] {
			p.LastSyncedIDs = append(p.LastSyncedIDs, t.ID)
			members[t.ID] = true
		}
		if !partial {
			appendTrack(t)
		}
	}
	for _, t := range old.Tracks {
		current, incoming := details[t.ID]
		manual := added[t.ID] || !baseline[t.ID] || t.BookAlbumID != ""
		if len(old.LastSyncedIDs) == 0 && incoming && !added[t.ID] {
			manual = false
		}
		if manual && !excluded[t.ID] {
			p.LocallyAddedIDs = append(p.LocallyAddedIDs, t.ID)
		}
		if partial || manual {
			if incoming {
				t = current
			}
			appendTrack(t)
		}
	}
	if partial {
		for _, t := range remote.Tracks {
			if t, ok := details[t.ID]; ok {
				appendTrack(t)
			}
		}
	}
	if len(p.Tracks) > store.MaxUserPlaylistTracks || len(p.LastSyncedIDs) > store.MaxUserPlaylistTracks {
		return model.UserPlaylist{}, store.ErrUserPlaylistTrackLimit
	}
	p.TrackCount = len(p.Tracks)
	return p, nil
}

func playlistChanged(a, b model.UserPlaylist) bool {
	return !reflect.DeepEqual(a.ImportSource, b.ImportSource) || !slices.Equal(a.LastSyncedIDs, b.LastSyncedIDs) ||
		!slices.Equal(a.LocallyAddedIDs, b.LocallyAddedIDs) || !slices.EqualFunc(a.Tracks, b.Tracks, func(a, b model.Track) bool { return reflect.DeepEqual(a, b) })
}
