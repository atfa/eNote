package main

// 邮件 → 笔记：把一封邮件的正文与附件落成一条笔记。
//
// 为什么单独一个文件：这一步是「邮件模块」与「笔记模块」之间唯一的写路径，
// 也是阶段三（从邮件通知里提取待办）的落点。把边界写在一处，将来接 AI 提取时
// 只改这里，邮件同步与解析不受影响。
//
// 与草稿（draft.go）的关系：草稿是「用户还没确认的内容」，会先占位再等 LLM；
// 邮件转笔记是用户已经确认的动作，内容就是邮件的正文原文，所以直接落库、
// 不进 LLM 队列 —— 用户点「添加到笔记」要的是保存，不是重写。

import (
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"time"
)

// mailToNoteResult 是 /api/mail/to-note 的回包。
type mailToNoteResult struct {
	OK       bool   `json:"ok"`
	Error    string `json:"error,omitempty"`
	NoteID   string `json:"noteId,omitempty"`
	Title    string `json:"title,omitempty"`
	Attached int    `json:"attached"`
	Failed   int    `json:"failed"`
	// Already 表示这封邮件早就存过笔记（回包里的 noteId 是那个已存在的）。
	Already bool `json:"already,omitempty"`
}

// noteTitleFromMail 用邮件主题做笔记标题，空主题给兜底。
func noteTitleFromMail(subject string) string {
	t := strings.TrimSpace(subject)
	if t == "" {
		return "邮件"
	}
	return clipRunes(t, 120)
}

// noteBodyFromMail 拼笔记正文：发件人、时间与正文。
// 头部信息要留：脱离邮件列表之后，「谁在什么时候发的」是判断内容价值的第一依据。
func noteBodyFromMail(detail mailDetail) string {
	var b strings.Builder
	if from := mailAddressText(detail.From); from != "" {
		b.WriteString("发件人：" + from + "\n")
	}
	if detail.DateText != "" {
		b.WriteString("时间：" + detail.DateText + "\n")
	}
	body := strings.TrimSpace(detail.BodyText)
	if body != "" {
		b.WriteString("\n" + body)
	}
	return b.String()
}

// mailBodyAttachment 把邮件正文写成文本文件，返回对应的附件记录。
// 为什么必须留：笔记正文会被 AI 改写成摘要，邮箱清空或删号后也拉不回原邮件；
// 没有这份文件，用户就只剩「AI 整理后的摘要」，原始通知丢失。
// 文件名取邮件主题，与其它附件区分开；内容就是 noteBodyFromMail 的原文。
func mailBodyAttachment(noteID, subject, raw string) (Attachment, bool, error) {
	if strings.TrimSpace(raw) == "" {
		return Attachment{}, false, nil
	}
	inbox := filepath.Join(filepath.Dir(store.path), "inbox")
	name := safeAttachmentName(noteTitleFromMail(subject)+".txt", "邮件正文.txt")
	path, err := writeInboxFile(inbox, name, []byte(raw))
	if err != nil {
		return Attachment{}, false, err
	}
	a := attachmentFor(noteID, path, filepath.Base(path), "text/plain; charset=utf-8", "mail", time.Now())
	a.Role = attachmentOriginal
	return a, true, nil
}

// attachMailBody 给新建的笔记挂上原文附件（尚未入库，直接改 n）。
func attachMailBody(n *Note, raw string) error {
	a, ok, err := mailBodyAttachment(n.ID, n.Title, raw)
	if err != nil || !ok {
		return err
	}
	attachTo(n, a)
	return nil
}

// ensureMailBodyText 给已有邮件笔记补上原文附件（旧版本保存的笔记没这份文件）。
// 幂等：已有原始文本附件就什么也不做。
func ensureMailBodyText(n *Note, subject, raw string) {
	if n == nil || strings.TrimSpace(raw) == "" {
		return
	}
	for _, a := range n.Attachments {
		if a.Source == "mail" && a.Role == attachmentOriginal && attachmentKind(a) == "text" {
			return
		}
	}
	a, ok, err := mailBodyAttachment(n.ID, subject, raw)
	if err != nil {
		logf("mail: 原文附件写入失败 note=%s: %v", n.ID, err)
		return
	}
	if !ok {
		return
	}
	store.update(n.ID, func(x *Note) { attachTo(x, a) })
	logf("mail: 为已有笔记补上原文附件 note=%s file=%s", n.ID, a.Name)
}

