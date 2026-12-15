package main

import (
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"time"
)

// ingestReq is what Java hands over: shared text, or an image plus the text the local
// vivo OCR engine read out of it. The image itself never goes to the LLM.
type ingestReq struct {
	ID       string `json:"id"`   // set = re-ingest an existing note (re-OCR + re-parse)
	Kind     string `json:"kind"` // text | image
	Text     string `json:"text"`
	Subject  string `json:"subject"`
	Path     string `json:"path"`
	Name     string `json:"name"`
	OCR      string `json:"ocr"`
	OCRMs    int64  `json:"ocrMs"`
	OCRError string `json:"ocrError"`
	// P16 语音：识别出来的文字 + 原音频附件。ST/STError 与 OCR*/OCRMs 对称。
	ST        string `json:"st"`
	STMs      int64  `json:"stMs"`
	STError   string `json:"stError"`
	MIME      string `json:"mime"`      // kind=file
	FileError string `json:"fileError"` // kind=file: the copy failed, keep the reason
	Raw       bool   `json:"raw"`       // true = store as-is, no LLM call
	Source    string `json:"source"`    // share-text | share-image | manual-text | manual-image | share-file | manual-file | clipboard-*
	// Defer 是「手动选图先占位」的开关（Java 占位入队设 true）：图片立刻进列表显「排队中」，
	// 但不推 LLM 队列，等 Java OCR 完成后带同一 id reingest 才推进（重 OCR → 空文本/失败各自落位）。
	Defer bool `json:"defer"`
	// Images 只在 kind=images 时用：一次导入的多张截图（合并成一条笔记，P11）。
	Images []ingestImage `json:"images,omitempty"`
	// P18 多段语音：一次发多条。每条含识别文本 + 原音频附件。
	Audios []voiceSeg `json:"audios,omitempty"`
}

// voiceSeg 是多段语音里的一段：识别文本 + 音频文件（原样保留，可"重新识别语音"）。
type voiceSeg struct {
	Text string `json:"text"`
	Path string `json:"path"`
	Name string `json:"name"`
	MIME string `json:"mime,omitempty"`
}

// ingestImage 是"合并成一条笔记"里的单张图：OCR 结果由 Java 侧（ML Kit）给。
type ingestImage struct {
	Path string `json:"path"`
	Name string `json:"name"`
	MIME string `json:"mime,omitempty"`
	OCR  string `json:"ocr,omitempty"`
	Ms   int64  `json:"ocrMs,omitempty"`
	Err  string `json:"err,omitempty"`
}

var jobs = make(chan string, 256)

type enqueueResult struct {
	ID    string `json:"id"`
	Kind  string `json:"kind"`
	Error string `json:"error,omitempty"`
}

// enqueueRaw is the single entry point: Java (share intent, image picker) and the web UI
// (manual text) both end up here.
func enqueueRaw(payload string) enqueueResult {
	var r ingestReq
	if err := json.Unmarshal([]byte(payload), &r); err != nil {
		return enqueueResult{Error: "payload 解析失败: " + err.Error()}
	}
	return enqueue(r)
}

func enqueue(r ingestReq) enqueueResult {
	if r.ID != "" && store.get(r.ID) != nil {
		if r.Kind == "voice" {
			return reingestVoice(r) // P16：重新识别语音（回源音频重跑 STT）
		}
		return reingest(r)
	}
	n := &Note{
		ID:        newID(),
		CreatedAt: time.Now(),
		UpdatedAt: time.Now(),
		Status:    stQueued,
		Source:    r.Source,
	}
	if n.Source == "" {
		n.Source = "manual-text"
	}
	var e string
	switch r.Kind {
	case "image":
		fillImage(n, r)
	case "images":
		e = fillImages(n, r)
	case "clipmerge":
		e = fillClipMerge(n, r)
	case "file":
		e = fillFile(n, r)
	case "voice": // P16：语音识别文本 + 原音频附件
		e = fillVoice(n, r)
	default: // text
		e = fillText(n, r)
	}
	if e != "" {
		return enqueueResult{Kind: r.Kind, Error: e}
	}
	store.add(n)
	logf("enqueue %s kind=%s source=%s len=%d ocrMs=%d status=%s",
		n.ID, r.Kind, r.Source, len(n.RawText), n.OCRMs, n.Status)
	if n.Status == stQueued && !r.Defer {
		jobs <- n.ID
	}
	return enqueueResult{ID: n.ID, Kind: r.Kind}
}

