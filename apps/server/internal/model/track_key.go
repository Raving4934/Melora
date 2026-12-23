package model

import "strings"

// TrackKey 是曲库成员和播放队列的标识。音源请求仍使用原始 RID。
func TrackKey(track Track) string {
	if track.BookAlbumID != "" && strings.HasPrefix(track.ID, "kw:") {
		album := strings.TrimPrefix(track.BookAlbumID, "kw:book_album_")
		if validKuwoNumber(album) && validKuwoNumber(track.ID[3:]) {
			return track.ID + "@" + album
		}
	}
	return track.ID
}

// SplitTrackKey 只解释酷我章节，其他音源和本地文件的 ID 视为不透明值。
func SplitTrackKey(key string) (id, albumID string) {
	if strings.HasPrefix(key, "kw:") {
		if id, album, ok := strings.Cut(key, "@"); ok && validKuwoNumber(id[3:]) && validKuwoNumber(album) {
			return id, album
		}
	}
	return key, ""
}

func validKuwoNumber(s string) bool {
	if len(s) == 0 || len(s) > 19 || s[0] == '0' {
		return false
	}
	for i := range len(s) {
		if s[i] < '0' || s[i] > '9' {
			return false
		}
	}
	return true
}
