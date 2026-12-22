package davsync

import (
	"bytes"
	"compress/gzip"
	"context"
	"crypto/sha256"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"maps"
	"slices"
	"strings"
	"testing"
)

const (
	phone  = "89de5743-7a5c-45f6-9908-5c85577162de"
	tablet = "973ee44e-9613-491a-9662-52759dea18fb"
	server = "b06459fc-8a33-4d4a-8e79-5eff37e79a11"
)

type memoryFiles struct {
	data     map[string][]byte
	writes   []string
	writeErr error
}

func newFiles() *memoryFiles { return &memoryFiles{data: make(map[string][]byte)} }

func (f *memoryFiles) List(context.Context) ([]string, error) {
	names := slices.Sorted(maps.Keys(f.data))
	slices.Reverse(names)
	return names, nil
}

func (f *memoryFiles) Read(_ context.Context, name string) ([]byte, error) {
	return f.data[name], nil
}

func (f *memoryFiles) Write(_ context.Context, name string, content []byte) error {
	f.writes = append(f.writes, name)
	f.data[name] = bytes.Clone(content)
	return f.writeErr
}

func song(id int) Row {
	return Row{"source": "kw", "songmid": fmt.Sprint(id), "name": fmt.Sprintf("曲目%d", id)}
}
func playlist(tracks ...Row) Row {
	if tracks == nil {
		tracks = []Row{}
	}
	return Row{"id": "phone-31", "name": "收藏歌单", "songs": tracks}
}
func book(id, pos, updated int64) Row {
	chapter := song(int(id))
	chapter["albumId"] = "456"
	chapter["isBookChapter"] = true
	return Row{
		"song": chapter, "positionMs": pos * 1000, "durationMs": 180_000, "completed": false, "updatedAt": updated,
	}
}

func change(device string, sequence int64, field string, value Row) *edit {
	return &edit{key: rowID{field, Key(field, value)}, clock: clock{device: sequence}, ancestor: clock{}, after: value}
}

func install(t *testing.T, files *memoryFiles, record replica) string {
	t.Helper()
	if record.floor == nil {
		record.floor = make(map[string]int64)
	}
	name, data, err := encodeReplica(record)
	if err != nil {
		t.Fatal(err)
	}
	files.data[name] = data
	return name
}

func run(t *testing.T, files *memoryFiles, local Rows, baseline json.RawMessage) Result {
	t.Helper()
	result, err := Sync(t.Context(), files, nil, server, local, baseline)
	if err != nil {
		t.Fatal(err)
	}
	return result
}

func written(t *testing.T, files *memoryFiles) *edit {
	t.Helper()
	name := files.writes[len(files.writes)-1]
	result, _, err := decodeReplica(name, files.data[name])
	if err != nil || len(result.edits) != 1 {
		t.Fatalf("published device file = %+v, %v", result, err)
	}
	return result.edits[0]
}

func TestReadAndroidWritesOnlyOwnVersionAndIsIdempotent(t *testing.T) {
	files := newFiles()
	mobileSong := put(song(11), "songmid", "MUSIC_11")
	install(t, files, replica{device: phone, sequence: 1, edits: []*edit{
		change(phone, 1, "favorites", mobileSong),
		change(phone, 1, "favoritePlaylists", Row{"source": "kw", "id": "digest-8__47", "name": "官方歌单"}),
		change(phone, 1, "favoriteAlbums", Row{"source": "kw", "name": "专辑", "artist": "歌手"}),
		change(phone, 1, "favoriteArtists", Row{"source": "kw", "name": "歌手"}),
		change(phone, 1, "playlists", playlist(mobileSong)),
		change(phone, 1, "recents", put(song(11), "playedAt", 1720000000000)),
		change(phone, 1, "recentContainers", Row{"source": "kw", "kind": "chart", "id": "17", "name": "榜单", "updatedAt": 1720000000000}),
		change(phone, 1, "books", book(17, 27, 1720000001000)),
	}})
	synced := run(t, files, Rows{"favorites": {song(20)}}, nil)
	if !synced.Changed || synced.Conflicts != 0 || len(synced.Incoming) != 8 || len(files.writes) != 1 {
		t.Fatalf("unexpected sync result: %+v / %v", synced, files.writes)
	}
	if !sameJSON(synced.Incoming["favorites"][0], mobileSong) || !sameJSON(synced.Incoming["books"][0], book(17, 27, 1720000001000)) {
		t.Fatalf("Android rows failed to round trip: %v", synced.Incoming)
	}
	entry := written(t, files)
	if entry.clock[server] != 1 || entry.key.id != "kw_20" {
		t.Fatalf("wrong published edit: %+v", entry)
	}

	local := synced.Incoming
	// On the Web the Android alias and the local canonical ID represent one track.
	local["favorites"] = []Row{song(11), song(20)}
	next := run(t, files, local, synced.Baseline)
	if next.Changed || len(next.Incoming) != 0 || len(files.writes) != 1 {
		t.Fatalf("unchanged records published again: %+v / %v", next, files.writes)
	}
}

