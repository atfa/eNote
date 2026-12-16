package main

// 邮件同步 / 列表 / 正文 / 附件的集成测试。
//
// 用 go-imap 自带的 imapmemserver 在进程内起一个真 IMAP 服务，往里 APPEND 真实 MIME 邮件，
// 再走 syncMailbox / listMail / loadMessage / downloadAttachment 这几条生产路径。
// 不注入替身：被测的正是「协议 + 解析 + 缓存」这条链。
//
// 覆盖点：
//  1. 增量同步：第一次拉全部，第二次不重复拉（fetched=0），新邮件只拉新的那封。
//  2. UIDVALIDITY 变化时整份重建。
//  3. 中文主题（RFC 2047）、GBK 正文（charset 转码）、附件计数。
//  4. 正文抽取：multipart/alternative 取 text/plain；只有 HTML 时转成可读文本。
//  5. 附件下载的字节与原文一致；附件名经过安全清洗。
//  6. 同步与读正文都不改服务器上的 \Seen（BODY.PEEK + 只读 SELECT）。

import (
	"bytes"
	"fmt"
	"net"
	"os"
	"strings"
	"testing"
	"time"

	"github.com/emersion/go-imap/v2"
	"github.com/emersion/go-imap/v2/imapserver"
	"github.com/emersion/go-imap/v2/imapserver/imapmemserver"
)

// testLiteral 是 Append 需要的 LiteralReader。
type testLiteral struct{ *bytes.Reader }

func (l testLiteral) Size() int64 { return int64(l.Reader.Len()) }

func newLiteral(b []byte) imap.LiteralReader { return testLiteral{bytes.NewReader(b)} }

// mailTestServer 是一个跑着 imapmemserver 的测试服务器，附带往收件箱塞邮件的能力。
type mailTestServer struct {
	t    *testing.T
	acct MailAccount
	user *imapmemserver.User
}

// startMailServerWithUser 起服务并把 User 句柄交给测试，便于直接 APPEND 邮件。
func startMailServerWithUser(t *testing.T) *mailTestServer {
	t.Helper()
	u := imapmemserver.NewUser("me@example.com", "auth-code")
	if err := u.Create("INBOX", nil); err != nil {
		t.Fatalf("创建收件箱失败：%v", err)
	}
	memServer := imapmemserver.New()
	memServer.AddUser(u)

	host, port := startServerFor(t, memServer)
	// 缓存与账号文件都放在临时目录里，各测试互不影响。
	dir := t.TempDir()
	inboxDir = dir + "/enote/inbox"
	if err := mkdirAllForTest(inboxDir); err != nil {
		t.Fatalf("建目录失败：%v", err)
	}
	prev := mailbox
	m, err := openMailStore()
	if err != nil {
		t.Fatalf("打开邮件存储失败：%v", err)
	}
	mailbox = m
	t.Cleanup(func() { mailbox = prev })

	acct := MailAccount{Host: host, Port: port, Security: "none",
		Username: "me@example.com", Password: "auth-code"}
	if err := m.save(acct); err != nil {
		t.Fatalf("保存账号失败：%v", err)
	}
	return &mailTestServer{t: t, acct: acct, user: u}
}

// appendMail 往收件箱追加一封邮件，返回它的 UID。
func (s *mailTestServer) appendMail(raw string, flags []imap.Flag) imap.UID {
	s.t.Helper()
	data, err := s.user.Append("INBOX", newLiteral([]byte(raw)), &imap.AppendOptions{
		Flags: flags, Time: time.Now(),
	})
	if err != nil {
		s.t.Fatalf("追加邮件失败：%v", err)
	}
	return data.UID
}

// plainMail 造一封最简单的纯文本邮件。
func plainMail(subject, body string) string {
	return "From: Sender <sender@example.com>\r\n" +
		"To: me@example.com\r\n" +
		"Subject: " + subject + "\r\n" +
		"Date: Mon, 15 Dec 2026 10:00:00 +0800\r\n" +
		"Message-ID: <" + strings.ReplaceAll(subject, " ", "-") + "@example.com>\r\n" +
		"MIME-Version: 1.0\r\n" +
		"Content-Type: text/plain; charset=utf-8\r\n" +
		"Content-Transfer-Encoding: 8bit\r\n" +
		"\r\n" + body + "\r\n"
}

