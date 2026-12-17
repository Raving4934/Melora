package config

import (
	"errors"
	"os"
	"path/filepath"
	"slices"
	"testing"

	"melora/internal/storage"
)

func TestMusicRootConfiguration(t *testing.T) {
	root := t.TempDir()
	data, web, music := filepath.Join(root, "data"), filepath.Join(root, "web"), filepath.Join(root, "music")
	for _, dir := range []string{data, web, music} {
		if err := os.Mkdir(dir, 0700); err != nil {
			t.Fatal(err)
		}
	}
	link := filepath.Join(root, "alias")
	if err := os.Symlink(music, link); err != nil {
		t.Fatal(err)
	}
	env := map[string]string{
		"MELORA_DEPLOY_MODE":    "cloud",
		"MELORA_ADMIN_PASSWORD": "fixture-password",
		"MELORA_DATA_DIR":       data,
		"WEB_DIR":               web,
	}
	for _, allowed := range []string{"", music} {
		env["MELORA_MUSIC_ROOT"] = allowed
		cfg, err := FromEnv(func(key string) string { return env[key] })
		if err != nil || cfg.MusicRoot != allowed {
			t.Fatalf("valid cloud music root rejected: %v", err)
		}
	}
	for _, invalid := range []string{"music", "/", root, data, web, link, filepath.Join(root, "missing")} {
		env["MELORA_MUSIC_ROOT"] = invalid
		if _, err := FromEnv(func(key string) string { return env[key] }); err == nil {
			t.Fatalf("allowed invalid music root %q", invalid)
		}
	}
}

func TestFNOSMusicRootsIndependentFromDownloadSettings(t *testing.T) {
	env, a, b := directoryEnv(t)
	album := filepath.Join(b, "只读专辑")
	mustDirectory(t, album)
	if err := os.Chmod(b, 0500); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = os.Chmod(b, 0700) })
	env["MELORA_DOWNLOAD_ROOT"] = a
	env["MELORA_MUSIC_ROOT"] = a
	env["TRIM_PKGETC"] = t.TempDir()
	env["TRIM_DATA_ACCESSIBLE_PATHS"] += ":" + env["MELORA_DATA_DIR"] + ":" + env["WEB_DIR"] + ":" + env["TRIM_PKGETC"]
	cfg := aliasConfig(t, env)
	if roots := cfg.AuthorizedMusicRoots(); !slices.Equal(roots, []string{a, b}) {
		t.Fatalf("music roots %v", roots)
	}
	if roots := cfg.AuthorizedDownloadRoots(); !slices.Equal(roots, []string{a}) {
		t.Fatalf("download roots %v", roots)
	}
	root, directory, err := cfg.OpenMusicDirectory(album)
	if err != nil {
		t.Fatal(err)
	}
	defer root.Close()
	if filepath.Clean(root.Name()) != album || directory.Root != b {
		t.Fatalf("opened %q, breadcrumbs root %q", root.Name(), directory.Root)
	}
	if selected, err := cfg.ValidateMusicPath(album); err != nil || selected != album {
		t.Fatalf("readable directory rejected: %q %v", selected, err)
	}
	for _, path := range []string{env["MELORA_DATA_DIR"], env["WEB_DIR"], env["TRIM_PKGETC"], filepath.Dir(a)} {
		if _, err := cfg.ValidateMusicPath(path); !errors.Is(err, storage.ErrDirectoryOutside) {
			t.Fatalf("%q outside authorization: %v", path, err)
		}
	}
}

func TestFNOSMusicAliasesAndRevocation(t *testing.T) {
	env, physical, outside := directoryEnv(t)
	grant := filepath.Join(filepath.Dir(physical), "应用授权")
	visible := filepath.Join(filepath.Dir(physical), "我的音乐")
	album := filepath.Join(physical, "专辑")
	mustAlias(t, physical, grant)
	mustAlias(t, physical, visible)
	mustDirectory(t, album)
	env["TRIM_DATA_ACCESSIBLE_PATHS"] = grant + ":" + physical
	env["MELORA_MUSIC_ROOT"] = filepath.Join(visible, "专辑")
	cfg := aliasConfig(t, env)
	if roots := cfg.AuthorizedMusicRoots(); !slices.Equal(roots, []string{grant}) {
		t.Fatal(roots)
	}
	if cfg.MusicRoot != album {
		t.Fatalf("legacy path did not migrate: %q", cfg.MusicRoot)
	}
	for _, prefix := range []string{grant, visible, physical} {
		root, directory, err := cfg.OpenMusicDirectory(filepath.Join(prefix, "专辑"))
		if err != nil {
			t.Fatal(prefix, err)
		}
		if filepath.Clean(root.Name()) != album || directory.Root != prefix {
			t.Errorf("opened %q, breadcrumbs root %q, want %q and %q", root.Name(), directory.Root, album, prefix)
		}
		root.Close()
	}
	for _, target := range []string{album, outside} {
		link := filepath.Join(physical, "跳转-"+filepath.Base(target))
		mustAlias(t, target, link)
		if _, err := cfg.ValidateMusicPath(link); !errors.Is(err, storage.ErrDirectoryLink) {
			t.Fatalf("accepted symlink under authorized root: %v", err)
		}
	}
	if err := os.Remove(grant); err != nil {
		t.Fatal(err)
	}
	mustAlias(t, outside, grant)
	if _, err := cfg.ValidateMusicPath(grant); !errors.Is(err, storage.ErrDirectoryChanged) {
		t.Fatalf("replaced alias accepted: %v", err)
	}
	env["TRIM_DATA_ACCESSIBLE_PATHS"] = ""
	cfg = aliasConfig(t, env)
	if cfg.MusicRoot != "" || len(cfg.AuthorizedMusicRoots()) != 0 {
		t.Fatal("revoked grant was restored")
	}
	if _, err := cfg.ValidateMusicPath(album); !errors.Is(err, storage.ErrDirectoryOutside) {
		t.Fatal(err)
	}
	if err := cfg.ValidateRuntimePaths(); err != nil {
		t.Fatalf("revocation prevented startup: %v", err)
	}
}

func TestStandaloneMusicUsesOnlyMountedRoot(t *testing.T) {
	env, a, b := directoryEnv(t)
	delete(env, "MELORA_GATEWAY_AUTH")
	delete(env, "MELORA_BASE_PATH")
	delete(env, "MELORA_SOCKET")
	env["MELORA_DEPLOY_MODE"] = "cloud"
	env["MELORA_ADMIN_PASSWORD"] = "fixture-password"
	env["TRIM_DATA_ACCESSIBLE_PATHS"] = b
	env["MELORA_DOWNLOAD_ROOT"] = b
	if roots := aliasConfig(t, env).AuthorizedMusicRoots(); len(roots) != 0 {
		t.Fatalf("inherited grant leaked to standalone: %v", roots)
	}

	env["MELORA_MUSIC_ROOT"] = a
	cfg := aliasConfig(t, env)
	album := filepath.Join(a, "专辑")
	mustDirectory(t, album)
	if roots := cfg.AuthorizedMusicRoots(); !slices.Equal(roots, []string{a}) {
		t.Fatal(roots)
	}
	if selected, err := cfg.ValidateMusicPath(album); err != nil || selected != album {
		t.Fatalf("mounted subdirectory: %q %v", selected, err)
	}
	if _, err := cfg.ValidateMusicPath(b); !errors.Is(err, storage.ErrDirectoryOutside) {
		t.Fatalf("accepted download-only directory: %v", err)
	}
}
