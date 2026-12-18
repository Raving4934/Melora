package davsync

import (
	"context"
	"encoding/json"
)

// Row values use the Android portable records format.
type Row = map[string]any
type Rows map[string][]Row

// Files is a directory of sync records. Read returns nil data for a missing file.
type Files interface {
	List(context.Context) ([]string, error)
	Read(context.Context, string) ([]byte, error)
	Write(context.Context, string, []byte) error
}

type Result struct {
	Incoming        Rows
	PlaylistUpdates []ImportedPlaylistUpdate
	Baseline        json.RawMessage
	Changed         bool
	Conflicts       int
}

// ImportedPlaylistUpdate carries the observed local membership separately from
// the Android wire record so the store can reject edits that raced with sync.
type ImportedPlaylistUpdate struct {
	Expected string
	Next     Row
}
