package store

import (
	"context"
	"encoding/json"
)

// ClientState 分开保存队列和小体积的断点，播放时无需反复提交整份曲目。
type ClientState struct {
	Preferences json.RawMessage `json:"preferences"`
	QueueKey    string          `json:"queueKey"`
	Queue       json.RawMessage `json:"queue,omitempty"`
	Playback    json.RawMessage `json:"playback,omitempty"`
}

func (s *Store) ClientState(ctx context.Context) (ClientState, error) {
	var state ClientState
	var prefs, queue, playback string
	err := s.db.QueryRowContext(ctx, "SELECT preferences,queue_key,COALESCE(queue,''),COALESCE(playback,'') FROM client_state WHERE id=1").Scan(&prefs, &state.QueueKey, &queue, &playback)
	state.Preferences = json.RawMessage(prefs)
	state.Queue = json.RawMessage(queue)
	state.Playback = json.RawMessage(playback)
	return state, err
}

// 首次迁移只补空值。旧标签页的进度不能覆盖另一设备刚建立的新队列。
func (s *Store) UpdateClientState(ctx context.Context, patch ClientState, seed bool) error {
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	if len(patch.Preferences) > 0 {
		_, err = tx.ExecContext(ctx, `UPDATE client_state SET preferences=CASE WHEN ? THEN json_patch(?,preferences) ELSE json_patch(preferences,?) END WHERE id=1`, seed, string(patch.Preferences), string(patch.Preferences))
		if err != nil {
			return err
		}
	}
	if len(patch.Queue) > 0 {
		_, err = tx.ExecContext(ctx, `UPDATE client_state SET queue_key=?,queue=?,playback=? WHERE id=1 AND (NOT ? OR queue IS NULL)`, patch.QueueKey, string(patch.Queue), string(patch.Playback), seed)
	} else if len(patch.Playback) > 0 {
		_, err = tx.ExecContext(ctx, `UPDATE client_state SET playback=? WHERE id=1 AND queue_key=?`, string(patch.Playback), patch.QueueKey)
	}
	if err != nil {
		return err
	}
	return tx.Commit()
}
