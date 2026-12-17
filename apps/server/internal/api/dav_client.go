package api

import (
	"bytes"
	"context"
	"crypto/sha256"
	"crypto/tls"
	"encoding/hex"
	"encoding/json"
	"encoding/xml"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/url"
	"strings"
	"time"
	"unicode/utf8"

	"melora/internal/davsync"
	"melora/internal/netguard"
)

const (
	davFileLimit = davsync.MaxFileBytes
	davPropfind  = "PROPFIND"
	davMakeDir   = "MKCOL"
)

var (
	errDavOperation = errors.New("无效的 WebDAV 同步操作")
	errDavFileLimit = errors.New("单个同步文件不能超过 16 MiB")
	errDavListing   = errors.New("WebDAV 返回的目录与配置不符，请核对路径")
	errDavNetwork   = errors.New("无法连接 WebDAV，请检查地址、网络和证书")
)

type davHTTPError int

func (status davHTTPError) Error() string {
	hint := "请检查服务器地址和权限"
	switch {
	case status == 401:
		hint = "请核对账号与应用密码"
	case status == 403:
		hint = "请检查文件夹读写权限"
	case status == 404:
		hint = "找不到目录，请检查服务器根地址"
	case status == 429:
		hint = "请求过于频繁，请稍后再试"
	case status >= 300 && status < 400:
		hint = "请填写重定向后的 WebDAV 地址"
	}
	return fmt.Sprintf("WebDAV %d · %s", int(status), hint)
}

// 仅缓存文件名带内容摘要且已核验的设备记录。目录每次都重新读取；
// 不在本次清单内的旧版本不能从缓存恢复，服务端丢失文件时必须让同步失败。
type davReadCache struct {
	expires time.Time
	files   map[string][]byte
	size    int
}

func (c *davReadCache) retain(names []string) {
	next := make(map[string][]byte)
	c.size = 0
	for _, name := range names {
		if data := c.files[name]; data != nil {
			next[name] = data
			c.size += len(data)
		}
	}
	c.files = next
}

func davHashMatches(name string, data []byte) bool {
	digest := sha256.Sum256(data)
	return strings.HasSuffix(name, hex.EncodeToString(digest[:])+".json")
}

type davFolder struct {
	cache    *davReadCache
	client   *http.Client
	config   davConfig
	root     url.URL
	writable bool
}

func openDav(config davConfig) (davFolder, func()) {
	// 地址已由 normalizeDavConfig 校验，后续只在其路径下追加目录名和受限记录名。
	base, _ := url.Parse(config.Server)
	client, closeIdle := davHTTPClient(base)
	return davFolder{client: client, config: config, root: *base}, closeIdle
}

