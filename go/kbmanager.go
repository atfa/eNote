package main

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"

	kb "dev.xduo.enote/kb"
	"github.com/xoai/sage-wiki/pkg/engine"
)

const (
	kbStatusIndexed = "indexed"
	kbStatusPending = "pending"
	kbStatusError   = "error"
	kbJobIdle       = "idle"
	kbJobRunning    = "running"
	kbJobDone       = "done"
	kbJobError      = "error"
)

type kbSource struct {
	Key       string `json:"key"`
	Kind      string `json:"kind"`
	Ref       string `json:"ref"`
	Acct      string `json:"acct,omitempty"`
	UID       uint32 `json:"uid,omitempty"`
	Title     string `json:"title"`
	Subtitle  string `json:"subtitle,omitempty"`
	Hash      string `json:"hash"`
	DocID     string `json:"docId"`
	Chars     int    `json:"chars"`
	Status    string `json:"status"`
	Error     string `json:"error,omitempty"`
	UpdatedAt string `json:"updatedAt"`
	IndexedAt string `json:"indexedAt,omitempty"`
}

type kbJob struct {
	ID         string `json:"id"`
	State      string `json:"state"`
	Phase      string `json:"phase"`
	Total      int    `json:"total"`
	Done       int    `json:"done"`
	Saved      int    `json:"saved"`
	Skipped    int    `json:"skipped"`
	Failed     int    `json:"failed"`
	Message    string `json:"message,omitempty"`
	Error      string `json:"error,omitempty"`
	Deep       bool   `json:"deep"`
	StartedAt  string `json:"startedAt,omitempty"`
	FinishedAt string `json:"finishedAt,omitempty"`
}

type kbCompile struct {
	Added       int    `json:"added"`
	Modified    int    `json:"modified"`
	Skipped     int    `json:"skipped"`
	Errors      int    `json:"errors"`
	TierIndexed int    `json:"tierIndexed"`
	FinishedAt  string `json:"finishedAt,omitempty"`
}

type kbState struct {
	Sources   map[string]kbSource `json:"sources"`
	Job       kbJob               `json:"job"`
	LastBuild kbCompile           `json:"lastBuild"`
	OpenError string              `json:"-"`
}

var (
	kbMu        sync.Mutex
	kbSvc       *kb.Service
	kbData      = kbState{Sources: map[string]kbSource{}}
	kbStatePath string
	kbJobBusy   bool
)

func kbWorkspaceDir() string { return filepath.Join(filepath.Dir(inboxDir), "kbws") }

func kbStart() {
	kbStatePath = filepath.Join(filepath.Dir(inboxDir), "kb-state.json")
	kbTempDir := filepath.Join(filepath.Dir(inboxDir), "kbtmp")
	if err := os.MkdirAll(kbTempDir, 0o700); err == nil {
		os.Setenv("TMPDIR", kbTempDir)
		os.Setenv("SQLITE_TMPDIR", kbTempDir)
	}
	kbLoadState()
	svc, err := kbOpenWorkspace()
	if err != nil && len(kbData.Sources) == 0 {
		// A previous init can leave config.yaml without a usable database (the
		// first packaged build hit this). Nothing is indexed yet, so rebuild.
		os.RemoveAll(kbWorkspaceDir())
		svc, err = kbOpenWorkspace()
	}
	if err != nil {
		kbData.OpenError = "打开知识库失败：" + err.Error()
		logf("kb: open workspace: %v", err)
		return
	}
	kbSvc = svc
	kbData.OpenError = ""
	recovered := false
	if kbData.Job.State == kbJobRunning {
		kbData.Job.State = kbJobError
		kbData.Job.Error = "上次整理被应用重启中断，可以重新选择资料"
		kbData.Job.FinishedAt = kbStamp()
		recovered = true
	}
	for key, src := range kbData.Sources {
		if src.Status == kbStatusPending {
			src.Status = kbStatusError
			src.Error = "上次整理未完成，请重新整理"
			src.UpdatedAt = kbStamp()
			kbData.Sources[key] = src
			recovered = true
		}
	}
	if recovered {
		kbSaveState()
	}
	logf("kb: ready dir=%s sources=%d", svc.Dir(), len(kbData.Sources))
}

