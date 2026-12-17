package provider

import (
	"context"
	"encoding/json"
	"errors"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"melora/internal/model"
)

func TestMasterChecksEachPlatformAndDoesNotRetryMasterAlias(t *testing.T) {
	opts := ResolveOptions{AutoSwitch: true, ProbeAudio: func(context.Context, string) *model.AudioSpec { return nil }}
	if _, ok := opts.candidateQuality([]string{"flac24bit", "hires"}, "master"); ok {
		t.Fatal("non-master accepted")
	}
	if q, ok := opts.candidateQuality([]string{"hires", "master"}, "master"); !ok || q != "master" {
		t.Fatal("missing exact master")
	}
	opts.AfterMaster = true
	if _, ok := opts.candidateQuality([]string{"master"}, "flac24bit"); ok {
		t.Fatal("master retried as hi-res")
	}
	if q, ok := opts.candidateQuality([]string{"master", "hires"}, "flac24bit"); !ok || q != "hires" {
		t.Fatal("lost hi-res alias")
	}
}

func TestNestedPlaybackQualityBelongsToSelectedURL(t *testing.T) {
	_, _, _, sources := liveFixture(t, 1, map[string][]string{"// fixture 0": {"master"}})
	candidate := resolveCandidate{source: sources[0], quality: "master"}
	for _, tc := range []struct {
		body string
		want error
	}{
		{`{"data":{"result":[{"url":"https://8.8.8.8/media","type":"hires"}]}}`, nil},
		{`{"data":{"url":"https://8.8.8.8/media","type":"128k"}}`, ErrQuality},
		{`{"headers":{"x":"v"},"result":{"url":"https://8.8.8.8/media","type":"master"}}`, ErrMediaHeaders},
		{`{"data":{"url":"https://8.8.8.8/media","source":"kw","type":"master"}}`, ErrMediaResult},
	} {
		out, err := parseSourceMediaResult(json.RawMessage(tc.body), candidate, fixtureTrack(), nil)
		if !errors.Is(err, tc.want) || err == nil && (!out.ReportedQuality || out.Quality != "hires") {
			t.Errorf("nested response %+v, got %v want %v", out, err, tc.want)
		}
	}
}

func TestVerifiedTierCanReachLaterScriptsWithinSharedLimit(t *testing.T) {
	l, r, _, sources := liveFixture(t, 7, nil)
	r.invoke = func(_ context.Context, code string, data map[string]any) (json.RawMessage, error) {
		if code == "// fixture 5" {
			return json.RawMessage(`"https://8.8.8.8/high"`), nil
		}
		return json.RawMessage(`"https://8.8.8.8/low"`), nil
	}
	opts := ResolveOptions{AutoSwitch: true, ProbeAudio: func(_ context.Context, raw string) *model.AudioSpec {
		if strings.HasSuffix(raw, "high") {
			return &model.AudioSpec{Codec: "mp3", BitrateKbps: 320}
		}
		return &model.AudioSpec{Codec: "mp3", BitrateKbps: 128}
	}}
	out, err := l.PlayInfoWithOptions(t.Context(), fixtureTrack(), "320k", opts)
	if err != nil || out.SourceID != sources[5].ID || len(out.AttemptedSources) != 6 {
		t.Fatalf("late candidate missing: %+v, %v", out, err)
	}
}

func TestPlaybackVerifiedMasterRejectsFastSilentDowngrade(t *testing.T) {
	l, r, _, sources := liveFixture(t, 3, map[string][]string{"// fixture 0": {"master"}, "// fixture 1": {"master"}, "// fixture 2": {"master"}})
	r.invoke = func(_ context.Context, code string, data map[string]any) (json.RawMessage, error) {
		if data["type"] != "master" {
			t.Error("wrong tier")
		}
		if code == "// fixture 0" {
			return json.RawMessage(`"https://8.8.8.8/first.flac"`), nil
		}
		if code == "// fixture 1" {
			return json.RawMessage(`{"url":"https://8.8.8.8/second.flac","type":"master"}`), nil
		}
		return json.RawMessage(`"https://8.8.8.8/third.flac"`), nil
	}
	opts := ResolveOptions{AutoSwitch: true, TierBudget: time.Second, ProbeAudio: func(_ context.Context, url string) *model.AudioSpec {
		if strings.HasSuffix(url, "first.flac") {
			return &model.AudioSpec{Codec: "mp3", BitrateKbps: 128}
		}
		if strings.HasSuffix(url, "second.flac") {
			return &model.AudioSpec{Codec: "flac", BitDepth: 16}
		}
		return &model.AudioSpec{Codec: "flac", BitDepth: 24, SampleRate: 96000}
	}}
	out, err := l.PlayInfoWithOptions(t.Context(), fixtureTrack(), "master", opts)
	if err != nil || out.SourceID != sources[2].ID || out.VerifiedTier != "master" || out.QualityReported || out.AudioSpec.BitDepth != 24 {
		t.Fatalf("%+v %v", out, err)
	}
	opts.AutoSwitch = false
	out, err = l.PlayInfoWithOptions(t.Context(), fixtureTrack(), "master", opts)
	if err != nil || out.SourceID != sources[0].ID || out.VerifiedTier != "128k" || len(out.AttemptedSources) != 1 {
		t.Fatalf("unexpected switch: %+v %v", out, err)
	}
}
func TestPlaybackProbeDedupAndDeadlineFallback(t *testing.T) {
	l, r, _, sources := liveFixture(t, 3, map[string][]string{"// fixture 0": {"flac24bit"}, "// fixture 1": {"hires"}, "// fixture 2": {"flac24bit"}})
	var probes atomic.Int32
	r.invoke = func(ctx context.Context, code string, _ map[string]any) (json.RawMessage, error) {
		if code == "// fixture 2" {
			<-ctx.Done()
			return nil, ctx.Err()
		}
		return json.RawMessage(`"https://8.8.8.8/same"`), nil
	}
	opts := ResolveOptions{AutoSwitch: true, TierBudget: 200 * time.Millisecond, ProbeAudio: func(_ context.Context, url string) *model.AudioSpec {
		probes.Add(1)
		return &model.AudioSpec{Codec: "flac", BitDepth: 16}
	}}
	out, err := l.PlayInfoWithOptions(t.Context(), fixtureTrack(), "flac24bit", opts)
	if err != nil || probes.Load() != 1 || out.SourceID != sources[0].ID || out.VerifiedTier != "flac" {
		t.Fatalf("lost fallback: %+v %v probes %d", out, err, probes.Load())
	}
	ctx, cancel := context.WithTimeout(t.Context(), 50*time.Millisecond)
	defer cancel()
	out, err = l.PlayInfoWithOptions(ctx, fixtureTrack(), "flac24bit", opts)
	if !errors.Is(err, context.DeadlineExceeded) || out.URL != "" {
		t.Fatal("owner cancellation must not commit fallback")
	}
}
func TestPlaybackProbesDoNotAffectDownloadsOrBooks(t *testing.T) {
	l, _, _, _ := liveFixture(t, 1, nil)
	opts := ResolveOptions{AutoSwitch: true, ProbeAudio: func(context.Context, string) *model.AudioSpec { t.Error("unexpected probe"); return nil }}
	track := fixtureTrack()
	if _, err := l.ResolveWithOptions(t.Context(), track, "320k", opts); err != nil {
		t.Fatal(err)
	}
	track.BookAlbumID = "1"
	if _, err := l.PlayInfoWithOptions(t.Context(), track, "320k", opts); err != nil {
		t.Fatal(err)
	}
}
