package main

// 邮件接口（第一阶段）：账号配置 + 连接测试。
// 列表 / 正文 / 附件在后续步骤加到这里，路由一并注册在 mailRoutes 里。

import (
	"encoding/json"
	"net/http"
	"net/url"
	"strings"
	"time"
)

type mailConfigPatch struct {
	Host     *string `json:"host"`
	Port     *int    `json:"port"`
	Security *string `json:"security"`
	Username *string `json:"username"`
	Password *string `json:"password"`
	FromName *string `json:"fromName"`
}

func (p mailConfigPatch) applyTo(a *MailAccount) {
	if p.Host != nil {
		a.Host = strings.TrimSpace(*p.Host)
	}
	if p.Port != nil {
		a.Port = *p.Port
	}
	if p.Security != nil {
		a.Security = *p.Security
	}
	if p.Username != nil {
		a.Username = strings.TrimSpace(*p.Username)
	}
	if p.Password != nil {
		a.Password = *p.Password
	}
	if p.FromName != nil {
		a.FromName = strings.TrimSpace(*p.FromName)
	}
}

// mailRoutes 把邮件相关的路由挂到 mux 上。分成一张表而不是塞进 apiMux 的长列表：
// 邮件功能会分阶段长出十几个端点，集中在这里便于对照。
func mailRoutes(m *http.ServeMux) {
	m.HandleFunc("GET /api/mail/config", handleMailConfigGet)
	m.HandleFunc("POST /api/mail/config", handleMailConfigSave)
	m.HandleFunc("POST /api/mail/logout", handleMailLogout)
	m.HandleFunc("POST /api/mail/test", handleMailTest)
	m.HandleFunc("POST /api/mail/sync", handleMailSync)
	m.HandleFunc("GET /api/mail/list", handleMailList)
	m.HandleFunc("GET /api/mail/msg", handleMailMsg)
	m.HandleFunc("GET /api/mail/att", handleMailAtt)
	m.HandleFunc("POST /api/mail/to-note", handleMailToNote)
	m.HandleFunc("POST /api/mail/read", handleMailRead)
}

// requireMailAccount 抽出「已配置」这道门：邮件页的每个接口都要它，
// 漏一个就是“未配置时返回空列表”这种看起来正常的错误。
func requireMailAccount(w http.ResponseWriter) (MailAccount, bool) {
	if mailbox == nil {
		jsonOut(w, map[string]any{"ok": false, "error": "邮件存储未就绪"})
		return MailAccount{}, false
	}
	acct := mailbox.snapshot()
	if !acct.configured() {
		jsonOut(w, map[string]any{"ok": false, "error": "请先在设置里配置邮箱账号"})
		return MailAccount{}, false
	}
	return acct, true
}

// handleMailSync 增量同步收件箱。第一阶段只由用户主动触发（邮件页刷新）。
func handleMailSync(w http.ResponseWriter, r *http.Request) {
	acct, ok := requireMailAccount(w)
	if !ok {
		return
	}
	res, err := syncMailbox(acct)
	if err != nil {
		logf("mail: sync failed: %v", err)
		jsonOut(w, map[string]any{"ok": false, "error": err.Error()})
		return
	}
	jsonOut(w, res)
}

func handleMailList(w http.ResponseWriter, r *http.Request) {
	acct, ok := requireMailAccount(w)
	if !ok {
		return
	}
	q := r.URL.Query()
	before := uint32(atoiDefault(q.Get("before"), 0))
	limit := atoiDefault(q.Get("limit"), mailListPage)
	jsonOut(w, listMail(acct, before, limit))
}

func handleMailMsg(w http.ResponseWriter, r *http.Request) {
	acct, ok := requireMailAccount(w)
	if !ok {
		return
	}
	uid := atoiDefault(r.URL.Query().Get("uid"), 0)
	if uid <= 0 {
		jsonOut(w, map[string]any{"ok": false, "error": "邮件编号无效"})
		return
	}
	detail, err := loadMessage(acct, uint32(uid))
	if err != nil {
		logf("mail: load msg uid=%d: %v", uid, err)
		jsonOut(w, map[string]any{"ok": false, "error": err.Error()})
		return
	}
	jsonOut(w, detail)
}

// handleMailRead 把一封邮件标成已读。打开正文后由前端调一次：
// 只在本地改旗标的话，用户换个客户端看到的还是未读。
func handleMailRead(w http.ResponseWriter, r *http.Request) {
	acct, ok := requireMailAccount(w)
	if !ok {
		return
	}
	var body struct {
		UID uint32 `json:"uid"`
	}
	if err := readBody(r, &body); err != nil {
		jsonOut(w, map[string]any{"ok": false, "error": "请求体解析失败：" + err.Error()})
		return
	}
	if body.UID == 0 {
		jsonOut(w, map[string]any{"ok": false, "error": "邮件编号无效"})
		return
	}
	if err := markMailRead(acct, body.UID); err != nil {
		logf("mail: mark read uid=%d: %v", body.UID, err)
		jsonOut(w, map[string]any{"ok": false, "error": err.Error()})
		return
	}
	jsonOut(w, map[string]any{"ok": true, "uid": body.UID})
}

// handleMailToNote 把一封邮件存成笔记（正文 + 附件）。
// 这是邮件模块与笔记模块之间唯一的写路径：阶段三的待办提取也接在这里。
func handleMailToNote(w http.ResponseWriter, r *http.Request) {
	acct, ok := requireMailAccount(w)
	if !ok {
		return
	}
	var body struct {
		UID uint32 `json:"uid"`
	}
	if err := readBody(r, &body); err != nil {
		jsonOut(w, map[string]any{"ok": false, "error": "请求体解析失败：" + err.Error()})
		return
	}
	res, err := mailToNote(acct, body.UID)
	if err != nil {
		logf("mail: to-note uid=%d: %v", body.UID, err)
		jsonOut(w, mailToNoteResult{Error: err.Error()})
		return
	}
	jsonOut(w, res)
}

