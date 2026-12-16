package main

// 邮件同步：把收件箱的邮件头拉进本地缓存，正文与附件按需取。
//
// 第一阶段的范围：
//   - 只同步 INBOX，增量按 UID 递增，UIDVALIDITY 变了就整份重建。
//   - 列表读本地缓存，分页也在本地做，不重复打服务器。
//   - 正文与附件用 BODY.PEEK[part]，只取 BODYSTRUCTURE 定位到的那几个 part。
//     PEEK 保证「取正文」这一步不改服务器上的 \Seen：同步与下载附件都会读正文，
//     它们不该顺手把整箱邮件标成已读。用户真正打开一封邮件时，标已读由
//     markMailRead 显式发一次 STORE 完成。
//
// 缓存分两层：state.json 存 mailbox 状态与邮件头，msg/<uid>.json 存正文。
// 两者都在 enote/mail/<acct>/ 下，清除账号时整个目录一起删。

import (
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"sync"
	"time"

	"github.com/emersion/go-imap/v2"
	"github.com/emersion/go-imap/v2/imapclient"
)

const (
	mailMailbox      = "INBOX"
	mailSyncBatch    = 200 // 一次同步最多取多少封新邮件的头
	mailListPage     = 50  // 列表默认一页条数
	mailListPageMax  = 200
	mailHeaderFetchN = 200
)

// mailHeader 是一封邮件在列表里需要的全部字段。存盘时一并保留，
// 列表与后续的待办提取都读它，不需要再连服务器。
type mailHeader struct {
	UID         uint32        `json:"uid"`
	Subject     string        `json:"subject"`
	From        []addressView `json:"from,omitempty"`
	To          []addressView `json:"to,omitempty"`
	Date        string        `json:"date,omitempty"` // RFC3339，UTC
	DateText    string        `json:"dateText,omitempty"`
	Seen        bool          `json:"seen"`
	Size        int64         `json:"size,omitempty"`
	MessageID   string        `json:"messageId,omitempty"`
	HasAttach   bool          `json:"hasAttach,omitempty"`
	AttachCount int           `json:"attachCount,omitempty"`
	// NoteID 是「这封邮件已经存成哪条笔记」。它为空的才给「添加到笔记」按钮；
	// 非空时按钮变灰并改为「打开笔记」。存盘后重新打开 app 仍然有效。
	NoteID string `json:"noteId,omitempty"`
}

// mailState 是每个账号一份的同步状态。
type mailState struct {
	Account     string       `json:"account"`
	Mailbox     string       `json:"mailbox"`
	UIDValidity uint32       `json:"uidValidity"`
	UIDNext     uint32       `json:"uidNext"`
	NumMessages uint32       `json:"numMessages"`
	SyncedAt    string       `json:"syncedAt"`
	Headers     []mailHeader `json:"headers"`
}

type mailCache struct {
	mu   sync.Mutex
	acct string
	dir  string
}

var mailStateMu sync.Mutex

func newMailCache(acct string) *mailCache {
	return &mailCache{acct: acct, dir: filepath.Join(mailRoot(), acct)}
}

func (c *mailCache) statePath() string { return filepath.Join(c.dir, "state.json") }
func (c *mailCache) msgDir() string    { return filepath.Join(c.dir, "msg") }
func (c *mailCache) msgPath(uid uint32) string {
	return filepath.Join(c.msgDir(), fmt.Sprintf("%d.json", uid))
}

func (c *mailCache) load() mailState {
	var st mailState
	b, err := os.ReadFile(c.statePath())
	if err == nil && len(b) > 0 {
		if err := json.Unmarshal(b, &st); err != nil {
			logf("mail: %s 损坏，按空缓存处理：%v", c.statePath(), err)
			return mailState{Account: c.acct, Mailbox: mailMailbox}
		}
	}
	st.Account = c.acct
	if st.Mailbox == "" {
		st.Mailbox = mailMailbox
	}
	return st
}