func TestAndroidDeletionSuppressesOldRowsAndWebDoesNotPublishDeletes(t *testing.T) {
	files := newFiles()
	original := put(song(41), "songmid", "MUSIC_41")
	old := install(t, files, replica{device: phone, sequence: 1, edits: []*edit{change(phone, 1, "favorites", original)}})
	initial := run(t, files, Rows{"favorites": {song(43)}}, nil)
	delete(files.data, old)
	deleted := change(phone, 2, "favorites", original)
	deleted.before, deleted.after, deleted.ancestor = original, nil, clock{phone: 1}
	install(t, files, replica{device: phone, sequence: 2, edits: []*edit{deleted}})
	next := run(t, files, Rows{"favorites": {song(41)}}, initial.Baseline)
	if next.Changed || len(next.Incoming) != 0 || len(files.writes) != 1 || written(t, files).key.id != "kw_43" {
		t.Fatalf("old records resurrected or missing local favorite deleted: %+v", next)
	}
}

func TestHistoryWindowRejectsClearedPlaysAndAcceptsRealReplay(t *testing.T) {
	files := newFiles()
	before := put(song(21), "playedAt", 155)
	removed := change(phone, 2, "recents", before)
	removed.before, removed.after, removed.ancestor, removed.deletedPlaybackTime = before, nil, clock{phone: 1}, 155
	install(t, files, replica{device: phone, sequence: 2, clearedAt: 100,
		floor: map[string]int64{"recents": 110},
		edits: []*edit{removed, change(phone, 1, "recents", put(song(23), "playedAt", 98))},
	})
	replayed := put(song(21), "playedAt", 200)
	result := run(t, files, Rows{"recents": {put(song(92), "playedAt", 96), replayed}}, nil)
	entry := written(t, files)
	if !result.Changed || len(result.Incoming) != 0 || !sameJSON(entry.after, replayed) ||
		entry.before != nil || !maps.Equal(entry.clock, clock{phone: 2, server: 1}) {
		t.Fatalf("wrong replay: %+v, %+v", result, entry)
	}
}

func TestSameNumberRecentTrackAndChapterImportAfterUpgrade(t *testing.T) {
	for _, chapterMid := range []string{"81", "MUSIC_81"} {
		t.Run(chapterMid, func(t *testing.T) {
			files := newFiles()
			track := put(song(81), "playedAt", 155)
			chapter := book(81, 4, 160)["song"].(Row)
			chapter["songmid"], chapter["playedAt"] = chapterMid, 160
			install(t, files, replica{device: phone, sequence: 1, edits: []*edit{change(phone, 1, "recents", track)}})
			install(t, files, replica{device: tablet, sequence: 1, edits: []*edit{change(tablet, 1, "recents", chapter)}})

			oldKey := (rowID{"recents", "kw:81"}).baselineKey()
			old, err := json.Marshal(checkout{Version: 1, Rows: map[string]seenRow{oldKey: {Stamp: phone + ":1"}}})
			if err != nil {
				t.Fatal(err)
			}
			first := run(t, files, nil, old)
			recents := first.Incoming["recents"]
			if first.Changed || first.Conflicts != 0 || len(recents) != 2 ||
				!sameJSON(recents[0], chapter) || !sameJSON(recents[1], track) {
				t.Fatalf("旧版标记丢失同号记录: %+v", first)
			}
			next := run(t, files, first.Incoming, first.Baseline)
			if next.Changed || next.Conflicts != 0 || len(next.Incoming) != 0 {
				t.Fatalf("重复同步不应更改同号记录: %+v", next)
			}
		})
	}
}

