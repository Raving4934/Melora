package store

import (
	"context"
	"database/sql"
	"encoding/json"
	"errors"
	"slices"
)

// ClientState 分开保存队列和小体积的断点，播放时无需反复提交整份曲目。
type ClientState struct {
	Preferences map[string]any  `json:"preferences"`
	QueueKey    string          `json:"queueKey"`
	Queue       json.RawMessage `json:"queue,omitempty"`
	Playback    json.RawMessage `json:"playback,omitempty"`
}

func (s *Store) ClientState(ctx context.Context) (ClientState, error) {
	var state ClientState
	var prefs, queue, playback string
	if err := s.db.QueryRowContext(ctx, "SELECT preferences,queue_key,COALESCE(queue,''),COALESCE(playback,'') FROM client_state WHERE id=1").Scan(&prefs, &state.QueueKey, &queue, &playback); err != nil {
		return state, err
	}
	var err error
	state.Preferences, err = readClientPreferences(prefs)
	state.Queue = json.RawMessage(queue)
	state.Playback = json.RawMessage(playback)
	return state, err
}

func clientPreferenceOption(raw any, options ...string) bool {
	value, ok := raw.(string)
	return ok && slices.Contains(options, value)
}

func clientPreference(key string, raw any) (shared, valid bool) {
	switch key {
	case "startup":
		return true, clientPreferenceOption(raw, "/", "/search", "/discover", "/playlists", "/audiobooks", "/local-music", "/library")
	case "localLyricMode":
		return true, clientPreferenceOption(raw, "auto", "words", "file")
	case "lyricsLift", "wordLyrics", "simulateWordLyrics", "preferMaster", "sourceAliases", "rememberProgress", "clearPlayed":
		_, ok := raw.(bool)
		return true, ok
	// 已缓存的旧前端仍可发送这些字段，新的共享状态只保留跨设备偏好。
	case "theme", "playerTheme":
		return false, clientPreferenceOption(raw, "auto", "dark", "light")
	case "coverStyle":
		return false, clientPreferenceOption(raw, "default", "circle", "vinyl")
	case "badge":
		return false, clientPreferenceOption(raw, "compact", "icon-label", "split")
	case "lyricFont":
		return false, clientPreferenceOption(raw, "small", "standard", "large", "extra-large")
	case "lyricsCentered", "lyricsBold", "lyricsBlur", "showCovers", "autoPlay":
		_, ok := raw.(bool)
		return false, ok
	default:
		return false, false
	}
}

// SharedClientPreferences 同时用于校验客户端输入和过滤数据库中的旧状态。
func SharedClientPreferences(prefs map[string]any) (map[string]any, bool) {
	result := make(map[string]any, len(prefs))
	valid := true
	for key, value := range prefs {
		shared, accepted := clientPreference(key, value)
		valid = valid && accepted
		if shared && accepted {
			result[key] = value
		}
	}
	return result, valid
}

func readClientPreferences(payload string) (map[string]any, error) {
	var prefs map[string]any
	if err := json.Unmarshal([]byte(payload), &prefs); err != nil {
		return nil, err
	}
	shared, _ := SharedClientPreferences(prefs)
	return shared, nil
}

func updateClientPreferences(ctx context.Context, tx *sql.Tx, prefs map[string]any, seed bool) error {
	var payload string
	if err := tx.QueryRowContext(ctx, "SELECT preferences FROM client_state WHERE id=1").Scan(&payload); err != nil {
		return err
	}
	current, err := readClientPreferences(payload)
	if err != nil {
		return err
	}
	for key, value := range prefs {
		if _, exists := current[key]; !seed || !exists {
			current[key] = value
		}
	}
	updated, err := json.Marshal(current)
	if err != nil {
		return err
	}
	if payload == string(updated) {
		return nil
	}
	_, err = tx.ExecContext(ctx, "UPDATE client_state SET preferences=? WHERE id=1", string(updated))
	return err
}

var ErrQueueChanged = errors.New("playback queue changed")

// 首次迁移只补空值。离线补传时，在同一个事务内确认其他设备未切换队列。
func (s *Store) UpdateClientState(ctx context.Context, patch ClientState, seed bool, expectedQueueKey *string) error {
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	if patch.Preferences != nil {
		if err = updateClientPreferences(ctx, tx, patch.Preferences, seed); err != nil {
			return err
		}
	}
	if len(patch.Queue) > 0 {
		result, err := tx.ExecContext(ctx, `UPDATE client_state SET queue_key=?,queue=?,playback=?
			WHERE id=1 AND (NOT ? OR queue IS NULL) AND (? IS NULL OR queue_key=?)`,
			patch.QueueKey, string(patch.Queue), string(patch.Playback), seed, expectedQueueKey, expectedQueueKey)
		if err != nil {
			return err
		}
		if expectedQueueKey != nil {
			count, err := result.RowsAffected()
			if err != nil {
				return err
			}
			if count == 0 {
				return ErrQueueChanged
			}
		}
	} else if len(patch.Playback) > 0 {
		_, err = tx.ExecContext(ctx, `UPDATE client_state SET playback=? WHERE id=1 AND queue_key=?`, string(patch.Playback), patch.QueueKey)
	}
	if err != nil {
		return err
	}
	return tx.Commit()
}