func TestMailSyncIncremental(t *testing.T) {
	s := startMailServerWithUser(t)
	s.appendMail(plainMail("first", "第一封"), nil)
	s.appendMail(plainMail("second", "第二封"), nil)

	res, err := syncMailbox(s.acct)
	if err != nil {
		t.Fatalf("首次同步失败：%v", err)
	}
	if res.Fetched != 2 || res.Total != 2 {
		t.Fatalf("首次同步应拉 2 封，得到 fetched=%d total=%d", res.Fetched, res.Total)
	}

	// 第二次没有新邮件：fetched 必须为 0，且不重建。
	res2, err := syncMailbox(s.acct)
	if err != nil {
		t.Fatalf("二次同步失败：%v", err)
	}
	if res2.Fetched != 0 || res2.Rebuilt {
		t.Errorf("没有新邮件时应 fetched=0 rebuilt=false，得到 fetched=%d rebuilt=%v",
			res2.Fetched, res2.Rebuilt)
	}

	// 追加一封：只拉这一封。
	s.appendMail(plainMail("third", "第三封"), nil)
	res3, err := syncMailbox(s.acct)
	if err != nil {
		t.Fatalf("三次同步失败：%v", err)
	}
	if res3.Fetched != 1 || res3.Total != 3 {
		t.Errorf("增量应只拉 1 封、总数 3，得到 fetched=%d total=%d", res3.Fetched, res3.Total)
	}
}

func TestMailListNewestFirst(t *testing.T) {
	s := startMailServerWithUser(t)
	s.appendMail(plainMail("older", "早"), nil)
	s.appendMail(plainMail("newer", "晚"), nil)
	if _, err := syncMailbox(s.acct); err != nil {
		t.Fatalf("同步失败：%v", err)
	}
	res := listMail(s.acct, 0, 50)
	if !res.OK || len(res.Items) != 2 {
		t.Fatalf("列表应有 2 封，得到 %+v", res)
	}
	if res.Items[0].Subject != "newer" {
		t.Errorf("最新一封应排在最前，得到 %q", res.Items[0].Subject)
	}
	if res.Items[0].From[0].Mailbox != "sender" {
		t.Errorf("发件人解析错误：%+v", res.Items[0].From)
	}
}

func TestMailListPagination(t *testing.T) {
	s := startMailServerWithUser(t)
	for _, sub := range []string{"m1", "m2", "m3"} {
		s.appendMail(plainMail(sub, "正文"), nil)
	}
	if _, err := syncMailbox(s.acct); err != nil {
		t.Fatalf("同步失败：%v", err)
	}
	first := listMail(s.acct, 0, 2)
	if len(first.Items) != 2 || !first.HasMore {
		t.Fatalf("第一页应 2 封且有更多，得到 %+v", first)
	}
	before := first.Items[len(first.Items)-1].UID
	second := listMail(s.acct, before, 2)
	if len(second.Items) != 1 {
		t.Fatalf("第二页应剩 1 封，得到 %d", len(second.Items))
	}
	if second.Items[0].UID >= before {
		t.Errorf("第二页的 UID 应小于游标 %d，得到 %d", before, second.Items[0].UID)
	}
}

func TestMailSyncRebuildsOnUIDValidityChange(t *testing.T) {
	s := startMailServerWithUser(t)
	s.appendMail(plainMail("keep", "内容"), nil)
	if _, err := syncMailbox(s.acct); err != nil {
		t.Fatalf("同步失败：%v", err)
	}
	// 直接把缓存里的 UIDVALIDITY 改成一个别的值，模拟服务器重建邮箱。
	cache := newMailCache(acctID(s.acct))
	st := cache.load()
	st.UIDValidity = st.UIDValidity + 1
	if err := cache.save(st); err != nil {
		t.Fatalf("改缓存失败：%v", err)
	}
	res, err := syncMailbox(s.acct)
	if err != nil {
		t.Fatalf("重建同步失败：%v", err)
	}
	if !res.Rebuilt {
		t.Errorf("UIDVALIDITY 变了应标记 rebuilt，得到 %+v", res)
	}
	if res.Total != 1 {
		t.Errorf("重建后应重新拉到 1 封，得到 %d", res.Total)
	}
}

func TestMailDetailPlainBody(t *testing.T) {
	s := startMailServerWithUser(t)
	uid := s.appendMail(plainMail("正文测试", "第一行\n第二行"), nil)
	if _, err := syncMailbox(s.acct); err != nil {
		t.Fatalf("同步失败：%v", err)
	}
	detail, err := loadMessage(s.acct, uint32(uid))
	if err != nil {
		t.Fatalf("读正文失败：%v", err)
	}
	if detail.BodyKind != "plain" {
		t.Errorf("正文类型应为 plain，得到 %q", detail.BodyKind)
	}
	if !strings.Contains(detail.BodyText, "第一行") || !strings.Contains(detail.BodyText, "第二行") {
		t.Errorf("正文内容不对：%q", detail.BodyText)
	}
}

