package main

import (
	"context"
	"path/filepath"
	"strings"
	"testing"
	"time"

	kb "dev.xduo.enote/kb"
)

func TestKBCaptureTextCompilesAndReadsBack(t *testing.T) {
	svc, err := kb.Init(context.Background(), t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	defer svc.Close()
	first, err := svc.CaptureText(context.Background(), "# 项目例会\n\n项目例会时间调整为每周三下午三点，地点在 B2-206，负责人林舟。", "enote")
	if err != nil {
		t.Fatal(err)
	}
	if _, err := svc.Compile(context.Background(), kb.CompileOptions{Tier: 1}); err != nil {
		t.Fatal(err)
	}
	hits, err := svc.Search(context.Background(), "项目例会", 5)
	if err != nil || len(hits) == 0 {
		t.Fatalf("first search: hits=%d err=%v", len(hits), err)
	}
	text, err := svc.ReadSource(first)
	if err != nil || !strings.Contains(text, "项目例会") {
		t.Fatalf("read source: %v %q", err, text)
	}
	second, err := svc.CaptureText(context.Background(), "# 合成资料\n\n星云编码只出现在这份合成资料里，用于验证中文 BM25 检索。", "enote")
	if err != nil {
		t.Fatal(err)
	}
	if second == first {
		t.Fatalf("new capture should have a new doc id")
	}
	if _, err := svc.Compile(context.Background(), kb.CompileOptions{Tier: 1}); err != nil {
		t.Fatal(err)
	}
	hits, err = svc.Search(context.Background(), "星云编码", 5)
	if err != nil || len(hits) == 0 {
		t.Fatalf("second search: hits=%d err=%v", len(hits), err)
	}
}

func TestKBJobPersistsIndexedNoteAndSkipsUnchanged(t *testing.T) {
	svc, err := kb.Init(context.Background(), t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	oldSvc, oldState, oldData, oldStore := kbSvc, kbStatePath, kbData, store
	defer func() {
		svc.Close()
		kbSvc, kbStatePath, kbData, store = oldSvc, oldState, oldData, oldStore
		kbJobBusy = false
	}()
	kbSvc = svc
	kbStatePath = filepath.Join(t.TempDir(), "kb-state.json")
	kbData = kbState{Sources: map[string]kbSource{}}
	store = &Store{Notes: []*Note{{
		ID: "n1", Title: "星云会议", Content: "项目例会讨论星云编码",
		RawText: "OCR 原文：星云编码", OCRText: "星云编码 OCR",
		UpdatedAt: time.Now(),
	}}}

	key := kbSourceKeyNote("n1")
	started := kbJobStart([]string{key, key}, false)
	if ok, _ := started["ok"].(bool); !ok {
		t.Fatalf("job did not start: %v", started["error"])
	}
	waitKBJob(t)
	if _, ok := kbData.Sources[key]; !ok {
		t.Fatalf("source key not persisted: %+v", kbData.Sources)
	}
	if kbData.Sources[key].Status != kbStatusIndexed {
		t.Fatalf("source status = %q", kbData.Sources[key].Status)
	}
	hits, err := kbSearch("项目例会", 5)
	if err != nil || len(hits) == 0 {
		t.Fatalf("search after job: hits=%d err=%v", len(hits), err)
	}
	doc, err := kbDoc(key)
	if err != nil || !strings.Contains(doc["text"].(string), "OCR 原文") {
		t.Fatalf("detail should include OCR text: %v", err)
	}

	started = kbJobStart([]string{key}, false)
	if ok, _ := started["ok"].(bool); !ok {
		t.Fatalf("second job did not start: %v", started["error"])
	}
	waitKBJob(t)
	if kbData.Job.Saved != 0 || kbData.Job.Skipped != 1 || kbData.Job.State != kbJobDone {
		t.Fatalf("unchanged source should be skipped: %+v", kbData.Job)
	}
}

func waitKBJob(t *testing.T) {
	t.Helper()
	deadline := time.Now().Add(30 * time.Second)
	for time.Now().Before(deadline) {
		kbMu.Lock()
		running := kbJobBusy
		job := kbData.Job
		kbMu.Unlock()
		if !running && job.State != kbJobRunning {
			return
		}
		time.Sleep(20 * time.Millisecond)
	}
	t.Fatal("kb job did not finish in 30s")
}