func kbOpenWorkspace() (*kb.Service, error) {
	dir := kbWorkspaceDir()
	if _, err := os.Stat(filepath.Join(dir, "config.yaml")); err == nil {
		return kb.Open(context.Background(), dir, engine.WithCompileProvider(kbProvider()))
	}
	return kb.Init(context.Background(), dir, engine.WithCompileProvider(kbProvider()))
}

func kbProvider() *kb.EnoteProvider {
	model := ""
	if config != nil {
		model = config.get().Model
	}
	return kb.NewEnoteProvider(model, kbModelCall)
}

// kbModelCall reuses eNote's model chain, but only in local mode: knowledge
// sources contain private notes and mail, and tier-3 compilation must not send
// them to a remote account by accident.
func kbModelCall(ctx context.Context, system, user string) (string, error) {
	if config == nil || config.get().Provider != "local" {
		return "", errors.New("知识库深度整理只在本机模型模式下可用")
	}
	type result struct {
		text string
		err  error
	}
	ch := make(chan result, 1)
	go func() {
		call, err := callLLM(system, user)
		if err != nil {
			ch <- result{err: err}
			return
		}
		ch <- result{text: call.Raw}
	}()
	select {
	case <-ctx.Done():
		return "", ctx.Err()
	case r := <-ch:
		return r.text, r.err
	}
}

func kbStamp() string { return time.Now().Format(time.RFC3339) }

func kbLoadState() {
	b, err := os.ReadFile(kbStatePath)
	if err != nil {
		if !errors.Is(err, os.ErrNotExist) {
			logf("kb: read state: %v", err)
		}
		return
	}
	var st kbState
	if err := jsonUnmarshal(b, &st); err != nil {
		logf("kb: state is not valid JSON, starting empty: %v", err)
		return
	}
	if st.Sources == nil {
		st.Sources = map[string]kbSource{}
	}
	kbData = st
}

func kbSaveState() {
	if kbStatePath == "" {
		return
	}
	if err := writeJSONAtomic(kbStatePath, &kbData); err != nil {
		logf("kb: save state: %v", err)
	}
}

func kbSourceKeyNote(id string) string { return "note:" + id }

func kbSourceKeyMail(acct string, uid uint32) string {
	return fmt.Sprintf("mail:%s:%d", acct, uid)
}

func kbHash(text string) string {
	sum := sha256.Sum256([]byte(text))
	return hex.EncodeToString(sum[:])
}

func kbNoteText(n *Note) string {
	if n == nil {
		return ""
	}
	var b strings.Builder
	title := strings.TrimSpace(n.Title)
	if title == "" {
		title = "未命名笔记"
	}
	b.WriteString("# ")
	b.WriteString(title)
	b.WriteString("\n\n")
	b.WriteString("来源：eNote 笔记 · 更新 ")
	b.WriteString(n.UpdatedAt.Format("2006-01-02 15:04"))
	b.WriteString("\n\n")
	if s := strings.TrimSpace(n.Description); s != "" {
		b.WriteString(s)
		b.WriteString("\n\n")
	}
	if s := strings.TrimSpace(n.Content); s != "" {
		b.WriteString(s)
		b.WriteString("\n\n")
	}
	if s := strings.TrimSpace(n.RawText); s != "" && !strings.Contains(n.Content, s) {
		b.WriteString("原文：\n")
		b.WriteString(s)
		b.WriteString("\n\n")
	}
	if s := strings.TrimSpace(n.OCRText); s != "" && !strings.Contains(n.Content, s) && !strings.Contains(n.RawText, s) {
		b.WriteString("OCR 文本：\n")
		b.WriteString(s)
		b.WriteString("\n\n")
	}
	if len(n.Facts) > 0 {
		b.WriteString("要点：\n")
		for _, f := range n.Facts {
			if strings.TrimSpace(f.Q) == "" || strings.TrimSpace(f.A) == "" {
				continue
			}
			b.WriteString("- ")
			b.WriteString(f.Q)
			b.WriteString("：")
			b.WriteString(f.A)
			b.WriteString("\n")
		}
		b.WriteString("\n")
	}
	return strings.TrimSpace(b.String())
}