func TestMailDetailPrefersPlainInAlternative(t *testing.T) {
	s := startMailServerWithUser(t)
	raw := "From: A <a@example.com>\r\n" +
		"To: me@example.com\r\n" +
		"Subject: =?UTF-8?B?5Lit5paH5Li76aKY?=\r\n" +
		"Date: Mon, 15 Dec 2026 10:00:00 +0800\r\n" +
		"MIME-Version: 1.0\r\n" +
		"Content-Type: multipart/alternative; boundary=BB\r\n" +
		"\r\n" +
		"--BB\r\n" +
		"Content-Type: text/plain; charset=utf-8\r\n" +
		"\r\n" +
		"纯文本版本\r\n" +
		"--BB\r\n" +
		"Content-Type: text/html; charset=utf-8\r\n" +
		"\r\n" +
		"<p>HTML 版本</p>\r\n" +
		"--BB--\r\n"
	uid := s.appendMail(raw, nil)
	if _, err := syncMailbox(s.acct); err != nil {
		t.Fatalf("同步失败：%v", err)
	}
	detail, err := loadMessage(s.acct, uint32(uid))
	if err != nil {
		t.Fatalf("读正文失败：%v", err)
	}
	if detail.BodyKind != "plain" || !strings.Contains(detail.BodyText, "纯文本版本") {
		t.Errorf("应优先取 text/plain，得到 kind=%q body=%q", detail.BodyKind, detail.BodyText)
	}
	// 中文主题必须解成可读文本，不能留着 =?UTF-8?B?...
	if !strings.Contains(detail.Subject, "中文主题") {
		t.Errorf("RFC 2047 主题没解开：%q", detail.Subject)
	}
}

func TestMailDetailHTMLOnlyBecomesText(t *testing.T) {
	s := startMailServerWithUser(t)
	raw := "From: A <a@example.com>\r\n" +
		"To: me@example.com\r\n" +
		"Subject: html only\r\n" +
		"Date: Mon, 15 Dec 2026 10:00:00 +0800\r\n" +
		"MIME-Version: 1.0\r\n" +
		"Content-Type: text/html; charset=utf-8\r\n" +
		"\r\n" +
		"<html><head><style>p{color:red}</style></head><body>" +
		"<p>第一段</p><p>第二段</p><ul><li>项目一</li></ul>" +
		"<a href=\"https://example.com/x\">链接</a>" +
		"<script>alert(1)</script></body></html>\r\n"
	uid := s.appendMail(raw, nil)
	if _, err := syncMailbox(s.acct); err != nil {
		t.Fatalf("同步失败：%v", err)
	}
	detail, err := loadMessage(s.acct, uint32(uid))
	if err != nil {
		t.Fatalf("读正文失败：%v", err)
	}
	if detail.BodyKind != "html-text" {
		t.Errorf("HTML 邮件应标成 html-text，得到 %q", detail.BodyKind)
	}
	body := detail.BodyText
	for _, want := range []string{"第一段", "第二段", "· 项目一", "https://example.com/x"} {
		if !strings.Contains(body, want) {
			t.Errorf("转出的文本缺 %q：\n%s", want, body)
		}
	}
	for _, ban := range []string{"alert(1)", "color:red", "<p>", "<script"} {
		if strings.Contains(body, ban) {
			t.Errorf("转出的文本里不该有 %q：\n%s", ban, body)
		}
	}
}

func TestMailAttachmentDownload(t *testing.T) {
	s := startMailServerWithUser(t)
	payload := "attachment-bytes-\x00\x01\x02"
	raw := "From: A <a@example.com>\r\n" +
		"To: me@example.com\r\n" +
		"Subject: with attachment\r\n" +
		"Date: Mon, 15 Dec 2026 10:00:00 +0800\r\n" +
		"MIME-Version: 1.0\r\n" +
		"Content-Type: multipart/mixed; boundary=MM\r\n" +
		"\r\n" +
		"--MM\r\n" +
		"Content-Type: text/plain; charset=utf-8\r\n" +
		"\r\n" +
		"正文\r\n" +
		"--MM\r\n" +
		"Content-Type: application/octet-stream; name=\"../evil name.bin\"\r\n" +
		"Content-Disposition: attachment; filename=\"../evil name.bin\"\r\n" +
		"Content-Transfer-Encoding: base64\r\n" +
		"\r\n" +
		base64Of(payload) + "\r\n" +
		"--MM--\r\n"
	uid := s.appendMail(raw, nil)
	if _, err := syncMailbox(s.acct); err != nil {
		t.Fatalf("同步失败：%v", err)
	}
	detail, err := loadMessage(s.acct, uint32(uid))
	if err != nil {
		t.Fatalf("读正文失败：%v", err)
	}
	if len(detail.Attachments) != 1 {
		t.Fatalf("应有 1 个附件，得到 %d（%+v）", len(detail.Attachments), detail.Attachments)
	}
	att := detail.Attachments[0]
	// 文件名里的 ../ 与空格必须被清洗：它会被写进 Download 目录。
	if strings.Contains(att.Name, "..") || strings.Contains(att.Name, "/") {
		t.Errorf("附件名没清洗：%q", att.Name)
	}

	data, name, err := downloadAttachment(s.acct, uint32(uid), att.Part)
	if err != nil {
		t.Fatalf("下载附件失败：%v", err)
	}
	if string(data) != payload {
		t.Errorf("附件字节不一致：得到 %q，期望 %q", string(data), payload)
	}
	if name != att.Name {
		t.Errorf("下载返回的名字 %q 与列表里的 %q 不一致", name, att.Name)
	}
}

