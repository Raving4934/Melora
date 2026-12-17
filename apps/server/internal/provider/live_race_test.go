package provider

import (
	"context"
	"encoding/json"
	"errors"
	"slices"
	"testing"
	"time"

	"melora/internal/lxruntime"
)

func TestPlaybackStartsBackupWithoutWaitingForSlowPrimary(t *testing.T) {
	l, r, _, sources := liveFixture(t, 3, nil)
	stopped := make(chan struct{})
	r.invoke = func(ctx context.Context, code string, data map[string]any) (json.RawMessage, error) {
		if code == "// fixture 0" {
			defer close(stopped)
			data["musicInfo"].(map[string]any)["songmid"] = "changed"
			<-ctx.Done()
			return nil, ctx.Err()
		}
		if data["musicInfo"].(map[string]any)["songmid"] != "123" || data["type"] != "320k" {
			return nil, lxruntime.ErrScript
		}
		return json.RawMessage(`"https://8.8.8.8/backup.mp3"`), nil
	}
	ctx, cancel := context.WithTimeout(t.Context(), 2*time.Second)
	defer cancel()
	out, err := l.PlayInfoWithOptions(ctx, fixtureTrack(), "320k", ResolveOptions{AutoSwitch: true})
	if err != nil || out.SourceID != sources[1].ID || !slices.Equal(out.PendingSources, []string{sources[0].ID}) || !slices.Equal(out.AttemptedSources, []string{sources[0].ID, sources[1].ID}) {
		t.Fatalf("expected second script while primary is pending: %+v %v", out, err)
	}
	select {
	case <-stopped:
	case <-ctx.Done():
		t.Fatal("winning result did not cancel slower script")
	}
}

func TestPlaybackHedgeFailureDoesNotDiscardPrimary(t *testing.T) {
	l, r, _, sources := liveFixture(t, 2, nil)
	backup := make(chan struct{})
	r.invoke = func(ctx context.Context, code string, _ map[string]any) (json.RawMessage, error) {
		if code == "// fixture 1" {
			close(backup)
			return nil, lxruntime.ErrScript
		}
		select {
		case <-backup:
			return json.RawMessage(`"https://8.8.8.8/main.mp3"`), nil
		case <-ctx.Done():
			return nil, ctx.Err()
		}
	}
	ctx, cancel := context.WithTimeout(t.Context(), 2*time.Second)
	defer cancel()
	out, err := l.PlayInfoWithOptions(ctx, fixtureTrack(), "128k", ResolveOptions{AutoSwitch: true})
	if err != nil || out.SourceID != sources[0].ID || len(out.AttemptedSources) != 2 {
		t.Fatalf("lost primary result: %+v %v", out, err)
	}
}

func TestPlaybackFastPrimaryNoHedgeAndCancellation(t *testing.T) {
	l, r, _, sources := liveFixture(t, 3, nil)
	out, err := l.PlayInfoWithOptions(t.Context(), fixtureTrack(), "128k", ResolveOptions{AutoSwitch: true})
	if err != nil || len(out.AttemptedSources) != 1 || len(out.PendingSources) != 0 || out.SourceID != sources[0].ID {
		t.Fatal("fast primary spawned fallback")
	}
	ctx, cancel := context.WithCancel(t.Context())
	defer cancel()
	r.invoke = func(ctx context.Context, _ string, _ map[string]any) (json.RawMessage, error) {
		cancel()
		return json.RawMessage(`"https://8.8.8.8/late.mp3"`), nil
	}
	out, err = l.PlayInfoWithOptions(ctx, fixtureTrack(), "128k", ResolveOptions{AutoSwitch: true})
	if !errors.Is(err, context.Canceled) || out.URL != "" || len(out.AttemptedSources) != 1 {
		t.Fatalf("late result or extra attempts: %+v %v", out, err)
	}
}