func TestPublishesSameNumberRecentTrackAndChapterWithCompatibleWireKeys(t *testing.T) {
	files := newFiles()
	track := put(song(81), "playedAt", 160)
	chapter := put(book(81, 4, 155)["song"].(Row), "playedAt", 155)
	local := Rows{"recents": {track, chapter}}
	first := run(t, files, local, nil)
	if !first.Changed || first.Conflicts != 0 || len(files.writes) != 1 {
		t.Fatalf("同号记录无法发布: %+v", first)
	}
	name := files.writes[0]
	device, _, err := decodeReplica(name, files.data[name])
	if err != nil || len(device.edits) != 2 {
		t.Fatalf("安卓原始键重复或缺失: %+v %v", device, err)
	}
	if device.edits[0].key.id != "kw_81" || !isChapter(device.edits[0].after) ||
		device.edits[1].key.id != "kw_MUSIC_81" || isChapter(device.edits[1].after) {
		t.Fatalf("章节保留原始编号，歌曲应使用已有别名: %+v", device.edits)
	}
	peer, err := Sync(t.Context(), files, nil, phone, nil, nil)
	if err != nil || peer.Conflicts != 0 || len(peer.Incoming["recents"]) != 2 {
		t.Fatalf("同步到另一设备缺失同号记录: %+v %v", peer, err)
	}
	next := run(t, files, local, first.Baseline)
	if next.Changed || next.Conflicts != 0 || len(next.Incoming) != 0 {
		t.Fatalf("别名应和原编号视为同一条歌曲记录: %+v", next)
	}
}

func TestRecentChapterDeletionKeepsSameNumberTrack(t *testing.T) {
	for _, withoutPayload := range []bool{false, true} {
		t.Run(fmt.Sprintf("withoutPayload=%t", withoutPayload), func(t *testing.T) {
			files := newFiles()
			track := put(put(song(81), "songmid", "MUSIC_81"), "playedAt", 151)
			chapter := put(book(81, 4, 155)["song"].(Row), "playedAt", 155)
			install(t, files, replica{device: tablet, sequence: 1, edits: []*edit{change(tablet, 1, "recents", track)}})
			deleted := change(phone, 2, "recents", chapter)
			deleted.before, deleted.after, deleted.deletedPlaybackTime = chapter, nil, 155
			if withoutPayload {
				// 旧客户端的删除决议仅带原始键和时间。被它覆盖的分支仍可提供类型。
				other := "078f537d-acff-49c8-b854-9df04d6a93f1"
				install(t, files, replica{device: other, sequence: 1, edits: []*edit{change(other, 1, "recents", chapter)}})
				deleted.before = nil
				deleted.clock[other], deleted.ancestor[other] = 1, 1
			}
			install(t, files, replica{device: phone, sequence: 2, edits: []*edit{deleted}})
			result := run(t, files, Rows{"recents": {chapter}}, nil)
			recents := result.Incoming["recents"]
			if result.Changed || result.Conflicts != 0 || len(recents) != 1 || !sameJSON(recents[0], track) {
				t.Fatalf("删除章节影响同号歌曲或恢复了旧记录: %+v", result)
			}
		})
	}
}