func TestMailSyncDoesNotMarkSeen(t *testing.T) {
	s := startMailServerWithUser(t)
	uid := s.appendMail(plainMail("unread", "不该被标成已读"), nil)
	if _, err := syncMailbox(s.acct); err != nil {
		t.Fatalf("同步失败：%v", err)
	}
	if _, err := loadMessage(s.acct, uint32(uid)); err != nil {
		t.Fatalf("读正文失败：%v", err)
	}

	// 直接用客户端查旗标：读列表与读正文都不该让服务器把邮件标成 \Seen。
	if s.seenOnServer(uid) {
		t.Errorf("读正文把邮件标成了 \\Seen：BODY.PEEK 或只读 SELECT 失效了")
	}
}

// 用户打开一封未读邮件后，服务器的旗标与本地缓存都要变成已读。
// 只改本地等于没改：换个客户端看到的还是未读。
func TestMailMarkReadSetsSeen(t *testing.T) {
	s := startMailServerWithUser(t)
	uid := s.appendMail(plainMail("unread", "点开以后变已读"), nil)
	if _, err := syncMailbox(s.acct); err != nil {
		t.Fatalf("同步失败：%v", err)
	}
	if mailSeenCached(s.acct, uint32(uid)) {
		t.Fatalf("同步后应是未读")
	}

	if err := markMailRead(s.acct, uint32(uid)); err != nil {
		t.Fatalf("标已读失败：%v", err)
	}
	if !s.seenOnServer(uid) {
		t.Errorf("服务器上的 \\Seen 没加上：STORE 没发出去或 SELECT 是只读的")
	}
	if !mailSeenCached(s.acct, uint32(uid)) {
		t.Errorf("本地缓存里的旗标没跟着改，未读点会留到下次同步")
	}
	// 已读的邮件再调一次是幂等的：前端重开同一封不应报错。
	if err := markMailRead(s.acct, uint32(uid)); err != nil {
		t.Errorf("重复标已读报错：%v", err)
	}
}

// seenOnServer 开一条独立连接读一封邮件在服务器上的旗标。
// 断言要看服务器：本地缓存自己说了不算。
func (s *mailTestServer) seenOnServer(uid imap.UID) bool {
	s.t.Helper()
	c, err := dialIMAP(s.acct)
	if err != nil {
		s.t.Fatalf("连接失败：%v", err)
	}
	defer c.Close()
	if err := c.Login(s.acct.Username, s.acct.Password).Wait(); err != nil {
		s.t.Fatalf("登录失败：%v", err)
	}
	if _, err := c.Select("INBOX", &imap.SelectOptions{ReadOnly: true}).Wait(); err != nil {
		s.t.Fatalf("SELECT 失败：%v", err)
	}
	uidSet := imap.UIDSet{}
	uidSet.AddNum(uid)
	bufs, err := c.Fetch(uidSet, &imap.FetchOptions{UID: true, Flags: true}).Collect()
	if err != nil {
		s.t.Fatalf("取旗标失败：%v", err)
	}
	if len(bufs) != 1 {
		s.t.Fatalf("应取回 1 封，得到 %d", len(bufs))
	}
	for _, f := range bufs[0].Flags {
		if strings.EqualFold(string(f), string(imap.FlagSeen)) {
			return true
		}
	}
	return false
}

func base64Of(s string) string {
	const alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
	var b strings.Builder
	src := []byte(s)
	for i := 0; i < len(src); i += 3 {
		var chunk [3]byte
		n := copy(chunk[:], src[i:])
		b.WriteByte(alphabet[chunk[0]>>2])
		b.WriteByte(alphabet[(chunk[0]&0x03)<<4|chunk[1]>>4])
		if n > 1 {
			b.WriteByte(alphabet[(chunk[1]&0x0f)<<2|chunk[2]>>6])
		} else {
			b.WriteByte('=')
		}
		if n > 2 {
			b.WriteByte(alphabet[chunk[2]&0x3f])
		} else {
			b.WriteByte('=')
		}
	}
	return b.String()
}

