package catalog

import (
	"container/list"
	"context"
	"sync"
	"time"
)

// 由调用处持锁，数据只读。命中只改变淘汰顺序，不延长有效期。
type lruEntry[K comparable, V any] struct {
	key     K
	value   V
	size    int
	expires time.Time
}

type boundedLRU[K comparable, V any] struct {
	now                    func() time.Time
	ttl                    time.Duration
	limit, maxBytes, bytes int
	entries                map[K]*list.Element
	recent                 list.List
}

func newBoundedLRU[K comparable, V any](now func() time.Time, ttl time.Duration, limit, maxBytes int) *boundedLRU[K, V] {
	if now == nil {
		now = time.Now
	}
	return &boundedLRU[K, V]{now: now, ttl: ttl, limit: limit, maxBytes: maxBytes, entries: make(map[K]*list.Element)}
}

func (c *boundedLRU[K, V]) get(key K) (V, bool) {
	if element := c.entries[key]; element != nil {
		entry := element.Value.(lruEntry[K, V])
		if c.now().Before(entry.expires) {
			c.recent.MoveToFront(element)
			return entry.value, true
		}
		c.remove(element)
	}
	var zero V
	return zero, false
}

func (c *boundedLRU[K, V]) put(key K, value V, size int) {
	if size <= 0 || size > c.maxBytes || c.limit <= 0 {
		return
	}
	if prev := c.entries[key]; prev != nil {
		c.remove(prev)
	}
	now := c.now()
	// 只有容量紧张时才扫描过期项，避免每次写入遍历全部封面。
	if len(c.entries) >= c.limit || c.bytes+size > c.maxBytes {
		for _, element := range c.entries {
			if !now.Before(element.Value.(lruEntry[K, V]).expires) {
				c.remove(element)
			}
		}
	}
	for len(c.entries) >= c.limit || c.bytes+size > c.maxBytes {
		c.remove(c.recent.Back())
	}
	c.entries[key] = c.recent.PushFront(lruEntry[K, V]{key, value, size, now.Add(c.ttl)})
	c.bytes += size
}

func (c *boundedLRU[K, V]) remove(element *list.Element) {
	entry := c.recent.Remove(element).(lruEntry[K, V])
	delete(c.entries, entry.key)
	c.bytes -= entry.size
}

type cacheFlight[V any] struct {
	done     chan struct{}
	cancel   context.CancelFunc
	waiters  int
	response V
	err      error
}

// 缓存和在途请求共用一把锁。size 返回 0 时只合并本次请求。
type sharedCache[K comparable, V any] struct {
	mu      sync.Mutex
	values  *boundedLRU[K, V]
	flights map[K]*cacheFlight[V]
	size    func(V) int
}

func newSharedCache[K comparable, V any](now func() time.Time, ttl time.Duration, limit, maxBytes int, size func(V) int) *sharedCache[K, V] {
	return &sharedCache[K, V]{values: newBoundedLRU[K, V](now, ttl, limit, maxBytes), flights: make(map[K]*cacheFlight[V]), size: size}
}

func (c *sharedCache[K, V]) load(ctx context.Context, key K, fetch func(context.Context) (V, error)) (V, error) {
	return c.loadIfFresh(ctx, key, nil, func(ctx context.Context, _ V) (V, error) {
		return fetch(ctx)
	})
}

// fresh 控制何时刷新仍保留的值，fetch 可在上游限流时使用该键的旧值。
func (c *sharedCache[K, V]) loadIfFresh(ctx context.Context, key K, fresh func(V) bool, fetch func(context.Context, V) (V, error)) (V, error) {
	var zero V
	if err := ctx.Err(); err != nil {
		return zero, err
	}
	c.mu.Lock()
	saved, ok := c.values.get(key)
	if ok && (fresh == nil || fresh(saved)) {
		c.mu.Unlock()
		return saved, nil
	}
	flight := c.flights[key]
	if flight == nil {
		// 上游仍受 Broker 的超时控制。调用方各自等到自己的截止时间。
		upstream, cancel := context.WithCancel(context.Background())
		flight = &cacheFlight[V]{done: make(chan struct{}), cancel: cancel}
		c.flights[key] = flight
		go c.complete(upstream, key, flight, func(ctx context.Context) (V, error) {
			return fetch(ctx, saved)
		})
	}
	flight.waiters++
	c.mu.Unlock()

	select {
	case <-flight.done:
		if err := ctx.Err(); err != nil {
			return zero, err
		}
		return flight.response, flight.err
	case <-ctx.Done():
		c.mu.Lock()
		if c.flights[key] == flight {
			flight.waiters--
			if flight.waiters == 0 {
				delete(c.flights, key)
				flight.cancel()
			}
		}
		c.mu.Unlock()
		return zero, ctx.Err()
	}
}

func (c *sharedCache[K, V]) complete(ctx context.Context, key K, flight *cacheFlight[V], fetch func(context.Context) (V, error)) {
	defer flight.cancel()
	response, err := fetch(ctx)
	var size int
	if err == nil {
		size = c.size(response)
	}

	c.mu.Lock()
	defer c.mu.Unlock()
	// 最后一个调用方离开后，同键的新请求可能已启动。旧响应无法写入这个键。
	if c.flights[key] == flight {
		delete(c.flights, key)
		c.values.put(key, response, size)
	}
	flight.response, flight.err = response, err
	close(flight.done)
}