func TestRecentChapterReplayRemainsVisibleWithAlternateWireKey(t *testing.T) {
	files := newFiles()
	track := put(song(81), "playedAt", 150)
	chapter := put(book(81, 4, 155)["song"].(Row), "playedAt", 155)
	install(t, files, replica{device: tablet, sequence: 1, edits: []*edit{change(tablet, 1, "recents", track)}})
	deleted := change(phone, 2, "recents", chapter)
	deleted.before, deleted.after, deleted.deletedPlaybackTime = chapter, nil, 155
	install(t, files, replica{device: phone, sequence: 2, edits: []*edit{deleted}})

	local := Rows{"recents": {track, put(chapter, "playedAt", 200)}}
	first := run(t, files, local, nil)
	entry := written(t, files)
	if !first.Changed || first.Conflicts != 0 || entry.key.id != "kw_MUSIC_81" || entry.ancestor[phone] != 2 {
		t.Fatalf("新播放未保留删除分支和另一个原始键: %+v %+v", first, entry)
	}
	second := run(t, files, local, first.Baseline)
	if second.Changed || second.Conflicts != 0 || len(second.Incoming) != 0 {
		t.Fatalf("旧删除标记覆盖新播放，或重复发布同一记录: %+v", second)
	}
}

func TestPlaylistAddsOnlyUnseenMembersAndRetainsAndroidMetadata(t *testing.T) {
	files := newFiles()
	original := playlist(song(1), song(2))
	install(t, files, replica{device: phone, sequence: 1, edits: []*edit{change(phone, 1, "playlists", original)}})
	initial := run(t, files, Rows{"playlists": {original}}, nil)
	remote := put(playlist(song(1), song(8)), "lastSyncedUids", []string{"kw_1"})
	remote["importSource"] = Row{"source": "wy", "value": "123"}
	update := change(phone, 2, "playlists", remote)
	update.before, update.ancestor = original, clock{phone: 1}
	install(t, files, replica{device: phone, sequence: 2, edits: []*edit{update}})
	// Two installations can create a playlist with the same name under different IDs.
	local := put(playlist(song(1), song(2), song(9)), "id", "go-1")
	got := run(t, files, Rows{"playlists": {local}}, initial.Baseline)
	entry := written(t, files)
	expected := put(remote, "songs", []Row{song(1), song(8), song(9)})
	if !got.Changed || got.Conflicts != 0 || len(got.Incoming["playlists"]) != 1 ||
		!sameJSON(entry.before, remote) || !sameJSON(entry.after, expected) {
		t.Fatalf("unexpected playlist merge: %v, %v", got.Incoming, entry.after)
	}
	additions, _ := rowSongs(got.Incoming["playlists"][0])
	if !sameJSON(additions, []Row{song(8)}) {
		t.Fatalf("expected only incoming chapter's tracks, got %v", additions)
	}
}

func TestEmptyPlaylistRetainsObservedMembershipAcrossProcessRestart(t *testing.T) {
	files := newFiles()
	install(t, files, replica{device: phone, sequence: 1, edits: []*edit{change(phone, 1, "playlists", playlist())}})
	first := run(t, files, Rows{"playlists": {playlist()}}, nil)
	next := run(t, files, Rows{"playlists": {playlist(song(6))}}, first.Baseline)
	if !next.Changed || !sameJSON(written(t, files).after, playlist(song(6))) {
		t.Fatalf("first member was not published: %+v", next)
	}
}