// startServerFor 起一个挂指定 memserver 的 IMAP 服务，返回主机与端口。
func startServerFor(t *testing.T, memServer *imapmemserver.Server) (string, int) {
	t.Helper()
	ln, err := netListen(t)
	if err != nil {
		t.Fatalf("监听失败：%v", err)
	}
	opts := &imapserver.Options{
		NewSession: func(*imapserver.Conn) (imapserver.Session, *imapserver.GreetingData, error) {
			return memServer.NewSession(), nil, nil
		},
		InsecureAuth: true,
		Caps:         imap.CapSet{imap.CapIMAP4rev1: {}},
	}
	srv := imapserver.New(opts)
	go func() { _ = srv.Serve(ln) }()
	t.Cleanup(func() { _ = srv.Close() })
	return splitHostPort(t, ln.Addr().String())
}

// 避免测试文件互相依赖：这两个小工具各自定义一份，读起来比跨文件引用清楚。
func netListen(t *testing.T) (net.Listener, error) {
	t.Helper()
	return net.Listen("tcp", "127.0.0.1:0")
}

func splitHostPort(t *testing.T, addr string) (string, int) {
	t.Helper()
	host, portStr, err := net.SplitHostPort(addr)
	if err != nil {
		t.Fatalf("拆分地址失败：%v", err)
	}
	port := 0
	if _, err := fmt.Sscanf(portStr, "%d", &port); err != nil {
		t.Fatalf("端口解析失败：%v", err)
	}
	return host, port
}

func mkdirAllForTest(dir string) error { return os.MkdirAll(dir, 0o700) }

// 中文邮件的常见形态：charset=GB2312 + base64。
// 早期版本拿 BODYSTRUCTURE 的 MediaType()（只有 "text/plain"）去推 charset，
// 参数里的 GB2312 被丢掉，正文一律按 UTF-8 解，整封显示成乱码。
func TestMailDetailGB2312Base64Body(t *testing.T) {
	s := startMailServerWithUser(t)
	// "通知内容" 的 GB2312 字节
	gb := []byte{0xCD, 0xA8, 0xD6, 0xAA, 0xC4, 0xDA, 0xC8, 0xDD}
	raw := "From: A <a@example.com>\r\n" +
		"To: me@example.com\r\n" +
		"Subject: gb2312\r\n" +
		"Date: Mon, 15 Dec 2026 10:00:00 +0800\r\n" +
		"MIME-Version: 1.0\r\n" +
		"Content-Type: text/plain; charset=GB2312\r\n" +
		"Content-Transfer-Encoding: base64\r\n" +
		"\r\n" +
		base64OfBytes(gb) + "\r\n"
	uid := s.appendMail(raw, nil)
	if _, err := syncMailbox(s.acct); err != nil {
		t.Fatalf("同步失败：%v", err)
	}
	detail, err := loadMessage(s.acct, uint32(uid))
	if err != nil {
		t.Fatalf("读正文失败：%v", err)
	}
	if !strings.Contains(detail.BodyText, "通知内容") {
		t.Errorf("GB2312 正文没解对：%q", detail.BodyText)
	}
}

// 同一封邮件在 multipart/alternative 里同时给 GB2312 的 plain 与 html：
// 两个 part 各自按自己的 charset 解，不能被前一个 part 的结果影响。
func TestMailDetailGB2312InAlternative(t *testing.T) {
	s := startMailServerWithUser(t)
	gb := []byte{0xCD, 0xA8, 0xD6, 0xAA, 0xC4, 0xDA, 0xC8, 0xDD}
	raw := "From: A <a@example.com>\r\n" +
		"To: me@example.com\r\n" +
		"Subject: gb2312 alt\r\n" +
		"Date: Mon, 15 Dec 2026 10:00:00 +0800\r\n" +
		"MIME-Version: 1.0\r\n" +
		"Content-Type: multipart/alternative; boundary=GG\r\n" +
		"\r\n" +
		"--GG\r\n" +
		"Content-Type: text/plain; charset=GB2312\r\n" +
		"Content-Transfer-Encoding: base64\r\n" +
		"\r\n" +
		base64OfBytes(gb) + "\r\n" +
		"--GG\r\n" +
		"Content-Type: text/html; charset=GB2312\r\n" +
		"Content-Transfer-Encoding: base64\r\n" +
		"\r\n" +
		base64OfBytes(gb) + "\r\n" +
		"--GG--\r\n"
	uid := s.appendMail(raw, nil)
	if _, err := syncMailbox(s.acct); err != nil {
		t.Fatalf("同步失败：%v", err)
	}
	detail, err := loadMessage(s.acct, uint32(uid))
	if err != nil {
		t.Fatalf("读正文失败：%v", err)
	}
	if detail.BodyKind != "plain" {
		t.Errorf("应取 text/plain，得到 %q", detail.BodyKind)
	}
	if !strings.Contains(detail.BodyText, "通知内容") {
		t.Errorf("GB2312 正文没解对：%q", detail.BodyText)
	}
}

