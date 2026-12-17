package catalog

import (
	"bytes"
	"compress/zlib"
	"encoding/base64"
	"io"
	"net/http"
	"reflect"
	"strings"
	"testing"

	"melora/internal/model"
)

func TestWYLyricsUsesSameRequestForVerifiedWordAndLineTimings(t *testing.T) {
	for _, tc := range []struct {
		name string
		yrc  any
		want LyricLine
	}{
		{
			name: "real timestamps and exact line text",
			yrc:  map[string]any{"lyric": "[1000,1300](1000,500,0)  海 &amp; (1775,525,0)风  "},
			want: LyricLine{Time: 1, Text: "海 & 风", Words: []LyricWord{
				{Time: 1, End: 1.5, Text: "海 & "},
				{Time: 1.775, End: 2.3, Text: "风"},
			}},
		},
		{
			name: "missing word timings",
			want: LyricLine{Time: 1, Text: "原逐行数据"},
		},
		{
			name: "malformed optional field",
			yrc:  []any{true},
			want: LyricLine{Time: 1, Text: "原逐行数据"},
		},
	} {
		t.Run(tc.name, func(t *testing.T) {
			calls := 0
			client := NewWY(doerFunc(func(req *http.Request) (*http.Response, error) {
				calls++
				if req.URL.Path != "/api/song/lyric" || req.URL.Query().Get("yv") != "0" || req.URL.Query().Get("id") != "123" {
					t.Fatalf("wrong lyrics request: %s", req.URL)
				}
				return response(map[string]any{"code": 200, "lrc": map[string]any{"lyric": "[00:01]原逐行数据"}, "yrc": tc.yrc}), nil
			}))
			got, err := client.Lyrics(t.Context(), "wy:123")
			if err != nil || !reflect.DeepEqual(got.Lines, []LyricLine{tc.want}) || calls != 1 {
				t.Fatalf("lyrics=%+v calls=%d err=%v", got, calls, err)
			}
		})
	}
}

func compressedLyricFixture(t *testing.T, plain []byte) []byte {
	t.Helper()
	var compressed bytes.Buffer
	writer := zlib.NewWriter(&compressed)
	if _, err := writer.Write(plain); err != nil {
		t.Fatal(err)
	}
	if err := writer.Close(); err != nil {
		t.Fatal(err)
	}
	return compressed.Bytes()
}

func TestKGLyricsDownloadsAdvertisedKRCWithSingleLRCFallback(t *testing.T) {
	payload := compressedLyricFixture(t, []byte("[offset:25]\r\n[1100,900]<0,200,0>晨<325,575,0>风\n"))
	const mask = "\x40\x47\x61\x77\x5e\x32\x74\x47\x51\x36\x31\x2d\xce\xd2\x6e\x69"
	for i := range payload {
		payload[i] ^= mask[i%len(mask)]
	}
	krc := base64.StdEncoding.EncodeToString(append([]byte("krc1"), payload...))
	for _, broken := range []bool{false, true} {
		var formats []string
		k := NewKG(kgTestDoer(func(r *http.Request) (*http.Response, error) {
			switch r.URL.Path {
			case "/app/i/getSongInfo.php":
				if !broken {
					t.Fatal("lyrics must reuse verified catalog metadata when available")
				}
				return kgTestResponse(kgTestColdSong(1)), nil
			case "/search":
				return kgTestResponse(map[string]any{"status": 200, "candidates": []any{
					map[string]any{"id": "99", "song": "测试歌曲", "singer": "测试歌手", "duration": 125000, "accesskey": "public-key", "krctype": "1", "contenttype": 0},
				}}), nil
			case "/download":
				fmt := r.URL.Query().Get("fmt")
				formats = append(formats, fmt)
				content := krc
				if fmt == "lrc" {
					content = base64.StdEncoding.EncodeToString([]byte("[00:01.100]晨风"))
				} else if broken {
					content = "bad-format!"
				}
				return kgTestResponse(map[string]any{"status": 200, "fmt": fmt, "content": content}), nil
			default:
				t.Fatalf("unexpected request %s", r.URL)
				return nil, nil
			}
		}))
		if !broken {
			k.metadata.put(model.CatalogMetadata{Track: model.Track{
				ID: "kg:" + kgTestHash(1), ProviderID: "kg", Title: "测试歌曲", Artist: "测试歌手", Duration: 125,
			}})
		}
		got, err := k.Lyrics(t.Context(), "kg:"+kgTestHash(1))
		if err != nil || len(got.Lines) != 1 || got.Lines[0].Text != "晨风" {
			t.Fatalf("lyrics=%+v err=%v", got, err)
		}
		if broken {
			if !reflect.DeepEqual(formats, []string{"krc", "lrc"}) || got.Lines[0].Words != nil {
				t.Fatalf("fallback formats=%v lyric=%+v", formats, got.Lines[0])
			}
		} else {
			want := []LyricWord{{Time: 1.125, End: 1.325, Text: "晨"}, {Time: 1.45, End: 2.025, Text: "风"}}
			if !reflect.DeepEqual(formats, []string{"krc"}) || !reflect.DeepEqual(got.Lines[0].Words, want) {
				t.Fatalf("formats=%v lyric=%+v", formats, got.Lines[0])
			}
		}
	}
}

