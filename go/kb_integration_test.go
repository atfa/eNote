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
	started := kbJobStart([]string{key, key}, false, "", false)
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

	started = kbJobStart([]string{key}, false, "", false)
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

func TestKBSearchChineseSubstringTitleFirstAndDedupes(t *testing.T) {
	svc, err := kb.Init(context.Background(), t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	oldSvc, oldData := kbSvc, kbData
	defer func() {
		svc.Close()
		kbSvc, kbData = oldSvc, oldData
	}()
	kbSvc = svc
	kbData = kbState{Sources: map[string]kbSource{}}
	titleDoc, err := svc.CaptureText(context.Background(),
		"# 科研管理部关于规范结题材料风险提示\n\n成都东软学院科研管理部要求各项目负责人核对结题材料。", "enote")
	if err != nil {
		t.Fatal(err)
	}
	bodyDoc, err := svc.CaptureText(context.Background(),
		"# 项目例会记录\n\n会上只提了一次风险，其余是排期。", "enote")
	if err != nil {
		t.Fatal(err)
	}
	if _, err := svc.Compile(context.Background(), kb.CompileOptions{Tier: 1}); err != nil {
		t.Fatal(err)
	}
	kbData.Sources["note:title"] = kbSource{Key: "note:title", Kind: "note", Ref: "title",
		Title: "科研管理部关于规范结题材料风险提示", DocID: titleDoc, Status: kbStatusIndexed}
	kbData.Sources["note:body"] = kbSource{Key: "note:body", Kind: "note", Ref: "body",
		Title: "项目例会记录", DocID: bodyDoc, Status: kbStatusIndexed}

	hits, err := kbSearch("风险", 10)
	if err != nil {
		t.Fatal(err)
	}
	if len(hits) != 2 {
		t.Fatalf("风险 hits = %d, want 2 (title and body once each): %+v", len(hits), hits)
	}
	if hits[0]["key"] != "note:title" {
		t.Fatalf("title substring should rank first, got %v", hits[0])
	}
	if hits[1]["key"] != "note:body" {
		t.Fatalf("body substring should follow the title, got %v", hits[1])
	}
	if !strings.Contains(hits[0]["snippet"].(string), "风险") {
		t.Fatalf("snippet should center on the query: %q", hits[0]["snippet"])
	}
	for _, q := range []string{"风险提示", "材料", "结题材料"} {
		hits, err = kbSearch(q, 10)
		if err != nil || len(hits) == 0 || hits[0]["key"] != "note:title" {
			t.Fatalf("%s: hits=%v err=%v", q, hits, err)
		}
	}
	hits, err = kbSearch("完全不存在", 10)
	if err != nil || len(hits) != 0 {
		t.Fatalf("unknown query should be empty: %v %v", hits, err)
	}
}

func TestKBAskHitsChineseQuestionBigrams(t *testing.T) {
	svc, err := kb.Init(context.Background(), t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	oldSvc, oldData := kbSvc, kbData
	defer func() {
		svc.Close()
		kbSvc, kbData = oldSvc, oldData
	}()
	kbSvc = svc
	kbData = kbState{Sources: map[string]kbSource{}}
	doc, err := svc.CaptureText(context.Background(),
		"# 科研管理部关于规范结题材料风险提示\n\n科研管理部要求各项目负责人核对结题材料，提示知识产权与出版物风险。", "enote")
	if err != nil {
		t.Fatal(err)
	}
	if _, err := svc.Compile(context.Background(), kb.CompileOptions{Tier: 1}); err != nil {
		t.Fatal(err)
	}
	kbData.Sources["note:risk"] = kbSource{Key: "note:risk", Kind: "note", Ref: "risk",
		Title: "科研管理部关于规范结题材料风险提示", DocID: doc, Status: kbStatusIndexed}

	hits := kbAskHits("科研管理部对结题材料提出了哪些风险提示？", 5)
	if len(hits) == 0 || hits[0].key != "note:risk" {
		t.Fatalf("natural question should retrieve the note: %+v", hits)
	}
	if len(kbQuestionTerms("哪些风险提示")) == 0 {
		t.Fatalf("question terms should not be empty")
	}
}