func base64OfBytes(b []byte) string { return base64Of(string(b)) }

// 正文缓存要带版本号：解码逻辑改了之后，旧缓存不能继续被当成命中，
// 否则升级后用户看到的还是上一版写下的结果（GB2312 乱码修复曾因此看上去没生效）。
func TestMailBodyCacheVersionInvalidatesOld(t *testing.T) {
	s := startMailServerWithUser(t)
	uid := s.appendMail(plainMail("cache", "缓存版本"), nil)
	if _, err := syncMailbox(s.acct); err != nil {
		t.Fatalf("同步失败：%v", err)
	}
	if _, err := loadMessage(s.acct, uint32(uid)); err != nil {
		t.Fatalf("首次读正文失败：%v", err)
	}
	cache := newMailCache(acctID(s.acct))
	if _, ok := readCachedDetail(cache, uint32(uid)); !ok {
		t.Fatalf("写下的缓存应能读到")
	}
	// 把盘上的版本号改成上一版，读缓存必须当未命中。
	old := cachedDetail{Version: mailBodyCacheVersion - 1, BodyText: "旧结果", BodyKind: "plain"}
	if err := writeJSONAtomic(cache.msgPath(uint32(uid)), old); err != nil {
		t.Fatalf("改写缓存失败：%v", err)
	}
	if _, ok := readCachedDetail(cache, uint32(uid)); ok {
		t.Errorf("版本号不一致的缓存仍被当成命中，升级后看不到修复结果")
	}
	// 重新读正文应重新抓取并写回当前版本。
	detail, err := loadMessage(s.acct, uint32(uid))
	if err != nil {
		t.Fatalf("重读正文失败：%v", err)
	}
	if !strings.Contains(detail.BodyText, "缓存版本") {
		t.Errorf("重读后正文不对：%q", detail.BodyText)
	}
	if d, ok := readCachedDetail(cache, uint32(uid)); !ok || d.Version != mailBodyCacheVersion {
		t.Errorf("重读后应写回当前版本，得到 ok=%v version=%d", ok, d.Version)
	}
}

// 「添加到笔记」：正文与附件都要落成一条笔记。
// 断言四件事：笔记存在、标题取邮件主题、正文含发件人与原文、附件文件真在盘上且被引用。
func TestMailToNote(t *testing.T) {
	s := startMailServerWithUser(t)
	newTestNoteStore(t)
	payload := "attached-report-bytes"
	raw := "From: 科研管理部 <sr@example.com>\r\n" +
		"To: me@example.com\r\n" +
		"Subject: =?UTF-8?B?5YWz5LqO5byA5bGV56eR56CU5rS75Yqo55qE6YCa55+l?=\r\n" +
		"Date: Mon, 15 Dec 2026 10:00:00 +0800\r\n" +
		"MIME-Version: 1.0\r\n" +
		"Content-Type: multipart/mixed; boundary=TT\r\n" +
		"\r\n" +
		"--TT\r\n" +
		"Content-Type: text/plain; charset=utf-8\r\n" +
		"\r\n" +
		"各位老师好，请查收附件。\r\n" +
		"--TT\r\n" +
		"Content-Type: application/pdf; name=\"report.pdf\"\r\n" +
		"Content-Disposition: attachment; filename=\"report.pdf\"\r\n" +
		"Content-Transfer-Encoding: base64\r\n" +
		"\r\n" +
		base64Of(payload) + "\r\n" +
		"--TT--\r\n"
	uid := s.appendMail(raw, nil)
	if _, err := syncMailbox(s.acct); err != nil {
		t.Fatalf("同步失败：%v", err)
	}

	res, err := mailToNote(s.acct, uint32(uid))
	if err != nil {
		t.Fatalf("存成笔记失败：%v", err)
	}
	if !res.OK || res.NoteID == "" {
		t.Fatalf("回包不对：%+v", res)
	}
	if res.Attached != 1 || res.Failed != 0 {
		t.Errorf("附件应 1 成功 0 失败，得到 %d/%d", res.Attached, res.Failed)
	}

	n := store.get(res.NoteID)
	if n == nil {
		t.Fatalf("笔记没落库：%s", res.NoteID)
	}
	if n.Source != "mail" {
		t.Errorf("笔记来源应为 mail，得到 %q", n.Source)
	}
	// 邮件笔记必须进 AI 解析队列：落成 stRaw 等于让用户自己从正文里找待办。
	if n.Status != stQueued {
		t.Errorf("存成笔记后应排队等 AI 解析（stQueued），得到 %q", n.Status)
	}
	if !strings.Contains(n.Title, "关于开展科研活动的通知") {
		t.Errorf("标题应取邮件主题，得到 %q", n.Title)
	}
	if !strings.Contains(n.Content, "各位老师好") {
		t.Errorf("正文缺邮件原文：%q", n.Content)
	}
	if !strings.Contains(n.Content, "发件人：") {
		t.Errorf("正文应保留发件人：%q", n.Content)
	}
	// 两个附件：邮件原文 .txt（原始文件）+ 邮件自带的 report.pdf
	if len(n.Attachments) != 2 {
		t.Fatalf("应挂 2 个附件（原文 + 附件），得到 %d", len(n.Attachments))
	}
	var att, body *Attachment
	for i := range n.Attachments {
		if n.Attachments[i].Name == "report.pdf" {
			att = &n.Attachments[i]
		}
		if strings.HasSuffix(n.Attachments[i].Name, ".txt") {
			body = &n.Attachments[i]
		}
	}
	if att == nil {
		t.Fatalf("附件名不对：%+v", n.Attachments)
	}
	data, err := os.ReadFile(att.Path)
	if err != nil {
		t.Fatalf("附件文件不在盘上：%v", err)
	}
	if string(data) != payload {
		t.Errorf("附件字节不一致：%q", string(data))
	}
	// 正文原文必须落成附件：邮箱清空后用户仍能找到原文（不只是 AI 摘要）。
	if body == nil {
		t.Fatalf("缺少邮件正文的原文附件：%+v", n.Attachments)
	}
	if body.Role != attachmentOriginal || attachmentKind(*body) != "text" {
		t.Errorf("原文附件应为原始文本：role=%q kind=%q", body.Role, attachmentKind(*body))
	}
	rawBytes, err := os.ReadFile(body.Path)
	if err != nil {
		t.Fatalf("原文附件不在盘上：%v", err)
	}
	if !strings.Contains(string(rawBytes), "各位老师好") || !strings.Contains(string(rawBytes), "发件人：") {
		t.Errorf("原文附件内容不完整：%q", string(rawBytes))
	}
}