func kbMailText(acct MailAccount, uid uint32) (string, string, string, error) {
	detail, err := loadMessage(acct, uid)
	if err != nil {
		return "", "", "", err
	}
	title := strings.TrimSpace(detail.Subject)
	if title == "" {
		title = "（无主题邮件）"
	}
	var b strings.Builder
	b.WriteString("# ")
	b.WriteString(title)
	b.WriteString("\n\n")
	b.WriteString("来源：eNote 邮件 · ")
	b.WriteString(detail.DateText)
	b.WriteString("\n\n")
	if from := mailAddressText(detail.From); from != "" {
		b.WriteString("发件人：")
		b.WriteString(from)
		b.WriteString("\n\n")
	}
	b.WriteString(strings.TrimSpace(detail.BodyText))
	return b.String(), title, detail.DateText, nil
}

func kbLoadSourceText(key string) (string, string, string, error) {
	switch {
	case strings.HasPrefix(key, "note:"):
		id := strings.TrimPrefix(key, "note:")
		n := store.get(id)
		if n == nil {
			return "", "", "", errors.New("笔记不存在")
		}
		title := strings.TrimSpace(n.Title)
		if title == "" {
			title = "未命名笔记"
		}
		return kbNoteText(n), title, n.UpdatedAt.Format("2006-01-02 15:04"), nil
	case strings.HasPrefix(key, "mail:"):
		parts := strings.Split(key, ":")
		if len(parts) != 3 {
			return "", "", "", errors.New("邮件标识无效")
		}
		acct := mailbox.snapshot()
		if acctID(acct) != parts[1] {
			return "", "", "", errors.New("邮件账号已变更，请重新选择")
		}
		uid64, err := strconv.ParseUint(parts[2], 10, 32)
		if err != nil || uid64 == 0 {
			return "", "", "", errors.New("邮件标识无效")
		}
		return kbMailText(acct, uint32(uid64))
	default:
		return "", "", "", errors.New("不支持的资料来源")
	}
}

func kbCaptureOne(ctx context.Context, key string) (kbSource, int, error) {
	text, title, subtitle, err := kbLoadSourceText(key)
	if err != nil {
		return kbSource{}, 0, err
	}
	if strings.TrimSpace(text) == "" {
		return kbSource{}, 0, errors.New("资料没有可整理的文本")
	}
	hash := kbHash(text)
	if prev, ok := kbData.Sources[key]; ok && prev.Hash == hash && prev.Status == kbStatusIndexed {
		return prev, 0, nil
	}
	svc := kbSvc
	if svc == nil {
		return kbSource{}, 0, errors.New("知识库引擎未就绪")
	}
	docID, err := svc.CaptureText(ctx, text, "enote")
	if err != nil {
		return kbSource{}, 0, err
	}
	src := kbSource{
		Key: key, Title: title, Subtitle: subtitle, Hash: hash, DocID: docID,
		Chars: len([]rune(text)), Status: kbStatusPending, UpdatedAt: kbStamp(),
	}
	if strings.HasPrefix(key, "note:") {
		src.Kind = "note"
		src.Ref = strings.TrimPrefix(key, "note:")
	} else {
		src.Kind = "mail"
		parts := strings.Split(key, ":")
		src.Acct = parts[1]
		uid64, _ := strconv.ParseUint(parts[2], 10, 32)
		src.UID = uint32(uid64)
		src.Ref = parts[2]
	}
	return src, 1, nil
}

