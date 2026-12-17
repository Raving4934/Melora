// Package catalog 读取WY公开元数据；不解析、代理或下载音频，不绕过登录/验证码。
package catalog

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"
	"unicode"
	"unicode/utf8"

	"melora/internal/model"
	"melora/internal/netguard"
)

var (
	ErrUnavailable = errors.New("音乐目录暂不可用，请稍后重试")
	ErrNotFound    = errors.New("未找到该歌曲或歌单")
	ErrInput       = errors.New("目录参数无效")
)

const maxResponseBytes = 2 << 20
const maxTrackCache = 4000
const PageSize = 20
const wyPlaylistBatch = 100

type HTTPDoer interface {
	Do(*http.Request) (*http.Response, error)
}
type WY struct {
	metadata metadataMemory
	http     HTTPDoer
	base     string
	mu       sync.Mutex
	cache    *boundedLRU[string, []byte]
	tracks   map[string]model.Track
	music    map[string]map[string]any
}

func NewWY(client HTTPDoer) *WY {
	return &WY{http: client, base: "https://music.163.com", cache: newBoundedLRU[string, []byte](time.Now, 2*time.Minute, 64, 8<<20), tracks: map[string]model.Track{}, music: map[string]map[string]any{}}
}
func (c *WY) get(ctx context.Context, path string, params url.Values, out any) error {
	if c.http == nil {
		return ErrUnavailable
	}
	key := path + "?" + params.Encode()
	c.mu.Lock()
	item, ok := c.cache.get(key)
	c.mu.Unlock()
	if ok && json.Unmarshal(item, out) == nil {
		return nil
	}
	bounded, cancel := context.WithTimeout(ctx, 9*time.Second)
	defer cancel()
	req, err := http.NewRequestWithContext(bounded, http.MethodGet, c.base+key, nil)
	if err != nil {
		return ErrUnavailable
	}
	req.Header.Set("User-Agent", netguard.DefaultUserAgent)
	req.Header.Set("Referer", "https://music.163.com/")
	req.Header.Set("Accept", "application/json")
	resp, err := c.http.Do(req)
	if err != nil {
		return catalogIssueError(err)
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return ErrUnavailable
	}
	data, err := io.ReadAll(io.LimitReader(resp.Body, maxResponseBytes+1))
	if err != nil || len(data) > maxResponseBytes {
		return ErrUnavailable
	}
	var envelope struct {
		Code int `json:"code"`
	}
	if json.Unmarshal(data, &envelope) != nil || envelope.Code != 200 {
		return ErrUnavailable
	}
	if json.Unmarshal(data, out) != nil {
		return ErrUnavailable
	}
	c.mu.Lock()
	c.cache.put(key, data, len(data))
	c.mu.Unlock()
	return nil
}
func clean(s string, max int) string {
	s = strings.TrimSpace(strings.Map(func(r rune) rune {
		if unicode.IsControl(r) && r != '\n' {
			return ' '
		}
		return r
	}, s))
	r := []rune(s)
	if len(r) > max {
		return string(r[:max])
	}
	return s
}
func image(s string) string {
	u, err := url.Parse(s)
	if err != nil || u.User != nil {
		return ""
	}
	host := strings.ToLower(u.Hostname())
	if !strings.HasSuffix(host, ".music.126.net") && host != "music.126.net" {
		return ""
	}
	if u.Scheme != "http" && u.Scheme != "https" {
		return ""
	}
	u.Scheme = "https"
	return u.String()
}
func id(number int64) string { return "wy:" + strconv.FormatInt(number, 10) }
func number(raw string) (int64, error) {
	if !strings.HasPrefix(raw, "wy:") {
		return 0, ErrNotFound
	}
	value := strings.TrimPrefix(raw, "wy:")
	if value == "" || len(value) > 16 {
		return 0, ErrNotFound
	}
	for _, c := range value {
		if c < '0' || c > '9' {
			return 0, ErrNotFound
		}
	}
	n, err := strconv.ParseInt(value, 10, 64)
	if err != nil || n <= 0 {
		return 0, ErrNotFound
	}
	return n, nil
}

