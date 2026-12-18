package api

import (
	"crypto/aes"
	"crypto/cipher"
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"errors"
	"io"
	"net"
	"net/http"
	"net/netip"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"unicode/utf8"

	"melora/internal/config"
	"melora/internal/netguard"
)

const (
	davGenerationHeader = "X-Melora-Data-Generation"
	davConfigFile       = ".webdav-config.json"
	davKeyFile          = ".webdav-key"
)

var errDavConfig = errors.New("WebDAV 配置不可用")

type davPublic struct {
	Server      string `json:"server"`
	Account     string `json:"account"`
	Folder      string `json:"folder"`
	Enabled     bool   `json:"enabled"`
	HasPassword bool   `json:"hasPassword"`
}

type davConfig struct {
	Server   string `json:"server"`
	Account  string `json:"account"`
	Folder   string `json:"folder"`
	Enabled  bool   `json:"enabled"`
	Password string `json:"password,omitempty"`
}

type davStored struct {
	Generation string `json:"generation"`
	Revision   string `json:"revision"`
	Ciphertext []byte `json:"ciphertext,omitempty"`
}

type davView struct {
	Status   davStatus  `json:"status"`
	Revision string     `json:"revision"`
	Config   *davPublic `json:"config"`
}

func (s *Server) davGeneration(w http.ResponseWriter, r *http.Request) (string, bool) {
	w.Header().Set("Cache-Control", "no-store")
	generation := s.store.DataIdentity().Generation
	if generation == "" || r.Header.Get(davGenerationHeader) != generation {
		fail(w, http.StatusConflict, "data_generation_changed", "当前资料库已切换，请刷新后重试")
		return "", false
	}
	return generation, true
}

func (s *Server) davConfig(w http.ResponseWriter, r *http.Request) {
	generation, ok := s.davGeneration(w, r)
	if !ok {
		return
	}
	var input struct {
		Revision string     `json:"revision"`
		Config   *davConfig `json:"config"`
		Enabled  *bool      `json:"enabled"`
	}
	if r.Method != http.MethodGet && !decode(w, r, &input) {
		return
	}
	d := &s.dav
	d.mu.Lock()
	defer d.mu.Unlock()
	saved := d.config
	if r.Method != http.MethodGet {
		if !d.valid(w, input.Revision) {
			return
		}
		if r.Method == http.MethodPut {
			switch {
			case input.Enabled != nil && input.Config == nil && saved != nil:
				next := *saved
				next.Enabled = *input.Enabled
				saved = &next
			case input.Config == nil || input.Enabled != nil:
				fail(w, http.StatusBadRequest, "invalid_dav_config", "请填写完整的 WebDAV 连接")
				return
			default:
				next, err := normalizeDavConfig(*input.Config, s.localDav(r))
				if err != nil {
					fail(w, http.StatusBadRequest, "invalid_dav_config", err.Error())
					return
				}
				useSavedDavPassword(&next, saved)
				saved = &next
			}
		} else {
			saved = nil
		}
		stored, err := writeDavConfig(s.cfg.DataDir, generation, saved)
		if err != nil {
			internalError(w)
			return
		}
		s.configureDAV(stored.Revision, saved)
	}
	writeJSON(w, http.StatusOK, d.view())
}

func (d *davWorker) view() davView {
	saved := d.config
	view := davView{Revision: d.revision, Status: d.status}
	if d.configErr != nil {
		// 连接凭据不可读时仍提供资料库版本，禁止覆盖原连接。
		view.Status.Problem, view.Status.Message = true, errDavConfig.Error()
		return view
	}
	if saved != nil {
		view.Config = &davPublic{
			Server: saved.Server, Account: saved.Account, Folder: saved.Folder,
			Enabled: saved.Enabled, HasPassword: saved.Password != "",
		}
	}
	return view
}

