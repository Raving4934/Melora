package config

import (
	"errors"
	"os"
	"path/filepath"

	"melora/internal/storage"
)

func (c Config) makeMusicGrants() []directoryReference {
	fnos := c.GatewayAuth == "fnos-admin"
	paths := []string{c.MusicRoot}
	if fnos {
		// 直接使用「可访问文件」的范围。下载目录限制和旧向导配置均不参与授权。
		paths = c.DownloadRoots
	}
	grants := []directoryReference{}
	for _, path := range paths {
		if !validDirectoryInput(path) || len(grants) >= 64 {
			continue
		}
		ref := captureDirectoryReference(path, fnos)
		if ref.problem == nil && c.safeUserDirectory(ref.canonical) {
			grants = append(grants, ref)
		}
	}
	return grants
}

func (c Config) musicGrantList() []directoryReference {
	if c.musicGrants != nil {
		return c.musicGrants
	}
	// 直接构造 Config 的嵌入端与测试沿用相同校验。
	return c.makeMusicGrants()
}

// AuthorizedMusicRoots 返回可读取的显示路径。只读挂载也可浏览、扫描和播放。
func (c Config) AuthorizedMusicRoots() []string {
	roots := []string{}
	seen := map[string]bool{}
	for _, ref := range c.musicGrantList() {
		if seen[ref.canonical] {
			continue
		}
		opened, err := ref.open()
		if err != nil {
			continue
		}
		opened.Close()
		seen[ref.canonical] = true
		roots = append(roots, ref.path)
	}
	return roots
}

func openMusicDirectory(grants []directoryReference, path string) (*os.Root, string, error) {
	var first error
	for _, ref := range grants {
		displayRoot := ref.path
		if !Within(displayRoot, path) {
			displayRoot = ref.canonical
			if !Within(displayRoot, path) {
				continue
			}
		}
		base, err := ref.open()
		if err == nil {
			relative, _ := filepath.Rel(displayRoot, path)
			selected, openErr := storage.OpenRelativeDirectory(base, relative)
			base.Close()
			if openErr == nil {
				return selected, displayRoot, nil
			}
			err = openErr
		}
		if first == nil {
			first = err
		}
	}
	if first != nil {
		return nil, "", first
	}
	return nil, "", storage.ErrDirectoryOutside
}

// OpenMusicDirectory 固定物理目录，面包屑仍使用用户选择的显示路径。
func (c Config) OpenMusicDirectory(path string) (*os.Root, DirectoryInfo, error) {
	if !validDirectoryInput(path) {
		return nil, DirectoryInfo{}, storage.ErrDirectoryInvalid
	}
	path = filepath.Clean(path)
	grants := c.musicGrantList()
	opened, displayRoot, err := openMusicDirectory(grants, path)
	if c.GatewayAuth == "fnos-admin" && errors.Is(err, storage.ErrDirectoryOutside) && len(grants) > 0 {
		// 飞牛可用另一系统别名显示同一目录。实际访问仍从授权根句柄打开。
		canonical, aliasErr := storage.CanonicalDirectoryPath(path)
		if aliasErr == nil && canonical != path {
			opened, displayRoot, err = openMusicDirectory(grants, canonical)
			if err == nil {
				displayRoot, err = verifyDirectoryAlias(path, displayRoot, opened)
				if err != nil {
					opened.Close()
				}
			}
		}
	}
	if err != nil {
		return nil, DirectoryInfo{}, err
	}
	return opened, DirectoryInfo{Path: path, CanonicalPath: filepath.Clean(opened.Name()), Root: displayRoot}, nil
}

// ValidateMusicPath 校验目录并返回用于保存设置的物理路径。
func (c Config) ValidateMusicPath(path string) (string, error) {
	root, directory, err := c.OpenMusicDirectory(path)
	if err != nil {
		return "", err
	}
	defer root.Close()
	return directory.CanonicalPath, nil
}
