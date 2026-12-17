package catalog

import (
	"context"
	"errors"
	"net/url"
	"strings"
	"sync"
	"time"

	"melora/internal/netguard"
)

var (
	// ErrCoverTarget 表示地址不在固定图片域白名单内。
	ErrCoverTarget = errors.New("封面地址不在允许范围")
	// ErrCoverUnavailable 表示上游图片不可用或响应不符合图片合同。
	ErrCoverUnavailable = errors.New("封面暂不可用")
)

const (
	coverCacheTTL        = 6 * time.Hour
	coverCacheMaxEntries = 256
	coverCacheMaxBytes   = 32 << 20
	coverBodyLimit       = netguard.MaxImageResponseBytes
)

// CoverDownloadTarget 在 netguard.CoverTarget 的固定图片域白名单上保留受控 HTTP。
// HTTP 仅用于已支持的 CDN 主机，实际请求仍由 netguard 负责公网 DNS、逐跳重定向与响应限制。
func CoverDownloadTarget(raw string) (string, string, bool) {
	raw = strings.TrimSpace(raw)
	parsed, err := url.Parse(raw)
	if err != nil {
		return "", "", false
	}
	target, ok := netguard.CoverTarget(raw)
	if !ok {
		return "", "", false
	}
	if parsed.Scheme != "http" {
		return target, "", true
	}
	u, err := url.Parse(target)
	if err != nil {
		return "", "", false
	}
	u.Scheme = "http"
	return u.String(), u.Hostname(), true
}

func coverMIMEAllowed(value string) bool {
	switch strings.ToLower(strings.TrimSpace(strings.Split(value, ";")[0])) {
	case "image/jpeg", "image/png", "image/webp":
		return true
	default:
		return false
	}
}

type coverImage struct {
	data []byte
	mime string
}

// CoverStore 通过固定白名单与公网 Broker 读取封面并做有界缓存、并发合并与按域限流。
// 作用：浏览器只访问同源封面代理，避免客户端无法直连平台 CDN 的 DNS/IPv6 故障。
type CoverStore struct {
	fetch     func(context.Context, string) ([]byte, string, error)
	limits    *hostLimiter
	cache     *sharedCache[string, coverImage]
	close     func()
	closeOnce sync.Once
}

// NewCoverStoreWith 支持注入取图函数，便于测试固定响应。
func NewCoverStoreWith(fetch func(context.Context, string) ([]byte, string, error), now func() time.Time) *CoverStore {
	if now == nil {
		now = time.Now
	}
	return &CoverStore{
		fetch:  fetch,
		limits: newHostLimiter(now),
		cache:  newSharedCache[string](now, coverCacheTTL, coverCacheMaxEntries, coverCacheMaxBytes, func(v coverImage) int { return len(v.data) }),
	}
}

// NewCoverStore 使用与目录相同的公网安全边界读取图片，允许长连接复用。
func NewCoverStore() *CoverStore {
	broker, err := netguard.NewBroker(netguard.Options{
		KeepAlive:                   true,
		MaxRequests:                 1 << 24,
		AllowedRedirectHostSuffixes: netguard.CoverImageHosts(),
	})
	if err != nil {
		return NewCoverStoreWith(func(context.Context, string) ([]byte, string, error) {
			return nil, "", ErrCoverUnavailable
		}, time.Now)
	}
	fetch := func(ctx context.Context, raw string) ([]byte, string, error) {
		data, mime, err := broker.GetImage(ctx, raw)
		if err == nil {
			return data, mime, nil
		}
		if ctx.Err() != nil {
			return nil, "", ctx.Err()
		}
		return nil, "", ErrCoverUnavailable
	}
	store := NewCoverStoreWith(fetch, time.Now)
	store.close = broker.Close
	return store
}

// Close 释放封面代理复用的空闲连接；可重复调用。
func (c *CoverStore) Close() {
	if c == nil {
		return
	}
	c.closeOnce.Do(func() {
		if c.close != nil {
			c.close()
		}
	})
}

// Get 读取封面：命中缓存直接返回；同 URL 并发请求只向上游取一次。
func (c *CoverStore) Get(ctx context.Context, raw string) ([]byte, string, error) {
	target, ok := netguard.CoverTarget(raw)
	if !ok {
		return nil, "", ErrCoverTarget
	}
	image, err := c.cache.load(ctx, target, func(ctx context.Context) (coverImage, error) {
		parsed, _ := url.Parse(target)
		if allowed, _ := c.limits.take(parsed.Host); !allowed {
			return coverImage{}, ErrCoverUnavailable
		}
		data, mime, err := c.fetch(ctx, target)
		if err != nil {
			return coverImage{}, err
		}
		if !coverMIMEAllowed(mime) || len(data) == 0 || len(data) > coverBodyLimit {
			return coverImage{}, ErrCoverUnavailable
		}
		return coverImage{data, mime}, nil
	})
	if err != nil {
		return nil, "", err
	}
	// 复制放在锁外，每个浏览器拥有自己的图片数据。
	return append([]byte(nil), image.data...), image.mime, nil
}
