package netguard

import (
	"context"
	"crypto/tls"
	"errors"
	"net"
	"net/http"
	"net/netip"
	"time"
)

var (
	ErrDownloadURL      = errors.New("下载地址不符合公网地址安全策略")
	ErrDownloadDNS      = errors.New("下载来源 DNS 验证失败")
	ErrDownloadRedirect = errors.New("下载重定向次数超过限制")
)

// NewDownloadClient 使用同一套公网地址校验和固定 IP 拨号，保留长下载的超时和重定向策略。
// lookup 和 base 用于包内测试注入。生产调用使用默认解析器及固定拨号传输。
func NewDownloadClient(lookup func(context.Context, string, string) ([]netip.Addr, error), base http.RoundTripper) (*http.Client, func()) {
	if lookup == nil {
		lookup = net.DefaultResolver.LookupNetIP
	}
	closeIdle := func() {}
	if base == nil {
		d := &net.Dialer{Timeout: 10 * time.Second, KeepAlive: 30 * time.Second}
		tr := &http.Transport{
			Proxy: nil, DialContext: pinnedDial(d.DialContext), TLSClientConfig: &tls.Config{MinVersion: tls.VersionTLS12},
			TLSHandshakeTimeout: 10 * time.Second, ResponseHeaderTimeout: 15 * time.Second,
			ExpectContinueTimeout: time.Second, IdleConnTimeout: 30 * time.Second,
			MaxResponseHeaderBytes: 64 << 10, MaxIdleConns: 6, MaxIdleConnsPerHost: 3, MaxConnsPerHost: 3,
			DisableCompression: true, ForceAttemptHTTP2: false,
		}
		base = tr
		closeIdle = tr.CloseIdleConnections
	}
	guard := &safeTransport{base: base, lookup: lookup, interfaceAddrs: net.InterfaceAddrs, allowPublicHTTP: true, download: true}
	client := &http.Client{Transport: guard, Timeout: 10 * time.Minute,
		CheckRedirect: func(req *http.Request, via []*http.Request) error {
			if len(via) > 5 {
				return ErrDownloadRedirect
			}
			if guard.validateURL(req.URL) != nil {
				return ErrDownloadURL
			}
			req.Header.Del("Authorization")
			req.Header.Del("Cookie")
			req.Header.Del("Referer")
			return nil // DNS 检查仍由每次 RoundTrip 执行。
		},
	}
	return client, closeIdle
}
