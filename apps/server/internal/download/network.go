package download

import (
	"errors"
	"net/url"

	"melora/internal/netguard"
)

var (
	errUnsafeURL   = netguard.ErrDownloadURL
	errDNS         = netguard.ErrDownloadDNS
	errNetwork     = errors.New("无法安全连接下载来源")
	errRateLimited = errors.New("音源请求频率受限，请稍后手动重试")
	errRedirect    = netguard.ErrDownloadRedirect
)

func validateURL(u *url.URL) error {
	if err := netguard.ValidateDownloadURLSyntax(u); err != nil {
		return errUnsafeURL
	}
	return nil
}