func TestKWVerifiedLRCXTimingsAndPlainFallback(t *testing.T) {
	encoded := []byte("[kuwo:070]\r\n[00:01.200]<1260,-1260>晨<1100,-100> 风")
	for i := range encoded {
		encoded[i] ^= "yeelion"[i%len("yeelion")]
	}
	content := append([]byte("TP=content\r\nlrcx=1\r\n\r\n"), compressedLyricFixture(t, []byte(base64.StdEncoding.EncodeToString(encoded)))...)
	for _, valid := range []bool{true, false} {
		var hosts []string
		client := NewKW(kwTestDoer(func(req *http.Request) (*http.Response, error) {
			hosts = append(hosts, req.URL.Host)
			switch req.URL.Host {
			case "mlyric.kuwo.cn":
				if req.URL.Scheme != "https" || req.URL.Path != "/mobi.s" || req.URL.Query().Get("rid") != "123" || req.URL.Query().Get("lrcx") != "1" {
					t.Fatalf("invalid public lyric request: %s", req.URL)
				}
				body := content
				if !valid {
					body = []byte("not a lyric payload")
				}
				return &http.Response{StatusCode: http.StatusOK, Body: io.NopCloser(bytes.NewReader(body))}, nil
			case "m.kuwo.cn":
				return kwTestResponse(kwTestH5("123")), nil
			default:
				t.Fatalf("unexpected request %s", req.URL)
				return nil, nil
			}
		}))
		got, err := client.Lyrics(t.Context(), "kw:123")
		if err != nil {
			t.Fatal(err)
		}
		if valid {
			want := LyricLine{Time: 1.2, Text: "晨 风", Words: []LyricWord{
				{Time: 1.2, End: 1.41, Text: "晨"},
				{Time: 1.3, End: 1.4, Text: " 风"},
			}}
			if !reflect.DeepEqual(hosts, []string{"mlyric.kuwo.cn"}) || !reflect.DeepEqual(got.Lines, []LyricLine{want}) {
				t.Fatalf("hosts=%v lyrics=%+v", hosts, got)
			}
		} else if !reflect.DeepEqual(hosts, []string{"mlyric.kuwo.cn", "m.kuwo.cn"}) || len(got.Lines) != 2 || got.Lines[0].Words != nil {
			t.Fatalf("fallback hosts=%v lyric=%+v", hosts, got)
		}
	}
}

func TestLyricsCacheCopiesWordTimings(t *testing.T) {
	track := model.Track{ID: "wy:123", ProviderID: "wy"}
	first := LyricWord{Time: 0, End: 1, Text: "词"}
	provider := &lyricsStub{
		lyrics: map[string]Lyrics{track.ID: {Lines: []LyricLine{{Text: first.Text, Words: []LyricWord{first}}}}},
	}
	registry := NewRegistry(map[string]Adapter{"wy": provider})
	for i := range 3 {
		got, err := registry.LyricsWithFallback(t.Context(), track)
		if err != nil || len(got.Lines) != 1 || len(got.Lines[0].Words) != 1 || got.Lines[0].Words[0] != first {
			t.Fatalf("read %d lyric=%+v, err=%v", i, got, err)
		}
		got.Lines[0].Words[0].Text = "changed by caller"
	}
	if provider.fetches.Load() != 1 {
		t.Fatal("expected one upstream lyrics call")
	}
}

