package api

import (
	"bytes"
	"encoding/binary"
	"encoding/json"
	"image"
	"image/color"
	"image/jpeg"
	"image/png"
	"net/http"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"testing"

	"melora/internal/audiotags"
	"melora/internal/localmusic"
	"melora/internal/model"
	"melora/internal/provider"
	"melora/internal/store"
)

type metadataLibrary struct {
	Configured bool
	Tracks     []localmusic.Track
}

const (
	originalMetadataLyrics = "[00:01.000]原歌词"
	metadataAlbumArtist    = "保留专辑歌手"
)

func TestLocalMetadataEditsPersistAcrossRefreshAndRestart(t *testing.T) {
	for _, format := range []string{"mp3", "flac", "m4a"} {
		t.Run(format, func(t *testing.T) {
			fixture, db, root := setup(t, "")
			file, cover := writeMetadataFixture(t, root, format, 0600)
			neighborFile := filepath.Join(root, "其他歌曲.wav")
			if err := os.WriteFile(neighborFile, musicWave(), 0600); err != nil {
				t.Fatal(err)
			}
			s := startMetadataServer(t, fixture, db, root)
			listing := musicRequest[metadataLibrary](t, s, localMusicPath, nil)
			if !listing.Configured || len(listing.Tracks) != 2 {
				t.Fatalf("listing = %+v", listing)
			}
			index := slices.IndexFunc(listing.Tracks, func(track localmusic.Track) bool {
				return track.FileName == filepath.Base(file)
			})
			if index < 0 {
				t.Fatalf("test file missing from listing: %+v", listing)
			}
			id, neighbor := listing.Tracks[index].ID, listing.Tracks[1-index].Track
			trackURL := localMusicPath + "/" + id
			metadataURL := trackURL + "/metadata"
			original := musicRequest[localmusic.Metadata](t, s, metadataURL, nil)
			if !localmusic.ValidID(original.Revision) || !original.Writable || original.Sidecar ||
				original.Track.Title != "原歌名" || original.Track.Artist != "原歌手" || original.Track.Album != "原专辑" ||
				original.Track.Year != 1998 || original.Lyrics != originalMetadataLyrics {
				t.Fatalf("original metadata = %+v", original)
			}
			assertMetadataCover(t, s, original.Track.CoverURL, "image/png", cover)

			favoritesURL := "/api/v1/library/favorites/tracks"
			historyURL := "/api/v1/library/history"
			playlist := createAPIPlaylist(t, s)
			playlistURL := userPlaylistsPath + "/" + playlist.ID
			assertStatus(t, request(s, http.MethodPost, favoritesURL+"/"+id, nil, nil), http.StatusOK)
			assertStatus(t, request(s, http.MethodPost, historyURL, map[string]string{
				"trackId": id, "kind": "playlist", "contextId": playlist.ID,
			}, nil), http.StatusOK)
			assertStatus(t, request(s, http.MethodPost, playlistURL+"/tracks", map[string]string{"trackId": id}, nil), http.StatusOK)
			queueKey := strings.Repeat("a", 32)
			trackIDs := []string{neighbor.ID, id, id}
			playback := clientPlayback{Version: 1, TrackID: &id, Position: .25, Duration: 1, Rate: 1.25, Mode: "list"}
			assertStatus(t, request(s, http.MethodPatch, "/api/v1/client-state", map[string]any{
				"generation": db.DataIdentity().Generation,
				"queueKey":   queueKey,
				"queue": clientQueue{Version: 1, Track: &original.Track.Track, CollectionID: &playlist.ID,
					Queue: []model.Track{neighbor, original.Track.Track, original.Track.Track}, TrackIDs: trackIDs},
				"playback": playback,
			}, nil), http.StatusNoContent)

			first := musicRequest[localmusic.Track](t, s, metadataURL, map[string]any{
				"revision": original.Revision, "title": " 修改后的歌名 ",
			})
			want := original.Track.Track
			want.Title = "修改后的歌名"
			want.CoverURL = first.CoverURL
			assertMetadataTrack(t, first.Track, want)
			assertMetadataCover(t, s, first.CoverURL, "image/png", cover)
			afterTitle := musicRequest[localmusic.Metadata](t, s, metadataURL, nil)
			if afterTitle.Revision == original.Revision || afterTitle.Lyrics != originalMetadataLyrics {
				t.Fatalf("metadata after title-only edit = %+v", afterTitle)
			}
			assertMetadataWriteRejected(t, s, metadataURL, file, map[string]any{
				"revision": original.Revision, "title": "旧窗口覆盖",
			}, http.StatusConflict, "local_music_changed")

			newCover := metadataImage(t, true)
			newLyrics := "[00:00.250]编辑后的歌词"
			edited := musicRequest[localmusic.Track](t, s, metadataURL, map[string]any{
				"revision": afterTitle.Revision, "artist": "新歌手", "album": "新专辑", "year": 2026,
				"lyrics": newLyrics, "cover": newCover,
			})
			if edited.CoverURL == original.Track.CoverURL || edited.CoverURL == first.CoverURL {
				t.Fatalf("replacement cover reused cached URL: %q", edited.CoverURL)
			}
			want.Artist, want.Album, want.Year, want.CoverURL = "新歌手", "新专辑", 2026, edited.CoverURL
			assertState := func(s *Server, want model.Track, lyrics string) {
				t.Helper()
				got := musicRequest[localmusic.Metadata](t, s, metadataURL, nil)
				if got.Lyrics != lyrics || !localmusic.ValidID(got.Revision) {
					t.Fatalf("stored metadata = %+v, want lyrics %q", got, lyrics)
				}
				assertMetadataTrack(t, got.Track.Track, want)
				assertMetadataTrack(t, musicRequest[localmusic.Track](t, s, trackURL, nil).Track, want)
				liked := musicRequest[[]model.Track](t, s, favoritesURL, nil)
				if len(liked) != 1 {
					t.Fatalf("favorites = %+v", liked)
				}
				assertMetadataTrack(t, liked[0], want)
				entries := musicRequest[[]model.HistoryEntry](t, s, historyURL+"/entries", nil)
				if len(entries) != 1 || entries[0].Kind != "playlist" || entries[0].ContextID != playlist.ID {
					t.Fatalf("history entries = %+v", entries)
				}
				assertMetadataTrack(t, entries[0].Track, want)
				p := playlistResponse(t, request(s, http.MethodGet, playlistURL, nil, nil), http.StatusOK)
				if len(p.Tracks) != 1 || p.ID != playlist.ID {
					t.Fatalf("playlist detail = %+v", p)
				}
				assertMetadataTrack(t, p.Tracks[0], want)
				state := musicRequest[struct {
					QueueKey string
					Queue    clientQueue
					Playback clientPlayback
				}](t, s, "/api/v1/client-state", nil)
				if state.QueueKey != queueKey || state.Queue.Track == nil || len(state.Queue.Queue) != 3 ||
					!slices.Equal(state.Queue.TrackIDs, trackIDs) || state.Queue.CollectionID == nil || *state.Queue.CollectionID != playlist.ID ||
					state.Playback.TrackID == nil || *state.Playback.TrackID != id || state.Playback.Position != playback.Position ||
					state.Playback.Mode != playback.Mode || state.Playback.Rate != playback.Rate {
					t.Fatalf("client state = %+v", state)
				}
				assertMetadataTrack(t, *state.Queue.Track, want)
				assertMetadataTrack(t, state.Queue.Queue[0], neighbor)
				for _, entry := range state.Queue.Queue[1:] {
					assertMetadataTrack(t, entry, want)
				}
			}
			assertMetadataTrack(t, edited.Track, want)
			assertMetadataCover(t, s, edited.CoverURL, "image/jpeg", newCover)
			assertState(s, want, newLyrics)
			assertMetadataListing(t, s, localMusicPath+"?refresh=1", want, neighbor)
			assertState(s, want, newLyrics)

			s.Close()
			reopened, err := store.Open(filepath.Join(fixture.cfg.DataDir, "melora.db"))
			if err != nil {
				t.Fatal(err)
			}
			t.Cleanup(func() { _ = reopened.Close() })
			s = startMetadataServer(t, fixture, reopened, root)
			assertMetadataListing(t, s, localMusicPath, want, neighbor)
			assertState(s, want, newLyrics)
			assertMetadataCover(t, s, want.CoverURL, "image/jpeg", newCover)

			current := musicRequest[localmusic.Metadata](t, s, metadataURL, nil)
			cleared := musicRequest[localmusic.Track](t, s, metadataURL, map[string]any{
				"revision": current.Revision, "artist": "", "album": "", "year": 0, "lyrics": "", "cover": []byte{},
			})
			want.Artist, want.Album, want.Year, want.CoverURL = "", "", 0, ""
			assertMetadataTrack(t, cleared.Track, want)
			assertStatus(t, request(s, http.MethodGet, edited.CoverURL, nil, nil), http.StatusNotFound)
			assertMetadataListing(t, s, localMusicPath+"?refresh=1", want, neighbor)
			assertState(s, want, "")
			s.Close()
			s = startMetadataServer(t, fixture, reopened, root)
			assertMetadataListing(t, s, localMusicPath, want, neighbor)
			assertState(s, want, "")
			contents, err := os.ReadFile(file)
			if err != nil {
				t.Fatal(err)
			}
			if format == "m4a" && !bytes.Contains(contents, []byte(metadataAlbumArtist)) {
				t.Fatal("clearing the track artist removed the distinct album artist field")
			}
			audio := request(s, http.MethodGet, trackURL+"/audio?download=1", nil, nil)
			assertStatus(t, audio, http.StatusOK)
			if !bytes.Equal(audio.Body.Bytes(), contents) {
				t.Fatal("original track ID did not serve the edited file")
			}
		})
	}
}

