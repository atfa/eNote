package kb_test

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
	"testing"
	"time"

	"dev.xduo.enote/kb"
	"github.com/xoai/sage-wiki/pkg/engine"
	"github.com/xoai/sage-wiki/pkg/provider"
)

// localMNNCall runs the eNote local MNN engine through the same headless
// runner used by localllm/bench.sh. The runner is a real model invocation,
// not a stub; the test only runs when the caller supplies its path and a
// prepared model directory.
type localMNNCall struct {
	run     string
	model   string
	threads int
	maxTok  int
}

func (l localMNNCall) Complete(ctx context.Context, system, user string) (string, error) {
	dir, err := os.MkdirTemp("", "enote-kb-mnn-*")
	if err != nil {
		return "", err
	}
	defer os.RemoveAll(dir)
	sysPath := filepath.Join(dir, "system.txt")
	userPath := filepath.Join(dir, "user.txt")
	if err := os.WriteFile(sysPath, []byte(system), 0o600); err != nil {
		return "", err
	}
	if err := os.WriteFile(userPath, []byte(user), 0o600); err != nil {
		return "", err
	}
	cmd := exec.CommandContext(ctx, l.run, l.model, sysPath, userPath,
		strconv.Itoa(l.maxTok), strconv.Itoa(l.threads))
	var stdout, stderr bytes.Buffer
	cmd.Stdout = &stdout
	cmd.Stderr = &stderr
	err = cmd.Run()
	if err != nil {
		return "", fmt.Errorf("local MNN %s: %w: %s", l.run, err, strings.TrimSpace(stderr.String()))
	}
	lines := strings.SplitN(stdout.String(), "\n", 2)
	if len(lines) != 2 {
		return "", fmt.Errorf("local MNN output missing header/content: %q", stdout.String())
	}
	var stats map[string]any
	if err := json.Unmarshal([]byte(lines[0]), &stats); err != nil {
		return "", fmt.Errorf("local MNN header: %w", err)
	}
	return strings.TrimSpace(lines[1]), nil
}

func TestEnoteProviderLocalMNNCompletion(t *testing.T) {
	run := os.Getenv("ENOTE_KB_LLM_RUN")
	model := os.Getenv("ENOTE_KB_MODEL")
	if run == "" || model == "" {
		t.Skip("set ENOTE_KB_LLM_RUN and ENOTE_KB_MODEL to run the real local model")
	}
	call := localMNNCall{run: run, model: model, threads: 4, maxTok: 48}
	p := kb.NewEnoteProvider("local-mnn", call.Complete)
	start := time.Now()
	resp, err := p.Complete(context.Background(), provider.CompleteRequest{
		Messages: []provider.Message{
			{Role: "system", Content: "你是一个只回答短语的助手。"},
			{Role: "user", Content: "只回复：知识库连通"},
		},
		Model:     "local-mnn",
		MaxTokens: 32,
		Tier:      3,
	})
	if err != nil {
		t.Fatalf("real local model completion: %v", err)
	}
	if !strings.Contains(resp.Content, "知识库连通") {
		t.Fatalf("real local model reply = %q, want it to contain 知识库连通", resp.Content)
	}
	if _, err := p.Embed(context.Background(), []string{"合成文本"}); !errors.Is(err, kb.ErrEmbeddingUnavailable) {
		t.Fatalf("embedding error = %v, want ErrEmbeddingUnavailable", err)
	}
	models, err := p.Models(context.Background())
	if err != nil || len(models) != 1 || models[0].ID != "local-mnn" {
		t.Fatalf("models = %+v, err=%v", models, err)
	}
	t.Logf("ENOTE_PROVIDER_OK model=%s ms=%d reply=%q", resp.Model, time.Since(start).Milliseconds(), resp.Content)
}

func TestEnoteProviderLocalMNNCompileTier3(t *testing.T) {
	if os.Getenv("ENOTE_KB_TRY_TIER3") != "1" {
		t.Skip("set ENOTE_KB_TRY_TIER3=1 to run a real tier-3 compile with the local model")
	}
	run := os.Getenv("ENOTE_KB_LLM_RUN")
	modelDir := os.Getenv("ENOTE_KB_MODEL")
	if run == "" || modelDir == "" {
		t.Skip("set ENOTE_KB_LLM_RUN and ENOTE_KB_MODEL to run the real local model")
	}
	ctx := context.Background()
	dir := t.TempDir()
	call := localMNNCall{run: run, model: modelDir, threads: 4, maxTok: 640}
	p := kb.NewEnoteProvider("local-mnn", call.Complete)
	svc, err := kb.Init(ctx, dir, engine.WithCompileProvider(p))
	if err != nil {
		t.Fatalf("init: %v", err)
	}
	defer svc.Close()
	if _, err := svc.CaptureText(ctx, docMeeting, "enote:test"); err != nil {
		t.Fatalf("capture: %v", err)
	}
	start := time.Now()
	res, err := svc.Compile(ctx, kb.CompileOptions{Tier: 3})
	if err != nil {
		t.Fatalf("real tier-3 compile with local model: %v", err)
	}
	if res.TierCompiled < 1 || res.Summarized < 1 {
		t.Fatalf("tier-3 compile = %+v, want compiled/summarized source", res)
	}
	hits, err := svc.Search(ctx, "项目例会", 5)
	if err != nil || len(hits) == 0 {
		t.Fatalf("search after tier-3 compile: hits=%v err=%v", hits, err)
	}
	stats, err := svc.Stats(ctx)
	if err != nil {
		t.Fatalf("stats after tier-3 compile: %v", err)
	}
	dirBytes, dirFiles, err := kb.DirSize(dir)
	if err != nil {
		t.Fatalf("dir size after tier-3 compile: %v", err)
	}
	t.Logf("TIER3_COMPILE_OK ms=%d result=%+v hits=%+v stats=%+v workspace_bytes=%d files=%d rss_peak_bytes=%d",
		time.Since(start).Milliseconds(), res, hits, stats, dirBytes, dirFiles, kb.RSSBytes())
}
