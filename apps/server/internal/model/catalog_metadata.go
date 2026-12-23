package model

import (
	"fmt"
	"maps"
)

const (
	trackOnly = iota
	missingAlbum
	partialMusicInfo
	completeMusicInfo
)

func (item CatalogMetadata) HasCompleteMusicInfo() bool {
	return item.musicInfoDetail() == completeMusicInfo
}

func (item CatalogMetadata) musicInfoDetail() int {
	if len(item.MusicInfo) == 0 {
		return trackOnly
	}
	if item.Track.ProviderID == "kw" && item.kuwoAlbumID() == "" {
		return missingAlbum
	}
	// 旧版本可能把缺字段的酷我搜索结果标成完整。
	if item.Partial || item.Track.ProviderID == "kw" && kuwoFieldsMissing(item.Track) {
		return partialMusicInfo
	}
	return completeMusicInfo
}

func (item CatalogMetadata) kuwoAlbumID() string {
	id, _ := item.MusicInfo["albumId"].(string)
	return id
}

func kuwoFieldsMissing(track Track) bool {
	return track.Artist == "" || track.Album == "" || track.Duration <= 0
}

// MergeCatalogMetadata 补全同一曲目的新鲜资料。沿用旧播放字段时返回 true，保留原有期限。
func MergeCatalogMetadata(previous, incoming CatalogMetadata) (CatalogMetadata, bool) {
	if previous.Track.ID != incoming.Track.ID || previous.Track.ProviderID != incoming.Track.ProviderID {
		return incoming, false
	}
	// 精确 RID 可在音乐检索里出现。只有父书一致的目录元数据能更新已核实的章节。
	// 不同专辑的完整歌曲与已核实章节允许同号。原始 RID 供歌曲和旧客户端
	// 查询，章节通过含父书的成员键精确查询。
	switch {
	case incoming.Track.BookAlbumID != "":
		if previous.Track.BookAlbumID == "" && previous.kuwoAlbumID() != "" && previous.kuwoAlbumID() != incoming.Track.BookAlbumID {
			return previous, true
		}
		if previous.kuwoAlbumID() != incoming.Track.BookAlbumID {
			return incoming, false
		}
	case previous.Track.BookAlbumID != "":
		if incoming.kuwoAlbumID() != "" && incoming.kuwoAlbumID() != previous.Track.BookAlbumID {
			return incoming, false
		}
		if incoming.kuwoAlbumID() != previous.Track.BookAlbumID {
			return previous, true
		}
		incoming.Track.BookAlbumID = previous.Track.BookAlbumID
	}
	if len(previous.MusicInfo) == 0 {
		return incoming, false
	}
	if len(incoming.MusicInfo) == 0 {
		incoming.MusicInfo, incoming.Partial = previous.MusicInfo, previous.Partial
		return incoming, true
	}
	detail := incoming.musicInfoDetail()
	if detail < previous.musicInfoDetail() {
		previous.Track.BookAlbumID = incoming.Track.BookAlbumID
		return previous, true
	}
	album := incoming.kuwoAlbumID()
	if incoming.Track.ProviderID != "kw" || detail != partialMusicInfo || album != previous.kuwoAlbumID() {
		return incoming, false
	}

	// 只有已确认属于同一专辑的同一 RID 才能复用缺失的字段。
	before, track := incoming.Track, &incoming.Track
	old := previous.Track
	info := maps.Clone(incoming.MusicInfo)
	if track.Artist == "" && old.Artist != "" {
		track.Artist = old.Artist
		info["singer"], info["artist"] = old.Artist, old.Artist
	}
	if track.Album == "" && old.Album != "" {
		track.Album, info["albumName"] = old.Album, old.Album
	}
	if track.Duration <= 0 && old.Duration > 0 {
		track.Duration, info["duration"] = old.Duration, old.Duration
		info["interval"] = fmt.Sprintf("%02d:%02d", old.Duration/60, old.Duration%60)
	}
	if track.CoverURL == "" && old.CoverURL != "" {
		track.CoverURL, info["img"] = old.CoverURL, old.CoverURL
	}
	changed := track.Artist != before.Artist || track.Album != before.Album || track.Duration != before.Duration || track.CoverURL != before.CoverURL
	if changed {
		incoming.MusicInfo = info
		incoming.Partial = kuwoFieldsMissing(*track)
	}
	return incoming, changed
}
