package config

import (
	"errors"
	"os"
	"path/filepath"

	"melora/internal/storage"
)

var (
	errDownloadNotAuthorized = errors.New("目录尚未获得授权，请在飞牛应用设置授权后重启乐屿")
	errDownloadRestricted    = errors.New("目录不在管理员限定范围内，请选择已授权的下载目录")
	errDownloadPrivate       = errors.New("该目录属于应用私有区域，请选择独立的音乐目录")
)

type downloadGrant struct {
	source    directoryReference
	limit     *directoryReference
	canonical string
	identity  os.FileInfo
	problem   error
}

func (c Config) makeDownloadGrants() []downloadGrant {
	fnos := c.DownloadAuthorization == "fnos"
	paths := c.DownloadRoots
	if !fnos && len(paths) == 0 && c.DownloadRoot != "" {
		paths = []string{c.DownloadRoot}
	}
	var limit *directoryReference
	if fnos && c.DownloadRoot != "" {
		ref := captureDirectoryReference(c.DownloadRoot, true)
		limit = &ref
	}
	out := []downloadGrant{}
	for _, path := range paths {
		if len(out) >= 64 {
			break
		}
		grant := downloadGrant{source: captureDirectoryReference(path, fnos), limit: limit}
		if grant.source.problem != nil {
			grant.problem = grant.source.problem
		} else if limit != nil && limit.problem != nil {
			grant.problem = limit.problem
		} else {
			grant.canonical, grant.identity = grant.source.canonical, grant.source.identity
			if limit != nil {
				if Within(grant.canonical, limit.canonical) {
					grant.canonical, grant.identity = limit.canonical, limit.identity
				} else if !Within(limit.canonical, grant.canonical) {
					grant.problem = errDownloadRestricted
				}
			}
			if !c.safeUserDirectory(grant.canonical) {
				grant.problem = errDownloadPrivate
			}
		}
		out = append(out, grant)
	}
	return out
}

func (c Config) downloadGrantList() []downloadGrant {
	if c.downloadGrants != nil {
		return c.downloadGrants
	}
	// 兼容嵌入式部署/测试直接构造 Config；正式 FromEnv 在启动时已建立不可变快照。
	return c.makeDownloadGrants()
}

func (g downloadGrant) open() (*os.Root, error) {
	// 即便启动时失败，也保留具体的当前 ENOENT/EACCES，而不是统一报未授权。
	source, err := g.source.open()
	if err != nil {
		return nil, err
	}
	defer source.Close()
	if g.limit != nil {
		limited, err := g.limit.open()
		if err != nil {
			return nil, err
		}
		limited.Close()
	}
	if g.problem != nil {
		return nil, g.problem
	}
	rel, err := filepath.Rel(g.source.canonical, g.canonical)
	if err != nil || !Within(g.source.canonical, g.canonical) {
		return nil, errDownloadRestricted
	}
	root, err := storage.OpenRelativeDirectory(source, rel)
	if err != nil {
		return nil, err
	}
	actual, err := root.Stat(".")
	if err != nil {
		root.Close()
		return nil, storage.DirectoryError(err)
	}
	if !os.SameFile(g.identity, actual) {
		root.Close()
		return nil, storage.ErrDirectoryChanged
	}
	return root, nil
}

func (g downloadGrant) displayRoots() []string {
	if g.canonical == "" {
		return nil
	}
	out := []string{}
	refs := []directoryReference{g.source}
	if g.limit != nil {
		refs = append(refs, *g.limit)
	}
	for _, ref := range refs {
		if ref.canonical == "" || !Within(ref.canonical, g.canonical) {
			continue
		}
		rel, _ := filepath.Rel(ref.canonical, g.canonical)
		out = append(out, filepath.Join(ref.path, rel))
	}
	return append(out, g.canonical)
}

func (g downloadGrant) match(path string) (displayRoot, relative string, ok bool) {
	for _, root := range g.displayRoots() {
		if Within(root, path) {
			rel, _ := filepath.Rel(root, path)
			return root, rel, true
		}
	}
	// 未能解析的已授权根仍能向用户报告准确故障；不会因此进行文件操作。
	if g.problem != nil && Within(g.source.path, path) {
		return g.source.path, "", true
	}
	return "", "", false
}