func kbJobStart(keys []string, deep bool) map[string]any {
	kbMu.Lock()
	defer kbMu.Unlock()
	if kbSvc == nil {
		msg := kbData.OpenError
		if msg == "" {
			msg = "知识库引擎未就绪"
		}
		return map[string]any{"ok": false, "error": msg}
	}
	if kbJobBusy || kbData.Job.State == kbJobRunning {
		return map[string]any{"ok": false, "error": "正在整理中，请等待当前任务完成", "job": kbData.Job}
	}
	if deep && (config == nil || config.get().Provider != "local") {
		return map[string]any{"ok": false, "error": "深度整理需要先切换到本机模型"}
	}
	seen := map[string]bool{}
	clean := make([]string, 0, len(keys))
	for _, k := range keys {
		k = strings.TrimSpace(k)
		if k == "" || seen[k] {
			continue
		}
		if _, ok := kbData.Sources[k]; !ok {
			// A new key is valid as long as the source still exists; capture
			// validates it, but reject obvious garbage before starting a job.
			if !strings.HasPrefix(k, "note:") && !strings.HasPrefix(k, "mail:") {
				continue
			}
		}
		seen[k] = true
		clean = append(clean, k)
	}
	if len(clean) == 0 {
		return map[string]any{"ok": false, "error": "请选择要整理的资料"}
	}
	kbData.Job = kbJob{
		ID: newID(), State: kbJobRunning, Phase: "capturing", Total: len(clean),
		Message: "正在整理", Deep: deep, StartedAt: kbStamp(),
	}
	kbJobBusy = true
	kbSaveState()
	go kbJobRun(clean, deep)
	return map[string]any{"ok": true, "job": kbData.Job}
}

func kbJobRun(keys []string, deep bool) {
	tier := 1
	if deep {
		tier = 3
	}
	updated := map[string]kbSource{}
	failed := 0
	saved := 0
	skipped := 0
	for _, key := range keys {
		src, n, err := kbCaptureOne(context.Background(), key)
		kbMu.Lock()
		kbData.Job.Done++
		if err != nil {
			failed++
			kbData.Job.Failed = failed
			if prev, ok := kbData.Sources[key]; ok {
				prev.Status = kbStatusError
				prev.Error = err.Error()
				prev.UpdatedAt = kbStamp()
				kbData.Sources[key] = prev
			} else {
				kbData.Sources[key] = kbSource{Key: key, Status: kbStatusError, Error: err.Error(), UpdatedAt: kbStamp()}
			}
		} else if n == 0 {
			skipped++
		} else {
			saved++
			updated[key] = src
			kbData.Sources[key] = src
		}
		kbData.Job.Saved = saved
		kbData.Job.Skipped = skipped
		kbData.Job.Phase = "capturing"
		kbData.Job.Message = "正在整理资料"
		kbSaveState()
		kbMu.Unlock()
	}
	if saved > 0 {
		kbMu.Lock()
		kbData.Job.Phase = "compiling"
		kbData.Job.Message = "正在建立索引"
		kbSaveState()
		kbMu.Unlock()
		res, err := kbSvc.Compile(context.Background(), kb.CompileOptions{Tier: tier})
		kbMu.Lock()
		if err != nil {
			failed += len(updated)
			kbData.Job.State = kbJobError
			kbData.Job.Error = "建立索引失败：" + err.Error()
			for key, src := range updated {
				src.Status = kbStatusError
				src.Error = err.Error()
				src.UpdatedAt = kbStamp()
				kbData.Sources[key] = src
			}
		} else {
			kbData.LastBuild = kbCompile{Added: res.Added, Modified: res.Modified,
				Skipped: res.Skipped, Errors: res.Errors, TierIndexed: res.TierIndexed,
				FinishedAt: kbStamp()}
			kbData.Job.State = kbJobDone
			kbData.Job.Message = fmt.Sprintf("已整理 %d 份资料", saved)
			for key, src := range updated {
				src.Status = kbStatusIndexed
				src.IndexedAt = kbStamp()
				kbData.Sources[key] = src
			}
		}
	} else {
		kbMu.Lock()
		if failed > 0 {
			kbData.Job.State = kbJobError
			kbData.Job.Error = fmt.Sprintf("%d 份资料整理失败", failed)
		} else {
			kbData.Job.State = kbJobDone
			kbData.Job.Message = "所选资料都已是最新"
		}
	}
	kbData.Job.Saved = saved
	kbData.Job.Skipped = skipped
	kbData.Job.Failed = failed
	kbData.Job.FinishedAt = kbStamp()
	kbJobBusy = false
	kbSaveState()
	jobID, jobState, jobTotal := kbData.Job.ID, kbData.Job.State, kbData.Job.Total
	kbMu.Unlock()
	logf("kb: job %s state=%s total=%d saved=%d skipped=%d failed=%d",
		jobID, jobState, jobTotal, saved, skipped, failed)
}