func TestLocalMetadataRejectsInvalidAndFailedWrites(t *testing.T) {
	fixture, db, root := setup(t, "")
	file, _ := writeMetadataFixture(t, root, "mp3", 0600)
	if err := os.WriteFile(filepath.Join(root, "录音.wav"), musicWave(), 0600); err != nil {
		t.Fatal(err)
	}
	s := startMetadataServer(t, fixture, db, root)
	listing := musicRequest[metadataLibrary](t, s, localMusicPath, nil)
	if len(listing.Tracks) != 2 {
		t.Fatalf("listing = %+v", listing)
	}
	var url, waveURL string
	for _, track := range listing.Tracks {
		if filepath.Ext(track.FileName) == ".mp3" {
			url = localMusicPath + "/" + track.ID + "/metadata"
		} else {
			waveURL = localMusicPath + "/" + track.ID + "/metadata"
			assertMetadataWriteRejected(t, s, waveURL, filepath.Join(root, track.FileName), map[string]any{
				"revision": track.ID, "title": "不支持的格式",
			}, http.StatusUnprocessableEntity, "tag_unsupported")
		}
	}
	playlistErrorCode(t, request(s, http.MethodGet, waveURL, nil, nil), http.StatusUnprocessableEntity, "tag_unsupported")
	missing := localMusicPath + "/local:" + strings.Repeat("0", 64) + "/metadata"
	playlistErrorCode(t, request(s, http.MethodGet, missing, nil, nil), http.StatusConflict, "local_music_changed")
	metadata := musicRequest[localmusic.Metadata](t, s, url, nil)
	for _, tc := range []struct {
		name   string
		patch  map[string]any
		status int
	}{
		{"empty", map[string]any{}, http.StatusBadRequest},
		{"blank title", map[string]any{"title": " "}, http.StatusBadRequest},
		{"out-of-range year", map[string]any{"year": 999}, http.StatusUnprocessableEntity},
		{"invalid picture", map[string]any{"cover": []byte("not an image")}, http.StatusUnprocessableEntity},
	} {
		t.Run(tc.name, func(t *testing.T) {
			tc.patch["revision"] = metadata.Revision
			assertMetadataWriteRejected(t, s, url, file, tc.patch, tc.status, "invalid_metadata")
		})
	}

	// SQLite cannot commit the new local ID mapping after the database is closed.
	if err := db.Close(); err != nil {
		t.Fatal(err)
	}
	assertMetadataWriteRejected(t, s, url, file, map[string]any{
		"revision": metadata.Revision, "title": "不能写入",
	}, http.StatusInternalServerError, "tag_write_failed")
	if current := musicRequest[localmusic.Metadata](t, s, url, nil); current.Revision != metadata.Revision || current.Track.Title != metadata.Track.Title {
		t.Fatalf("failed edit changed the index: %+v", current)
	}
}