// handleMailAtt 把附件原样发给 WebView：前端拿它存到 Download，
// 或者交给系统查看器打开。Content-Disposition 用 attachment 而不是 inline：
// 附件不是用来在页内渲染的（PDF 会被 CSP 挡）。
func handleMailAtt(w http.ResponseWriter, r *http.Request) {
	acct, ok := requireMailAccount(w)
	if !ok {
		return
	}
	q := r.URL.Query()
	uid := atoiDefault(q.Get("uid"), 0)
	part := q.Get("part")
	if uid <= 0 || part == "" {
		jsonOut(w, map[string]any{"ok": false, "error": "附件参数无效"})
		return
	}
	data, name, err := downloadAttachment(acct, uint32(uid), part)
	if err != nil {
		logf("mail: download att uid=%d part=%s: %v", uid, part, err)
		jsonOut(w, map[string]any{"ok": false, "error": err.Error()})
		return
	}
	name = safeAttachmentName(name, "附件")
	w.Header().Set("Content-Type", "application/octet-stream")
	w.Header().Set("Content-Disposition", "attachment; filename*=UTF-8''"+url.PathEscape(name))
	w.Header().Set("X-Content-Type-Options", "nosniff")
	w.Header().Set("Cache-Control", "no-store")
	w.Write(data)
}

// handleMailLogout 清除账号与它的缓存目录。换邮箱、授权码泄露、卸载前都要走这里：
// 只清 account.json 不够，缓存里还有上一账号的邮件头与正文。
func handleMailLogout(w http.ResponseWriter, r *http.Request) {
	if mailbox == nil {
		jsonOut(w, map[string]any{"ok": false, "error": "邮件存储未就绪"})
		return
	}
	if err := mailbox.clear(); err != nil {
		jsonOut(w, map[string]any{"ok": false, "error": "清除失败：" + err.Error()})
		return
	}
	jsonOut(w, mailbox.view())
}

func handleMailConfigGet(w http.ResponseWriter, r *http.Request) {
	if mailbox == nil {
		jsonOut(w, mailConfigView{Error: "邮件存储未就绪"})
		return
	}
	jsonOut(w, mailbox.view())
}

// handleMailConfigSave 保存账号。校验只做「形状」层面的事（主机非空、端口范围、
// 加密方式枚举），连通性由 /api/mail/test 单独触发：用户可能想先存下来再改网络。
func handleMailConfigSave(w http.ResponseWriter, r *http.Request) {
	if mailbox == nil {
		jsonOut(w, map[string]any{"ok": false, "error": "邮件存储未就绪"})
		return
	}
	var p mailConfigPatch
	if err := readBody(r, &p); err != nil {
		jsonOut(w, map[string]any{"ok": false, "error": "请求体解析失败：" + err.Error()})
		return
	}
	next := mailbox.snapshot()
	p.applyTo(&next)
	next.normalize()
	if next.Host == "" {
		jsonOut(w, map[string]any{"ok": false, "error": "请填写收件服务器地址"})
		return
	}
	if strings.ContainsAny(next.Host, " \t/") {
		jsonOut(w, map[string]any{"ok": false, "error": "服务器地址里不能有空格或斜杠"})
		return
	}
	if next.Username == "" {
		jsonOut(w, map[string]any{"ok": false, "error": "请填写邮箱账号"})
		return
	}
	if !next.configured() {
		jsonOut(w, map[string]any{"ok": false, "error": "请填写授权码或密码"})
		return
	}
	if err := mailbox.save(next); err != nil {
		jsonOut(w, map[string]any{"ok": false, "error": "保存失败：" + err.Error()})
		return
	}
	jsonOut(w, mailbox.view())
}

// handleMailTest 用已保存的账号（或请求体里的临时值）做一次连接 + 登录 + SELECT。
// 请求体为空时测已保存的账号；带字段时按「保存的账号 + 这些字段」测，
// 这样用户可以在不保存的情况下先验证一遍。
func handleMailTest(w http.ResponseWriter, r *http.Request) {
	if mailbox == nil {
		jsonOut(w, map[string]any{"ok": false, "error": "邮件存储未就绪"})
		return
	}
	acct := mailbox.snapshot()
	var p mailConfigPatch
	if err := readBody(r, &p); err != nil {
		jsonOut(w, map[string]any{"ok": false, "error": "请求体解析失败：" + err.Error()})
		return
	}
	p.applyTo(&acct)
	acct.normalize()
	if !acct.configured() {
		jsonOut(w, map[string]any{"ok": false, "error": "请先填写服务器、账号与授权码"})
		return
	}
	start := time.Now()
	err := mailProbe(acct)
	ms := time.Since(start).Milliseconds()
	if err != nil {
		logf("mail: probe failed host=%s user=%s: %v", acct.Host, acct.Username, err)
		jsonOut(w, map[string]any{"ok": false, "error": err.Error(), "ms": ms})
		return
	}
	mailbox.markChecked(time.Now())
	out := mailbox.view()
	jsonOut(w, map[string]any{"ok": true, "ms": ms, "config": out})
}

// mailDebugJSON 只给日志用：打印账号时永远不带上授权码。
func mailDebugJSON(v any) string {
	b, err := json.Marshal(v)
	if err != nil {
		return ""
	}
	return string(b)
}