type Artist struct {
	ID        int64  `json:"id"`
	Name      string `json:"name"`
	PicURL    string `json:"picUrl"`
	Img1v1URL string `json:"img1v1Url"`
	MusicSize int    `json:"musicSize"`
}
type Album struct {
	PublishTime json.RawMessage `json:"publishTime"`
	ID          int64           `json:"id"`
	Name        string          `json:"name"`
	PicURL      string          `json:"picUrl"`
	Size        int             `json:"size"`
	Artist      Artist          `json:"artist"`
}
type Song struct {
	PublishTime json.RawMessage `json:"publishTime"`
	ID          int64           `json:"id"`
	Name        string          `json:"name"`
	Duration    int             `json:"duration"`
	DT          int             `json:"dt"`
	Artists     []Artist        `json:"artists"`
	AR          []Artist        `json:"ar"`
	Album       Album           `json:"album"`
	AL          Album           `json:"al"`
	Privilege   json.RawMessage `json:"privilege"`
	L           json.RawMessage `json:"l"`
	M           json.RawMessage `json:"m"`
	H           json.RawMessage `json:"h"`
	SQ          json.RawMessage `json:"sq"`
	HR          json.RawMessage `json:"hr"`
	BMusic      json.RawMessage `json:"bMusic"`
	LMusic      json.RawMessage `json:"lMusic"`
	MMusic      json.RawMessage `json:"mMusic"`
	HMusic      json.RawMessage `json:"hMusic"`
}

type wySongPrivilege struct {
	ID    json.Number `json:"id"`
	MaxBR json.Number `json:"maxbr"`
	Level string      `json:"maxBrLevel"`
}

func wyApplyPrivileges(songs []Song, raw json.RawMessage) {
	var rows []json.RawMessage
	if json.Unmarshal(raw, &rows) != nil || len(rows) == 0 {
		return
	}
	// 独立权限数组可能与曲目错位，只按歌曲 ID 匹配。
	byID := make(map[int64]json.RawMessage, len(rows))
	for _, row := range rows {
		var privilege wySongPrivilege
		if json.Unmarshal(row, &privilege) != nil {
			continue
		}
		if id, err := privilege.ID.Int64(); err == nil && id > 0 && byID[id] == nil {
			byID[id] = row
		}
	}
	for i := range songs {
		if privilege, ok := byID[songs[i].ID]; ok {
			songs[i].Privilege = privilege
		}
	}
}

func wyCatalogQualities(song Song) []string {
	var qualities []string
	add := func(quality string) {
		if !slices.Contains(qualities, quality) {
			qualities = append(qualities, quality)
		}
	}
	for _, format := range [...]struct {
		file    json.RawMessage
		quality string
	}{
		{song.L, ""}, {song.M, ""}, {song.H, ""},
		{song.BMusic, ""}, {song.LMusic, ""}, {song.MMusic, ""}, {song.HMusic, ""},
		{song.SQ, "flac"}, {song.HR, "flac24bit"},
	} {
		var audio struct {
			Size    any         `json:"size"`
			BR      json.Number `json:"br"`
			Bitrate json.Number `json:"bitrate"`
		}
		if len(format.file) == 0 || json.Unmarshal(format.file, &audio) != nil || !positiveSize(audio.Size) {
			continue
		}
		if format.quality != "" {
			add(format.quality)
			continue
		}
		bitrate, err := audio.BR.Int64()
		if err != nil {
			bitrate, _ = audio.Bitrate.Int64()
		}
		if bitrate >= 1000 && bitrate < 1_000_000 {
			add(strconv.FormatInt(bitrate/1000, 10) + "k")
		}
	}
	var privilege wySongPrivilege
	if json.Unmarshal(song.Privilege, &privilege) != nil {
		return qualities
	}
	if id, err := privilege.ID.Int64(); privilege.ID != "" && (err != nil || id != song.ID) {
		return qualities
	}
	switch privilege.Level {
	case "hires":
		add("flac24bit")
	case "lossless":
		add("flac")
	}
	switch maxBR, _ := privilege.MaxBR.Int64(); maxBR {
	case 999000:
		add("flac")
	case 128000, 192000, 320000:
		add(strconv.FormatInt(maxBR/1000, 10) + "k")
	}
	return qualities
}