func TestImportedPlaylistSyncPreservesSourceStateAndCommonVersion(t *testing.T) {
	before := playlist(song(1), song(2), song(4))
	before["importSource"] = Row{"source": "kw", "value": "https://www.kuwo.cn/playlist_detail/42"}
	before["lastSyncedUids"] = []string{"kw_1", "kw_2", "kw_3"}
	before["excludedImportedUids"] = []string{"kw_3"}
	before["locallyAddedUids"] = []string{"kw_4"}
	after := put(before, "songs", []Row{song(2), song(5), song(4)})
	after["lastSyncedUids"] = []string{"kw_2", "kw_5", "kw_3"}

	for _, scenario := range []string{"pull", "publish", "conflict", "media"} {
		t.Run(scenario, func(t *testing.T) {
			files := newFiles()
			install(t, files, replica{device: phone, sequence: 1, edits: []*edit{change(phone, 1, "playlists", before)}})
			first := run(t, files, Rows{"playlists": {before}}, nil)
			local := before
			if scenario == "publish" {
				local = after
			} else {
				remoteRow := after
				if scenario == "media" {
					chapter := put(song(2), "isBookChapter", true)
					chapter["albumId"] = "99"
					remoteRow = put(after, "songs", []Row{chapter, song(5), song(4)})
				}
				remote := change(phone, 2, "playlists", remoteRow)
				remote.before, remote.ancestor = before, clock{phone: 1}
				install(t, files, replica{device: phone, sequence: 2, edits: []*edit{remote}})
				if scenario == "conflict" {
					local = put(before, "songs", []Row{song(4), song(1), song(2)})
				}
			}
			got := run(t, files, Rows{"playlists": {local}}, first.Baseline)
			switch scenario {
			case "pull":
				if len(got.PlaylistUpdates) != 1 || got.PlaylistUpdates[0].Expected != ImportedPlaylistSignature(before) ||
					!sameJSON(got.PlaylistUpdates[0].Next, after) || got.Changed || len(got.Incoming) != 0 {
					t.Fatalf("错误的同步计划 %+v", got)
				}
				next := run(t, files, Rows{"playlists": {after}}, got.Baseline)
				if next.Changed || len(next.PlaylistUpdates) != 0 || len(next.Incoming) != 0 {
					t.Fatalf("重复同步 %+v", next)
				}
			case "publish":
				if !got.Changed || len(got.PlaylistUpdates) != 0 || !sameJSON(written(t, files).after, after) {
					t.Fatalf("曲目与来源基线未同时发布 %+v", got)
				}
			case "conflict", "media":
				if got.Conflicts != 1 || got.Changed || len(got.PlaylistUpdates) != 0 || len(got.Incoming) != 0 {
					t.Fatalf("并发编辑未保留 %+v", got)
				}
			}
		})
	}
}

func TestObservedBookCanChangeChapterButConcurrentJumpsRemainConflicts(t *testing.T) {
	files := newFiles()
	original := book(1, 28, 100)
	install(t, files, replica{device: phone, sequence: 1, edits: []*edit{change(phone, 1, "books", original)}})
	first := run(t, files, Rows{"books": {original}}, nil)
	update := run(t, files, Rows{"books": {book(2, 12, 101)}}, first.Baseline)
	if !update.Changed {
		t.Fatal("intentional chapter jump was not published")
	}
	offline := change(tablet, 1, "books", book(3, 15, 102))
	offline.before, offline.ancestor, offline.clock[phone] = original, clock{phone: 1}, 1
	install(t, files, replica{device: tablet, sequence: 1, edits: []*edit{offline}})
	result := run(t, files, Rows{"books": {book(2, 30, 109)}}, update.Baseline)
	if result.Conflicts != 1 || result.Changed || len(result.Incoming) > 0 || len(files.writes) != 1 {
		t.Fatalf("concurrent chapter jumps got overwritten: %+v", result)
	}
}

func TestBookRewindRemainsRelevantAfterListeningPastEarlierPosition(t *testing.T) {
	files := newFiles()
	original := book(1, 45, 100)
	first := run(t, files, Rows{"books": {original}}, nil)
	rewind := run(t, files, Rows{"books": {book(1, 9, 101)}}, first.Baseline)
	current := book(1, 46, 102)
	update := run(t, files, Rows{"books": {current}}, rewind.Baseline)
	entry := written(t, files)
	if entry.rewind == nil || *entry.rewind != (revision{server, 2}) {
		t.Fatalf("lost rewind while advancing: %+v", entry)
	}
	offline := change(phone, 1, "books", book(1, 52, 103))
	offline.before, offline.ancestor, offline.clock[server] = original, clock{server: 1}, 1
	install(t, files, replica{device: phone, sequence: 1, edits: []*edit{offline}})
	got := run(t, files, Rows{"books": {current}}, update.Baseline)
	if got.Changed || got.Conflicts != 1 || len(got.Incoming) != 0 {
		t.Fatalf("offline checkpoint ignored rewind: %+v", got)
	}
}

