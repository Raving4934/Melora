package api

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"sync"
	"testing"
	"time"

	"melora/internal/catalog"
	"melora/internal/model"
)

type pendingHistoryCatalog struct {
	catalog.Adapter
	entered chan struct{}
	release chan struct{}
}

func (a *pendingHistoryCatalog) Track(ctx context.Context, id string) (model.Track, error) {
	a.entered <- struct{}{}
	select {
	case <-a.release:
		return model.Track{ID: id, ProviderID: "wy", Title: "测试曲目", Artist: "测试歌手", Duration: 180}, nil
	case <-ctx.Done():
		return model.Track{}, ctx.Err()
	}
}

func TestClearHistoryCancelsPendingCatalogWrite(t *testing.T) {
	s, _, _ := liveSetup(t, "")
	fixture := &pendingHistoryCatalog{entered: make(chan struct{}, 1), release: make(chan struct{})}
	s.live.Catalog = catalog.NewRegistry(map[string]catalog.Adapter{"wy": fixture})
	release := sync.OnceFunc(func() { close(fixture.release) })
	defer release()
	result := make(chan *httptest.ResponseRecorder, 1)
	const historyPath = "/api/v1/library/history"
	body := map[string]string{"trackId": "wy:123"}
	go func() { result <- request(s, http.MethodPost, historyPath, body, nil) }()
	select {
	case <-fixture.entered:
	case <-time.After(2 * time.Second):
		t.Fatal("history request did not reach catalog")
	}
	assertStatus(t, request(s, http.MethodDelete, historyPath, nil, nil), http.StatusOK)
	release()
	select {
	case response := <-result:
		assertStatus(t, response, http.StatusConflict)
		var failure struct{ Error struct{ Code string } }
		if err := json.Unmarshal(response.Body.Bytes(), &failure); err != nil || failure.Error.Code != "history_generation_changed" {
			t.Fatalf("wrong expired history response %s", response.Body.String())
		}
	case <-time.After(2 * time.Second):
		t.Fatal("history request is still pending")
	}
	if entries := decodeHistory(t, request(s, "GET", historyPath+"/entries", nil, nil)); len(entries) != 0 {
		t.Fatalf("late history write revived a cleared track: %+v", entries)
	}
	next := request(s, "POST", historyPath, body, nil)
	assertStatus(t, next, http.StatusOK)
	var accepted struct{ HistoryGeneration int64 }
	if err := json.Unmarshal(next.Body.Bytes(), &accepted); err != nil || accepted.HistoryGeneration != 1 {
		t.Fatalf("new play did not enter the current generation %s", next.Body.String())
	}
}
