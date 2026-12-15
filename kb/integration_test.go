package kb_test

import (
	"context"
	"encoding/json"
	"runtime"
	"strings"
	"testing"
	"time"

	"dev.xduo.enote/kb"
)

const (
	docMeeting = "# 项目例会\n\n项目例会时间调整为每周三下午三点，地点在 B2-206，负责人林舟。"
	docNebula  = "# 合成资料\n\n星云编码只出现在这份合成资料里，用于验证中文 BM25 检索。"
)

func TestPhase1BM25ChineseCompileIncrementalAndReopen(t *testing.T) {
	ctx := context.Background()
	dir := t.TempDir()

	start := time.Now()
	svc, err := kb.Init(ctx, dir)
	if err != nil {
		t.Fatalf("init: %v", err)
	}
	initMS := time.Since(start).Milliseconds()

	start = time.Now()
	id1, err := svc.CaptureText(ctx, docMeeting, "enote:test")
	if err != nil {
		t.Fatalf("capture first: %v", err)
	}
	captureMS := time.Since(start).Milliseconds()
	if !strings.HasPrefix(id1, "raw/captures/") {
		t.Fatalf("first doc id = %q, want raw/captures/...", id1)
	}

	start = time.Now()
	first, err := svc.Compile(ctx, kb.CompileOptions{Tier: 1})
	if err != nil {
		t.Fatalf("first compile: %v", err)
	}
	firstMS := time.Since(start).Milliseconds()
	if first.Added != 1 || first.TierIndexed < 1 {
		t.Fatalf("first compile = %+v, want Added 1 and TierIndexed >= 1", first)
	}

	firstHits := searchOrFail(t, ctx, svc, "项目例会", 5)
	if !hitContains(firstHits, "项目例会") {
		t.Fatalf("BM25 Chinese query did not hit first doc: %+v", firstHits)
	}
	assertSource(t, firstHits, id1)
	if firstHits[0].SourcePath == "" {
		t.Fatalf("first hit has no source path: %+v", firstHits[0])
	}

	start = time.Now()
	id2, err := svc.CaptureText(ctx, docNebula, "enote:test")
	if err != nil {
		t.Fatalf("capture second: %v", err)
	}
	second, err := svc.Compile(ctx, kb.CompileOptions{Tier: 1})
	if err != nil {
		t.Fatalf("incremental compile: %v", err)
	}
	incrementalMS := time.Since(start).Milliseconds()
	if second.Added != 1 || second.TierIndexed < 1 {
		t.Fatalf("incremental compile = %+v, want only the second doc added/indexed", second)
	}
	if second.Skipped < 1 {
		t.Fatalf("incremental compile skipped %d docs, want the unchanged first doc skipped", second.Skipped)
	}

	nebulaHits := searchOrFail(t, ctx, svc, "星云编码", 5)
	if !hitContains(nebulaHits, "星云编码") {
		t.Fatalf("BM25 Chinese query did not hit second doc: %+v", nebulaHits)
	}
	assertSource(t, nebulaHits, id2)
	for _, hit := range nebulaHits {
		if hit.SourcePath == id1 {
			t.Fatalf("query only in the second doc also hit the first: %+v", hit)
		}
	}

	statsBefore, err := svc.Stats(ctx)
	if err != nil {
		t.Fatalf("stats before close: %v", err)
	}
	if statsBefore.EntryCount < 2 {
		t.Fatalf("stats before close = %+v, want >= 2 indexed entries", statsBefore)
	}
	if err := svc.Close(); err != nil {
		t.Fatalf("close: %v", err)
	}

	start = time.Now()
	reopened, err := kb.Open(ctx, dir)
	if err != nil {
		t.Fatalf("reopen: %v", err)
	}
	reopenMS := time.Since(start).Milliseconds()
	defer reopened.Close()
	reopenHits := searchOrFail(t, ctx, reopened, "项目例会", 5)
	if !hitContains(reopenHits, "项目例会") {
		t.Fatalf("search after reopen did not hit persisted index: %+v", reopenHits)
	}
	statsAfter, err := reopened.Stats(ctx)
	if err != nil {
		t.Fatalf("stats after reopen: %v", err)
	}
	if statsAfter.EntryCount != statsBefore.EntryCount {
		t.Fatalf("entry count changed across reopen: before=%d after=%d", statsBefore.EntryCount, statsAfter.EntryCount)
	}

	dirBytes, dirFiles, err := kb.DirSize(dir)
	if err != nil {
		t.Fatalf("dir size: %v", err)
	}
	var mem runtime.MemStats
	runtime.ReadMemStats(&mem)
	report, err := json.Marshal(map[string]any{
		"init_ms":           initMS,
		"capture_ms":        captureMS,
		"first_compile_ms":  firstMS,
		"incremental_ms":    incrementalMS,
		"reopen_ms":         reopenMS,
		"first_compile":     first,
		"incremental":       second,
		"first_hits":        hitReport(firstHits),
		"second_hits":       hitReport(nebulaHits),
		"stats_before":      statsBefore,
		"stats_after":       statsAfter,
		"workspace_bytes":   dirBytes,
		"workspace_files":   dirFiles,
		"heap_alloc_bytes":  mem.HeapAlloc,
		"heap_sys_bytes":    mem.HeapSys,
		"rss_peak_bytes":    kb.RSSBytes(),
		"source_first":      id1,
		"source_second":     id2,
		"reopen_equal_hits": true,
	})
	if err != nil {
		t.Fatalf("marshal metrics: %v", err)
	}
	t.Logf("PHASE1_METRICS %s", report)
}

func searchOrFail(t *testing.T, ctx context.Context, svc *kb.Service, query string, limit int) []kb.Hit {
	t.Helper()
	hits, err := svc.Search(ctx, query, limit)
	if err != nil {
		t.Fatalf("search %q: %v", query, err)
	}
	if len(hits) == 0 {
		t.Fatalf("search %q returned no hits", query)
	}
	return hits
}

func hitContains(hits []kb.Hit, needle string) bool {
	for _, hit := range hits {
		if strings.Contains(hit.Text, needle) {
			return true
		}
	}
	return false
}

func assertSource(t *testing.T, hits []kb.Hit, want string) {
	t.Helper()
	for _, hit := range hits {
		if hit.SourcePath == want || hit.ArticlePath == want {
			return
		}
	}
	t.Fatalf("no hit points at source %q: %+v", want, hits)
}

func hitReport(hits []kb.Hit) []map[string]any {
	out := make([]map[string]any, 0, len(hits))
	for _, hit := range hits {
		out = append(out, map[string]any{
			"doc_id":       hit.DocID,
			"source_path":  hit.SourcePath,
			"article_path": hit.ArticlePath,
			"score":        hit.Score,
			"bm25_rank":    hit.BM25Rank,
			"text":         hit.Text,
		})
	}
	return out
}
