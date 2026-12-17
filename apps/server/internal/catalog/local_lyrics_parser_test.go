package catalog

import (
	"reflect"
	"strings"
	"testing"
)

func TestLocalLyricsKeepsOrdinaryLRC(t *testing.T) {
	raw := "\ufeff[offset:100]\r\n[00:02.002]A &amp; B\r\n[00:01.01][00:03]普通歌词"
	if got, want := ParseLocalLyrics(raw), ParseLRC(raw); !reflect.DeepEqual(got, want) {
		t.Fatalf("ordinary lyrics changed: got %+v want %+v", got, want)
	}
}

func TestLocalLyricsEnhancedLRC(t *testing.T) {
	raw := "[offset:+100]\n[00:03.000]Next\n[00:01.000]<00:01.200>  Hello <00:01:75>world!  \n"
	got := ParseLocalLyrics(raw)
	want := []LyricLine{
		{Time: .9, Text: "Hello world!", Words: []LyricWord{
			{Time: 1.1, End: 1.65, Text: "Hello "}, {Time: 1.65, End: 2.9, Text: "world!"},
		}},
		{Time: 2.9, Text: "Next"},
	}
	if !reflect.DeepEqual(got, want) {
		t.Fatalf("got %+v want %+v", got, want)
	}

	last := ParseLocalLyrics("[00:10]<00:10.0>清<00:10.5>晨<00:11>")
	if len(last) != 1 || !reflect.DeepEqual(last[0].Words, []LyricWord{
		{Time: 10, End: 10.5, Text: "清"}, {Time: 10.5, End: 11, Text: "晨"},
	}) {
		t.Fatalf("explicit end marker lost: %+v", last)
	}
}

func TestLocalLyricsLXWithOffsetsAndRepeatedLines(t *testing.T) {
	got := ParseLocalLyrics("[offset:100]\n[00:01][00:05]<200,500>你 <1000,400>好<1450,0>。")
	want := []LyricLine{
		{Time: .9, Text: "你 好。", Words: []LyricWord{
			{1.1, 1.6, "你 "}, {1.9, 2.3, "好"}, {2.35, 2.35, "。"},
		}},
		{Time: 4.9, Text: "你 好。", Words: []LyricWord{
			{5.1, 5.6, "你 "}, {5.9, 6.3, "好"}, {6.35, 6.35, "。"},
		}},
	}
	if !reflect.DeepEqual(got, want) {
		t.Fatalf("got %+v want %+v", got, want)
	}
	got = ParseLocalLyrics("[offset:1500]\n[00:01]<0,800>你<800,400>好")
	want = []LyricLine{{Time: 0, Text: "你好", Words: []LyricWord{{0, .3, "你"}, {.3, .7, "好"}}}}
	if !reflect.DeepEqual(got, want) {
		t.Fatalf("clipped got %+v want %+v", got, want)
	}
}

func TestLocalLyricsInvalidTimingsKeepWordsReadable(t *testing.T) {
	for _, tc := range []struct{ raw, text string }{
		{"[00:01]<00:01.1>清<00:01.8>晨", "清晨"},
		{"[00:01]前缀<00:01.1>清<00:01.8>晨\n[00:02]后句", "前缀清晨"},
		{"[00:01]<200,200>清<50,200>晨", "清晨"},
		{"[00:01]<0,-1>清<50,200>晨", "清晨"},
		{"[00:01]<0,10000000000000000000000000000>清<50,200>晨", "清晨"},
		{"[1439:59]<0,1001>清<50,200>晨", "清晨"},
		{"[00:01]" + strings.Repeat("<0,0>字", maxLocalWordsPerLine+1), strings.Repeat("字", maxLocalWordsPerLine+1)},
	} {
		lines := ParseLocalLyrics(tc.raw)
		if len(lines) == 0 || lines[0].Text != tc.text || len(lines[0].Words) != 0 {
			t.Fatalf("invalid timings affected text: %+v", lines)
		}
	}
	if len(ParseLocalLyrics(strings.Repeat("a", maxLyricBytes+1))) > 0 {
		t.Fatal("accepted an oversize lyric")
	}
}

func TestLocalLyricsTextualYRCAndKRC(t *testing.T) {
	const yrc = "[1000,1000](1000,400,0)清(1500,500,0)晨"
	const krc = "[1000,1000]<0,400,0>清<500,500,0>晨"
	want := []LyricLine{{Time: 1, Text: "清晨", Words: []LyricWord{
		{Time: 1, End: 1.4, Text: "清"}, {Time: 1.5, End: 2, Text: "晨"},
	}}}
	for _, raw := range []string{yrc, krc} {
		if got := ParseLocalLyrics(raw); !reflect.DeepEqual(got, want) {
			t.Fatalf("%q: got %+v want %+v", raw, got, want)
		}
	}
}

func TestLocalLyricsParsesAndroidEmbeddedTTML(t *testing.T) {
	raw := "\ufeff " + "<tt xmlns=\"http://www.w3.org/ns/ttml\" xmlns:ttm=\"http://www.w3.org/ns/ttml#metadata\">" +
		"<body><div><p begin=\"2700ms\">第二句</p>" +
		"<p begin=\"1000ms\" end=\"2600ms\"><span begin=\"1050ms\" end=\"1500ms\">A&amp;</span>" +
		"<span begin=\"1600ms\" end=\"2480ms\">B &lt; C</span><span ttm:role=\"x-translation\">译文</span>" +
		"<span ttm:role=\"x-roman\">Romanization</span></p></div></body></tt>"
	want := []LyricLine{
		{Time: 1, Text: "A&B < C", Words: []LyricWord{
			{1.05, 1.5, "A&"}, {1.6, 2.48, "B < C"},
		}},
		{Time: 2.7, Text: "第二句"},
	}
	if got := ParseLocalLyrics(raw); !reflect.DeepEqual(got, want) {
		t.Fatalf("got %+v want %+v", got, want)
	}
}

func TestLocalLyricsTTMLInvalidOrUnmatchedTimingFallback(t *testing.T) {
	for _, raw := range []string{
		"<tt><body><p begin=\"1s\">未闭合",
		"<!DOCTYPE tt SYSTEM \"local.dtd\"><tt><body><p begin=\"1s\">不要解析</p></body></tt>",
		"<html><body><p begin=\"1s\">非 TTML</p></body></html>",
		"<tt><body><p begin=\"25h\">越界</p></body></tt>",
	} {
		if got := ParseLocalLyrics(raw); len(got) != 0 {
			t.Fatalf("invalid TTML parsed: %+v", got)
		}
	}
	raw := "<tt><body><p begin=\"00:00:01.500\"><span begin=\"1.5s\" end=\"1.2s\">甲</span>乙</p></body></tt>"
	if got := ParseLocalLyrics(raw); !reflect.DeepEqual(got, []LyricLine{{Time: 1.5, Text: "甲乙"}}) {
		t.Fatalf("bad word timing lost text: %+v", got)
	}
}