func (c *mailCache) save(st mailState) error {
	if err := os.MkdirAll(c.dir, 0o700); err != nil {
		return err
	}
	return writeJSONAtomic(c.statePath(), st)
}

// reset 丢掉整个缓存目录：UIDVALIDITY 变了、或者换了账号时调用。
func (c *mailCache) reset() error {
	if err := os.RemoveAll(c.dir); err != nil {
		return err
	}
	return os.MkdirAll(c.dir, 0o700)
}

// sortHeaders 按 UID 倒序：新邮件在前。UID 是单调递增的，比日期更可靠
// （服务器的 Date 头可以是任意值，甚至为未来时间）。
func sortHeaders(list []mailHeader) {
	sort.SliceStable(list, func(i, j int) bool { return list[i].UID > list[j].UID })
}

// mergeHeaders 把新取到的头合并进缓存：同 UID 覆盖（旗标可能变了），其余保留。
func mergeHeaders(old, fresh []mailHeader) []mailHeader {
	byUID := make(map[uint32]mailHeader, len(old)+len(fresh))
	for _, h := range old {
		byUID[h.UID] = h
	}
	for _, h := range fresh {
		// NoteID 是本地状态，服务端不知道它：合并时不能把它冲掉。
		if prev, ok := byUID[h.UID]; ok && h.NoteID == "" {
			h.NoteID = prev.NoteID
		}
		byUID[h.UID] = h
	}
	out := make([]mailHeader, 0, len(byUID))
	for _, h := range byUID {
		out = append(out, h)
	}
	sortHeaders(out)
	return out
}

// headerFromEnvelope 把 ENVELOPE + 旗标 + BODYSTRUCTURE 拼成缓存条目。
func headerFromEnvelope(uid imap.UID, env *imap.Envelope, flags []imap.Flag,
	size int64, bs imap.BodyStructure) mailHeader {
	h := mailHeader{UID: uint32(uid), Size: size}
	if env != nil {
		h.Subject = decodeHeaderText(env.Subject)
		h.MessageID = env.MessageID
		for _, a := range env.From {
			h.From = append(h.From, addressView{Name: decodeHeaderText(a.Name),
				Mailbox: a.Mailbox, Host: a.Host})
		}
		for _, a := range env.To {
			h.To = append(h.To, addressView{Name: decodeHeaderText(a.Name),
				Mailbox: a.Mailbox, Host: a.Host})
		}
		if !env.Date.IsZero() {
			h.Date = env.Date.UTC().Format(time.RFC3339)
			h.DateText = formatMailDate(env.Date)
		}
	}
	for _, f := range flags {
		if strings.EqualFold(string(f), string(imap.FlagSeen)) {
			h.Seen = true
		}
	}
	if bs != nil {
		for _, p := range partsFromStructure(bs) {
			if p.isAttachment() {
				h.AttachCount++
			}
		}
		h.HasAttach = h.AttachCount > 0
	}
	if h.Subject == "" {
		h.Subject = "（无主题）"
	}
	return h
}

// syncResult 是 /api/mail/sync 的回包。
type syncResult struct {
	OK      bool   `json:"ok"`
	Error   string `json:"error,omitempty"`
	Fetched int    `json:"fetched"`
	Total   int    `json:"total"`
	UIDNext uint32 `json:"uidNext"`
	Rebuilt bool   `json:"rebuilt,omitempty"`
}

