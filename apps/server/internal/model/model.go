package model

// 公共数据契约供 API、Provider 和下载 Worker 共享。
type Track struct {
	Year       int    `json:"year,omitempty"`
	ID         string `json:"id"`
	ProviderID string `json:"providerId"`
	Title      string `json:"title"`
	Artist     string `json:"artist"`
	Album      string `json:"album"`
	Duration   int    `json:"duration"`
	CoverURL   string `json:"coverUrl"`
	// CatalogQualities 只存单曲目录声明，缺失时保持未知。Qualities 是音源能尝试的档位。
	CatalogQualities []string `json:"catalogQualities,omitempty"`
	Qualities        []string `json:"qualities"`
	CanDownload      bool     `json:"canDownload"`
	BookAlbumID      string   `json:"bookAlbumId,omitempty"` // 已核实的有声书父专辑。
}
type Collection struct {
	// 上游仅返回节选或缺少可信总数，更新时不能据此移除旧歌曲。
	Incomplete bool `json:"incomplete,omitempty"`
	// 下一批从上游原始顺序的哪一项开始，不能用去重后的 Tracks 长度代替。
	NextOffset  int     `json:"nextOffset,omitempty"`
	ID          string  `json:"id"`
	ProviderID  string  `json:"providerId"`
	Title       string  `json:"title"`
	Artist      string  `json:"artist,omitempty"`
	Description string  `json:"description"`
	CoverURL    string  `json:"coverUrl"`
	TrackCount  int     `json:"trackCount"`
	PlayCount   *int64  `json:"playCount,omitempty"`
	Category    string  `json:"category"`
	Tracks      []Track `json:"tracks,omitempty"`
	// 部分目录仅提供缩写总播放量，保留原始精度用于展示。
	PlayCountLabel string `json:"playCountLabel,omitempty"`
}
type UserPlaylist struct {
	ID          string  `json:"id"`
	ProviderID  string  `json:"providerId"`
	Title       string  `json:"title"`
	Description string  `json:"description"`
	CoverURL    string  `json:"coverUrl"`
	TrackCount  int     `json:"trackCount"`
	Tracks      []Track `json:"tracks,omitempty"`
	CreatedAt   string  `json:"createdAt"`
	UpdatedAt   string  `json:"updatedAt"`

	ImportSource        *PlaylistSource `json:"importSource,omitempty"`
	LastSyncedIDs       []string        `json:"lastSyncedIDs,omitempty"`
	ExcludedImportedIDs []string        `json:"excludedImportedIDs,omitempty"`
	LocallyAddedIDs     []string        `json:"locallyAddedIDs,omitempty"`
	LastSyncedAt        string          `json:"lastSyncedAt,omitempty"`
	LastAttemptAt       string          `json:"lastAttemptAt,omitempty"`
	SyncWarning         string          `json:"syncWarning,omitempty"`
}

// PlaylistSource retains the Android-compatible public link and the resolved
// catalog ID. Some older synced links need resolving on the first Web update.
type PlaylistSource struct {
	Source string `json:"source"`
	Value  string `json:"value"`
	ID     string `json:"id,omitempty"`
}

// AudioSpec 来自实际音频头。零值表示音频头未提供可用信息。
type AudioSpec struct {
	Codec       string `json:"codec,omitempty"`
	BitDepth    int    `json:"bitDepth,omitempty"`
	SampleRate  int    `json:"sampleRate,omitempty"`
	BitrateKbps int    `json:"bitrateKbps,omitempty"`
}

