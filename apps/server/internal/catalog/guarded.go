package catalog

import (
	"context"
	"io"
	"net/http"
	"strings"
	"time"

	"melora/internal/netguard"
)

// 仅固定平台目录主机；不把用户提交的URL或LX脚本的任意主机加入此表。
// 同一份名单也用于拒绝跨主机的目录重定向。
var catalogHostList = []string{
	"music.163.com",
	"u.y.qq.com", "c.y.qq.com",
	"search.kuwo.cn", "qukudata.kuwo.cn", "kbangserver.kuwo.cn", "wapi.kuwo.cn", kwChartHost, "nplserver.kuwo.cn", "m.kuwo.cn", "mobileinterfaces.kuwo.cn", "mlyric.kuwo.cn", kwBookLibraryHost,
	"mobiles.kugou.com", "m.kugou.com", "m3ws.kugou.com", "www.kugou.com", "songsearch.kugou.com", "lyrics.kugou.com",
	"app.c.nf.migu.cn", "c.musicapp.migu.cn", "d.musicapp.migu.cn",
	"hotword.kuwo.cn", "gateway.kugou.com", "jadeite.migu.cn", kwBodianHost,
}

var catalogHosts = func() map[string]bool {
	hosts := make(map[string]bool, len(catalogHostList))
	for _, host := range catalogHostList {
		hosts[host] = true
	}
	return hosts
}()

// 目录 Broker 是长生命周期实例：进程内连接复用、跨请求限流与缓存共用同一预算。
// 预算足够覆盖数周的正常浏览，仅防脚本化轰炸；LX 沙箱仍使用默认的 12 次。
const catalogBrokerRequests = 1 << 24

type continuationKey struct{}

const catalogTokenWait = time.Second / catalogHostRatePerSec

// GuardedClient 使用相同公网DNS/重定向/媒体MIME/体积限制，绝不代理音频。
// 相同的匿名 GET 共用在途请求和短时缓存。实际外发仍执行逐请求公网校验、限流及 Retry-After 冷却。
func GuardedClient() HTTPDoer {
	broker, err := netguard.NewBroker(netguard.Options{
		MaxRequests:          catalogBrokerRequests,
		KeepAlive:            true,
		AllowHTTPHosts:       []string{kgSpecialHost},
		AllowedRedirectHosts: catalogHostList,
	})
	if err != nil {
		return unavailableDoer{}
	}
	return &guardedClient{broker: broker, limits: newHostLimiter(time.Now), cache: newResponseCache(time.Now)}
}

type guardedClient struct {
	broker brokerDoer
	limits *hostLimiter
	cache  *sharedCache[catalogRequestKey, catalogResponse]
}

// brokerDoer 便于测试注入固定响应；生产实现是 netguard.Broker。
type brokerDoer interface {
	Do(context.Context, netguard.Request) (netguard.Response, error)
}

// unavailableDoer 在 Broker 构造失败时保持“所有目录请求安全失败”的合同。
type unavailableDoer struct{}

func (unavailableDoer) Do(*http.Request) (*http.Response, error) { return nil, ErrUnavailable }

func (c *guardedClient) Do(request *http.Request) (*http.Response, error) {
	if request == nil || request.URL == nil || request.URL.User != nil || request.Method != http.MethodGet {
		return nil, ErrUnavailable
	}
	u := request.URL
	// 酷狗旧版公开歌单仅有 HTTP。只准匿名请求固定路径，不将其加入重定向目标。
	if u.Scheme == "http" && u.Host == kgSpecialHost && u.EscapedPath() == kgSpecialPath {
		if publicCatalogKey(request, u.String()).url == "" {
			return nil, ErrUnavailable
		}
	} else if u.Scheme != "https" || !catalogHosts[u.Host] {
		return nil, ErrUnavailable
	}
	var body []byte
	if request.Body != nil && request.Body != http.NoBody {
		var err error
		body, err = io.ReadAll(io.LimitReader(request.Body, netguard.MaxRequestBytes+1))
		request.Body.Close()
		if err != nil || len(body) > netguard.MaxRequestBytes {
			return nil, ErrUnavailable
		}
	}
	headers := make(map[string]string, len(request.Header))
	for name, values := range request.Header {
		// 适配器用 no-store 跳过本地原始响应缓存，由适配器验证业务响应再存。
		// 不改变上游 CDN 的缓存行为。
		if http.CanonicalHeaderKey(name) == "Cache-Control" && len(values) == 1 && values[0] == "no-store" {
			continue
		}
		if len(values) > 0 {
			headers[name] = values[0]
		}
	}
	upstream := netguard.Request{URL: request.URL.String(), Method: request.Method, Headers: headers, Body: body}
	ctx := request.Context()
	host := request.URL.Host
	// 榜单目录和歌单与章节共用 wapi。为听书留一个请求额度，音乐任务仅在本地短等补充。
	// 真正的上游冷却仍作用于整个主机，缓存命中不消耗额度。
	reserve := 0
	var wait time.Duration
	if ctx.Value(continuationKey{}) == true || host == kwChartHost {
		wait = catalogTokenWait
	}
	if host == "wapi.kuwo.cn" {
		switch {
		case request.URL.Path == "/api/www/album/albumInfo":
			wait = catalogTokenWait
		case strings.HasPrefix(request.URL.Path, "/api/pc/"):
			reserve, wait = 1, 2*catalogTokenWait
		}
	}
	fetch := func(ctx context.Context) (catalogResponse, error) {
		return c.fetch(ctx, host, upstream, reserve, wait)
	}
	var (
		response catalogResponse
		err      error
	)
	if key := publicCatalogKey(request, upstream.URL); key.url != "" {
		response, err = c.cache.load(ctx, key, fetch)
	} else {
		response, err = fetch(ctx)
	}
	if ctx.Err() != nil {
		return nil, ctx.Err()
	}
	if err != nil {
		return nil, err
	}
	return response.httpResponse(request), nil
}

func (c *guardedClient) fetch(ctx context.Context, host string, request netguard.Request, reserve int, wait time.Duration) (catalogResponse, error) {
	for {
		if err := ctx.Err(); err != nil {
			return catalogResponse{}, err
		}
		limited := c.limits.take(host, reserve)
		if limited == nil {
			break
		}
		if limited.Upstream || limited.RetryAfter <= 0 || limited.RetryAfter > wait {
			return catalogResponse{}, limited
		}
		wait -= limited.RetryAfter
		select {
		case <-ctx.Done():
			return catalogResponse{}, ctx.Err()
		case <-time.After(limited.RetryAfter):
		}
	}
	response, err := c.broker.Do(ctx, request)
	if ctx.Err() != nil {
		return catalogResponse{}, ctx.Err()
	}
	if err != nil {
		return catalogResponse{}, err
	}
	header := make(http.Header, len(response.Headers))
	for name, value := range response.Headers {
		header.Set(name, value)
	}
	if delay, blocked := retryAfterDelay(response.StatusCode, header.Get("Retry-After"), c.limits.now()); blocked {
		c.limits.block(host, delay)
	}
	return catalogResponse{statusCode: response.StatusCode, status: response.StatusMessage, header: header, body: response.Body}, nil
}
