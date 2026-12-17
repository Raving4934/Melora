package catalog

import (
	"bytes"
	"context"
	"crypto/aes"
	"crypto/cipher"
	"crypto/md5"
	"encoding/base64"
	"encoding/json"
	"fmt"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"time"
)

// 与 Android 的酷我匿名榜单目录协议一致，仅用于公开榜单元数据。
const (
	kwChartHost       = "wbd.kuwo.cn"
	kwChartPath       = "/api/bd/bang/bang_info"
	kwChartApp        = "y67sprxhhpws"
	kwChartKey        = "cFcnPcf6Kb85RC1y3V6M5A=="
	kwChartPageSize   = 100
	kwChartBatchSize  = 120
	kwChartOffsetStep = 30 // Web 已有游标的步长，预览只处理一个步长。
)

type kwChartPageKey struct {
	id   string
	page int
}

type kwChartPage struct {
	title, cover string
	total, size  int
	rows         []kwObject
}

// WBD 使用 AES-128-ECB 和标准分组填充，签名覆盖 Base64 文本与毫秒时间戳。
var kwChartCipher = func() cipher.Block {
	key, err := base64.StdEncoding.DecodeString(kwChartKey)
	if err != nil {
		panic(err)
	}
	block, err := aes.NewCipher(key)
	if err != nil {
		panic(err)
	}
	return block
}()

func kwChartEncode(plain []byte) string {
	pad := aes.BlockSize - len(plain)%aes.BlockSize
	buf := append(plain, bytes.Repeat([]byte{byte(pad)}, pad)...)
	for i := 0; i < len(buf); i += aes.BlockSize {
		kwChartCipher.Encrypt(buf[i:], buf[i:])
	}
	return base64.StdEncoding.EncodeToString(buf)
}

func kwChartDecode(raw []byte) ([]byte, error) {
	// Android 的 decodeURIComponent 保留未转义的加号。
	text, err := url.PathUnescape(strings.TrimSpace(string(raw)))
	if err != nil {
		return nil, kwErrUnavailable
	}
	buf, err := base64.StdEncoding.DecodeString(text)
	if err != nil || len(buf) == 0 || len(buf)%aes.BlockSize != 0 {
		return nil, kwErrUnavailable
	}
	for i := 0; i < len(buf); i += aes.BlockSize {
		kwChartCipher.Decrypt(buf[i:], buf[i:])
	}
	pad := int(buf[len(buf)-1])
	if pad < 1 || pad > aes.BlockSize || !bytes.Equal(buf[len(buf)-pad:], bytes.Repeat([]byte{byte(pad)}, pad)) {
		return nil, kwErrUnavailable
	}
	return buf[:len(buf)-pad], nil
}

func (p kwChartPageKey) url(now time.Time) string {
	body := fmt.Sprintf(`{"uid":"","devId":"","sFrom":"kuwo_sdk","user_type":"AP","carSource":"kwplayercar_ar_6.0.1.0_apk_keluze.apk","id":%q,"pn":%d,"rn":%d}`, p.id, p.page, kwChartPageSize)
	data := kwChartEncode([]byte(body))
	stamp := strconv.FormatInt(now.UnixMilli(), 10)
	sign := md5.Sum([]byte(kwChartApp + data + stamp))
	return fmt.Sprintf("https://%s%s?data=%s&time=%s&appId=%s&sign=%X", kwChartHost, kwChartPath, url.QueryEscape(data), stamp, kwChartApp, sign)
}

func (k *KW) readChartPage(ctx context.Context, p kwChartPageKey) (kwChartPage, error) {
	headers := http.Header{"Accept": {"application/json"}, "Referer": {"https://www.kuwo.cn/"}, "Cache-Control": {"no-store"}}
	raw, err := catalogRequest(ctx, k.http, http.MethodGet, p.url(time.Now()), headers, nil)
	if err != nil {
		return kwChartPage{}, err
	}
	plain, err := kwChartDecode(raw)
	if err != nil {
		return kwChartPage{}, err
	}
	var response kwObject
	if json.Unmarshal(plain, &response) != nil {
		return kwChartPage{}, kwErrUnavailable
	}
	if err := k.kwBodyLimit(response, kwChartHost); err != nil {
		return kwChartPage{}, err
	}
	if kwCheckError(response) != nil || kwStatus(response, "code") != nil {
		return kwChartPage{}, kwErrUnavailable
	}
	data, err := kwChild(response, "data")
	if err != nil {
		return kwChartPage{}, err
	}
	total, ok := kwCount(data, "total")
	rows, err := kwObjects(data, "musiclist")
	expected := min(kwChartPageSize, max(0, total-p.page*kwChartPageSize))
	if !ok || err != nil || len(rows) != expected || !kwPageMatches(data, p.page, "pn") || !kwPageMatches(data, kwChartPageSize, "rn") {
		return kwChartPage{}, kwErrUnavailable
	}
	return kwChartPage{title: kwClean(kwText(data, "name"), 200), cover: kwImage(kwText(data, "pic")), total: total, size: len(plain), rows: rows}, nil
}