type PlayInfo struct {
	TrackID          string     `json:"trackId"`
	URL              string     `json:"url"`
	MIMEType         string     `json:"mimeType"`
	ExpiresAt        string     `json:"expiresAt,omitempty"`
	Direct           bool       `json:"direct"`
	Quality          string     `json:"quality,omitempty"`
	QualityReported  bool       `json:"qualityReported"` // 仅音源显式返回档位时为真，URL 本身不能证明音质。
	AudioSpec        *AudioSpec `json:"audioSpec,omitempty"`
	VerifiedTier     string     `json:"verifiedTier,omitempty"`
	SourceID         string     `json:"sourceId,omitempty"`
	ResolvedSource   string     `json:"resolvedSource,omitempty"`
	ResourceID       string     `json:"resourceId,omitempty"`
	AttemptedSources []string   `json:"attemptedSources,omitempty"`
	PendingSources   []string   `json:"pendingSources,omitempty"` // 尚未完成即被取消，媒体失败后仍可重试
	ResolvedTrack    *Track     `json:"resolvedTrack,omitempty"`
}
type LibrarySummary struct {
	FavoriteTracks    int `json:"favoriteTracks"`
	FavoritePlaylists int `json:"favoritePlaylists"`
	History           int `json:"history"`
	HistoryTracks     int `json:"historyTracks"`
	HistoryPlaylists  int `json:"historyPlaylists"`
	HistoryAudiobooks int `json:"historyAudiobooks"`
	UserPlaylists     int `json:"userPlaylists"`
}

// 播放历史来源：单曲、歌单/榜单、听书专辑；旧记录默认 track。
const (
	HistoryKindTrack     = "track"
	HistoryKindPlaylist  = "playlist"
	HistoryKindAudiobook = "audiobook"
)

// HistoryKindValid 只接受已声明的来源，防止客户端写入任意分类。
func HistoryKindValid(kind string) bool {
	switch kind {
	case HistoryKindTrack, HistoryKindPlaylist, HistoryKindAudiobook:
		return true
	}
	return false
}

type HistoryEntry struct {
	Track          Track  `json:"track"`
	Kind           string `json:"kind"`
	ContextID      string `json:"contextId,omitempty"`
	PlayedAt       int64  `json:"playedAt"`
	PlayCount      int    `json:"playCount"`
	CompletedCount int    `json:"completedCount"`
	SkipCount      int    `json:"skipCount"`
	ListenedMs     int64  `json:"listenedMs"`
}
type DownloadJob struct {
	FileNameFormat string `json:"fileNameFormat,omitempty"`
	WriteLyrics    bool   `json:"writeLyrics"`
	WriteCover     bool   `json:"writeCover"`
	EmbedTags      bool   `json:"embedTags"`
	LyricsPath     string `json:"lyricsPath,omitempty"`
	CoverPath      string `json:"coverPath,omitempty"`
	TagsWritten    bool   `json:"tagsWritten"`
	WriteMetadata  bool   `json:"writeMetadata"`
	MetadataPath   string `json:"metadataPath,omitempty"`
	Warning        string `json:"warning,omitempty"`
	ID             string `json:"id"`
	Track          Track  `json:"track"`
	Quality        string `json:"quality"`
	State          string `json:"state"`
	BytesDone      int64  `json:"bytesDone"`
	BytesTotal     int64  `json:"bytesTotal"`
	Speed          int64  `json:"speed"`
	TargetPath     string `json:"targetPath"`
	Error          string `json:"error,omitempty"`
	CreatedAt      string `json:"createdAt"`
	UpdatedAt      string `json:"updatedAt"`
}
type LocalMusicSettings struct {
	AutoComplete bool   `json:"autoComplete"`
	PreferLocal  bool   `json:"preferLocal"`
	Enabled      bool   `json:"enabled"`
	Root         string `json:"root"`
	ExcludeShort bool   `json:"excludeShort"`
	ExcludeSmall bool   `json:"excludeSmall"`
}

type Settings struct {
	DownloadMode     string `json:"downloadMode,omitempty"`
	FileNameFormat   string `json:"fileNameFormat"`
	EmbedTags        bool   `json:"embedTags"`
	AutoSwitchSource bool   `json:"autoSwitchSource"`
	WriteMetadata    bool   `json:"writeMetadata"`
	DownloadRoot     string `json:"downloadRoot"`
	Concurrency      int    `json:"concurrency"`
	WriteLyrics      bool   `json:"writeLyrics"`
	WriteCover       bool   `json:"writeCover"`
	DefaultQuality   string `json:"defaultQuality"`
	ShowDirect       bool   `json:"showDirect"`
}

// CatalogMetadata 只保存目录返回的曲目身份与LX参数，绝不接收解析后的媒体URL或脚本凭据。
type CatalogMetadata struct {
	Track     Track          `json:"track"`
	MusicInfo map[string]any `json:"musicInfo,omitempty"`
	Partial   bool           `json:"partial,omitempty"`
}