/* 步骤 55：enqueue 原来 109 行，四个 kind 的填充分支各占 15~35 行，读一遍要在脑子里同时装下
   「新建笔记」「四种入队形态」「谁负责落库」。现在 enqueue 只剩路由：新建 → 按 kind 填 →
   填不出内容就直接返回（不落库）→ 落库 → 排队。四个 fill* 逐字搬自原来的四个 case，
   语义一个字节没改：返回非空字符串 =「这条别存」，对应原来 case 里的
   `return enqueueResult{Kind: …, Error: …}`；文件分支那个 `break`（跳出 switch 继续落库）
   现在写成 `return ""`。 */

// newNote 是入队时的空壳：状态先给 queued，各 kind 的 fill* 负责把内容填进去。
func newNote(r ingestReq) *Note {
	n := &Note{
		ID:        newID(),
		CreatedAt: time.Now(),
		UpdatedAt: time.Now(),
		Status:    stQueued,
		Source:    r.Source,
	}
	if n.Source == "" {
		n.Source = "manual-text"
	}
	return n
}

// fillImage：单张图（分享图片 / 相册选一张），OCR 文本就是正文。
func fillImage(n *Note, r ingestReq) {
	if r.OCRError != "" {
		n.Status = stError
		n.Error = r.OCRError
	}
	n.ImagePath = r.Path
	n.ImageName = firstNonEmpty(r.Name, filepath.Base(r.Path))
	if r.Path != "" {
		attachOriginal(n, r.Path, n.ImageName, r.MIME)
	}
	n.OCRText = strings.TrimSpace(r.OCR)
	n.OCRMs = r.OCRMs
	n.RawText = n.OCRText
	n.Content = n.OCRText
	// 占位入队（defer）时 OCR 还没跑：保持 stQueued「排队中」，不能落成 stRaw「仅原文」
	// —— 那会把「正在识别」误画成「识别完了没字」。空文本的落位由 reingest 负责。
	if n.Status != stError && n.OCRText == "" && !r.Defer {
		n.Status = stRaw
		n.Error = "图片里没有识别到文字"
	}
}

// fillImages：多张截图合成一条笔记（P11 合并模式）：附件按时间顺序全部挂上，
// OCR 文本拼接后只调一次 LLM —— 10 张图 = 1 次调用，不是 10 次。
func fillImages(n *Note, r ingestReq) string {
	if len(r.Images) == 0 {
		return "没有图片"
	}
	var parts []string
	ocrErr := ""
	for _, im := range r.Images {
		name := firstNonEmpty(im.Name, filepath.Base(im.Path))
		attachOriginal(n, im.Path, name, im.MIME)
		if n.ImagePath == "" {
			n.ImagePath, n.ImageName = im.Path, name
		}
		if t := strings.TrimSpace(im.OCR); t != "" {
			parts = append(parts, t)
		}
		if im.Err != "" && ocrErr == "" {
			ocrErr = im.Err
		}
		n.OCRMs += im.Ms
	}
	n.OCRText = strings.Join(parts, "\n\n---\n\n")
	n.RawText = n.OCRText
	n.Content = n.OCRText
	n.Title = fmt.Sprintf("截图 %d 张 · %s", len(r.Images), time.Now().Format("01-02 15:04"))
	switch {
	case ocrErr != "":
		n.Status, n.Error = stError, ocrErr
	case n.OCRText == "":
		n.Status, n.Error = stRaw, "图片里没有识别到文字"
	case r.Raw:
		n.Status, n.Error = stRaw, "原样保存，未做 AI 解析"
	}
	return ""
}

// fillClipMerge：剪贴板「合并成一条笔记」。文本条目拼成一条正文，图片条目作为附件
// 并带上各自的 OCR 文本；一次入队、一次 LLM 调用。顺序由调用方按时间升序给。
func fillClipMerge(n *Note, r ingestReq) string {
	parts := []string{}
	if t := strings.TrimSpace(r.Text); t != "" {
		parts = append(parts, t)
	}
	ocrErr := ""
	for _, im := range r.Images {
		name := firstNonEmpty(im.Name, filepath.Base(im.Path))
		if im.Path != "" {
			attachOriginal(n, im.Path, name, im.MIME)
			if n.ImagePath == "" {
				n.ImagePath, n.ImageName = im.Path, name
			}
		}
		if t := strings.TrimSpace(im.OCR); t != "" {
			parts = append(parts, t)
		}
		if im.Err != "" && ocrErr == "" {
			ocrErr = im.Err
		}
		n.OCRMs += im.Ms
	}
	n.RawText = strings.Join(parts, "\n\n---\n\n")
	n.OCRText = n.RawText
	n.Content = n.RawText
	n.Title = "剪贴板合并 · " + time.Now().Format("01-02 15:04")
	switch {
	case ocrErr != "":
		n.Status, n.Error = stError, ocrErr
	case n.RawText == "":
		n.Status, n.Error = stRaw, "图片里没有识别到文字"
	}
	return ""
}

