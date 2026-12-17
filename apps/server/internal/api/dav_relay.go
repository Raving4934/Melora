package api

import (
	"context"
	"crypto/sha256"
	"crypto/tls"
	"encoding/hex"
	"encoding/json"
	"errors"
	"io"
	"net"
	"net/http"
	"net/url"
	"regexp"
	"strings"
	"time"
	"unicode/utf8"

	"melora/internal/netguard"
)

const (
	davFileLimit = 16 << 20
	davOldRecord = "melora-records-v1.json"
	davPropfind  = "PROPFIND"
	davMakeDir   = "MKCOL"
)

var (
	davRecordName   = regexp.MustCompile(`^melora-records-v2-[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}-[1-9][0-9]{0,18}-[a-f0-9]{64}\.json$`)
	errDavOperation = errors.New("无效的 WebDAV 同步操作")
	errDavFileLimit = errors.New("单个同步文件不能超过 16 MiB")
)

type davRelayRequest struct {
	Revision string     `json:"revision"`
	Config   *davConfig `json:"config"`
	Method   string     `json:"method"`
	Location string     `json:"location"`
	Name     string     `json:"name"`
	Body     string     `json:"body"`
	Depth    int        `json:"depth"`
}

type davRelayResponse struct {
	Status int    `json:"status"`
	Text   string `json:"text"`
}

func (s *Server) davRelay(w http.ResponseWriter, r *http.Request) {
	generation, ok := s.davGeneration(w, r)
	if !ok {
		return
	}
	var input davRelayRequest
	if !decode(w, r, &input) {
		return
	}
	if err := input.validate(); err != nil {
		if errors.Is(err, errDavFileLimit) {
			fail(w, http.StatusRequestEntityTooLarge, "dav_file_too_large", err.Error())
		} else {
			fail(w, http.StatusBadRequest, "invalid_dav_operation", err.Error())
		}
		return
	}
	davConfigMu.Lock()
	record, saved, err := readDavConfig(s.cfg.DataDir, generation)
	davConfigMu.Unlock()
	if err != nil {
		internalError(w)
		return
	}
	if record.Revision != input.Revision {
		davRevisionConflict(w)
		return
	}
	if input.Config == nil && saved == nil {
		fail(w, http.StatusBadRequest, "dav_not_configured", "请先配置 WebDAV")
		return
	}
	conf := input.Config
	if conf == nil {
		conf = saved
	}
	target, err := normalizeDavConfig(*conf, s.localDav(r))
	if err != nil {
		fail(w, http.StatusBadRequest, "invalid_dav_config", err.Error())
		return
	}
	useSavedDavPassword(&target, saved)
	u, err := url.Parse(target.Server)
	if err != nil {
		internalError(w)
		return
	}
	client, closeIdle := davHTTPClient(u)
	defer closeIdle()
	ctx, cancel := context.WithTimeout(r.Context(), 25*time.Second)
	defer cancel()
	result, err := sendDav(ctx, client, input, target, u)
	if err != nil {
		switch {
		case errors.Is(ctx.Err(), context.DeadlineExceeded):
			fail(w, http.StatusGatewayTimeout, "dav_timeout", "WebDAV 连接超时，请稍后重试")
		case errors.Is(err, errDavFileLimit):
			fail(w, http.StatusRequestEntityTooLarge, "dav_file_too_large", err.Error())
		default:
			fail(w, http.StatusBadGateway, "dav_unavailable", "无法连接 WebDAV，请检查地址、网络和证书")
		}
		return
	}
	writeJSON(w, http.StatusOK, result)
}

