package model

import "testing"

func TestTrackKey(t *testing.T) {
	for _, tt := range []struct{ id, album, want string }{
		{"kw:81", "", "kw:81"}, {"kw:81", "99", "kw:81@99"}, {"kw:81", "kw:book_album_99", "kw:81@99"},
		{"local:a@99", "99", "local:a@99"}, {"wy:81", "99", "wy:81"}, {"kw:81", "0", "kw:81"},
		{"kw:81", "99@22", "kw:81"}, {"kw:0", "99", "kw:0"}, {"kw:081", "99", "kw:081"},
	} {
		key := TrackKey(Track{ID: tt.id, BookAlbumID: tt.album})
		id, album := SplitTrackKey(key)
		if key != tt.want || id != tt.id || (tt.want != tt.id && album != "99") || (tt.want == tt.id && album != "") {
			t.Errorf("%+v -> %q %q %q", tt, key, id, album)
		}
	}
}