func (d davFolder) child(name string) davFolder {
	d.root.Path += name + "/"
	return d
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

func (d davFolder) send(ctx context.Context, method, name, depth string, data []byte) ([]byte, error) {
	target := d.root
	target.Path += name
	if method == davPropfind {
		data = []byte(`<propfind xmlns="DAV:"><prop><resourcetype/></prop></propfind>`)
	}
	ctx, cancel := context.WithTimeout(ctx, 25*time.Second)
	defer cancel()
	req, err := http.NewRequestWithContext(ctx, method, target.String(), bytes.NewReader(data))
	if err != nil {
		return nil, errDavOperation
	}
	req.Header.Set("Cache-Control", "no-cache")
	req.Header.Set("User-Agent", netguard.DefaultUserAgent)
	if d.config.Account != "" {
		req.SetBasicAuth(d.config.Account, d.config.Password)
	}
	switch method {
	case davPropfind:
		req.Header.Set("Depth", depth)
		req.Header.Set("Content-Type", "application/xml; charset=utf-8")
	case http.MethodPut:
		req.Header.Set("Content-Type", "application/json; charset=utf-8")
		req.Header.Set("If-None-Match", "*")
	}
	resp, err := d.client.Do(req)
	if err != nil {
		if ctx.Err() != nil {
			return nil, ctx.Err()
		}
		return nil, errDavNetwork
	}
	defer resp.Body.Close()
	status := resp.StatusCode
	switch {
	case method == http.MethodPut && (status == 200 || status == 201 || status == 204), method == davMakeDir && status == 201:
		return nil, nil
	case method == http.MethodGet && status == 200, method == davPropfind && status == 207:
		if resp.ContentLength > davFileLimit {
			return nil, errDavFileLimit
		}
		value, err := io.ReadAll(io.LimitReader(resp.Body, davFileLimit+1))
		if err != nil {
			return nil, errDavNetwork
		}
		if len(value) > davFileLimit {
			return nil, errDavFileLimit
		}
		if !utf8.Valid(value) {
			return nil, errDavOperation
		}
		return value, nil
	default:
		return nil, davHTTPError(status)
	}
}

// 只接受目标目录本身及其直接子文件。href 永远不作为下一次请求的地址。
func parseDavListing(data []byte, root url.URL) ([]string, error) {
	type response struct {
		Href  string `xml:"DAV: href"`
		Props []struct {
			Type struct {
				Collection *struct{} `xml:"DAV: collection"`
			} `xml:"DAV: resourcetype"`
		} `xml:"DAV: propstat>prop"`
	}
	decoder := xml.NewDecoder(bytes.NewReader(data))
	directory := strings.TrimSuffix(root.Path, "/")
	names := []string{}
	seen := make(map[string]bool)
	var depth int
	var started, exists bool
	for {
		token, err := decoder.Token()
		if err == io.EOF && exists && depth == 0 {
			return names, nil
		}
		if err != nil {
			return nil, errDavListing
		}
		switch value := token.(type) {
		case xml.Directive:
			return nil, errDavListing
		case xml.CharData:
			if depth == 0 && len(bytes.TrimSpace(value)) > 0 {
				return nil, errDavListing
			}
		case xml.EndElement:
			depth--
		case xml.StartElement:
			if depth == 0 {
				if started || value.Name.Space != "DAV:" || value.Name.Local != "multistatus" {
					return nil, errDavListing
				}
				started = true
			}
			if depth != 1 || value.Name.Space != "DAV:" || value.Name.Local != "response" {
				depth++
				continue
			}
			var item response
			if decoder.DecodeElement(&item, &value) != nil {
				return nil, errDavListing
			}
			ref := strings.TrimSpace(item.Href)
			entry, err := root.Parse(ref)
			if err != nil || ref == "" || entry.User != nil || !strings.EqualFold(entry.Host, root.Host) || entry.Scheme != root.Scheme || entry.RawQuery != "" || entry.Fragment != "" {
				continue
			}
			if strings.TrimSuffix(entry.Path, "/") == directory {
				for _, prop := range item.Props {
					if prop.Type.Collection != nil {
						exists = true
					}
				}
				continue
			}
			name, ok := strings.CutPrefix(entry.Path, root.Path)
			if ok && (name == davsync.LegacyFilename || davsync.IsRecordName(name)) && !seen[name] {
				names = append(names, name)
				seen[name] = true
			}
		}
	}
}

func (d davFolder) list(ctx context.Context, depth string) ([]string, error) {
	data, err := d.send(ctx, davPropfind, "", depth, nil)
	if err != nil {
		return nil, err
	}
	names, err := parseDavListing(data, d.root)
	if d.cache != nil && err == nil && depth == "1" {
		d.cache.retain(names)
	}
	return names, err
}

func (d davFolder) List(ctx context.Context) ([]string, error) {
	names, err := d.list(ctx, "1")
	if !d.writable && (err == davHTTPError(404) || err == davHTTPError(403)) {
		return nil, nil
	}
	if err != davHTTPError(404) || !d.writable {
		return names, err
	}
	parent := d
	parent.root.Path = strings.TrimSuffix(d.root.Path, "records/")
	if _, err = parent.list(ctx, "0"); err == davHTTPError(404) {
		if err = parent.create(ctx); err != nil {
			return nil, err
		}
		if _, err = parent.list(ctx, "0"); err != nil {
			return nil, err
		}
	} else if err != nil {
		return nil, err
	}
	if err = d.create(ctx); err != nil {
		return nil, err
	}
	return d.list(ctx, "1")
}

func (d davFolder) create(ctx context.Context) error {
	_, err := d.send(ctx, davMakeDir, "", "", nil)
	if err == davHTTPError(405) {
		return nil // 并发创建，调用者会再读取并核验目录。
	}
	return err
}

func (d davFolder) Read(ctx context.Context, name string) ([]byte, error) {
	if !davsync.IsRecordName(name) && name != davsync.LegacyFilename {
		return nil, errDavOperation
	}
	if d.cache != nil {
		if data, ok := d.cache.files[name]; ok {
			return data, nil
		}
	}
	data, err := d.send(ctx, http.MethodGet, name, "", nil)
	if err == nil && d.cache != nil && d.cache.files != nil && d.cache.size+len(data) <= 8<<20 && davHashMatches(name, data) {
		d.cache.files[name] = data
		d.cache.size += len(data)
	}
	if err == davHTTPError(404) || (!d.writable && err == davHTTPError(403)) {
		return nil, nil
	}
	return data, err
}

func (d davFolder) Write(ctx context.Context, name string, data []byte) error {
	if len(data) > davFileLimit {
		return errDavFileLimit
	}
	if !d.writable || !davsync.IsRecordName(name) || !davHashMatches(name, data) || !json.Valid(data) {
		return errDavOperation
	}
	if d.cache != nil {
		d.cache.size -= len(d.cache.files[name])
		delete(d.cache.files, name)
	}
	_, err := d.send(ctx, http.MethodPut, name, "", data)
	if err == davHTTPError(412) {
		// 上次写入可能已成功但响应丢失。仅接受逐字节一致的重试。
		existing, readErr := d.Read(ctx, name)
		if readErr != nil {
			return readErr
		}
		if bytes.Equal(existing, data) {
			return nil
		}
	}
	return err
}