func kbSourceViews() []kbSource {
	kbMu.Lock()
	defer kbMu.Unlock()
	out := make([]kbSource, 0, len(kbData.Sources))
	for _, src := range kbData.Sources {
		if src.Status == kbStatusIndexed {
			out = append(out, src)
		}
	}
	sort.Slice(out, func(i, j int) bool {
		if out[i].IndexedAt != out[j].IndexedAt {
			return out[i].IndexedAt > out[j].IndexedAt
		}
		return out[i].Key < out[j].Key
	})
	return out
}

func kbOverview() map[string]any {
	kbMu.Lock()
	openErr := kbData.OpenError
	job := kbData.Job
	last := kbData.LastBuild
	kbMu.Unlock()
	out := map[string]any{"ok": true, "openError": openErr, "job": job,
		"lastBuild": last, "sources": []kbSource{}, "total": 0,
		"notes": 0, "mails": 0, "chars": 0, "deepAvailable": false,
		"model": ""}
	if config != nil {
		s := config.get()
		out["deepAvailable"] = s.Provider == "local"
		out["model"] = s.Model
	}
	views := kbSourceViews()
	out["sources"] = views
	out["total"] = len(views)
	notes, mails, chars := 0, 0, 0
	for _, v := range views {
		if v.Kind == "mail" {
			mails++
		} else {
			notes++
		}
		chars += v.Chars
	}
	out["notes"] = notes
	out["mails"] = mails
	out["chars"] = chars
	kbMu.Lock()
	svc := kbSvc
	kbMu.Unlock()
	if svc != nil {
		ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer cancel()
		if st, err := svc.Stats(ctx); err == nil {
			out["engine"] = map[string]int{"sources": st.SourceCount, "pending": st.PendingCount,
				"concepts": st.ConceptCount, "entries": st.EntryCount, "vectors": st.VectorCount}
		} else {
			out["engineError"] = err.Error()
		}
	}
	return out
}