func TestConcurrentForwardCheckpointsChooseFurthest(t *testing.T) {
	files := newFiles()
	original := book(1, 20, 100)
	install(t, files, replica{device: phone, sequence: 1, edits: []*edit{change(phone, 1, "books", original)}})
	first := run(t, files, Rows{"books": {original}}, nil)
	advanced := book(1, 30, 101)
	local := run(t, files, Rows{"books": {advanced}}, first.Baseline)
	offline := change(tablet, 1, "books", book(1, 45, 103))
	offline.before, offline.ancestor, offline.clock[phone] = original, clock{phone: 1}, 1
	install(t, files, replica{device: tablet, sequence: 1, edits: []*edit{offline}})
	got := run(t, files, Rows{"books": {advanced}}, local.Baseline)
	if got.Changed || got.Conflicts != 0 || len(got.Incoming["books"]) != 1 || !sameJSON(got.Incoming["books"][0], offline.after) {
		t.Fatalf("forward checkpoints failed to merge: %+v", got)
	}
}

func TestLegacyAndIncompleteUploadFallbackRejectsChecksumMismatch(t *testing.T) {
	files, legacy := newFiles(), newFiles()
	install(t, legacy, replica{device: phone, sequence: 1, edits: []*edit{change(phone, 1, "favorites", song(64))}})
	lib := make(Rows)
	for _, field := range libraryFields {
		lib[field] = []Row{}
	}
	lib["favorites"] = []Row{song(65)}
	legacy.data[LegacyFilename], _ = json.Marshal(Row{"version": 1, "library": lib, "books": []Row{}})
	broken := install(t, files, replica{device: phone, sequence: 2, edits: []*edit{change(phone, 2, "favorites", song(66))}})
	files.data[broken] = []byte("{")
	got, err := Sync(t.Context(), files, legacy, server, nil, nil)
	if err != nil || len(got.Incoming["favorites"]) != 2 || !sameJSON(got.Incoming["favorites"][1], song(65)) {
		t.Fatalf("legacy fallback: %+v, %v", got, err)
	}
	files.data[broken] = []byte("{}")
	if _, err := Sync(t.Context(), files, legacy, server, Rows{"favorites": {song(67)}}, got.Baseline); err == nil || err.Error() != "WebDAV 同步记录校验失败" || len(files.writes) != 0 {
		t.Fatalf("successfully parsed bad checksum must stop writes, got %v / %v", err, files.writes)
	}
}

func TestMissingPreviouslyObservedFileStopsSync(t *testing.T) {
	files := newFiles()
	name := install(t, files, replica{device: phone, sequence: 1, edits: []*edit{change(phone, 1, "favorites", song(15))}})
	first := run(t, files, nil, nil)
	delete(files.data, name)
	_, err := Sync(t.Context(), files, nil, server, Rows{"favorites": {song(15), song(16)}}, first.Baseline)
	if err == nil || err.Error() != "无法读回先前的设备记录，请检查同步目录后重试" || len(files.writes) > 0 {
		t.Fatalf("lost peer file was silently ignored: %v", err)
	}
}

func TestLostWriteAcknowledgmentRecoversRemoteSequenceAndReplaysImport(t *testing.T) {
	files := newFiles()
	install(t, files, replica{device: phone, sequence: 1, edits: []*edit{change(phone, 1, "favorites", song(12))}})
	local := Rows{"favorites": {song(15)}}
	files.writeErr = errors.New("远端已保存，但响应丢失")
	failed, err := Sync(t.Context(), files, nil, server, local, nil)
	if err == nil || failed.Baseline != nil {
		t.Fatalf("acknowledgment was not required: %+v, %v", failed, err)
	}
	files.writeErr = nil
	next := run(t, files, local, nil)
	if next.Changed || len(next.Incoming["favorites"]) != 1 || len(files.writes) != 1 {
		t.Fatalf("retry either rewrote its device file or lost the incoming favorite: %+v", next)
	}
}

func remoteFile(t *testing.T, files *memoryFiles, device string, sequence int64, document Row) string {
	t.Helper()
	data, err := json.Marshal(document)
	if err != nil {
		t.Fatal(err)
	}
	name := fmt.Sprintf("%s%s-%d-%x.json", replicaPrefix, device, sequence, sha256.Sum256(data))
	files.data[name] = data
	return name
}