func (r davRelayRequest) validate() error {
	if r.Location != "base" && r.Location != "folder" && r.Location != "records" ||
		r.Depth < 0 || r.Depth > 1 ||
		r.Location == "base" && (r.Method != davPropfind || r.Depth != 0) ||
		r.Config != nil && r.Location != "base" {
		return errDavOperation
	}
	if r.Method == davPropfind || r.Method == davMakeDir {
		if r.Name != "" || r.Body != "" || r.Method == davMakeDir && r.Depth != 0 {
			return errDavOperation
		}
		return nil
	}
	if r.Depth != 0 || !davRecordName.MatchString(r.Name) && !(r.Location == "folder" && r.Name == davOldRecord) {
		return errDavOperation
	}
	switch r.Method {
	case http.MethodGet:
		if r.Body != "" {
			return errDavOperation
		}
	case http.MethodPut:
		if len(r.Body) > davFileLimit {
			return errDavFileLimit
		}
		hash := sha256.Sum256([]byte(r.Body))
		if r.Location != "records" || !json.Valid([]byte(r.Body)) || !strings.HasSuffix(r.Name, hex.EncodeToString(hash[:])+".json") {
			return errDavOperation
		}
	default:
		return errDavOperation
	}
	return nil
}

func davHTTPClient(target *url.URL) (*http.Client, func()) {
	if !localDavAddress(target.Hostname()) {
		client, closeIdle := netguard.NewDownloadClient(nil, nil)
		client.CheckRedirect = davStopRedirect
		return client, closeIdle
	}
	host := target.Hostname()
	if host == "localhost" {
		host = "127.0.0.1"
	}
	dialer := net.Dialer{Timeout: 5 * time.Second}
	transport := &http.Transport{
		DialContext: func(ctx context.Context, network, address string) (net.Conn, error) {
			_, port, err := net.SplitHostPort(address)
			if err != nil {
				return nil, err
			}
			return dialer.DialContext(ctx, network, net.JoinHostPort(host, port))
		},
		TLSClientConfig:        &tls.Config{MinVersion: tls.VersionTLS12},
		TLSHandshakeTimeout:    5 * time.Second,
		ResponseHeaderTimeout:  15 * time.Second,
		MaxResponseHeaderBytes: 64 << 10,
		DisableCompression:     true,
	}
	return &http.Client{Transport: transport, CheckRedirect: davStopRedirect}, transport.CloseIdleConnections
}

func davStopRedirect(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }

func sendDav(ctx context.Context, client *http.Client, operation davRelayRequest, config davConfig, target *url.URL) (davRelayResponse, error) {
	outbound := *target
	if operation.Location != "base" {
		outbound.Path += config.Folder + "/"
		if operation.Location == "records" {
			outbound.Path += "records/"
		}
		outbound.Path += operation.Name
	}
	var body io.Reader
	if operation.Method == davPropfind {
		body = strings.NewReader(`<propfind xmlns="DAV:"><prop><resourcetype/></prop></propfind>`)
	} else if operation.Method == http.MethodPut {
		body = strings.NewReader(operation.Body)
	}
	req, err := http.NewRequestWithContext(ctx, operation.Method, outbound.String(), body)
	if err != nil {
		return davRelayResponse{}, err
	}
	req.Header.Set("Cache-Control", "no-cache")
	req.Header.Set("User-Agent", netguard.DefaultUserAgent)
	if config.Account != "" {
		req.SetBasicAuth(config.Account, config.Password)
	}
	if operation.Method == davPropfind {
		req.Header.Set("Depth", string(rune('0'+operation.Depth)))
		req.Header.Set("Content-Type", "application/xml; charset=utf-8")
	} else if operation.Method == http.MethodPut {
		req.Header.Set("Content-Type", "application/json; charset=utf-8")
	}
	resp, err := client.Do(req)
	if err != nil {
		return davRelayResponse{}, err
	}
	defer resp.Body.Close()
	status := resp.StatusCode
	if status < 200 || status >= 300 || (operation.Method != davPropfind && operation.Method != http.MethodGet) {
		return davRelayResponse{Status: status}, nil
	}
	if resp.ContentLength > davFileLimit {
		return davRelayResponse{}, errDavFileLimit
	}
	value, err := io.ReadAll(io.LimitReader(resp.Body, davFileLimit+1))
	if err != nil {
		return davRelayResponse{}, err
	}
	if len(value) > davFileLimit {
		return davRelayResponse{}, errDavFileLimit
	}
	if !utf8.Valid(value) {
		return davRelayResponse{}, errDavOperation
	}
	return davRelayResponse{Status: status, Text: string(value)}, nil
}