// attachMailAttachments 把邮件的附件下载到 inbox 并挂到笔记上。
// 单个附件失败不影响其余：邮件里常有一堆签名图与超大附件，
// 因为一个下载失败就整条笔记不保存，用户会丢掉正文。
func attachMailAttachments(acct MailAccount, uid uint32, n *Note, list []mailAttach) (int, int) {
	inbox := filepath.Join(filepath.Dir(store.path), "inbox")
	attached, failed := 0, 0
	for _, a := range list {
		data, name, err := downloadAttachment(acct, uid, a.Part)
		if err != nil {
			logf("mail: 附件下载失败 uid=%d part=%s: %v", uid, a.Part, err)
			failed++
			continue
		}
		safe := safeAttachmentName(name, a.Name)
		path, err := writeInboxFile(inbox, safe, data)
		if err != nil {
			logf("mail: 附件写入失败 %s: %v", safe, err)
			failed++
			continue
		}
		attachTo(n, attachmentFor(n.ID, path, safe, a.MIME, "mail", time.Now()))
		attached++
	}
	return attached, failed
}

// writeInboxFile 把字节写进 inbox，重名时追加序号。
// 用 os.CreateTemp 起手再改名：写到一半被杀不会在 inbox 里留下半截文件，
// 而 /file 与附件页会把它当成真附件展示出来。
func writeInboxFile(inbox, name string, data []byte) (string, error) {
	if err := os.MkdirAll(inbox, 0o700); err != nil {
		return "", err
	}
	tmp, err := os.CreateTemp(inbox, "mail-*.part")
	if err != nil {
		return "", err
	}
	tmpName := tmp.Name()
	cleanup := func() { _ = os.Remove(tmpName) }
	if _, err := tmp.Write(data); err != nil {
		_ = tmp.Close()
		cleanup()
		return "", err
	}
	if err := tmp.Close(); err != nil {
		cleanup()
		return "", err
	}
	final, err := availableInboxName(inbox, name)
	if err != nil {
		cleanup()
		return "", err
	}
	if err := os.Rename(tmpName, final); err != nil {
		cleanup()
		return "", err
	}
	return final, nil
}

// availableInboxName 找一个不冲突的文件名：「报告.pdf」→「报告 (2).pdf」。
func availableInboxName(inbox, name string) (string, error) {
	base := strings.TrimSuffix(name, filepath.Ext(name))
	ext := filepath.Ext(name)
	for i := 1; i <= 999; i++ {
		candidate := name
		if i > 1 {
			candidate = fmt.Sprintf("%s (%d)%s", base, i, ext)
		}
		path := filepath.Join(inbox, candidate)
		_, statErr := os.Lstat(path)
		if errors.Is(statErr, os.ErrNotExist) {
			return path, nil
		}
		// 其它错误（权限、路径过长）不能当作「名字可用」：继续循环会
		// 把真实原因换成「同名附件过多」。
		if statErr != nil {
			return "", statErr
		}
	}
	return "", errors.New("同名附件过多")
}

// markMailNoteID 把「这封邮件已存成哪条笔记」写回头缓存。
// 不写的话，重新打开 app（缓存重新加载）就又出现「添加到笔记」按钮，
// 用户只能重复点、重复建笔记。
func markMailNoteID(acct MailAccount, uid uint32, noteID string) {
	mailStateMu.Lock()
	defer mailStateMu.Unlock()
	cache := newMailCache(acctID(acct))
	st := cache.load()
	changed := false
	for i := range st.Headers {
		if st.Headers[i].UID == uid && st.Headers[i].NoteID != noteID {
			st.Headers[i].NoteID = noteID
			changed = true
			break
		}
	}
	if !changed {
		return
	}
	if err := cache.save(st); err != nil {
		logf("mail: 记下邮件与笔记的关联失败 uid=%d: %v", uid, err)
	}
}