func TestReplicaReadsPackedAndCompactedPlaylistAncestors(t *testing.T) {
	original := playlist(song(1), song(2))
	after := playlist(song(1), song(3))
	for _, version := range []int64{2, 3, 4} {
		t.Run(fmt.Sprint(version), func(t *testing.T) {
			files := newFiles()
			entry := change(phone, 2, "playlists", after)
			entry.ancestor, entry.before = clock{phone: 1}, original
			var name string
			if version == 2 {
				text, _ := json.Marshal([]Row{song(1), song(2)})
				before := playlist(
					Row{"source": "kw", "songmid": "1", packedAncestor: string(text)},
					Row{"source": "kw", "songmid": "2"},
				)
				name = remoteFile(t, files, phone, 2, Row{
					"version": 2, "device": phone, "sequence": 2, "clearedAt": 0, "historyFloor": Row{},
					"edits": []any{[]any{"playlists", "phone-31", entry.clock, entry.ancestor, before, after, false, nil, 0}},
				})
			} else {
				bytes, err := encodeVersion(replica{device: phone, sequence: 2, floor: make(map[string]int64), edits: []*edit{entry}}, version)
				if err != nil {
					t.Fatal(err)
				}
				name = fmt.Sprintf("%s%s-2-%x.json", replicaPrefix, phone, sha256.Sum256(bytes))
				files.data[name] = bytes
			}
			unpacked, _, err := decodeReplica(name, files.data[name])
			if err != nil || len(unpacked.edits) != 1 || !sameJSON(unpacked.edits[0].before, original) {
				t.Fatalf("v%d ancestor: %+v, %v", version, unpacked, err)
			}
			got := run(t, files, nil, nil)
			if len(got.Incoming["playlists"]) != 1 || !sameJSON(got.Incoming["playlists"][0], after) {
				t.Fatalf("v%d playlist: %+v", version, got)
			}
		})
	}
}

func TestLargePlaylistChoosesCompatibleCompactAndCompressedVersions(t *testing.T) {
	for _, test := range []struct{ fields, version int }{{32, 3}, {64, 4}} {
		t.Run(fmt.Sprint(test.version), func(t *testing.T) {
			songs := make([]Row, 4000)
			for i := range songs {
				songs[i] = song(i + 1)
				for field := range test.fields {
					songs[i][fmt.Sprint("info", field)] = 1
				}
			}
			before := playlist(songs...)
			entry := change(server, 2, "playlists", put(before, "name", "重命名后的长歌单"))
			entry.before, entry.ancestor = before, clock{server: 1}
			name, data, err := encodeReplica(replica{device: server, sequence: 2, floor: map[string]int64{}, edits: []*edit{entry}})
			if err != nil {
				t.Fatal(err)
			}
			var header struct{ Version int }
			if err = json.Unmarshal(data, &header); err != nil || header.Version != test.version {
				t.Fatalf("want version %d, got %d and %v", test.version, header.Version, err)
			}
			out, _, err := decodeReplica(name, data)
			if err != nil || !sameJSON(out.edits[0].before, before) {
				t.Fatalf("could not expand v%d ancestor, %v", test.version, err)
			}
		})
	}
}

func TestImportedPlaylistReplicaCarriesTenThousandSongsAndBaseline(t *testing.T) {
	songs := make([]Row, 10_000)
	uids := make([]string, len(songs))
	for i := range songs {
		songs[i] = song(i + 1)
		uids[i] = Key("songs", songs[i])
	}
	row := playlist(songs...)
	row["importSource"] = Row{"source": "kw", "value": "https://www.kuwo.cn/playlist_detail/42"}
	row["lastSyncedUids"] = uids
	next := put(row, "songs", slices.Clone(songs))
	slices.Reverse(next["songs"].([]Row))
	update := change(server, 2, "playlists", next)
	update.before, update.ancestor = row, clock{server: 1}
	filename, body, err := encodeReplica(replica{device: server, sequence: 2, floor: map[string]int64{}, edits: []*edit{update}})
	if err != nil {
		t.Fatal(err)
	}
	decoded, _, err := decodeReplica(filename, body)
	if err != nil || len(decoded.edits) != 1 || !sameJSON(decoded.edits[0].before, row) || !sameJSON(decoded.edits[0].after, next) {
		t.Fatal("大歌单同步记录回读不完整", err)
	}
}