// syncMailbox 是增量同步的主流程。调用方负责保证 mailbox 已配置。
//
// 步骤：
//  1. 连接 → 登录 → 只读 SELECT INBOX，拿 UIDVALIDITY / UIDNEXT。
//  2. UIDVALIDITY 与缓存不符（或缓存为空）→ 清缓存，从 1 全量重建。
//  3. 用 UID SEARCH 找 >= lastUID+1 的邮件，只取这些的头。
//  4. 合并进缓存并落盘。
//
// 只读 SELECT 与 PEEK 一起保证同步本身不改服务器上的已读状态；
// 标已读是用户打开邮件时的独立动作，见 markMailRead。
func syncMailbox(acct MailAccount) (syncResult, error) {
	acctID := acctID(acct)
	cache := newMailCache(acctID)

	c, err := dialIMAP(acct)
	if err != nil {
		return syncResult{}, fmt.Errorf("连接 %s:%d 失败：%w", acct.Host, acct.Port, err)
	}
	defer c.Close()
	if err := c.Login(acct.Username, acct.Password).Wait(); err != nil {
		return syncResult{}, fmt.Errorf("登录失败：%w", err)
	}
	sel, err := c.Select(mailMailbox, &imap.SelectOptions{ReadOnly: true}).Wait()
	if err != nil {
		return syncResult{}, fmt.Errorf("打开收件箱失败：%w", err)
	}

	mailStateMu.Lock()
	defer mailStateMu.Unlock()

	st := cache.load()
	rebuilt := false
	if st.UIDValidity != sel.UIDValidity || len(st.Headers) == 0 {
		if st.UIDValidity != 0 && st.UIDValidity != sel.UIDValidity {
			logf("mail: UIDVALIDITY %d → %d，重建缓存", st.UIDValidity, sel.UIDValidity)
		}
		if err := cache.reset(); err != nil {
			return syncResult{}, fmt.Errorf("清理缓存失败：%w", err)
		}
		st = mailState{Account: acctID, Mailbox: mailMailbox}
		rebuilt = true
	}

	from := uint32(1)
	for _, h := range st.Headers {
		if h.UID >= from {
			from = h.UID + 1
		}
	}
	if sel.UIDNext > 0 && from >= uint32(sel.UIDNext) {
		// 没有新邮件：只更新状态，不碰缓存内容。
		st.UIDNext = uint32(sel.UIDNext)
		st.NumMessages = sel.NumMessages
		st.SyncedAt = time.Now().Format("2006-01-02 15:04:05")
		if err := cache.save(st); err != nil {
			return syncResult{}, fmt.Errorf("写缓存失败：%w", err)
		}
		return syncResult{OK: true, Total: len(st.Headers), UIDNext: st.UIDNext,
			Rebuilt: rebuilt}, nil
	}

	fresh, err := fetchHeaders(c, from, mailSyncBatch)
	if err != nil {
		return syncResult{}, err
	}
	st.Headers = mergeHeaders(st.Headers, fresh)
	st.UIDValidity = sel.UIDValidity
	st.UIDNext = uint32(sel.UIDNext)
	st.NumMessages = sel.NumMessages
	st.SyncedAt = time.Now().Format("2006-01-02 15:04:05")
	if err := cache.save(st); err != nil {
		return syncResult{}, fmt.Errorf("写缓存失败：%w", err)
	}
	logf("mail: sync acct=%s from=%d fetched=%d total=%d", acctID, from, len(fresh), len(st.Headers))
	return syncResult{OK: true, Fetched: len(fresh), Total: len(st.Headers),
		UIDNext: st.UIDNext, Rebuilt: rebuilt}, nil
}