// findMailNote 从笔记里反查这封邮件是不是已经存过。
//
// 为什么不能只靠邮件缓存里的 NoteID：缓存重建（UIDVALIDITY 变）或清缓存后就没了，
// 用户再点一次就会多出一条一模一样的笔记。所以笔记自己带 MailUID/MailAcct，
// 两个方向互相校验。旧版本存下的邮件笔记（MailUID 为空）用原文比对回填。
func findMailNote(acct MailAccount, uid uint32, raw string) *Note {
	acctKey := acctID(acct)
	for _, n := range store.snapshot() {
		if n.Source == "mail" && n.MailUID == uid && n.MailAcct == acctKey {
			return n
		}
	}
	for _, n := range store.snapshot() {
		if n.Source == "mail" && n.MailUID == 0 && n.RawText == raw {
			id := n.ID
			store.update(id, func(x *Note) {
				x.MailUID = uid
				x.MailAcct = acctKey
			})
			return store.get(id)
		}
	}
	return nil
}

// mailToNote 是主流程：读邮件 → 建笔记 → 拉附件 → 落库 → 进 AI 解析队列。
// 返回的 noteId 供前端跳转；前端拿到后调用既有的打开笔记入口即可。
func mailToNote(acct MailAccount, uid uint32) (mailToNoteResult, error) {
	if uid == 0 {
		return mailToNoteResult{}, errors.New("邮件编号无效")
	}
	detail, err := loadMessage(acct, uid)
	if err != nil {
		return mailToNoteResult{}, err
	}
	raw := noteBodyFromMail(detail)
	// 已经存过：直接返回那条笔记。用户重复点（网络慢、按钮没来得及变）时
	// 不能再建一条一模一样的。两个方向都查：邮件缓存里的 NoteID，以及笔记身上的 MailUID。
	if detail.NoteID != "" {
		if ex := store.get(detail.NoteID); ex != nil {
			// 旧版本存的笔记没有原文附件，趁这次访问补上（幂等）。
			ensureMailBodyText(ex, detail.Subject, raw)
			return mailToNoteResult{OK: true, NoteID: ex.ID, Title: ex.Title,
				Already: true}, nil
		}
	}
	if existing := findMailNote(acct, uid, raw); existing != nil {
		markMailNoteID(acct, uid, existing.ID)
		ensureMailBodyText(existing, detail.Subject, raw)
		return mailToNoteResult{OK: true, NoteID: existing.ID, Title: existing.Title,
			Already: true}, nil
	}
	n := &Note{
		ID:        newID(),
		CreatedAt: time.Now(),
		UpdatedAt: time.Now(),
		/* stQueued：邮件的价值全在「里面有没有要办的事」，直接落成仅原文
		   等于把解析工作丢给用户。用与其它笔记同一条解析链（本机模型会跑两段：
		   第一段提取标题/正文/要点，第二段专提取待办）。 */
		Status:   stQueued,
		Source:   "mail",
		Title:    noteTitleFromMail(detail.Subject),
		MailUID:  uid,
		MailAcct: acctID(acct),
	}
	n.Content = raw
	n.RawText = raw
	if strings.TrimSpace(detail.BodyText) == "" && len(detail.Attachments) == 0 {
		return mailToNoteResult{}, errors.New("这封邮件没有正文也没有附件")
	}

	/* 先把正文落成文本附件：它是这条笔记的「原始文件」。
	   AI 改写后的摘要存进 Content，原文只能靠这份附件找回。 */
	if err := attachMailBody(n, raw); err != nil {
		return mailToNoteResult{}, errors.New("原文保存失败：" + err.Error())
	}
	attached, failed := attachMailAttachments(acct, uid, n, detail.Attachments)
	if n.Content == "" && attached == 0 && len(n.Attachments) == 0 {
		return mailToNoteResult{}, errors.New("没有可保存的内容")
	}
	if attached > 0 && len(n.Attachments) > 0 && n.Attachments[0].Role != attachmentOriginal {
		// 没有正文文本（只有附件）时，第一条邮件附件当「原始附件」。
		n.Attachments[0].Role = attachmentOriginal
	}
	n.Error = ""
	store.add(n)
	select {
	case jobs <- n.ID:
	default:
		logf("mail: 解析队列已满，%s 停在排队中", n.ID)
	}
	markMailNoteID(acct, uid, n.ID)
	logf("mail: to-note uid=%d note=%s attachments=%d failed=%d", uid, n.ID, attached, failed)
	return mailToNoteResult{OK: true, NoteID: n.ID, Title: n.Title,
		Attached: attached, Failed: failed}, nil
}