func kbCandidates(q string) []map[string]any {
	q = strings.ToLower(strings.TrimSpace(q))
	kbMu.Lock()
	indexed := make(map[string]kbSource, len(kbData.Sources))
	for k, v := range kbData.Sources {
		indexed[k] = v
	}
	kbMu.Unlock()
	out := []map[string]any{}
	for _, n := range store.snapshot() {
		key := kbSourceKeyNote(n.ID)
		title := strings.TrimSpace(n.Title)
		if title == "" {
			title = "未命名笔记"
		}
		preview := strings.TrimSpace(n.Description)
		if preview == "" {
			preview = strings.TrimSpace(n.Content)
		}
		hasOCR := strings.TrimSpace(n.OCRText) != "" || strings.TrimSpace(n.RawText) != ""
		hasVoice := n.STMs > 0 || strings.Contains(n.Source, "voice")
		if q != "" && !strings.Contains(strings.ToLower(title), q) && !strings.Contains(strings.ToLower(preview), q) {
			continue
		}
		out = append(out, map[string]any{
			"key": key, "kind": "note", "ref": n.ID, "title": title,
			"subtitle": n.UpdatedAt.Format("2006-01-02 15:04"),
			"preview":  clipRunes(preview, 80), "hasOcr": hasOCR, "hasVoice": hasVoice,
			"indexed": indexed[key].Status == kbStatusIndexed,
			"chars":   len([]rune(kbNoteText(n))),
			"source":  n.Source,
		})
	}
	if mailbox != nil && mailbox.snapshot().configured() {
		acct := mailbox.snapshot()
		acctKey := acctID(acct)
		cache := newMailCache(acctKey)
		st := cache.load()
		for _, h := range st.Headers {
			key := kbSourceKeyMail(acctKey, h.UID)
			title := strings.TrimSpace(h.Subject)
			if title == "" {
				title = "（无主题邮件）"
			}
			from := mailAddressText(h.From)
			line := from
			if h.DateText != "" {
				line += " · " + h.DateText
			}
			_, cached := readCachedDetail(cache, h.UID)
			if q != "" && !strings.Contains(strings.ToLower(title), q) && !strings.Contains(strings.ToLower(from), q) {
				continue
			}
			out = append(out, map[string]any{
				"key": key, "kind": "mail", "ref": fmt.Sprintf("%d", h.UID),
				"title": title, "subtitle": line, "preview": line,
				"hasBody": cached || h.NoteID != "", "noteId": h.NoteID,
				"indexed": indexed[key].Status == kbStatusIndexed,
				"chars":   0, "source": "mail",
			})
		}
	}
	sort.SliceStable(out, func(i, j int) bool {
		ik, jk := fmt.Sprint(out[i]["kind"]), fmt.Sprint(out[j]["kind"])
		if ik != jk {
			return ik == "note"
		}
		return fmt.Sprint(out[i]["subtitle"]) > fmt.Sprint(out[j]["subtitle"])
	})
	return out
}

func kbSearch(q string, limit int) ([]map[string]any, error) {
	kbMu.Lock()
	svc := kbSvc
	byDoc := map[string]kbSource{}
	for _, src := range kbData.Sources {
		if src.DocID != "" {
			byDoc[src.DocID] = src
		}
	}
	kbMu.Unlock()
	if svc == nil {
		return nil, errors.New("知识库引擎未就绪")
	}
	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
	defer cancel()
	hits, err := svc.Search(ctx, q, limit)
	if err != nil {
		return nil, err
	}
	out := []map[string]any{}
	seen := map[string]bool{}
	for _, h := range hits {
		doc := strings.TrimPrefix(h.SourcePath, "src:")
		src, ok := byDoc[doc]
		if !ok {
			src, ok = byDoc[strings.TrimPrefix(h.DocID, "src:")]
		}
		if !ok || seen[src.Key] {
			continue
		}
		seen[src.Key] = true
		out = append(out, map[string]any{"key": src.Key, "title": src.Title,
			"kind": src.Kind, "ref": src.Ref, "snippet": clipRunes(h.Text, 180),
			"score": h.Score})
	}
	return out, nil
}

func kbDoc(key string) (map[string]any, error) {
	kbMu.Lock()
	src, ok := kbData.Sources[key]
	svc := kbSvc
	kbMu.Unlock()
	if !ok {
		return nil, errors.New("这份资料还没有整理")
	}
	if svc == nil {
		return nil, errors.New("知识库引擎未就绪")
	}
	text, err := svc.ReadSource(src.DocID)
	if err != nil {
		return nil, err
	}
	if strings.HasPrefix(text, "# ") {
		if end := strings.Index(text, "\n"); end >= 0 {
			text = strings.TrimSpace(text[end+1:])
		}
	}
	openable := true
	if src.Kind == "mail" {
		openable = mailbox != nil && src.Acct == acctID(mailbox.snapshot())
	}
	return map[string]any{"ok": true, "key": src.Key, "kind": src.Kind, "ref": src.Ref,
		"acct": src.Acct, "openable": openable, "title": src.Title,
		"subtitle": src.Subtitle, "text": text,
		"chars": src.Chars, "indexedAt": src.IndexedAt, "status": src.Status}, nil
}

func jsonUnmarshal(b []byte, v any) error {
	return json.Unmarshal(b, v)
}
