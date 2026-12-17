package catalog

import (
	"melora/internal/model"
	"testing"
)

func TestLocalMatchRequiresConsistentRecording(t *testing.T) {
	want := model.Track{ID: "local:music", Title: "小岛", Duration: 241}
	single := model.Track{ID: "wy:1", Artist: "歌手甲", Title: "小岛", Album: "春天", Duration: 239}
	version := single
	version.Title += " (Live)"
	wrong := single
	wrong.Artist = "歌手乙"
	long := single
	long.Duration = 260
	full := single
	full.ID = "tx:2"
	full.Year = 2012
	full.CoverURL = "https://example.org/cover.jpg"
	if got, ok := localMatch(want, []model.Track{long, version, single, full}); !ok || got.ID != full.ID {
		t.Fatalf("missing best result %+v", got)
	}
	if _, ok := localMatch(want, []model.Track{wrong, single}); ok {
		t.Error("ambiguous artist")
	}
	want.Artist = single.Artist
	if _, ok := localMatch(want, []model.Track{wrong, version, long}); ok {
		t.Error("wrong version accepted")
	}
	want.Artist = ""
	want.Duration = 0
	if _, ok := localMatch(want, []model.Track{single}); ok {
		t.Error("title-only match")
	}
}
func TestLocalMatchYear(t *testing.T) {
	for raw, want := range map[string]int{"": 0, "null": 0, "0000": 0, "2022-11-21": 2022, "20141207": 2014, "900000000000": 0, "1609459200000": 2021} {
		if got := releaseYear(raw); got != want {
			t.Errorf("%s -> %d", raw, got)
		}
	}
}
