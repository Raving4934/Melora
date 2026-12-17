package provider

import (
	"context"
	"slices"
	"sync"

	"melora/internal/model"
)

// 母带需脚本在当前平台明确支持。首选母带已经尝试过时，不把同一参数再当作 Hi-Res 调用。
func (opts ResolveOptions) candidateQuality(available []string, requested string) (string, bool) {
	if opts.ProbeAudio != nil && requested == "master" {
		return requested, slices.Contains(available, requested)
	}
	if opts.AfterMaster && requested == "flac24bit" {
		for _, q := range []string{"flac24bit", "hires", "flac32bit"} {
			if slices.Contains(available, q) {
				return q, true
			}
		}
		return "", false
	}
	return selectSourceQuality(available, requested)
}

// 只在本档合并指向同一最终地址的短探测，令牌与 URL 不跨请求保存。
func sharedAudioProbe(ctx context.Context, probe func(context.Context, string) *model.AudioSpec) func(string) *model.AudioSpec {
	var probes sync.Map
	return func(raw string) *model.AudioSpec {
		run, _ := probes.LoadOrStore(raw, sync.OnceValue(func() *model.AudioSpec { return probe(ctx, raw) }))
		return run.(func() *model.AudioSpec)()
	}
}

func tierRank(tier string) int {
	switch tier {
	case "master":
		return 5
	case "flac24bit", "hires", "flac32bit":
		return 4
	case "flac", "wav", "ape":
		return 3
	case "320k":
		return 2
	case "lossy", "128k":
		return 1
	}
	return 0
}

// verifiedTier 只用于候选比较。文件头只能证实规格，母带身份还必须来自本次脚本所选的母带档。
func verifiedTier(requested string, result sourceMediaResult, spec *model.AudioSpec) string {
	if spec == nil {
		return ""
	}
	switch spec.Codec {
	case "flac", "wav", "ape", "alac", "pcm":
		if spec.BitDepth == 0 {
			return ""
		}
		if spec.BitDepth < 24 {
			return "flac"
		}
		if requested == "master" && result.Quality == "master" {
			return "master"
		}
		return "flac24bit"
	case "mp3", "vorbis", "aac", "opus":
		if spec.BitrateKbps >= 300 {
			return "320k"
		}
		if spec.BitrateKbps > 0 {
			return "128k"
		}
		if requested != "320k" {
			return "lossy"
		}
	}
	return ""
}