func (c *WY) convert(song Song) (model.Track, bool) {
	if song.ID <= 0 || strings.TrimSpace(song.Name) == "" {
		return model.Track{}, false
	}
	artists := song.Artists
	if len(artists) == 0 {
		artists = song.AR
	}
	names := []string{}
	for _, artist := range artists {
		if n := clean(artist.Name, 100); n != "" {
			names = append(names, n)
		}
	}
	album := song.albumInfo()
	duration := song.Duration
	if duration == 0 {
		duration = song.DT
	}
	if duration < 0 || duration > 24*60*60*1000 {
		duration = 0
	}
	year := releaseYear(string(song.PublishTime))
	if year == 0 {
		year = releaseYear(string(album.PublishTime))
	}
	track := model.Track{Year: year, ID: id(song.ID), ProviderID: "wy", Title: clean(song.Name, 200), Artist: strings.Join(names, " / "), Album: clean(album.Name, 200), Duration: duration / 1000, CoverURL: image(album.PicURL), Qualities: []string{}, CatalogQualities: wyCatalogQualities(song), CanDownload: false}
	music := map[string]any{"id": song.ID, "songmid": song.ID, "songId": song.ID, "songid": song.ID, "name": track.Title, "songname": track.Title, "songName": track.Title, "singer": track.Artist, "artist": track.Artist, "albumId": album.ID, "albumName": track.Album, "duration": track.Duration, "source": "wy", "interval": fmt.Sprintf("%02d:%02d", track.Duration/60, track.Duration%60), "img": track.CoverURL, "typeUrl": map[string]any{}, "types": []any{}, "_types": map[string]any{}}
	c.mu.Lock()
	if len(c.tracks) >= maxTrackCache {
		c.tracks = map[string]model.Track{}
		c.music = map[string]map[string]any{}
	}
	cachedTrack := track
	cachedTrack.CatalogQualities = slices.Clone(track.CatalogQualities)
	c.tracks[track.ID] = cachedTrack
	c.music[track.ID] = music
	c.mu.Unlock()
	c.metadata.put(model.CatalogMetadata{Track: track, MusicInfo: music})
	return track, true
}
func (c *WY) convertAll(songs []Song, limit int) []model.Track {
	result := []model.Track{}
	seen := map[string]bool{}
	for _, song := range songs {
		if len(result) >= limit {
			break
		}
		track, ok := c.convert(song)
		if ok && !seen[track.ID] {
			result = append(result, track)
			seen[track.ID] = true
		}
	}
	return result
}

func (c *WY) songDetails(ctx context.Context, ids []int64) ([]Song, error) {
	encoded, _ := json.Marshal(ids)
	var response struct {
		Songs      []Song          `json:"songs"`
		Privileges json.RawMessage `json:"privileges"`
	}
	if err := c.get(ctx, "/api/song/detail", url.Values{"ids": {string(encoded)}}, &response); err != nil {
		return nil, err
	}
	wyApplyPrivileges(response.Songs, response.Privileges)
	return response.Songs, nil
}