// fetchHeaders 取 UID >= from 的邮件头，最多 limit 封。
// 用 UID SEARCH 而不是 UID FETCH 全量：服务器只回 UID 列表，再按 UID 精确取，
// 避免把整个邮箱的 ENVELOPE 拉回来。
func fetchHeaders(c *imapclient.Client, from uint32, limit int) ([]mailHeader, error) {
	set := imap.UIDSet{}
	set.AddRange(imap.UID(from), 0)
	searchData, err := c.UIDSearch(&imap.SearchCriteria{
		UID: []imap.UIDSet{set},
	}, nil).Wait()
	if err != nil {
		return nil, fmt.Errorf("搜索新邮件失败：%w", err)
	}
	uids := searchData.AllUIDs()
	if len(uids) == 0 {
		return nil, nil
	}
	// UIDSearch 返回升序；取最后 limit 个是「最新的那批」。重建时则取最前面的。
	if len(uids) > limit {
		uids = uids[len(uids)-limit:]
	}
	uidSet := imap.UIDSet{}
	for _, u := range uids {
		uidSet.AddNum(u)
	}
	cmd := c.Fetch(uidSet, &imap.FetchOptions{
		UID:           true,
		Envelope:      true,
		Flags:         true,
		RFC822Size:    true,
		BodyStructure: &imap.FetchItemBodyStructure{Extended: true},
	})
	bufs, err := cmd.Collect()
	if err != nil {
		return nil, fmt.Errorf("取邮件头失败：%w", err)
	}
	out := make([]mailHeader, 0, len(bufs))
	for _, buf := range bufs {
		out = append(out, headerFromEnvelope(buf.UID, buf.Envelope, buf.Flags,
			buf.RFC822Size, buf.BodyStructure))
	}
	return out, nil
}

// markMailRead 把一封邮件标成已读：服务器加 \Seen，本地缓存跟上。
//
// 服务器在前、本地在后。服务器是唯一事实源：本地先改而服务器写失败时，
// 界面上未读点没了、服务器上还是未读，用户换个客户端看就是两套状态。
func markMailRead(acct MailAccount, uid uint32) error {
	if mailSeenCached(acct, uid) {
		return nil
	}
	if err := storeSeenFlag(acct, uid); err != nil {
		return err
	}
	markMailSeenLocal(acct, uid)
	return nil
}

// mailSeenCached 查本地缓存里这封邮件是否已读。
// 已读的邮件不再连服务器：同一封反复打开不该每次都走一次 IMAP 往返。
func mailSeenCached(acct MailAccount, uid uint32) bool {
	mailStateMu.Lock()
	defer mailStateMu.Unlock()
	for _, h := range newMailCache(acctID(acct)).load().Headers {
		if h.UID == uid {
			return h.Seen
		}
	}
	return false
}

// storeSeenFlag 用 UID STORE 给一封邮件加 \Seen。
// 这里的 SELECT 必须可写：只读（EXAMINE）下服务器会拒绝 STORE。
func storeSeenFlag(acct MailAccount, uid uint32) error {
	c, err := dialIMAP(acct)
	if err != nil {
		return fmt.Errorf("连接 %s:%d 失败：%w", acct.Host, acct.Port, err)
	}
	defer c.Close()
	if err := c.Login(acct.Username, acct.Password).Wait(); err != nil {
		return fmt.Errorf("登录失败：%w", err)
	}
	if _, err := c.Select(mailMailbox, nil).Wait(); err != nil {
		return fmt.Errorf("打开收件箱失败：%w", err)
	}
	uidSet := imap.UIDSet{}
	uidSet.AddNum(imap.UID(uid))
	cmd := c.Store(uidSet, &imap.StoreFlags{Op: imap.StoreFlagsAdd, Silent: true,
		Flags: []imap.Flag{imap.FlagSeen}}, nil)
	if err := cmd.Close(); err != nil {
		return fmt.Errorf("标已读失败：%w", err)
	}
	return nil
}

// markMailSeenLocal 改本地缓存里的旗标并落盘。打开邮件后不必等下一次同步，
// 列表上的未读点当场消失。
func markMailSeenLocal(acct MailAccount, uid uint32) {
	mailStateMu.Lock()
	defer mailStateMu.Unlock()
	cache := newMailCache(acctID(acct))
	st := cache.load()
	for i := range st.Headers {
		if st.Headers[i].UID != uid || st.Headers[i].Seen {
			continue
		}
		st.Headers[i].Seen = true
		if err := cache.save(st); err != nil {
			logf("mail: 回写已读旗标失败 uid=%d: %v", uid, err)
		}
		return
	}
}