func TestValidateRejectsLocalPathsInvalidProgressAndUnknownFields(t *testing.T) {
	cases := []Rows{
		{"favorites": {put(song(1), "uri", "content://music/private")}},
		{"favorites": {put(song(1), "img", "/storage/emulated/0/cover.jpg")}},
		{"playlists": {playlist(put(song(1), "source", "local"))}},
		{"playlists": {playlist(song(1), song(1))}},
		{"playlists": {put(playlist(song(1)), "description", "仅供网页使用")}},
		{"playlists": {put(playlist(song(1)), "lastSyncedUids", []string{"kw_1"})}},
		{"books": {put(book(1, 20, 100), "positionMs", -1)}},
		{"books": {put(book(1, 20, 100), "updatedAt", timestampMax+1)}},
		{"unknown": {song(1)}},
	}
	for _, rows := range cases {
		if err := Validate(rows); err == nil {
			t.Fatalf("invalid rows accepted: %v", rows)
		}
	}
	if err := Validate(Rows{"books": {book(1, 20, 100)}, "playlists": {playlist(song(1))}}); err != nil {
		t.Fatalf("valid records rejected: %v", err)
	}
}

func TestLoadFormerWebBaselinePreservesKeysWithUnescapedText(t *testing.T) {
	legacy := json.RawMessage(`{"version":1,"files":{},"rows":{"[\"favoriteArtists\",\"kw_A & B\"]":{"stamp":"legacy:0"}}}`)
	seen, err := loadBaseline(legacy)
	key := (rowID{"favoriteArtists", "kw_A & B"}).baselineKey()
	if err != nil || seen.Rows[key].Stamp != "legacy:0" {
		t.Fatalf("failed to recover browser baseline, %v / %v", seen, err)
	}
}

func TestDecoderRejectsExcessiveExpansionAndNewerUnsupportedVersion(t *testing.T) {
	files := newFiles()
	future := remoteFile(t, files, phone, 1, Row{
		"version": 5, "device": phone, "sequence": 1, "clearedAt": 0, "historyFloor": Row{}, "edits": []any{},
	})
	if _, _, err := decodeReplica(future, files.data[future]); err == nil || err.Error() != "设备记录版本不受支持，请升级乐屿后再同步" {
		t.Fatalf("unsupported device file version: %v", err)
	}

	// 主要约束解压后的体积，填充空格可让压缩后的 JSON 非常小。
	var compressed bytes.Buffer
	writer := gzip.NewWriter(&compressed)
	if _, err := io.CopyN(writer, strings.NewReader(strings.Repeat(" ", MaxFileBytes+1)), MaxFileBytes+1); err != nil {
		t.Fatal(err)
	}
	if err := writer.Close(); err != nil {
		t.Fatal(err)
	}
	id := remoteFile(t, files, phone, 2, Row{
		"version": 4, "device": phone, "sequence": 2, "clearedAt": 0, "historyFloor": Row{},
		"edits": base64.StdEncoding.EncodeToString(compressed.Bytes()),
	})
	if _, _, err := decodeReplica(id, files.data[id]); !errors.Is(err, sizeLimit) {
		t.Fatalf("decoded document exceeded byte limit: %v", err)
	}
}

func TestFileListingRetainsOverflowForSyncToReport(t *testing.T) {
	files := newFiles()
	name := replicaPrefix + phone + "-9999999999999999999-" + strings.Repeat("0", 64) + ".json"
	if !IsRecordName(name) {
		t.Fatal("transport must keep filenames matching the Android naming format")
	}
	files.data[name] = []byte("{}")
	_, err := Sync(t.Context(), files, nil, server, Rows{"favorites": {song(1)}}, nil)
	if err == nil || err.Error() != "设备记录序号超出支持范围" || len(files.writes) != 0 {
		t.Fatalf("overflowed sequence must prevent writes, got %v / %v", err, files.writes)
	}
}