// fillFile：文档附件（pdf / docx / txt…）分享进来或选进来，只存不调 LLM。
func fillFile(n *Note, r ingestReq) string {
	if n.Source == "manual-text" {
		n.Source = "manual-file"
	}
	if r.FileError != "" {
		n.Status = stError
		n.Error = r.FileError
		n.Content = "文件接收失败：" + r.FileError
		n.Title = firstNonEmpty(r.Name, "文件")
		return ""
	}
	if r.Path == "" {
		return "文件路径为空"
	}
	n.Title = firstNonEmpty(r.Name, filepath.Base(r.Path))
	n.Status = stRaw
	attachOriginal(n, r.Path, n.Title, r.MIME)
	return ""
}

// fillText：纯文本（分享文本 / 手输），返回非空 = 这条别存。
func fillText(n *Note, r ingestReq) string {
	n.RawText = strings.TrimSpace(r.Text)
	n.Content = n.RawText
	n.Title = strings.TrimSpace(r.Subject)
	if n.RawText == "" {
		return "内容为空"
	}
	if r.Raw {
		// 原样存为笔记：不调 LLM，直接落库
		n.Status = stRaw
		n.Error = "原样保存，未做 AI 解析"
	}
	return ""
}

// reingest replaces the text of an existing note ("重新识别图片") and sends it back to the LLM.
func reingest(r ingestReq) enqueueResult {
	txt := strings.TrimSpace(r.OCR)
	err := ""
	status := stQueued
	if r.OCRError != "" {
		status, err = stError, r.OCRError
	} else if txt == "" {
		status, err = stRaw, "图片里没有识别到文字"
	}
	store.update(r.ID, func(n *Note) {
		if r.Path != "" {
			n.ImagePath = r.Path
			n.ImageName = firstNonEmpty(r.Name, filepath.Base(r.Path))
			attachOriginal(n, r.Path, n.ImageName, r.MIME)
		}
		n.OCRText = txt
		n.OCRMs = r.OCRMs
		n.RawText = txt
		n.Content = txt
		n.Status = status
		n.Error = err
	})
	if status == stQueued {
		select {
		case jobs <- r.ID:
		default:
		}
	}
	logf("reingest %s len=%d status=%s", r.ID, len(txt), status)
	return enqueueResult{ID: r.ID, Kind: "image"}
}

// reingestVoice is "重新识别语音": the stored audio attachment is re-fed through the STT
// engine, the note's text is replaced with the new transcript and it goes back to the LLM.
// Mirrors reingest (re-OCR of an image) but talks about text + audio instead of OCR.
func reingestVoice(r ingestReq) enqueueResult {
	txt := voiceText(r) // text 与 audios[].text 都可能是正文来源（多段语音）
	err := ""
	status := stQueued
	if r.STError != "" {
		status, err = stError, r.STError
	} else if txt == "" {
		status, err = stRaw, "语音里没有识别到文字"
	}
	store.update(r.ID, func(n *Note) {
		n.RawText = txt
		n.Content = txt
		n.STMs = r.STMs
		n.Status = status
		n.Error = err
	})
	if status == stQueued {
		select {
		case jobs <- r.ID:
		default:
		}
	}
	logf("reingestVoice %s len=%d status=%s", r.ID, len(txt), status)
	return enqueueResult{ID: r.ID, Kind: "voice"}
}

// requeue sends an existing note back through the LLM, using the text as it was received.
func requeue(id string) enqueueResult {
	n := store.get(id)
	if n == nil {
		return enqueueResult{ID: id, Error: "笔记不存在"}
	}
	if strings.TrimSpace(n.RawText) == "" {
		return enqueueResult{ID: id, Error: "没有可解析的原始文本"}
	}
	store.update(id, func(x *Note) { x.Status = stQueued; x.Error = "" })
	select {
	case jobs <- id:
	default:
		logf("requeue: queue full, dropping %s", id)
	}
	return enqueueResult{ID: id}
}