// mailListResult 是 /api/mail/list 的回包。
type mailListResult struct {
	OK       bool         `json:"ok"`
	Error    string       `json:"error,omitempty"`
	Items    []mailHeader `json:"items"`
	Total    int          `json:"total"`
	HasMore  bool         `json:"hasMore"`
	SyncedAt string       `json:"syncedAt,omitempty"`
}

// listMail 读本地缓存分页。before 是「上一页最后一封的 UID」，空表示第一页。
func listMail(acct MailAccount, before uint32, limit int) mailListResult {
	if limit <= 0 || limit > mailListPageMax {
		limit = mailListPage
	}
	cache := newMailCache(acctID(acct))
	st := cache.load()
	sortHeaders(st.Headers)
	items := st.Headers
	if before > 0 {
		filtered := make([]mailHeader, 0, len(items))
		for _, h := range items {
			if h.UID < before {
				filtered = append(filtered, h)
			}
		}
		items = filtered
	}
	total := len(items)
	if len(items) > limit {
		items = items[:limit]
	}
	// 笔记被删了就不再把邮件画成「已存笔记」：否则按钮指向一条不存在的记录。
	// 旧数据里邮件缓存没记下 NoteID 的，从笔记身上反查（MailUID）补上。
	items, changed := listNoteIDs(acct, items)
	if changed {
		mailStateMu.Lock()
		cache2 := newMailCache(acctID(acct))
		st2 := cache2.load()
		byUID := make(map[uint32]mailHeader, len(items))
		for _, h := range items {
			byUID[h.UID] = h
		}
		for i := range st2.Headers {
			if h, ok := byUID[st2.Headers[i].UID]; ok && h.NoteID != st2.Headers[i].NoteID {
				st2.Headers[i].NoteID = h.NoteID
			}
		}
		if err := cache2.save(st2); err != nil {
			logf("mail: 回写关联的 noteId 失败：%v", err)
		}
		mailStateMu.Unlock()
	}
	return mailListResult{OK: true, Items: items, Total: total,
		HasMore: total > len(items), SyncedAt: st.SyncedAt}
}

// listNoteIDs 清掉指向已删笔记的 NoteID，并用笔记的 MailUID 反查补上缺失的关联。
// 返回新切片与「是否有需要回写的变化」。只读快照不改原缓存，由调用方一次性落盘。
func listNoteIDs(acct MailAccount, items []mailHeader) ([]mailHeader, bool) {
	acctKey := acctID(acct)
	notes := store.snapshot()
	byMail := map[uint32]string{}
	for _, n := range notes {
		if n.Source == "mail" && n.MailUID != 0 && n.MailAcct == acctKey {
			byMail[n.MailUID] = n.ID
		}
	}
	out := make([]mailHeader, 0, len(items))
	changed := false
	for _, h := range items {
		orig := h.NoteID
		if h.NoteID != "" && store.get(h.NoteID) == nil {
			h.NoteID = ""
		}
		if h.NoteID == "" {
			if id, ok := byMail[h.UID]; ok {
				h.NoteID = id
			}
		}
		if h.NoteID != orig {
			changed = true
		}
		out = append(out, h)
	}
	return out, changed
}

// mailDetail 是 /api/mail/msg 的回包：正文 + 附件清单。
type mailDetail struct {
	OK          bool          `json:"ok"`
	Error       string        `json:"error,omitempty"`
	UID         uint32        `json:"uid"`
	Subject     string        `json:"subject"`
	From        []addressView `json:"from,omitempty"`
	To          []addressView `json:"to,omitempty"`
	DateText    string        `json:"dateText,omitempty"`
	BodyText    string        `json:"bodyText"`
	BodyKind    string        `json:"bodyKind"`
	Attachments []mailAttach  `json:"attachments,omitempty"`
	// NoteID 非空 = 已存成笔记（对应 mailHeader.NoteID）。
	NoteID string `json:"noteId,omitempty"`
}

