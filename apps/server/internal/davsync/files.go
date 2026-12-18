package davsync

import (
	"context"
	"encoding/json"
	"errors"
	"maps"
	"slices"
	"strings"
)

type seenRow struct {
	Stamp     string   `json:"stamp"`
	Members   []string `json:"members"`
	LocalBook string   `json:"localBook,omitempty"`
	Playlist  string   `json:"playlist,omitempty"`
	Conflict  bool     `json:"conflict,omitempty"`
}

type checkout struct {
	Version int                `json:"version"`
	Files   map[string]string  `json:"files"`
	Rows    map[string]seenRow `json:"rows"`
}

type directory struct {
	replicas    []replica
	names       map[string]string
	ownSequence int64
	legacy      Rows
	legacyClear int64
}

type candidateFile struct {
	name  string
	paths uint8
}

const (
	currentPath uint8 = 1 << iota
	legacyPath
)

func loadBaseline(data json.RawMessage) (checkout, error) {
	if len(data) == 0 {
		return checkout{}, nil
	}
	saved, _, err := parse[checkout](data, materializedTokens)
	if err != nil || saved.Version != 1 || len(saved.Files) > 128 {
		return checkout{}, errors.New("WebDAV 同步进度格式无效")
	}
	for device, name := range saved.Files {
		id, ok := fileIdentity(name)
		if !ok || id.device != device {
			return checkout{}, errors.New("WebDAV 同步进度格式无效")
		}
	}
	for key, row := range saved.Rows {
		// 旧版 JSON.stringify 不会转义名称里的 & 或尖括号。读取后统一键的编码。
		var pair []string
		if err := json.Unmarshal([]byte(key), &pair); err != nil || len(pair) != 2 || !isField(pair[0]) || pair[1] == "" {
			return checkout{}, errors.New("WebDAV 同步进度格式无效")
		}
		if canonical := (rowID{pair[0], pair[1]}).baselineKey(); canonical != key {
			if _, exists := saved.Rows[canonical]; exists {
				return checkout{}, errors.New("WebDAV 同步进度格式无效")
			}
			delete(saved.Rows, key)
			saved.Rows[canonical] = row
		}
	}
	return saved, nil
}

func readHeads(ctx context.Context, files, legacy Files, device string, prior map[string]string) (directory, error) {
	var result directory
	listed, err := files.List(ctx)
	if err != nil {
		return result, err
	}
	var old []string
	if legacy != nil {
		old, err = legacy.List(ctx)
		if err != nil {
			return result, err
		}
	}
	paths := make(map[string]uint8, len(listed)+len(old))
	for _, name := range listed {
		paths[name] |= currentPath
	}
	for _, name := range old {
		paths[name] |= legacyPath
	}
	for _, name := range prior {
		if paths[name] == 0 {
			paths[name] = currentPath
		}
	}
	byDevice := make(map[string]map[int64]candidateFile)
	for name, scope := range paths {
		id, ok := fileIdentity(name)
		if !ok {
			if recordName.MatchString(name) {
				return result, errors.New("设备记录序号超出支持范围")
			}
			continue
		}
		versions := byDevice[id.device]
		if versions == nil {
			versions = make(map[int64]candidateFile)
			byDevice[id.device] = versions
		}
		if peer := versions[id.sequence]; peer.name != "" && peer.name != name {
			return result, errors.New("同一设备存在互斥的同步版本，请检查目录")
		}
		versions[id.sequence] = candidateFile{name, scope}
	}
	if len(byDevice) > 128 {
		return result, errors.New("WebDAV 同步目录中的设备过多")
	}
	result.names = make(map[string]string, len(byDevice))
	hasMigratedLegacy := false
	// 逐设备取最新完整版本。总量限制涵盖所有设备和失败回退，避免同时持有过多解码记录。
	remainingBytes := 96 << 20
	remainingTokens := 4_000_000
	for _, peer := range slices.Sorted(maps.Keys(byDevice)) {
		versions := byDevice[peer]
		seqs := slices.Sorted(maps.Keys(versions))
		if peer == device {
			result.ownSequence = seqs[len(seqs)-1]
		}
		for i := len(seqs) - 1; i >= 0 && result.names[peer] == ""; i-- {
			entry := versions[seqs[i]]
			for _, path := range []uint8{currentPath, legacyPath} {
				if entry.paths&path == 0 {
					continue
				}
				if err := ctx.Err(); err != nil {
					return result, err
				}
				source := files
				if path == legacyPath {
					source = legacy
				}
				data, err := source.Read(ctx, entry.name)
				if err != nil {
					return result, err
				}
				if data == nil {
					continue
				}
				remainingBytes -= len(data)
				if remainingBytes < 0 {
					return result, sizeLimit
				}
				record, used, err := decodeReplica(entry.name, data)
				if errors.Is(err, incompleteReplica) {
					continue
				}
				if err != nil {
					return result, err
				}
				remainingTokens -= used
				if remainingTokens < 0 {
					return result, sizeLimit
				}
				result.replicas = append(result.replicas, record)
				result.names[peer] = entry.name
				hasMigratedLegacy = hasMigratedLegacy || strings.HasPrefix(peer, legacyPrefix)
				break
			}
		}
		if name := prior[peer]; name != "" {
			observed, _ := fileIdentity(name)
			current, ok := fileIdentity(result.names[peer])
			if !ok || current.sequence < observed.sequence {
				return result, errors.New("无法读回先前的设备记录，请检查同步目录后重试")
			}
		}
	}
	if err := ctx.Err(); err != nil {
		return result, err
	}
	if !hasMigratedLegacy {
		source := files
		switch paths[LegacyFilename] {
		case legacyPath:
			source = legacy
		case 0:
			return result, nil
		}
		data, err := source.Read(ctx, LegacyFilename)
		if err != nil {
			return result, err
		}
		if data != nil {
			result.legacy, result.legacyClear, err = decodeLegacy(data)
			if err != nil {
				return result, err
			}
		}
	}
	return result, nil
}