func TestMatchWordLyricsKeepsOriginalIsolatedAndOnlyAcceptsTimedMatches(t *testing.T) {
	want := model.Track{ID: "tx:1", ProviderID: "tx", Title: "潮汐（现场）", Artist: "陈墨", Duration: 216}
	plain := Lyrics{Source: "扣扣", Lines: []LyricLine{{Time: 1, Text: "本源歌词"}}}
	timed := Lyrics{Source: "酷沃", Lines: []LyricLine{{Time: 1, Text: "海", Words: []LyricWord{{Time: 1, End: 2, Text: "海"}}}}}
	own := &lyricsStub{lyrics: map[string]Lyrics{want.ID: plain}}
	match := func(source string, lyrics Lyrics) *lyricsStub {
		id := source + ":2"
		return &lyricsStub{
			candidates: []model.Track{{ID: id, ProviderID: source, Title: want.Title, Artist: want.Artist, Duration: want.Duration + 1}},
			lyrics:     map[string]Lyrics{id: lyrics},
		}
	}
	wy := match("wy", plain)
	kw := match("kw", timed)
	mg := match("mg", timed)
	registry := NewRegistry(map[string]Adapter{"tx": own, "wy": wy, "kw": kw, "mg": mg})
	got, err := registry.LyricsWithFallback(t.Context(), want)
	if err != nil || !reflect.DeepEqual(got, plain) || wy.searches.Load() != 0 {
		t.Fatalf("default lyrics changed or attempted extra matching: %+v, %v", got, err)
	}
	for range 2 {
		got, err = registry.MatchWordLyrics(t.Context(), want)
		if err != nil || !reflect.DeepEqual(got, timed) {
			t.Fatalf("matched lyrics=%+v err=%v", got, err)
		}
	}
	got, err = registry.LyricsWithFallback(t.Context(), want)
	if err != nil || !reflect.DeepEqual(got, plain) {
		t.Fatalf("manual match replaced original lyrics: %+v, %v", got, err)
	}
	if own.searches.Load() != 0 || own.fetches.Load() != 1 || wy.fetches.Load() != 1 || kw.fetches.Load() != 1 || mg.searches.Load() != 0 {
		t.Fatalf("wrong matching requests: own=%d/%d wy=%d kw=%d mg=%d", own.searches.Load(), own.fetches.Load(), wy.fetches.Load(), kw.fetches.Load(), mg.searches.Load())
	}
}

func TestMatchWordLyricsSkipsWrongVersionsAndAmbiguousCandidates(t *testing.T) {
	want := model.Track{ID: "tx:1", ProviderID: "tx", Title: "无题", Artist: "陈墨", Duration: 211}
	wy := &lyricsStub{candidates: []model.Track{
		{ID: "wy:1", ProviderID: "wy", Title: "无题（现场）", Artist: "陈墨", Duration: 211},
		{ID: "wy:2", ProviderID: "wy", Title: "无题", Artist: "陈墨 / 别的歌手", Duration: 211},
		{ID: "wy:3", ProviderID: "wy", Title: "无题", Artist: "陈墨", Duration: 214},
		{ID: "wy:4", ProviderID: "wy", Title: "无题", Artist: "陈墨", Duration: 211},
		{ID: "wy:5", ProviderID: "wy", Title: "无题", Artist: "陈墨", Duration: 211},
	}}
	registry := NewRegistry(map[string]Adapter{"wy": wy})
	for range 2 {
		got, err := registry.MatchWordLyrics(t.Context(), want)
		if err != nil || got.Lines == nil || len(got.Lines) != 0 {
			t.Fatalf("expected valid empty result, got %+v %v", got, err)
		}
	}
	want.BookAlbumID = "10"
	if got, err := registry.MatchWordLyrics(t.Context(), want); err != nil || got.Lines == nil || len(got.Lines) != 0 {
		t.Fatalf("chapter returned third-party lyrics: %+v %v", got, err)
	}
	if wy.searches.Load() != 1 || wy.fetches.Load() != 0 {
		t.Fatalf("searches=%d, unwanted lyric downloads=%d", wy.searches.Load(), wy.fetches.Load())
	}
}

func TestTimedLyricsTrimsWordsAndRejectsImpossibleTimestamp(t *testing.T) {
	long := strings.Repeat("海", 999)
	raw := "[1000,1000](1000,1000,0)   " + long + "(2000,100,0)好风 \n" +
		"[4000,300](99999999999999999999999999,300,0)仍可逐行显示\n" +
		"[5000,1000](5500,200,0)坏(5300,200,0)时间"
	lines := parseMillisecondLyrics(raw, yrcWord, false)
	if len(lines) != 3 || len(lines[0].Words) != 2 || lines[0].Text != long+"好" ||
		lines[0].Words[0].Text+lines[0].Words[1].Text != lines[0].Text || lines[1].Words != nil || lines[1].Text != "仍可逐行显示" ||
		lines[2].Words != nil || lines[2].Text != "坏时间" {
		t.Fatalf("incorrect text crop or malformed-data fallback (lines=%d)", len(lines))
	}
	if _, err := inflateLyric(compressedLyricFixture(t, []byte(strings.Repeat("a", maxLyricBytes+1)))); err == nil {
		t.Fatal("accepted expanded data above limit")
	}
}