// mailAttach 是附件在 UI 上的描述。Part 是 IMAP part 路径的字符串形式，
// 下载时原样回传给 /api/mail/att。
type mailAttach struct {
	Part string `json:"part"`
	Name string `json:"name"`
	MIME string `json:"mime"`
	Size int64  `json:"size"`
}

var errMailCachedMissing = errors.New("缓存里没有这封邮件，请先同步")

// loadMessage 取一封邮件的正文与附件清单。缓存命中就直接返回，
// 否则连服务器按 BODYSTRUCTURE 只取正文那几个 part。
func loadMessage(acct MailAccount, uid uint32) (mailDetail, error) {
	cache := newMailCache(acctID(acct))
	st := cache.load()
	var head *mailHeader
	for i := range st.Headers {
		if st.Headers[i].UID == uid {
			head = &st.Headers[i]
			break
		}
	}
	if head == nil {
		return mailDetail{}, errMailCachedMissing
	}

	detail := mailDetail{OK: true, UID: uid, Subject: head.Subject, From: head.From,
		To: head.To, DateText: head.DateText, NoteID: head.NoteID}
	if detail.NoteID != "" && store.get(detail.NoteID) == nil {
		detail.NoteID = ""
	}

	if cached, ok := readCachedDetail(cache, uid); ok {
		detail.BodyText = cached.BodyText
		detail.BodyKind = cached.BodyKind
		detail.Attachments = cached.Attachments
		resolveMailNoteID(acct, uid, &detail)
		return detail, nil
	}

	msg, parts, err := fetchBody(acct, uid)
	if err != nil {
		return mailDetail{}, err
	}
	detail.BodyText = msg.BodyText
	detail.BodyKind = msg.BodyKind
	for _, p := range parts {
		if !p.isAttachment() {
			continue
		}
		detail.Attachments = append(detail.Attachments, mailAttach{
			Part: partKey(p.Path), Name: p.Filename,
			MIME: firstNonEmpty(p.MediaType, guessMIMEByExt(p.Filename)),
			Size: int64(p.Size)})
	}
	resolveMailNoteID(acct, uid, &detail)
	writeCachedDetail(cache, uid, detail)
	return detail, nil
}

// resolveMailNoteID 在邮件缓存没记下 NoteID 时（旧数据、缓存重建）从笔记反查，
// 找到就补上并回写。不回写的话，打开邮件页依旧会显示「添加到笔记」，
// 点下去才由 mailToNote 的 findMailNote 绑定——那一步用户已经多等了一次。
func resolveMailNoteID(acct MailAccount, uid uint32, detail *mailDetail) {
	if store == nil {
		return
	}
	raw := noteBodyFromMail(*detail)
	if detail.NoteID != "" {
		if ex := store.get(detail.NoteID); ex != nil {
			// 旧版本存的笔记没有原文附件，打开邮件时顺手补上（幂等）。
			ensureMailBodyText(ex, detail.Subject, raw)
		}
		return
	}
	if ex := findMailNote(acct, uid, raw); ex != nil {
		detail.NoteID = ex.ID
		markMailNoteID(acct, uid, ex.ID)
		ensureMailBodyText(ex, detail.Subject, raw)
	}
}