func startWorker() {
	go func() {
		for id := range jobs {
			runNote(id)
		}
	}()
	logf("worker started")
}

func runNote(id string) {
	defer func() {
		if p := recover(); p != nil {
			logf("PANIC processing %s: %v", id, p)
			store.update(id, func(n *Note) { n.Status = stError; n.Error = "内部错误" })
		}
	}()
	n := store.get(id)
	if n == nil {
		return
	}
	text := noteText(n)
	if text == "" {
		store.update(id, func(x *Note) { x.Status = stRaw; x.Error = "没有文本" })
		return
	}
	if !config.get().UseAI {
		store.update(id, func(x *Note) {
			x.Status = stRaw
			x.Content = text
			x.Error = "AI 解析已关闭，仅保存原文"
		})
		return
	}
	runNoteAI(id, n, text)
}

// noteText 取笔记里能送去解析的正文：优先原文，没有就用正文。
func noteText(n *Note) string {
	text := strings.TrimSpace(n.RawText)
	if text == "" {
		text = strings.TrimSpace(n.Content)
	}
	return text
}

// noteFail 是 AI 解析失败的落库：状态退回 raw、正文保住原文、AI 原始输出留一份、错误写清原因。
// 两条失败出口（调用失败 / 输出解析不了）原来各写四行，只差一句原因文案。
func noteFail(id, text string, call *LLMCall, msg string) {
	store.update(id, func(x *Note) {
		x.Status = stRaw
		x.Content = text
		x.AIRaw = clip(call.Raw, 4000)
		x.Error = msg
	})
}

// runNoteAI 真调大模型：两条失败出口都走 noteFail（原文保住、可重试），成功走 applyParsed。
func runNoteAI(id string, n *Note, text string) {
	store.update(id, func(x *Note) { x.Status = stParsing; x.Error = "" })
	call, err := callLLM(systemPrompt(), userPromptFor(n))
	if err != nil {
		noteFail(id, text, call, "AI 解析失败："+clip(call.Err, 300)+"（原文已保留，可重试）")
		return
	}
	p, perr := parseNoteJSON(call.Raw)
	if perr != nil {
		noteFail(id, text, call, "AI 输出无法解析："+perr.Error()+"（原文已保留，可重试）")
		return
	}
	// 第二段：待办专项提取，仅本机小模型需要（在线模型一次调用就能稳定遵循待办规则，
	// 多一段只是白付一次往返）；输入用原文（总结可能丢时限细节）。
	//
	// 空的 todos 不能覆盖第一段：小模型对带大段转发名单的邮件正文（常见的转发通知）
	// 容易回空 todos，而第一段已正确提取待办；直接赋值会把它们抹成 0 条（真机撞过）。
	// 第二段只在拿到非空结果、或第一段本来就没有待办时才能接管。
	var todoMS int64
	if config.get().Provider == "local" {
		call2, err2 := callLLM(todoSystemPrompt(), clip(text, 6000))
		todoMS = call2.MS
		if err2 == nil {
			if todos, terr := parseTodosJSON(call2.Raw); terr == nil {
				merged := mergeTodoPass(p.Todos, todos)
				if len(todos) == 0 && len(merged) > 0 {
					logf("note %s todo pass: 空结果，保留第一段 todos=%d", id, len(merged))
				} else {
					logf("note %s todo pass: todos=%d in %dms", id, len(merged), call2.MS)
				}
				p.Todos = merged
			} else {
				logf("note %s todo pass 解析失败：%v", id, terr)
			}
		} else {
			logf("note %s todo pass 调用失败：%v", id, clip(call2.Err, 200))
		}
	}
	store.update(id, func(x *Note) {
		x.RawText = text
		x.AIRaw = clip(call.Raw, 8000)
		applyParsed(x, p, call.Model, call.MS+todoMS)
	})
	logf("note %s parsed: title=%q todos=%d in %dms", id, p.Title, len(p.Todos), call.MS)
}

// ---------------------------------------------------------------------------
// app lifecycle
// ---------------------------------------------------------------------------

var (
	appDir    string
	inboxDir  string
	bootTime  = time.Now()
	bootStats = map[string]any{}
)

