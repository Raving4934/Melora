package config

import (
	"os"
	"path/filepath"
	"strings"

	"melora/internal/storage"
)

type DirectoryInfo struct {
	Path          string
	CanonicalPath string
	Root          string
}

// directoryReference 只由进程授权环境构造，绑定初次解析时的物理对象。
type directoryReference struct {
	path       string
	canonical  string
	identity   os.FileInfo
	allowAlias bool
	problem    error
}

func captureDirectoryReference(path string, allowAlias bool) directoryReference {
	ref := directoryReference{path: filepath.Clean(path), allowAlias: allowAlias}
	root, canonical, err := openDirectoryReferencePath(ref.path, allowAlias)
	if err != nil {
		ref.problem = err
		return ref
	}
	defer root.Close()
	ref.canonical = canonical
	ref.identity, ref.problem = root.Stat(".")
	ref.problem = storage.DirectoryError(ref.problem)
	return ref
}

func openDirectoryReferencePath(path string, alias bool) (*os.Root, string, error) {
	if alias {
		return storage.OpenAuthorizedDirectory(path)
	}
	root, err := storage.OpenDirectory(path)
	return root, filepath.Clean(path), err
}

func (ref directoryReference) open() (*os.Root, error) {
	var root *os.Root
	var canonical string
	var err error
	if ref.allowAlias && ref.canonical != "" {
		root, canonical, err = storage.ReopenAuthorizedDirectory(ref.path, ref.canonical)
	} else {
		root, canonical, err = openDirectoryReferencePath(ref.path, ref.allowAlias)
	}
	if err != nil {
		return nil, err
	}
	actual, err := root.Stat(".")
	if err != nil {
		root.Close()
		return nil, storage.DirectoryError(err)
	}
	// 启动时无法建立物理授权对象的根，恢复后也需受控重启刷新，而非首次请求暗中扩权。
	if ref.problem != nil || canonical != ref.canonical || !os.SameFile(ref.identity, actual) {
		root.Close()
		return nil, storage.ErrDirectoryChanged
	}
	return root, nil
}

func (c Config) safeUserDirectory(root string) bool {
	if root == "" || root == string(filepath.Separator) || !filepath.IsAbs(root) {
		return false
	}
	for _, private := range append([]string{c.DataDir, c.WebDir}, c.privateDirs...) {
		if private != "" && overlaps(root, private) {
			return false
		}
	}
	return c.SocketPath == "" || !Within(root, c.SocketPath)
}

func validDirectoryInput(path string) bool {
	return path != "" && filepath.IsAbs(path) && len(path) <= 4096 && !strings.ContainsAny(path, "\x00\r\n")
}

// 调用者已通过固定授权根打开目录。核对显示路径的身份后，只返回仍在授权内的面包屑根。
func verifyDirectoryAlias(path, canonicalRoot string, opened *os.Root) (string, error) {
	actual, statErr := opened.Stat(".")
	expected, pathErr := os.Stat(path)
	if statErr != nil || pathErr != nil || !os.SameFile(actual, expected) {
		return "", storage.ErrDirectoryChanged
	}
	displayRoot := path
	for range 64 {
		parent := filepath.Dir(displayRoot)
		if parent == displayRoot {
			break
		}
		resolved, err := storage.CanonicalDirectoryPath(parent)
		if err != nil || !Within(canonicalRoot, resolved) {
			break
		}
		displayRoot = parent
	}
	return displayRoot, nil
}