// fetchBody 连服务器取正文 part，返回解析结果与完整 part 清单（附件清单由调用方筛）。
func fetchBody(acct MailAccount, uid uint32) (mailMessage, []mailPart, error) {
	c, err := dialIMAP(acct)
	if err != nil {
		return mailMessage{}, nil, fmt.Errorf("连接 %s:%d 失败：%w", acct.Host, acct.Port, err)
	}
	defer c.Close()
	if err := c.Login(acct.Username, acct.Password).Wait(); err != nil {
		return mailMessage{}, nil, fmt.Errorf("登录失败：%w", err)
	}
	if _, err := c.Select(mailMailbox, &imap.SelectOptions{ReadOnly: true}).Wait(); err != nil {
		return mailMessage{}, nil, fmt.Errorf("打开收件箱失败：%w", err)
	}

	uidSet := imap.UIDSet{}
	uidSet.AddNum(imap.UID(uid))
	bsBufs, err := c.Fetch(uidSet, &imap.FetchOptions{
		UID:           true,
		BodyStructure: &imap.FetchItemBodyStructure{Extended: true},
	}).Collect()
	if err != nil {
		return mailMessage{}, nil, fmt.Errorf("取邮件结构失败：%w", err)
	}
	if len(bsBufs) == 0 || bsBufs[0].BodyStructure == nil {
		return mailMessage{}, nil, errors.New("邮件结构为空")
	}
	parts := partsFromStructure(bsBufs[0].BodyStructure)

	// 只取正文 part：第一个 text/plain，没有则第一个 text/html。附件不在这里下载。
	var bodyPart *mailPart
	for i := range parts {
		if parts[i].isAttachment() {
			continue
		}
		if strings.HasPrefix(parts[i].MediaType, "text/plain") {
			bodyPart = &parts[i]
			break
		}
	}
	if bodyPart == nil {
		for i := range parts {
			if !parts[i].isAttachment() && strings.HasPrefix(parts[i].MediaType, "text/html") {
				bodyPart = &parts[i]
				break
			}
		}
	}
	partBytes := map[string][]byte{}
	if bodyPart != nil {
		raw, err := fetchPartBytes(c, uid, bodyPart.Path, bodyPart.Size)
		if err != nil {
			return mailMessage{}, nil, err
		}
		partBytes[partKey(bodyPart.Path)] = raw
	}
	msg := parseMailBody(partBytes, parts)
	return msg, parts, nil
}

// fetchPartBytes 用 BODY.PEEK[part] 取一个 part 的原始字节。
// PEEK 是关键：不带 PEEK 的 BODY[part] 会把邮件标成 \Seen，用户只是打开列表就全变已读。
func fetchPartBytes(c *imapclient.Client, uid uint32, path []int, size uint32) ([]byte, error) {
	uidSet := imap.UIDSet{}
	uidSet.AddNum(imap.UID(uid))
	section := &imap.FetchItemBodySection{Part: path, Peek: true}
	cmd := c.Fetch(uidSet, &imap.FetchOptions{UID: true, BodySection: []*imap.FetchItemBodySection{section}})
	var out []byte
	for {
		msg := cmd.Next()
		if msg == nil {
			break
		}
		buf, err := msg.Collect()
		if err != nil {
			_ = cmd.Close()
			return nil, fmt.Errorf("读取正文失败：%w", err)
		}
		for _, sec := range buf.BodySection {
			if len(out) >= mailMaxPartBytes {
				break
			}
			out = append(out, sec.Bytes...)
		}
	}
	if err := cmd.Close(); err != nil {
		return nil, fmt.Errorf("读取正文失败：%w", err)
	}
	if len(out) > mailMaxPartBytes {
		out = out[:mailMaxPartBytes]
	}
	return out, nil
}

