package main

// 邮件账号配置的集成测试：起一个进程内的 IMAP 服务（go-imap 自带的 imapmemserver），
// 用真实的 dialIMAP / mailProbe / mailStore 走完整条路径，不注入替身。
//
// 覆盖点：
// 1. 保存 → 读取：授权码不回传给前端，再次保存时留空沿用旧值。
// 2. 连接测试：正确的账号密码成功，错误密码返回可读错误。
// 3. acctID 只由 host|port|username 决定，改任一项就是另一个账号（缓存要跟着换）。
// 4. 落盘位置在 enote/mail/account.json，权限 0600。

import (
	"net"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"github.com/emersion/go-imap/v2"
	"github.com/emersion/go-imap/v2/imapserver"
	"github.com/emersion/go-imap/v2/imapserver/imapmemserver"
)

// startTestIMAP 起一个明文 IMAP 服务（DialInsecure 路径），返回主机与端口。
// 明文是为了不引入自签证书：本测试验的是「登录 + SELECT」这条业务路径，
// TLS 握手本身由 crypto/tls 与 DialTLS 负责，不在这里重复验证。
func startTestIMAP(t *testing.T, user, pass string) (string, int) {
	t.Helper()
	memServer := imapmemserver.New()
	u := imapmemserver.NewUser(user, pass)
	if err := u.Create("INBOX", nil); err != nil {
		t.Fatalf("创建收件箱失败：%v", err)
	}
	memServer.AddUser(u)

	opts := &imapserver.Options{
		NewSession: func(*imapserver.Conn) (imapserver.Session, *imapserver.GreetingData, error) {
			return memServer.NewSession(), nil, nil
		},
		InsecureAuth: true,
		Caps:         imap.CapSet{imap.CapIMAP4rev1: {}},
	}
	srv := imapserver.New(opts)
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("监听失败：%v", err)
	}
	go func() { _ = srv.Serve(ln) }()
	t.Cleanup(func() { _ = srv.Close() })
	addr := ln.Addr().(*net.TCPAddr)
	return "127.0.0.1", addr.Port
}

// newTestMailStore 在临时目录里建一个 mailStore，并把全局 mailbox 指过去。
func newTestMailStore(t *testing.T) *mailStore {
	t.Helper()
	dir := t.TempDir()
	inboxDir = filepath.Join(dir, "enote", "inbox")
	if err := os.MkdirAll(inboxDir, 0o700); err != nil {
		t.Fatalf("建目录失败：%v", err)
	}
	prev := mailbox
	m, err := openMailStore()
	if err != nil {
		t.Fatalf("打开邮件存储失败：%v", err)
	}
	mailbox = m
	t.Cleanup(func() { mailbox = prev })
	return m
}

// newTestNoteStore 在临时目录里开一个笔记存储，并把全局 store 指过去。
// 邮件 → 笔记的用例要真的落库：被测的正是「写进去之后能不能读回来」。
func newTestNoteStore(t *testing.T) *Store {
	t.Helper()
	dir := t.TempDir()
	prev := store
	s, err := openStore(dir)
	if err != nil {
		t.Fatalf("打开笔记存储失败：%v", err)
	}
	store = s
	t.Cleanup(func() { store = prev })
	return s
}

func TestMailAccountSaveKeepsSecret(t *testing.T) {
	m := newTestMailStore(t)

	acct := MailAccount{Host: "imap.example.com", Port: 993, Security: "tls",
		Username: "me@example.com", Password: "auth-code", FromName: "我"}
	if err := m.save(acct); err != nil {
		t.Fatalf("保存失败：%v", err)
	}

	// 第二次保存不带 password：必须沿用旧值，否则用户改个端口就把授权码弄丢了。
	next := m.snapshot()
	next.Port = 143
	next.Security = "starttls"
	next.Password = ""
	if err := m.save(next); err != nil {
		t.Fatalf("二次保存失败：%v", err)
	}
	got := m.snapshot()
	if got.Password != "auth-code" {
		t.Errorf("留空保存后授权码被清空了：%q", got.Password)
	}
	if got.Port != 143 || got.Security != "starttls" {
		t.Errorf("端口/加密方式没写进去：port=%d security=%s", got.Port, got.Security)
	}

	// 回给前端的视图不能带授权码原文。
	view := m.view()
	if !view.Configured || !view.HasSecret {
		t.Errorf("视图状态不对：configured=%v hasSecret=%v", view.Configured, view.HasSecret)
	}
	if strings.Contains(mailDebugJSON(view), "auth-code") {
		t.Errorf("账号视图里出现了授权码原文：%s", mailDebugJSON(view))
	}
}

func TestMailAccountFileMode(t *testing.T) {
	m := newTestMailStore(t)
	if err := m.save(MailAccount{Host: "imap.example.com", Port: 993, Security: "tls",
		Username: "me@example.com", Password: "x"}); err != nil {
		t.Fatalf("保存失败：%v", err)
	}
	path := filepath.Join(m.dir, mailAccountFile)
	st, err := os.Stat(path)
	if err != nil {
		t.Fatalf("账号文件没落盘：%v", err)
	}
	if mode := st.Mode().Perm(); mode != 0o600 {
		t.Errorf("账号文件权限 = %o，期望 600（凭据不能被同组/其他用户读到）", mode)
	}
}

func TestMailAcctIDTracksConnectionIdentity(t *testing.T) {
	base := MailAccount{Host: "imap.example.com", Port: 993, Username: "me@example.com"}
	id := acctID(base)
	if len(id) != 12 {
		t.Errorf("acctID 长度 = %d，期望 12", len(id))
	}
	if acctID(base) != id {
		t.Errorf("同一账号两次 acctID 不一致")
	}
	for _, changed := range []MailAccount{
		{Host: "imap.other.com", Port: 993, Username: "me@example.com"},
		{Host: "imap.example.com", Port: 143, Username: "me@example.com"},
		{Host: "imap.example.com", Port: 993, Username: "you@example.com"},
	} {
		if acctID(changed) == id {
			t.Errorf("%+v 与基准账号算出同一个 acctID，缓存会串", changed)
		}
	}
}

func TestMailProbeAgainstMemoryServer(t *testing.T) {
	host, port := startTestIMAP(t, "me@example.com", "auth-code")
	good := MailAccount{Host: host, Port: port, Security: "none",
		Username: "me@example.com", Password: "auth-code"}
	if err := mailProbe(good); err != nil {
		t.Fatalf("正确账号的探测失败：%v", err)
	}

	bad := good
	bad.Password = "wrong"
	err := mailProbe(bad)
	if err == nil {
		t.Fatalf("错误密码居然登录成功")
	}
	if !strings.Contains(err.Error(), "登录失败") {
		t.Errorf("错误密码的提示不够具体：%v", err)
	}
}

func TestMailProbeReportsConnectionFailure(t *testing.T) {
	// 关掉的端口：连接阶段就失败，错误信息要带主机与端口，用户才知道改哪一栏。
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("监听失败：%v", err)
	}
	port := ln.Addr().(*net.TCPAddr).Port
	_ = ln.Close()

	acct := MailAccount{Host: "127.0.0.1", Port: port, Security: "none",
		Username: "me@example.com", Password: "x"}
	err = mailProbe(acct)
	if err == nil {
		t.Fatalf("端口已关闭，探测却成功")
	}
	if !strings.Contains(err.Error(), "连接") {
		t.Errorf("连接失败的提示不对：%v", err)
	}
}