func davRevisionConflict(w http.ResponseWriter) {
	fail(w, http.StatusConflict, "dav_config_changed", "WebDAV 连接已更新，请刷新后重试")
}

func (s *Server) localDavServer() bool {
	bind, _, _ := net.SplitHostPort(s.cfg.Addr)
	return !s.gatewayMode() && config.IsLoopbackHost(bind)
}

func (s *Server) localDav(r *http.Request) bool {
	peer := remoteIP(r)
	client := s.auth.clientIP(r)
	return s.localDavServer() && config.IsLoopbackHost(requestHostname(r.Host)) &&
		peer != nil && peer.IsLoopback() && client != nil && client.IsLoopback()
}

func localDavAddress(host string) bool {
	ip, err := netip.ParseAddr(host)
	return host == "localhost" || err == nil && (ip.IsLoopback() || ip.IsPrivate())
}

func normalizeDavConfig(input davConfig, allowLocal bool) (davConfig, error) {
	input.Server = strings.TrimSpace(input.Server)
	input.Account = strings.TrimSpace(input.Account)
	input.Folder = strings.TrimSpace(input.Folder)
	if input.Folder == "" {
		input.Folder = "Melora"
	}
	u, err := url.Parse(input.Server)
	if err != nil || u.Host == "" || utf8.RuneCountInString(input.Server) > 2048 || u.Opaque != "" || u.User != nil ||
		strings.ContainsAny(input.Server, "?#") || strings.ContainsAny(u.Path, "\\") || davControl(u.Path) {
		return davConfig{}, errors.New("请填写完整的 WebDAV 根地址，账号和密码请单独填写")
	}
	escaped := strings.ToLower(u.EscapedPath())
	if strings.Contains(escaped, "%2f") || strings.Contains(escaped, "%5c") {
		return davConfig{}, errors.New("WebDAV 地址包含无效的路径分隔符")
	}
	for _, part := range strings.Split(u.Path, "/") {
		if part == "." || part == ".." {
			return davConfig{}, errors.New("WebDAV 地址包含无效的路径片段")
		}
	}
	host := strings.ToLower(u.Hostname())
	local := localDavAddress(host)
	if local && !allowLocal {
		return davConfig{}, errors.New("局域网 WebDAV 仅可在本机乐屿中使用")
	}
	if u.Scheme != "https" && !(u.Scheme == "http" && local) {
		return davConfig{}, errors.New("公网 WebDAV 请使用 HTTPS 地址")
	}
	if !local && netguard.ValidateDownloadURLSyntax(u) != nil {
		return davConfig{}, errors.New("WebDAV 地址不符合连接要求")
	}
	if strings.Contains(input.Account, ":") || utf8.RuneCountInString(input.Account) > 256 ||
		utf8.RuneCountInString(input.Password) > 4096 || input.Account == "" && input.Password != "" ||
		davControl(input.Account) || davControl(input.Password) {
		return davConfig{}, errors.New("请检查 WebDAV 账号或密码格式")
	}
	if input.Folder == "." || input.Folder == ".." || utf8.RuneCountInString(input.Folder) > 64 ||
		strings.ContainsAny(input.Folder, "/\\") || davControl(input.Folder) {
		return davConfig{}, errors.New("子文件夹只能填写一级目录名")
	}
	u.Host = strings.ToLower(u.Host)
	u.Path = strings.TrimRight(u.Path, "/") + "/"
	u.RawPath = ""
	input.Server = u.String()
	return input, nil
}

func davControl(text string) bool {
	return strings.ContainsFunc(text, func(r rune) bool { return r < 0x20 || r == 0x7f })
}

func useSavedDavPassword(candidate *davConfig, saved *davConfig) {
	if candidate.Password == "" && saved != nil && candidate.Server == saved.Server && candidate.Account == saved.Account {
		candidate.Password = saved.Password
	}
}