// 同一封邮件重复存成笔记时，附件文件名要自动避让，不能覆盖前一条笔记的附件。
func TestMailToNoteIsIdempotent(t *testing.T) {
	s := startMailServerWithUser(t)
	newTestNoteStore(t)
	raw := "From: A <a@example.com>\r\n" +
		"To: me@example.com\r\n" +
		"Subject: twice\r\n" +
		"Date: Mon, 15 Dec 2026 10:00:00 +0800\r\n" +
		"MIME-Version: 1.0\r\n" +
		"Content-Type: multipart/mixed; boundary=UU\r\n" +
		"\r\n" +
		"--UU\r\n" +
		"Content-Type: text/plain; charset=utf-8\r\n" +
		"\r\n" +
		"正文\r\n" +
		"--UU\r\n" +
		"Content-Type: application/octet-stream; name=\"same.bin\"\r\n" +
		"Content-Disposition: attachment; filename=\"same.bin\"\r\n" +
		"Content-Transfer-Encoding: base64\r\n" +
		"\r\n" +
		base64Of("payload") + "\r\n" +
		"--UU--\r\n"
	uid := s.appendMail(raw, nil)
	if _, err := syncMailbox(s.acct); err != nil {
		t.Fatalf("同步失败：%v", err)
	}
	first, err := mailToNote(s.acct, uint32(uid))
	if err != nil {
		t.Fatalf("第一次保存失败：%v", err)
	}
	// 重复点（网络慢、按钮还没变灰）不能再建一条：同一条邮件只能对应一条笔记，
	// 否则附件会被复制成两份，笔记页也会出现两条内容一样的记录。
	second, err := mailToNote(s.acct, uint32(uid))
	if err != nil {
		t.Fatalf("第二次保存失败：%v", err)
	}
	if second.NoteID != first.NoteID || !second.Already {
		t.Errorf("重复保存应返回同一条笔记并标记 already：first=%s second=%s already=%v",
			first.NoteID, second.NoteID, second.Already)
	}
	if n := len(store.snapshot()); n != 1 {
		t.Errorf("重复保存后笔记数应为 1，得到 %d", n)
	}
	n := store.get(first.NoteID)
	if n == nil || len(n.Attachments) != 2 {
		t.Fatalf("笔记或附件不完整")
	}
	for _, a := range n.Attachments {
		if _, err := os.Stat(a.Path); err != nil {
			t.Errorf("附件文件不在盘上：%v", err)
		}
	}
	// 关联要落盘：重新加载邮件缓存后仍然知道这封邮件已存成哪条笔记，
	// 否则重开 app 又会给出「添加到笔记」按钮。
	st := newMailCache(acctID(s.acct)).load()
	found := false
	for _, h := range st.Headers {
		if h.UID == uint32(uid) {
			found = h.NoteID == first.NoteID
		}
	}
	if !found {
		t.Errorf("邮件缓存里没记下 noteId，重开 app 会重复提供「添加到笔记」")
	}
}