/* 步骤 60：appInit 原来 44 行，建目录、开四个存储、给暂存区挂「笔记引用了哪些文件」的回调、
   起 worker、算启动快照，全平铺在一起。现在目录归 appDirs、开存储归 openStores、
   保留名单归 noteReferencedPaths，appInit 只剩「按顺序装配，任一步失败就把原因回给 Java」。 */

func appInit(dir string) map[string]any {
	appDir = dir
	if bad := appDirs(dir); bad != nil {
		return bad
	}
	if bad := openStores(dir); bad != nil {
		return bad
	}
	startWorker()
	bootStats = map[string]any{"ok": true, "dir": dir, "notes": len(store.snapshot()),
		"go": goVersion()}
	logf("appInit dir=%s notes=%d model=%s tz=%s now=%s", dir, len(store.snapshot()),
		config.get().Model, tzInfo(), nowStamp())
	return bootStats
}

// appDirs 记下两个全局路径并把目录建出来。返回 nil 表示成功。
func appDirs(dir string) map[string]any {
	logDir = filepath.Join(dir, "enote")
	inboxDir = filepath.Join(dir, "enote", "inbox")
	for _, d := range []string{logDir, inboxDir} {
		if err := os.MkdirAll(d, 0o700); err != nil {
			return map[string]any{"ok": false, "error": "mkdir: " + err.Error()}
		}
	}
	return nil
}

// openStores 依次打开四个存储，任一失败就把原因回给 Java（返回 nil 表示全开成功）。
func openStores(dir string) map[string]any {
	var err error
	if config, err = openConfig(dir + "/enote"); err != nil {
		return map[string]any{"ok": false, "error": "config: " + err.Error()}
	}
	if store, err = openStore(dir + "/enote"); err != nil {
		return map[string]any{"ok": false, "error": "store: " + err.Error()}
	}
	if clipStore, err = openClipStore(dir + "/enote"); err != nil {
		return map[string]any{"ok": false, "error": "clip store: " + err.Error()}
	}
	if shotStore, err = openShotStore(dir + "/enote"); err != nil {
		return map[string]any{"ok": false, "error": "shot store: " + err.Error()}
	}
	if mailbox, err = openMailStore(); err != nil {
		return map[string]any{"ok": false, "error": "mail store: " + err.Error()}
	}
	// 笔记已经引用的文件不归暂存区管：导入成功后清理暂存时不能把附件删掉
	shotStore.setKeep(noteReferencedPaths)
	kbStart()
	return nil
}

// noteReferencedPaths 是笔记已经用上的文件清单（正文图 + 附件），给截图暂存区当保留名单。
func noteReferencedPaths() map[string]bool {
	keep := map[string]bool{}
	for _, n := range store.snapshot() {
		if n.ImagePath != "" {
			keep[n.ImagePath] = true
		}
		for _, a := range n.Attachments {
			if a.Path != "" {
				keep[a.Path] = true
			}
		}
	}
	return keep
}

func appInfo() map[string]any {
	out := map[string]any{
		"dir":      appDir,
		"uptimeS":  int(time.Since(bootTime).Seconds()),
		"queue":    len(jobs),
		"notes":    0,
		"todos":    0,
		"open":     0,
		"overdue":  0,
		"clip":     clipCount(),
		"shot":     shotCount(),
		"server":   srvURL,
		"go":       goVersion(),
		"tz":       tzInfo(),
		"ocrReady": ocrReady,
		"ocrInfo":  ocrInfo,
		"sttReady": sttReady, // P16：离线语音识别引擎状态
		"sttInfo":  sttInfo,
		// 下载进度 JSON（idle/downloading/verifying/ready/failed），设置页据此画进度条。
		// 不能进 SIG_SKIP：下载中它每 500ms 变一次，排掉就是进度条不动。
		"sttProgress": sttProgress,
	}
	if store != nil {
		for _, n := range store.snapshot() {
			out["notes"] = out["notes"].(int) + 1
			for _, t := range n.Todos {
				out["todos"] = out["todos"].(int) + 1
				if !t.Done {
					out["open"] = out["open"].(int) + 1
					if t.Due != "" && t.Due < nowStamp() {
						out["overdue"] = out["overdue"].(int) + 1
					}
				}
			}
		}
	}
	return out
}

func goVersion() string { return goVersionString }

func nowStamp() string { return time.Now().Format("2006-01-02T15:04") }
