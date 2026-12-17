package catalog

import (
	"bytes"
	"encoding/json"
	"errors"
	"io"
	"math"
	"net/http"
	"strconv"
	"strings"
	"sync"
	"time"
	"unicode/utf8"

	"melora/internal/netguard"
)

// 目录加固参数：允许正常浏览的瞬时并发，但把长期平均速率压到很低；
// 上游明确限流时按 Retry-After 冷却，不自动重试，避免加重风控。
const (
	catalogHostBurst       = 12.0
	catalogHostRatePerSec  = 4.0
	catalogMaxHosts        = 64
	catalogDefaultCooldown = 60 * time.Second
	catalogMaxCooldown     = 10 * time.Minute

	catalogCacheTTL        = 45 * time.Second
	catalogCacheMaxEntries = 128
	catalogCacheMaxBytes   = 4 << 20
)

// RateLimitError 保留令牌等待或上游冷却的剩余时间。
type RateLimitError struct {
	RetryAfter time.Duration
	Upstream   bool
}

func (*RateLimitError) Error() string            { return "目录请求频率受限，请稍后重试" }
func (*RateLimitError) Unwrap() error            { return ErrUnavailable }
func (*RateLimitError) CatalogIssueCode() string { return "rate_limited" }

// CatalogRateLimit 读取限流等待时间。仅提供限流原因码的适配器沿用默认冷却。
func CatalogRateLimit(err error) (time.Duration, bool) {
	var limited *RateLimitError
	if errors.As(err, &limited) {
		return limited.RetryAfter, true
	}
	if catalogIssueCode(err) == "rate_limited" {
		return catalogDefaultCooldown, true
	}
	return 0, false
}

type hostBudget struct {
	tokens       float64
	last         time.Time
	blockedUntil time.Time
}

// hostLimiter 是每 host 令牌桶 + 冷却窗口；now 仅测试可替换。
type hostLimiter struct {
	mu    sync.Mutex
	hosts map[string]*hostBudget
	now   func() time.Time
}

func newHostLimiter(now func() time.Time) *hostLimiter {
	if now == nil {
		now = time.Now
	}
	return &hostLimiter{hosts: map[string]*hostBudget{}, now: now}
}

// take 在同一主机的总额度内预留 reserve 个令牌。返回 nil 表示已取得一个令牌。
func (l *hostLimiter) take(host string, reserve int) *RateLimitError {
	l.mu.Lock()
	defer l.mu.Unlock()
	now := l.now()
	budget, ok := l.hosts[host]
	if !ok {
		// 目录 host 是固定白名单；重置只是防御未来误加任意主机后的无界增长。
		if len(l.hosts) >= catalogMaxHosts {
			l.hosts = map[string]*hostBudget{}
		}
		budget = &hostBudget{tokens: catalogHostBurst, last: now}
		l.hosts[host] = budget
	}
	if wait := budget.blockedUntil.Sub(now); wait > 0 {
		return &RateLimitError{RetryAfter: wait, Upstream: true}
	}
	if elapsed := now.Sub(budget.last).Seconds(); elapsed > 0 {
		budget.tokens = math.Min(catalogHostBurst, budget.tokens+elapsed*catalogHostRatePerSec)
		budget.last = now
	}
	if required := float64(1 + reserve); budget.tokens < required {
		wait := time.Duration(math.Ceil((required - budget.tokens) / catalogHostRatePerSec * float64(time.Second)))
		return &RateLimitError{RetryAfter: wait}
	}
	budget.tokens--
	return nil
}

func (l *hostLimiter) block(host string, delay time.Duration) {
	if delay <= 0 {
		return
	}
	if delay > catalogMaxCooldown {
		delay = catalogMaxCooldown
	}
	l.mu.Lock()
	defer l.mu.Unlock()
	now := l.now()
	budget, ok := l.hosts[host]
	if !ok {
		budget = &hostBudget{tokens: catalogHostBurst, last: now}
		l.hosts[host] = budget
	}
	if until := now.Add(delay); until.After(budget.blockedUntil) {
		budget.blockedUntil = until
	}
}