func (c *WY) Track(ctx context.Context, raw string) (model.Track, error) {
	n, err := number(raw)
	if err != nil {
		return model.Track{}, err
	}
	c.mu.Lock()
	track, ok := c.tracks[raw]
	c.mu.Unlock()
	if ok {
		track.CatalogQualities = slices.Clone(track.CatalogQualities)
		return track, nil
	}
	songs, err := c.songDetails(ctx, []int64{n})
	if err != nil {
		return model.Track{}, err
	}
	for _, song := range songs {
		if song.ID == n {
			if t, ok := c.convert(song); ok {
				return t, nil
			}
		}
	}
	return model.Track{}, ErrNotFound
}
func (c *WY) MusicInfo(ctx context.Context, raw string) (map[string]any, error) {
	if _, err := c.Track(ctx, raw); err != nil {
		return nil, err
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	music, ok := c.music[raw]
	if !ok {
		return nil, ErrNotFound
	}
	// JSON复制不给脚本共享目录缓存对象引用。
	data, _ := json.Marshal(music)
	out := map[string]any{}
	decoder := json.NewDecoder(bytes.NewReader(data))
	decoder.UseNumber()
	_ = decoder.Decode(&out)
	return out, nil
}

type playlist struct {
	PlayCount   json.RawMessage `json:"playCount"`
	ID          int64           `json:"id"`
	Name        string          `json:"name"`
	Description string          `json:"description"`
	CoverImgURL string          `json:"coverImgUrl"`
	TrackCount  int             `json:"trackCount"`
	Tags        []string        `json:"tags"`
	Tracks      []Song          `json:"tracks"`
}

func collection(p playlist, category string) model.Collection {
	description := clean(p.Description, 1000)
	count := p.TrackCount
	if count < 0 {
		count = 0
	}
	return model.Collection{ID: id(p.ID), ProviderID: "wy", Title: clean(p.Name, 200), Description: description, CoverURL: image(p.CoverImgURL), TrackCount: count, PlayCount: publicPlayCount(p.PlayCount), Category: category}
}

// 只对同一上游响应中的 ID 去重并保留顺序；不跨分页/分类偷偷删条目。
func collections(items []playlist, category string, limit int) []model.Collection {
	out := []model.Collection{}
	seen := map[int64]bool{}
	for _, item := range items {
		if item.ID <= 0 || seen[item.ID] || clean(item.Name, 200) == "" {
			continue
		}
		seen[item.ID] = true
		out = append(out, collection(item, category))
		if len(out) == limit {
			break
		}
	}
	return out
}

func (c *WY) Charts(ctx context.Context) ([]model.Collection, error) {
	var response struct {
		List []playlist `json:"list"`
	}
	if err := c.get(ctx, "/api/toplist/detail", nil, &response); err != nil {
		return nil, err
	}
	return collections(response.List, "排行榜", 40), nil
}
func (c *WY) Playlists(ctx context.Context, category string, page int) ([]model.Collection, bool, error) {
	if category == "" || category == "all" {
		category = "全部"
	}
	if !utf8.ValidString(category) || utf8.RuneCountInString(category) > 40 || page < 1 || page > 50 {
		return nil, false, ErrInput
	}
	const limit = 24
	offset := (page - 1) * limit
	var response struct {
		Playlists []playlist `json:"playlists"`
		More      *bool      `json:"more"`
		Total     *int       `json:"total"`
	}
	if err := c.get(ctx, "/api/playlist/list", url.Values{"cat": {category}, "limit": {strconv.Itoa(limit)}, "offset": {strconv.Itoa(offset)}, "order": {"hot"}}, &response); err != nil {
		return nil, false, err
	}
	if response.Playlists == nil {
		return nil, false, ErrUnavailable
	}
	rows := response.Playlists
	more := len(rows) >= limit
	if response.More != nil {
		more = *response.More
	}
	if total := response.Total; total != nil && *total > 0 {
		// 达到总数后，上游可能重发首页并把 more 恢复为 true。
		remaining := max(0, *total-offset)
		rows = rows[:min(len(rows), remaining)]
		more = remaining > limit && (response.More == nil || more)
	}
	return collections(rows, category, limit), more, nil
}

type wyPlaylistTrackID int64

func (ref *wyPlaylistTrackID) UnmarshalJSON(raw []byte) error {
	*ref = 0
	var row struct {
		ID json.Number `json:"id"`
	}
	// 无效条目仍占一个原始位置，不能让后面的 ID 左移。
	if json.Unmarshal(raw, &row) == nil {
		n, _ := row.ID.Int64()
		if n > 0 && n < 10_000_000_000_000_000 {
			*ref = wyPlaylistTrackID(n)
		}
	}
	return nil
}

func (c *WY) Playlist(ctx context.Context, raw string, offset int) (model.Collection, error) {
	if offset < 0 {
		return model.Collection{}, ErrInput
	}
	n, err := number(raw)
	if err != nil {
		return model.Collection{}, err
	}
	type detail struct {
		playlist
		TrackIDs []wyPlaylistTrackID `json:"trackIds"`
	}
	var response struct {
		Result     detail          `json:"result"`
		Playlist   detail          `json:"playlist"`
		Privileges json.RawMessage `json:"privileges"`
	}
	ctx, cancel := context.WithTimeout(ctx, 9*time.Second)
	defer cancel()
	// 旧 /api/playlist/detail 实测会忽略 n，取完整榜单/歌单后再截断已太晚。
	// v6 返回有界的内联资料和完整曲目 ID，offset 由本地在同一份目录缓存中处理。
	if err = c.get(ctx, "/api/v6/playlist/detail", url.Values{"id": {strconv.FormatInt(n, 10)}, "n": {strconv.Itoa(wyPlaylistBatch)}, "s": {"0"}}, &response); err != nil {
		return model.Collection{}, err
	}
	p := response.Result
	if p.ID == 0 {
		p = response.Playlist
	}
	if p.ID != n {
		return model.Collection{}, ErrNotFound
	}
	if clean(p.Name, 200) == "" {
		return model.Collection{}, ErrUnavailable
	}
	out := collection(p.playlist, "歌单")
	wyApplyPrivileges(p.Tracks, response.Privileges)
	if !slices.ContainsFunc(p.TrackIDs, func(ref wyPlaylistTrackID) bool { return ref > 0 }) {
		// 只有内联资料时按实际返回的歌曲建立索引，上游忽略 n 时也能取到后面的批次。
		p.TrackIDs = nil
		seen := make(map[int64]bool, len(p.Tracks))
		for _, song := range p.Tracks {
			if song.ID > 0 && !seen[song.ID] && strings.TrimSpace(song.Name) != "" {
				seen[song.ID] = true
				p.TrackIDs = append(p.TrackIDs, wyPlaylistTrackID(song.ID))
			}
		}
		if len(p.TrackIDs) == 0 {
			if p.TrackCount > 0 || len(p.Tracks) > 0 {
				return model.Collection{}, ErrUnavailable
			}
			if offset != 0 {
				return model.Collection{}, ErrInput
			}
			out.Tracks = []model.Track{}
			return out, nil
		}
		out.TrackCount = max(out.TrackCount, len(p.TrackIDs))
	}
	if out.TrackCount == 0 {
		out.TrackCount = len(p.TrackIDs)
	}
	available := min(out.TrackCount, len(p.TrackIDs))
	if offset >= available {
		return model.Collection{}, ErrInput
	}
	end := offset + min(wyPlaylistBatch, available-offset)
	ids := make([]int64, 0, end-offset)
	seen := make(map[wyPlaylistTrackID]bool, end)
	for i, ref := range p.TrackIDs[:end] {
		if ref == 0 || seen[ref] {
			continue
		}
		seen[ref] = true
		if i >= offset {
			ids = append(ids, int64(ref))
		}
	}
	out.Tracks, err = c.playlistTracks(ctx, ids, p.Tracks)
	if err != nil {
		return model.Collection{}, err
	}
	if end < available {
		out.NextOffset = end
	}
	return out, nil
}

func (c *WY) playlistTracks(ctx context.Context, ids []int64, embedded []Song) ([]model.Track, error) {
	byID := make(map[int64]*Song, len(ids))
	remember := func(songs []Song) {
		for i := range songs {
			song := &songs[i]
			if byID[song.ID] == nil && strings.TrimSpace(song.Name) != "" {
				byID[song.ID] = song
			}
		}
	}
	remember(embedded)
	missing := make([]int64, 0, len(ids))
	for _, n := range ids {
		if byID[n] == nil {
			missing = append(missing, n)
		}
	}
	if len(missing) > 0 {
		songs, err := c.songDetails(ctx, missing)
		if err != nil {
			return nil, err
		}
		if songs == nil {
			return nil, ErrUnavailable
		}
		remember(songs)
	}
	// 详情回应可能重排、混入额外曲目或省略下架条目，最终顺序只由歌单 ID 决定。
	tracks := make([]model.Track, 0, len(ids))
	for _, n := range ids {
		if song := byID[n]; song != nil {
			if track, ok := c.convert(*song); ok {
				tracks = append(tracks, track)
			}
		}
	}
	return tracks, nil
}

type SearchArtist struct {
	ID         string `json:"id"`
	Name       string `json:"name"`
	CoverURL   string `json:"coverUrl"`
	TrackCount int    `json:"trackCount"`
}
type SearchAlbum struct {
	ID         string `json:"id"`
	Title      string `json:"title"`
	Artist     string `json:"artist"`
	CoverURL   string `json:"coverUrl"`
	TrackCount int    `json:"trackCount"`
}
type SearchResult struct {
	Tracks    []model.Track      `json:"tracks"`
	Playlists []model.Collection `json:"playlists"`
	Artists   []SearchArtist     `json:"artists"`
	Albums    []SearchAlbum      `json:"albums"`
	Total     int                `json:"total"`
	Page      int                `json:"page"`
	PageSize  int                `json:"pageSize"`
	HasMore   bool               `json:"hasMore"`
}

func (c *WY) Search(ctx context.Context, query, kind string, page int) (SearchResult, error) {
	return c.search(ctx, query, kind, page, true)
}

func (c *WY) search(ctx context.Context, query, kind string, page int, includeCovers bool) (SearchResult, error) {
	out := SearchResult{Tracks: []model.Track{}, Playlists: []model.Collection{}, Artists: []SearchArtist{}, Albums: []SearchAlbum{}, Page: page, PageSize: PageSize}
	query = strings.TrimSpace(query)
	types := map[string]string{"track": "1", "album": "10", "artist": "100", "playlist": "1000"}
	typ, ok := types[kind]
	if !ok || !utf8.ValidString(query) || utf8.RuneCountInString(query) > 200 || page < 1 || page > 50 {
		return out, ErrInput
	}
	if query == "" {
		return out, nil
	}
	var response struct {
		Privileges json.RawMessage `json:"privileges"`
		Result     struct {
			Songs         []Song     `json:"songs"`
			SongCount     int        `json:"songCount"`
			Playlists     []playlist `json:"playlists"`
			PlaylistCount int        `json:"playlistCount"`
			Artists       []Artist   `json:"artists"`
			ArtistCount   int        `json:"artistCount"`
			Albums        []Album    `json:"albums"`
			AlbumCount    int        `json:"albumCount"`
		} `json:"result"`
	}
	if err := c.get(ctx, "/api/search/get/web", url.Values{"s": {query}, "type": {typ}, "limit": {strconv.Itoa(PageSize)}, "offset": {strconv.Itoa((page - 1) * PageSize)}}, &response); err != nil {
		return out, err
	}
	r := response.Result
	switch kind {
	case "track":
		wyApplyPrivileges(r.Songs, response.Privileges)
		if !includeCovers {
			c.reuseSearchCovers(r.Songs)
		}
		out.Tracks = c.convertAll(r.Songs, PageSize)
		if includeCovers {
			out.Tracks = c.withSearchCovers(ctx, out.Tracks)
		}
		out.Total = r.SongCount
	case "playlist":
		out.Playlists = collections(r.Playlists, "歌单", PageSize)
		out.Total = r.PlaylistCount
	case "artist":
		for _, a := range r.Artists {
			cover := a.PicURL
			if cover == "" {
				cover = a.Img1v1URL
			}
			if a.ID > 0 {
				out.Artists = append(out.Artists, SearchArtist{id(a.ID), clean(a.Name, 200), image(cover), max(a.MusicSize, 0)})
			}
			if len(out.Artists) == PageSize {
				break
			}
		}
		out.Total = r.ArtistCount
	case "album":
		for _, a := range r.Albums {
			if a.ID > 0 {
				out.Albums = append(out.Albums, SearchAlbum{id(a.ID), clean(a.Name, 200), clean(a.Artist.Name, 200), image(a.PicURL), max(a.Size, 0)})
			}
			if len(out.Albums) == PageSize {
				break
			}
		}
		out.Total = r.AlbumCount
	}
	if out.Total < 0 {
		out.Total = 0
	}
	return out, nil
}

func (song *Song) albumInfo() *Album {
	if song.Album.ID == 0 {
		return &song.AL
	}
	return &song.Album
}

// 内部匹配跳过详情请求，但不清除已知同曲同专辑的封面。
func (c *WY) reuseSearchCovers(songs []Song) {
	c.mu.Lock()
	defer c.mu.Unlock()
	for i := range songs {
		album := songs[i].albumInfo()
		if album.ID <= 0 || album.PicURL != "" {
			continue
		}
		trackID := id(songs[i].ID)
		if c.music[trackID]["albumId"] == album.ID {
			album.PicURL = c.tracks[trackID].CoverURL
		}
	}
}

// 搜索轻量响应常省略专辑封面。批量补全最多一页的详情，避免逐首请求；
// 图片补全失败不丢弃已经取得的真实搜索结果，也不使用伪造唱片封面。
func (c *WY) withSearchCovers(ctx context.Context, tracks []model.Track) []model.Track {
	ids := []int64{}
	wanted := map[string]bool{}
	for _, track := range tracks {
		if track.CoverURL != "" {
			continue
		}
		n, err := number(track.ID)
		if err == nil {
			ids = append(ids, n)
			wanted[track.ID] = true
		}
	}
	if len(ids) == 0 {
		return tracks
	}
	bounded, cancel := context.WithTimeout(ctx, 3*time.Second)
	defer cancel()
	songs, err := c.songDetails(bounded, ids)
	if err != nil {
		return tracks
	}
	replacements := map[string]model.Track{}
	for _, song := range songs {
		if !wanted[id(song.ID)] {
			continue
		}
		if track, ok := c.convert(song); ok && track.CoverURL != "" {
			replacements[track.ID] = track
		}
	}
	for i, track := range tracks {
		if full, ok := replacements[track.ID]; ok {
			if len(full.CatalogQualities) == 0 {
				full.CatalogQualities = track.CatalogQualities
			}
			tracks[i] = full
		}
	}
	return tracks
}

func (c *WY) Lyrics(ctx context.Context, raw string) (Lyrics, error) {
	out := Lyrics{Lines: []LyricLine{}, Source: "网抑云"}
	n, err := number(raw)
	if err != nil {
		return out, err
	}
	type lyricPayload struct {
		Lyric string `json:"lyric"`
	}
	var response struct {
		LRC lyricPayload    `json:"lrc"`
		YRC json.RawMessage `json:"yrc"`
	}
	params := url.Values{"id": {strconv.FormatInt(n, 10)}, "lv": {"-1"}, "kv": {"-1"}, "tv": {"-1"}, "yv": {"0"}}
	if err = c.get(ctx, "/api/song/lyric", params, &response); err != nil {
		return out, err
	}
	var yrc lyricPayload
	// 逐字是可选字段，坏数据仍可用同一响应里的 LRC。
	_ = json.Unmarshal(response.YRC, &yrc)
	timed := parseMillisecondLyrics(yrc.Lyric, yrcWord, false)
	if hasTimedWords(timed) {
		out.Lines = timed
		return out, nil
	}
	out.Lines = ParseLRC(response.LRC.Lyric)
	if len(out.Lines) == 0 && len(timed) != 0 {
		out.Lines = timed
	}
	return out, nil
}