// 已有笔记（旧版本没写 MailUID）在再次点时应当按原文找回，
// 不重复建笔记；同时把 MailUID 回填，之后缓存清空也能查到。
func TestMailToNoteFindsExistingNote(t *testing.T) {
	s := startMailServerWithUser(t)
	newTestNoteStore(t)
	uid := s.appendMail(plainMail("dedupe", "正文内容"), nil)
	if _, err := syncMailbox(s.acct); err != nil {
		t.Fatalf("同步失败：%v", err)
	}
	first, err := mailToNote(s.acct, uint32(uid))
	if err != nil {
		t.Fatalf("首次保存失败：%v", err)
	}
	// 模拟旧数据：把 MailUID/MailAcct 清掉，并把邮件缓存里的 NoteID 也清掉。
	store.update(first.NoteID, func(n *Note) { n.MailUID = 0; n.MailAcct = "" })
	mailStateMu.Lock()
	cache := newMailCache(acctID(s.acct))
	st := cache.load()
	for i := range st.Headers {
		if st.Headers[i].UID == uint32(uid) {
			st.Headers[i].NoteID = ""
		}
	}
	if err := cache.save(st); err != nil {
		mailStateMu.Unlock()
		t.Fatalf("清 NoteID 失败：%v", err)
	}
	mailStateMu.Unlock()

	again, err := mailToNote(s.acct, uint32(uid))
	if err != nil {
		t.Fatalf("二次保存失败：%v", err)
	}
	if again.NoteID != first.NoteID || !again.Already {
		t.Errorf("应找回已有笔记而不是新建：first=%s second=%s already=%v",
			first.NoteID, again.NoteID, again.Already)
	}
	if n := len(store.snapshot()); n != 1 {
		t.Errorf("笔记数应为 1，得到 %d", n)
	}
	if got := store.get(first.NoteID); got == nil || got.MailUID != uint32(uid) || got.MailAcct == "" {
		t.Errorf("旧笔记的 MailUID/MailAcct 没有回填：%+v", got)
	}
	// 反向记录写入后，邮件缓存里的 NoteID 也要补上。
	st2 := newMailCache(acctID(s.acct)).load()
	for _, h := range st2.Headers {
		if h.UID == uint32(uid) && h.NoteID != first.NoteID {
			t.Errorf("邮件缓存 NoteID 没回填：%q", h.NoteID)
		}
	}
}

// 旧版本保存的邮件笔记没有原文附件；再次打开/保存时要补上（幂等）。
func TestMailToNoteBackfillsBodyAttachment(t *testing.T) {
	s := startMailServerWithUser(t)
	newTestNoteStore(t)
	uid := s.appendMail(plainMail("backfill", "原始正文内容"), nil)
	if _, err := syncMailbox(s.acct); err != nil {
		t.Fatalf("同步失败：%v", err)
	}
	res, err := mailToNote(s.acct, uint32(uid))
	if err != nil {
		t.Fatalf("保存失败：%v", err)
	}
	// 模拟旧数据：删掉原文附件，只保留邮件本身（无附件）。
	store.update(res.NoteID, func(n *Note) {
		kept := n.Attachments[:0]
		for _, a := range n.Attachments {
			if !strings.HasSuffix(a.Name, ".txt") {
				kept = append(kept, a)
			}
		}
		n.Attachments = kept
	})
	if got := store.get(res.NoteID); len(got.Attachments) != 0 {
		t.Fatalf("清空原文附件失败：%d", len(got.Attachments))
	}
	again, err := mailToNote(s.acct, uint32(uid))
	if err != nil || !again.Already || again.NoteID != res.NoteID {
		t.Fatalf("再次保存应返回已有笔记：%+v err=%v", again, err)
	}
	n := store.get(res.NoteID)
	if n == nil || len(n.Attachments) != 1 || !strings.HasSuffix(n.Attachments[0].Name, ".txt") {
		t.Fatalf("没有补回原文附件：%+v", n)
	}
	data, err := os.ReadFile(n.Attachments[0].Path)
	if err != nil {
		t.Fatalf("原文附件不在盘上：%v", err)
	}
	if !strings.Contains(string(data), "原始正文内容") {
		t.Errorf("原文附件内容不对：%q", string(data))
	}
}
