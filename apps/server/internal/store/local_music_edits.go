package store

import (
	"context"
	"encoding/json"
	"time"

	"melora/internal/model"
)

// 只有主动改过标签的文件需要关联原曲目 ID。数据库中不保存文件路径。
func (s *Store) LocalMusicEdits() (map[string]string, error) {
	rows, err := s.db.Query("SELECT file_key,track_id FROM local_music_edits")
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	ids := make(map[string]string)
	for rows.Next() {
		var version, id string
		if err := rows.Scan(&version, &id); err != nil {
			return nil, err
		}
		ids[version] = id
	}
	return ids, rows.Err()
}

// 先准备好所有关联记录，再提交文件替换。替换失败时数据库一起回滚。
func (s *Store) CommitLocalEdit(ctx context.Context, key string, t model.Track, replace func() error) error {
	data, err := json.Marshal(t)
	if err != nil {
		return err
	}
	// 文件已替换之后客户端断开也必须完成提交。replace 内部在改名之前再次检查请求。
	commitCtx, cancel := context.WithTimeout(context.WithoutCancel(ctx), 10*time.Second)
	defer cancel()
	tx, err := s.db.BeginTx(commitCtx, nil)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	if _, err := tx.ExecContext(commitCtx, `INSERT INTO local_music_edits(file_key,track_id) VALUES(?,?)
 ON CONFLICT(track_id) DO UPDATE SET file_key=excluded.file_key`, key, t.ID); err != nil {
		return err
	}
	for _, query := range []string{
		"UPDATE favorite_tracks SET payload=? WHERE id=?",
		"UPDATE play_history SET payload=? WHERE id=?",
		"UPDATE user_playlist_tracks SET payload=? WHERE track_id=?",
		"UPDATE client_state SET queue=json_set(queue,'$.track',json(?)) WHERE id=1 AND json_extract(queue,'$.track.id')=?",
		`UPDATE client_state SET queue=json_set(queue,'$.queue',json((
    SELECT json_group_array(json(CASE WHEN json_extract(value,'$.id')=?2 THEN ?1 ELSE value END) ORDER BY key)
    FROM json_each(queue,'$.queue'))))
   WHERE id=1 AND EXISTS(SELECT 1 FROM json_each(queue,'$.queue') WHERE json_extract(value,'$.id')=?2)`,
	} {
		if _, err := tx.ExecContext(commitCtx, query, string(data), t.ID); err != nil {
			return err
		}
	}
	if err := replace(); err != nil {
		return err
	}
	return tx.Commit()
}