// retryAfterDelay 只读取 429/503 的标准 Retry-After；缺失时仅对 429 使用保守默认冷却。
// 秒数先与冷却上限比较再转换为 Duration，避免超大值在乘法时溢出为负数而绕过冷却。
func retryAfterDelay(status int, retryAfter string, now time.Time) (time.Duration, bool) {
	if status != http.StatusTooManyRequests && status != http.StatusServiceUnavailable {
		return 0, false
	}
	maxSeconds := int64(catalogMaxCooldown / time.Second)
	if value := strings.TrimSpace(retryAfter); value != "" {
		if seconds, err := strconv.ParseInt(value, 10, 64); err == nil && seconds >= 0 {
			if seconds >= maxSeconds {
				return catalogMaxCooldown, true
			}
			return time.Duration(seconds) * time.Second, true
		} else if errors.Is(err, strconv.ErrRange) && value[0] != '-' {
			// 超出 int64 的正数同样按最大冷却处理，不能因解析溢出而失去退避保护。
			return catalogMaxCooldown, true
		}
		if when, err := http.ParseTime(value); err == nil {
			if delay := when.Sub(now); delay > catalogMaxCooldown {
				return catalogMaxCooldown, true
			} else if delay > 0 {
				return delay, true
			}
			return time.Second, true
		}
	}
	if status == http.StatusTooManyRequests {
		return catalogDefaultCooldown, true
	}
	return 0, false
}

type catalogRequestKey struct {
	url, accept, referer, userAgent string
}

// 只复用固定平台的无正文匿名 GET。其余头部可能改变响应，交给上游单独处理。
func publicCatalogKey(request *http.Request, rawURL string) catalogRequestKey {
	if (request.Body != nil && request.Body != http.NoBody) || request.ContentLength != 0 ||
		len(request.Trailer) != 0 || len(request.TransferEncoding) != 0 ||
		(request.Host != "" && request.Host != request.URL.Host) {
		return catalogRequestKey{}
	}
	key := catalogRequestKey{url: rawURL}
	for name, values := range request.Header {
		if len(values) != 1 || values[0] == "" {
			return catalogRequestKey{}
		}
		var field *string
		switch http.CanonicalHeaderKey(name) {
		case "Accept":
			field = &key.accept
		case "Referer":
			field = &key.referer
		case "User-Agent":
			field = &key.userAgent
		default:
			return catalogRequestKey{}
		}
		if *field != "" {
			return catalogRequestKey{}
		}
		*field = values[0]
	}
	return key
}

// 只保留不可变响应数据，调用方各自拥有响应头和读取游标。
type catalogResponse struct {
	statusCode int
	status     string
	header     http.Header
	body       []byte
}

func (r catalogResponse) httpResponse(request *http.Request) *http.Response {
	return &http.Response{
		StatusCode:    r.statusCode,
		Status:        r.status,
		Header:        r.header.Clone(),
		Body:          io.NopCloser(bytes.NewReader(r.body)),
		Request:       request,
		ContentLength: int64(len(r.body)),
	}
}

func (r catalogResponse) cacheable() bool {
	return r.statusCode == http.StatusOK && len(r.body) <= min(netguard.MaxResponseBytes, catalogCacheMaxBytes) &&
		strings.Contains(strings.ToLower(r.header.Get("Content-Type")), "json") &&
		utf8.Valid(r.body) && json.Valid(r.body)
}

func newResponseCache(now func() time.Time) *sharedCache[catalogRequestKey, catalogResponse] {
	return newSharedCache[catalogRequestKey](now, catalogCacheTTL, catalogCacheMaxEntries, catalogCacheMaxBytes, func(r catalogResponse) int {
		if !r.cacheable() {
			return 0
		}
		return len(r.body)
	})
}