// downloadAttachment 取一个附件的原始字节。上限 25 MB，超出直接报错而不是截断：
// 截断的附件比没有更糟，用户会以为文件坏了。
func downloadAttachment(acct MailAccount, uid uint32, partPath string) ([]byte, string, error) {
	path, err := parsePartKey(partPath)
	if err != nil {
		return nil, "", err
	}
	c, err := dialIMAP(acct)
	if err != nil {
		return nil, "", fmt.Errorf("连接 %s:%d 失败：%w", acct.Host, acct.Port, err)
	}
	defer c.Close()
	if err := c.Login(acct.Username, acct.Password).Wait(); err != nil {
		return nil, "", fmt.Errorf("登录失败：%w", err)
	}
	if _, err := c.Select(mailMailbox, &imap.SelectOptions{ReadOnly: true}).Wait(); err != nil {
		return nil, "", fmt.Errorf("打开收件箱失败：%w", err)
	}

	uidSet := imap.UIDSet{}
	uidSet.AddNum(imap.UID(uid))
	bsBufs, err := c.Fetch(uidSet, &imap.FetchOptions{
		UID:           true,
		BodyStructure: &imap.FetchItemBodyStructure{Extended: true},
	}).Collect()
	if err != nil {
		return nil, "", fmt.Errorf("取邮件结构失败：%w", err)
	}
	if len(bsBufs) == 0 || bsBufs[0].BodyStructure == nil {
		return nil, "", errors.New("邮件结构为空")
	}
	var target *mailPart
	for _, p := range partsFromStructure(bsBufs[0].BodyStructure) {
		if partKey(p.Path) == partKey(path) && p.isAttachment() {
			target = &p
			break
		}
	}
	if target == nil {
		return nil, "", errors.New("找不到这个附件")
	}
	if target.Size > mailAttachmentCap {
		return nil, "", fmt.Errorf("附件 %s 超过 %d MB 上限", target.Filename, mailAttachmentCap>>20)
	}

	raw, err := fetchPartBytes(c, uid, target.Path, target.Size)
	if err != nil {
		return nil, "", err
	}
	// 附件是二进制，只需要去传输编码（base64 / quoted-printable），不做 charset 转码。
	decoded := decodeTransfer(raw, target.Encoding)
	return decoded, target.Filename, nil
}

func parsePartKey(s string) ([]int, error) {
	if s == "" || s == "0" {
		return nil, nil
	}
	fields := strings.Split(s, ".")
	out := make([]int, 0, len(fields))
	for _, f := range fields {
		n := 0
		if _, err := fmt.Sscanf(f, "%d", &n); err != nil || n <= 0 {
			return nil, errors.New("附件编号无效")
		}
		out = append(out, n)
	}
	return out, nil
}

// mailBodyCacheVersion 是正文缓存的格式版本。解码逻辑一变就加一，
// 旧缓存直接作废 —— 否则用户升级后看到的还是上一版写下的结果，
// 修复看上去没生效（GB2312 乱码就是这样：正文缓存在盘上，改了代码也没用）。
const mailBodyCacheVersion = 2

// cachedDetail 是正文缓存的盘上形状。
type cachedDetail struct {
	Version     int          `json:"version"`
	BodyText    string       `json:"bodyText"`
	BodyKind    string       `json:"bodyKind"`
	Attachments []mailAttach `json:"attachments,omitempty"`
}

func readCachedDetail(cache *mailCache, uid uint32) (cachedDetail, bool) {
	var d cachedDetail
	b, err := os.ReadFile(cache.msgPath(uid))
	if err != nil || len(b) == 0 {
		return d, false
	}
	if err := json.Unmarshal(b, &d); err != nil {
		return d, false
	}
	// 旧版本写下的缓存直接当未命中：解码逻辑改了，旧结果可能是错的。
	if d.Version != mailBodyCacheVersion {
		return cachedDetail{}, false
	}
	return d, true
}

func writeCachedDetail(cache *mailCache, uid uint32, detail mailDetail) {
	if err := os.MkdirAll(cache.msgDir(), 0o700); err != nil {
		logf("mail: 建正文缓存目录失败：%v", err)
		return
	}
	d := cachedDetail{Version: mailBodyCacheVersion, BodyText: detail.BodyText,
		BodyKind: detail.BodyKind, Attachments: detail.Attachments}
	if err := writeJSONAtomic(cache.msgPath(uid), d); err != nil {
		logf("mail: 写正文缓存失败：%v", err)
	}
}