func TestLocalMetadataAuthenticationAndReadOnly(t *testing.T) {
	const token = "local-metadata-integration-test-auth-token"
	fixture, db, root := setup(t, token)
	file, _ := writeMetadataFixture(t, root, "mp3", 0400)
	s := startMetadataServer(t, fixture, db, root)
	login := request(s, http.MethodPost, "/api/v1/auth/session", map[string]string{"token": token}, nil)
	assertStatus(t, login, http.StatusOK)
	cookies := login.Result().Cookies()
	if len(cookies) != 1 {
		t.Fatalf("session cookies = %d", len(cookies))
	}
	cookie := cookies[0]
	w := request(s, http.MethodGet, localMusicPath, nil, cookie)
	assertStatus(t, w, http.StatusOK)
	var listing metadataLibrary
	if err := json.Unmarshal(w.Body.Bytes(), &listing); err != nil || len(listing.Tracks) != 1 {
		t.Fatalf("listing = %s (%v)", w.Body, err)
	}
	url := localMusicPath + "/" + listing.Tracks[0].ID + "/metadata"
	w = request(s, http.MethodGet, url, nil, cookie)
	assertStatus(t, w, http.StatusOK)
	var metadata localmusic.Metadata
	if err := json.Unmarshal(w.Body.Bytes(), &metadata); err != nil {
		t.Fatal(err)
	}
	patch := map[string]any{"revision": metadata.Revision, "title": "未授权修改"}
	before, err := os.ReadFile(file)
	if err != nil {
		t.Fatal(err)
	}
	assertStatus(t, request(s, http.MethodGet, url, nil, nil), http.StatusUnauthorized)
	assertStatus(t, request(s, http.MethodPatch, url, patch, nil), http.StatusUnauthorized)
	t.Run("file write permission", func(t *testing.T) {
		if os.Geteuid() == 0 {
			t.Skip("root can write a read-only test file")
		}
		if metadata.Writable {
			t.Fatal("read-only file advertised as writable")
		}
		playlistErrorCode(t, request(s, http.MethodPatch, url, patch, cookie), http.StatusForbidden, "music_read_only")
	})
	after, err := os.ReadFile(file)
	if err != nil || !bytes.Equal(before, after) {
		t.Fatalf("rejected write changed the file: %v", err)
	}
}

