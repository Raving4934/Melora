package api

import (
	"bytes"
	"encoding/json"
	"net/http"
	"testing"
	"time"

	"melora/internal/model"
	"melora/internal/netguard"
	"melora/internal/provider"
)

func TestPlaybackAudioSpecInlineDoesNotIssueReference(t *testing.T) {
	refs := audioSpecRefs{}
	want := model.AudioSpec{Codec: "flac", SampleRate: 96000, BitDepth: 24}
	info := model.PlayInfo{TrackID: "tx:123", URL: playbackV7URL, AudioSpec: &want, VerifiedTier: "flac24bit"}
	response := refs.playbackResponse(info)
	raw, err := json.Marshal(response)
	if err != nil || bytes.Contains(raw, []byte("audioSpecId")) || len(refs.pending) != 0 {
		t.Fatalf("inline audio spec issued another reference: %s %v", raw, err)
	}
	var roundTrip model.PlayInfo
	if err := json.Unmarshal(raw, &roundTrip); err != nil || roundTrip.AudioSpec == nil ||
		*roundTrip.AudioSpec != want || roundTrip.VerifiedTier != "flac24bit" {
		t.Fatalf("inline playback metadata was not preserved: %+v %v", roundTrip, err)
	}
}

func TestPlayInfoRejectsInvalidTierBudgets(t *testing.T) {
	s, _, runner, _, _ := playbackV7Setup(t, map[string][]string{"tx": {"flac"}})
	for _, tier := range []string{"", "0", "14001", "-1", "%2B10", "1.5", "%20", "10&tierMs=11"} {
		t.Run(tier, func(t *testing.T) {
			w := playbackV7Request(s, "?quality=flac&tierMs="+tier)
			assertStatus(t, w, http.StatusBadRequest)
			if !bytes.Contains(w.Body.Bytes(), []byte("invalid_resolve_options")) {
				t.Fatalf("unexpected error: %s", w.Body.Bytes())
			}
		})
	}
	if len(runner.recorded()) != 0 {
		t.Fatal("invalid tier budget reached the source runner")
	}
}

func TestConfigurePlaybackTier(t *testing.T) {
	for _, ms := range []struct {
		query string
		want  time.Duration
	}{
		{"1", time.Millisecond},
		{"14000", 14 * time.Second},
	} {
		if budget, ok := playbackTierBudget([]string{ms.query}); !ok || budget != ms.want {
			t.Errorf("budget %s: got %s %t, want %s", ms.query, budget, ok, ms.want)
		}
	}
	deadline := time.Now().Add(10 * time.Second)
	for _, quality := range []string{"master", "flac24bit", "flac", "wav", "ape", "320k"} {
		var opts provider.ResolveOptions
		configurePlaybackTier(&opts, model.Track{}, quality, true, deadline)
		if opts.TierBudget < 1*time.Millisecond || opts.TierBudget > 10*time.Second || opts.ProbeAudio == nil ||
			opts.AfterMaster != (quality == "flac24bit") {
			t.Errorf("incorrect options for %s: %+v", quality, opts)
		}
	}
	var opts provider.ResolveOptions
	configurePlaybackTier(&opts, model.Track{}, "master", true, time.Now().Add(-time.Second))
	if opts.TierBudget != time.Millisecond || opts.ProbeAudio == nil || opts.AfterMaster {
		t.Fatalf("spent budget was not clamped: %+v", opts)
	}
	for _, tc := range []struct {
		track    model.Track
		quality  string
		deadline time.Time
	}{
		{model.Track{BookAlbumID: "book"}, "flac24bit", deadline},
		{model.Track{}, "128k", deadline},
		{model.Track{}, "master", time.Time{}},
	} {
		opts = provider.ResolveOptions{}
		configurePlaybackTier(&opts, tc.track, tc.quality, true, tc.deadline)
		if opts.TierBudget != 0 || opts.ProbeAudio != nil || opts.AfterMaster {
			t.Errorf("probe unexpectedly enabled for %s: %+v", tc.quality, opts)
		}
	}
}

func TestPlaybackAudioSpecReference(t *testing.T) {
	s, _, runner, _, _ := playbackV7Setup(t, map[string][]string{"tx": {"flac"}})
	playbackV7Settings(t, s, false, "flac")
	w := playbackV7Request(s, "?quality=flac")
	assertStatus(t, w, 200)
	var info struct {
		Ref string `json:"audioSpecId"`
	}
	if json.Unmarshal(w.Body.Bytes(), &info) != nil || info.Ref == "" {
		t.Fatal("missing audio spec reference")
	}
	if len(runner.recorded()) != 1 {
		t.Fatal("unexpected duplicate source resolution")
	}
	assertStatus(t, request(s, "GET", "/api/v1/tracks/wy:123/audio-spec?ref="+info.Ref, nil, nil), 404)
	if s.audioRefs.take(playbackV7TrackID, info.Ref) != playbackV7URL {
		t.Fatal("missing resolved URL")
	}
	assertStatus(t, request(s, "GET", "/api/v1/tracks/"+playbackV7TrackID+"/audio-spec?ref="+info.Ref, nil, nil), 404)
	// 探测本身失败只省略规格，不返回播放地址或替用户选择音质。
	ref := s.audioRefs.issue(playbackV7TrackID, "invalid")
	w = request(s, "GET", "/api/v1/tracks/"+playbackV7TrackID+"/audio-spec?ref="+ref, nil, nil)
	assertStatus(t, w, 200)
	var result map[string]any
	if json.Unmarshal(w.Body.Bytes(), &result) != nil || len(result) != 0 || w.Header().Get("Cache-Control") != "no-store" {
		t.Fatal("unexpected audio spec fallback")
	}
}

func TestPlaybackAudioSpecExpired(t *testing.T) {
	a := audioSpecRefs{pending: map[string]audioSpecRef{"test": {"song", "file", time.Now().Add(-time.Second)}}}
	if a.take("song", "test") != "" {
		t.Fatal("expired playback reference")
	}
}

func TestPlaybackAudioSpecOnlyReadsFromStart(t *testing.T) {
	header := make([]byte, 42)
	copy(header, []byte("fLaC"))
	header[7], header[8], header[10] = 34, 16, 16
	header[18], header[19], header[20], header[21] = 0x17, 0x70, 0x03, 0x70
	response := netguard.Response{Body: header, StatusCode: 206, Headers: map[string]string{"content-range": "bytes 0-41/10000"}}
	spec := audioHeadSpec(response)
	if spec == nil || spec.SampleRate != 96000 || spec.BitDepth != 24 {
		t.Fatalf("incorrect FLAC result %+v", spec)
	}
	response.Headers["content-range"] = "bytes 8-49/10000"
	if audioHeadSpec(response) != nil {
		t.Fatal("accepted noninitial bytes")
	}
	response.StatusCode = 200
	response.Headers = nil
	if audioHeadSpec(response) == nil {
		t.Fatal("ignored range with valid prefix should work")
	}
}