func readDavConfig(dir, generation string) (davStored, *davConfig, error) {
	raw, err := readDavFile(filepath.Join(dir, davConfigFile), 128<<10)
	if errors.Is(err, os.ErrNotExist) {
		return davStored{}, nil, nil
	}
	var record davStored
	if err != nil || json.Unmarshal(raw, &record) != nil || len(record.Revision) != 32 {
		return davStored{}, nil, errDavConfig
	}
	if record.Generation != generation {
		return davStored{}, nil, nil
	}
	if len(record.Ciphertext) == 0 {
		return record, nil, nil
	}
	cipher, err := davCipher(dir, false)
	if err != nil || len(record.Ciphertext) < cipher.NonceSize() {
		return davStored{}, nil, errDavConfig
	}
	nonce := record.Ciphertext[:cipher.NonceSize()]
	clear, err := cipher.Open(nil, nonce, record.Ciphertext[len(nonce):], davAAD(record))
	var saved davConfig
	if err != nil || json.Unmarshal(clear, &saved) != nil {
		return davStored{}, nil, errDavConfig
	}
	return record, &saved, nil
}

func writeDavConfig(dir, generation string, saved *davConfig) (davStored, error) {
	random := make([]byte, 16)
	if _, err := rand.Read(random); err != nil {
		return davStored{}, err
	}
	record := davStored{Generation: generation, Revision: hex.EncodeToString(random)}
	if saved != nil {
		cipher, err := davCipher(dir, true)
		if err != nil {
			return davStored{}, err
		}
		nonce := make([]byte, cipher.NonceSize())
		if _, err := rand.Read(nonce); err != nil {
			return davStored{}, err
		}
		clear, err := json.Marshal(saved)
		if err != nil {
			return davStored{}, err
		}
		record.Ciphertext = cipher.Seal(nonce, nonce, clear, davAAD(record))
	}
	raw, err := json.Marshal(record)
	if err != nil {
		return davStored{}, err
	}
	return record, atomicDavFile(filepath.Join(dir, davConfigFile), raw, false)
}

func davAAD(record davStored) []byte {
	return []byte("melora-webdav-v1:" + record.Generation + ":" + record.Revision)
}

func davCipher(dir string, create bool) (cipher.AEAD, error) {
	path := filepath.Join(dir, davKeyFile)
	key, err := readDavFile(path, 32)
	if errors.Is(err, os.ErrNotExist) && create {
		fresh := make([]byte, 32)
		if _, err := rand.Read(fresh); err != nil {
			return nil, err
		}
		if err := atomicDavFile(path, fresh, true); err != nil && !errors.Is(err, os.ErrExist) {
			return nil, err
		}
		key, err = readDavFile(path, 32)
	}
	if err != nil || len(key) != 32 {
		return nil, errDavConfig
	}
	block, err := aes.NewCipher(key)
	if err != nil {
		return nil, err
	}
	return cipher.NewGCM(block)
}

func readDavFile(path string, limit int64) ([]byte, error) {
	info, err := os.Lstat(path)
	if err != nil {
		return nil, err
	}
	if !info.Mode().IsRegular() || info.Mode().Perm() != 0600 || info.Size() > limit {
		return nil, errDavConfig
	}
	f, err := os.Open(path)
	if err != nil {
		return nil, err
	}
	defer f.Close()
	return io.ReadAll(io.LimitReader(f, limit+1))
}

func atomicDavFile(path string, data []byte, exclusive bool) error {
	file, err := os.CreateTemp(filepath.Dir(path), ".webdav-")
	if err != nil {
		return err
	}
	defer os.Remove(file.Name())
	_, writeErr := file.Write(data)
	if writeErr == nil {
		writeErr = file.Sync()
	}
	if err := file.Close(); writeErr == nil {
		writeErr = err
	}
	if writeErr != nil {
		return writeErr
	}
	if exclusive {
		return os.Link(file.Name(), path)
	}
	return os.Rename(file.Name(), path)
}