func startMetadataServer(t *testing.T, fixture *Server, db *store.Store, root string) *Server {
	t.Helper()
	cfg := fixture.cfg
	cfg.MusicRoot, cfg.DownloadRoot = root, ""
	s, err := New(cfg, db, fixture.demo, nil)
	if err != nil {
		t.Fatal(err)
	}
	s.live = &provider.Live{}
	t.Cleanup(s.Close)
	return s
}

func assertMetadataTrack(t *testing.T, got, want model.Track) {
	t.Helper()
	if got.ID != want.ID || got.ProviderID != "local" || got.Title != want.Title || got.Artist != want.Artist ||
		got.Album != want.Album || got.Year != want.Year || got.CoverURL != want.CoverURL || got.Duration != want.Duration || !got.CanDownload {
		t.Fatalf("track = %+v, want %+v", got, want)
	}
}

func assertMetadataListing(t *testing.T, s *Server, url string, edited, neighbor model.Track) {
	t.Helper()
	listing := musicRequest[metadataLibrary](t, s, url, nil)
	if !listing.Configured || len(listing.Tracks) != 2 {
		t.Fatalf("listing = %+v", listing)
	}
	for _, want := range []model.Track{edited, neighbor} {
		index := slices.IndexFunc(listing.Tracks, func(track localmusic.Track) bool { return track.ID == want.ID })
		if index < 0 {
			t.Fatalf("original ID %s missing in %+v", want.ID, listing)
		}
		assertMetadataTrack(t, listing.Tracks[index].Track, want)
	}
}

func assertMetadataCover(t *testing.T, s *Server, url, mime string, contents []byte) {
	t.Helper()
	w := request(s, http.MethodGet, url, nil, nil)
	assertStatus(t, w, http.StatusOK)
	if w.Header().Get("Content-Type") != mime || !bytes.Equal(w.Body.Bytes(), contents) {
		t.Fatalf("cover %q failed round trip, content type = %q", url, w.Header().Get("Content-Type"))
	}
}

func assertMetadataWriteRejected(t *testing.T, s *Server, url, file string, patch map[string]any, status int, code string) {
	t.Helper()
	before, err := os.ReadFile(file)
	if err != nil {
		t.Fatal(err)
	}
	info, err := os.Stat(file)
	if err != nil {
		t.Fatal(err)
	}
	playlistErrorCode(t, request(s, http.MethodPatch, url, patch, nil), status, code)
	after, err := os.ReadFile(file)
	if err != nil || !bytes.Equal(before, after) {
		t.Fatalf("rejected write changed file contents: %v", err)
	}
	current, err := os.Stat(file)
	if err != nil || !os.SameFile(info, current) || !info.ModTime().Equal(current.ModTime()) {
		t.Fatalf("rejected write replaced or modified the file: %v", err)
	}
	entries, err := filepath.Glob(filepath.Join(filepath.Dir(file), ".melora-*.tmp"))
	if err != nil || len(entries) != 0 {
		t.Fatalf("staged files left behind: %v (%v)", entries, err)
	}
}

