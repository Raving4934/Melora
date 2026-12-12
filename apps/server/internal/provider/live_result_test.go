package provider

import (
	"crypto/sha256"
	"encoding/json"
	"errors"
	"fmt"
	"reflect"
	"strings"
	"testing"

	"melora/internal/lxruntime"
	"melora/internal/lxsource"
	"melora/internal/model"
)

func TestValidResourceID(t *testing.T) {
	for _, test := range []struct {
		name  string
		value string
		valid bool
	}{
		{name: "short identity", value: "physical-1", valid: true},
		{name: "byte limit", value: strings.Repeat("a", 16<<10), valid: true},
		{name: "UTF8 byte limit", value: strings.Repeat("é", 8<<10), valid: true},
		{name: "empty"},
		{name: "over byte limit", value: strings.Repeat("a", (16<<10)+1)},
		{name: "UTF8 over byte limit", value: strings.Repeat("é", 8<<10) + "a"},
		{name: "NUL", value: "file\x00id"},
		{name: "newline", value: "file\nid"},
		{name: "tab", value: "file\tid"},
		{name: "DEL", value: "file\x7fid"},
		{name: "C1 control", value: "file\u0085id"},
		{name: "format character", value: "file\u200bid"},
		{name: "invalid UTF8", value: "file\xffid"},
		{name: "truncated UTF8", value: "file\xe4\xb8"},
	} {
		t.Run(test.name, func(t *testing.T) {
			if got := validResourceID(test.value); got != test.valid {
				t.Fatalf("validResourceID(%d bytes) = %v; want %v", len(test.value), got, test.valid)
			}
		})
	}
}

func TestChapterMediaResultKeepsProviderRIDAndBook(t *testing.T) {
	track := model.Track{ID: "kw:123", ProviderID: "kw", BookAlbumID: "45", Title: "第001集", Artist: "播音员"}
	input := map[string]any{"songmid": "123", "albumId": "45"}
	candidate := resolveCandidate{quality: "128k", source: lxsource.Source{Status: "ready", Platforms: map[string]lxruntime.Source{
		"kw": {Actions: []string{"musicUrl"}, Qualitys: []string{"128k"}},
	}}}
	for _, tc := range []struct {
		name, raw string
		valid     bool
	}{
		{"URL only", `"https://8.8.8.8/chapter.mp3"`, true},
		{"legacy wrapped URL", `{"data":{"url":"https://8.8.8.8/chapter.mp3"}}`, true},
		{"same chapter", `{"url":"https://8.8.8.8/chapter.mp3","musicInfo":{"songmid":"123","albumId":45}}`, true},
		{"legacy RID", `{"url":"https://8.8.8.8/chapter.mp3","musicInfo":{"songmid":"123","MUSICRID":"MUSIC_123"}}`, true},
		{"wrong chapter", `{"url":"https://8.8.8.8/other.mp3","musicInfo":{"songmid":"456","albumId":"45"}}`, false},
		{"conflicting aliases", `{"url":"https://8.8.8.8/other.mp3","musicInfo":{"songmid":"456","id":"123"}}`, false},
		{"wrong book", `{"url":"https://8.8.8.8/other.mp3","musicInfo":{"songmid":"123","albumid":"46"}}`, false},
		{"wrong platform", `{"url":"https://8.8.8.8/other.mp3","source":"tx","musicInfo":{"id":"456","name":"第001集","singer":"播音员"}}`, false},
		{"wrong book inside wrapper", `{"data":{"url":"https://8.8.8.8/other.mp3","musicInfo":{"songmid":123,"albumId":46}}}`, false},
		{"wrong platform inside serialized wrapper", `"{\"data\":{\"url\":\"https://8.8.8.8/other.mp3\",\"source\":\"tx\"}}"`, false},
	} {
		t.Run(tc.name, func(t *testing.T) {
			result, err := parseSourceMediaResult(json.RawMessage(tc.raw), candidate, track, input)
			if tc.valid && (err != nil || result.Track.ID != track.ID || result.Track.BookAlbumID != track.BookAlbumID) ||
				!tc.valid && !errors.Is(err, ErrMediaResult) {
				t.Fatalf("result=%+v err=%v expected valid=%v", result, err, tc.valid)
			}
		})
	}
}