func writeMetadataFixture(t *testing.T, root, format string, permissions os.FileMode) (string, []byte) {
	t.Helper()
	var raw []byte
	switch format {
	case "mp3":
		frame := make([]byte, 417)
		copy(frame, []byte{0xff, 0xfb, 0x90, 0x64})
		raw = bytes.Repeat(frame, 3)
	case "flac":
		info := make([]byte, 34)
		binary.BigEndian.PutUint16(info[0:2], 4096)
		binary.BigEndian.PutUint16(info[2:4], 4096)
		binary.BigEndian.PutUint64(info[10:18], 44100<<44|1<<41|15<<36|44100)
		raw = append([]byte("fLaC\x80\x00\x00\x22"), info...)
		raw = append(raw, 0xff, 0xf8, 0, 0, 0, 0)
	case "m4a":
		raw = metadataM4A()
	default:
		t.Fatalf("unknown fixture format %s", format)
	}
	title, artist, album, year, lyrics := "原歌名", "原歌手", "原专辑", 1998, originalMetadataLyrics
	cover := metadataImage(t, false)
	var audio bytes.Buffer
	_, err := audiotags.Edit(t.Context(), bytes.NewReader(raw), int64(len(raw)), &audio, format, audiotags.Changes{
		Title: &title, Artist: &artist, Album: &album, Year: &year, Lyrics: &lyrics, Cover: &cover,
	})
	if err != nil {
		t.Fatal(err)
	}
	file := filepath.Join(root, "测试歌曲."+format)
	if err := os.WriteFile(file, audio.Bytes(), permissions); err != nil {
		t.Fatal(err)
	}
	return file, cover
}

func metadataImage(t *testing.T, useJPEG bool) []byte {
	t.Helper()
	img := image.NewRGBA(image.Rect(0, 0, 3, 2))
	img.Set(1, 1, color.RGBA{R: 100, G: 25, B: 125, A: 255})
	var buf bytes.Buffer
	var err error
	if useJPEG {
		err = jpeg.Encode(&buf, img, nil)
	} else {
		err = png.Encode(&buf, img)
	}
	if err != nil {
		t.Fatal(err)
	}
	return buf.Bytes()
}

// 最小单音轨 ISO BMFF 容器，测试无需外部编码器。
func metadataM4A() []byte {
	ftyp := metadataAtom("ftyp", []byte("M4A \x00\x00\x00\x00M4A "))
	mdat := metadataAtom("mdat", []byte{1, 2, 3, 4})
	chunk := make([]byte, 12)
	binary.BigEndian.PutUint32(chunk[4:8], 1)
	binary.BigEndian.PutUint32(chunk[8:12], uint32(len(ftyp)+8))
	stco := metadataAtom("stco", chunk)
	sample := metadataAtom("mp4a", make([]byte, 28))
	stsd := metadataAtom("stsd", []byte{0, 0, 0, 0, 0, 0, 0, 1}, sample)
	minf := metadataAtom("minf", metadataAtom("stbl", stco, stsd))
	handler := metadataAtom("hdlr", make([]byte, 8), []byte("soun"))
	duration := make([]byte, 20)
	binary.BigEndian.PutUint32(duration[12:16], 44100)
	binary.BigEndian.PutUint32(duration[16:20], 44100)
	mdia := metadataAtom("mdia", handler, metadataAtom("mdhd", duration), minf)
	albumArtist := metadataAtom("aART", metadataAtom("data", []byte{0, 0, 0, 1, 0, 0, 0, 0}, []byte(metadataAlbumArtist)))
	userData := metadataAtom("udta", metadataAtom("meta", make([]byte, 4), metadataAtom("ilst", albumArtist)))
	return bytes.Join([][]byte{ftyp, mdat, metadataAtom("moov", metadataAtom("trak", mdia), userData)}, nil)
}

func metadataAtom(kind string, parts ...[]byte) []byte {
	box := make([]byte, 8)
	copy(box[4:], kind)
	for _, part := range parts {
		box = append(box, part...)
	}
	binary.BigEndian.PutUint32(box, uint32(len(box)))
	return box
}