func TestParseSourceMediaResultResourceID(t *testing.T) {
	const urlPrefix = "https://8.8.8.8/"
	url600 := urlPrefix + strings.Repeat("a", 600-len(urlPrefix))
	url8192 := urlPrefix + strings.Repeat("a", 8192-len(urlPrefix))
	candidate := resolveCandidate{
		source: lxsource.Source{
			ID:     "aaaaaaaaaaaaaaaaaaaaaaaa",
			Status: "ready",
			Platforms: map[string]lxruntime.Source{
				"wy": {Actions: []string{"musicUrl"}, Qualitys: []string{"320k"}},
			},
		},
		quality: "320k",
	}
	actual := fixtureTrack()
	for _, test := range []struct {
		name       string
		url        string
		resourceID string
		invalid    bool
	}{
		{name: "short identity", url: url600, resourceID: "physical-1"},
		{name: "600 byte URL with format prefix", url: url600, resourceID: "url:320k:" + url600},
		{name: "8192 byte URL with format prefix", url: url8192, resourceID: "url:320k:" + url8192},
		{name: "identity at byte limit", url: url600, resourceID: strings.Repeat("a", 16<<10)},
		{name: "identity over byte limit", url: url600, resourceID: strings.Repeat("a", (16<<10)+1), invalid: true},
		{name: "control character", url: url600, resourceID: "file\nid", invalid: true},
		{name: "format character", url: url600, resourceID: "file\u200bid", invalid: true},
	} {
		t.Run(test.name, func(t *testing.T) {
			raw, err := json.Marshal(map[string]string{
				"url": test.url, "type": candidate.quality, "resourceId": test.resourceID,
			})
			if err != nil {
				t.Fatal(err)
			}
			result, err := parseSourceMediaResult(raw, candidate, actual, nil)
			if test.invalid {
				if !errors.Is(err, ErrMediaResult) || !reflect.DeepEqual(result, sourceMediaResult{}) {
					t.Fatalf("invalid resource identity accepted: %+v %v", result, err)
				}
				return
			}
			if err != nil {
				t.Fatal(err)
			}
			payload := strings.Join([]string{actual.ProviderID, actual.ID, candidate.quality, test.resourceID}, "\x00")
			want := sourceMediaResult{
				URL: test.url, Quality: candidate.quality, ReportedQuality: true,
				Platform: actual.ProviderID, Track: actual,
				ResourceID: fmt.Sprintf("lx:%s:%x", candidate.source.ID, sha256.Sum256([]byte(payload))),
			}
			if !reflect.DeepEqual(result, want) {
				t.Fatalf("source result = %+v; want %+v", result, want)
			}
		})
	}
}

func TestSourceMediaResultUsesAllowedCatalogCover(t *testing.T) {
	track := fixtureTrack()
	track.CoverURL = "https://p1.music.126.net/original.jpg"
	candidate := resolveCandidate{quality: "320k", source: lxsource.Source{Status: "ready", Platforms: map[string]lxruntime.Source{
		"wy": {Actions: []string{"musicUrl"}, Qualitys: []string{"320k"}},
	}}}
	for _, tc := range []struct{ image, want string }{
		{"http://p2.music.126.net/alternate.jpg", "https://p2.music.126.net/alternate.jpg"},
		{"https://unlisted.example.com/cover.jpg", track.CoverURL},
	} {
		raw, err := json.Marshal(map[string]any{
			"url": "https://8.8.8.8/audio.mp3", "type": "320k",
			"musicInfo": map[string]any{"source": "wy", "songmid": "123", "img": tc.image},
		})
		if err != nil {
			t.Fatal(err)
		}
		result, err := parseSourceMediaResult(raw, candidate, track, nil)
		if err != nil || result.Track.CoverURL != tc.want {
			t.Fatalf("unexpected cover after resolving: %q %v", result.Track.CoverURL, err)
		}
	}
}

func TestResourceIdentityIncludesLongResourceIDTail(t *testing.T) {
	for _, size := range []int{600, 8192, 16 << 10} {
		t.Run(fmt.Sprintf("%d bytes", size), func(t *testing.T) {
			const prefix = "url:320k:https://8.8.8.8/"
			resource := prefix + strings.Repeat("a", size-len(prefix)-1)
			first := scopedResourceID("script-a", "wy", "wy:123", "320k", resource+"a")
			second := scopedResourceID("script-a", "wy", "wy:123", "320k", resource+"b")
			if first == second {
				t.Fatal("resource identities differing only in the final byte collided")
			}
		})
	}
}
