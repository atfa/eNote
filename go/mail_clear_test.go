package main

// 邮件账号清除的集成测试：clear 必须连缓存目录一起删，否则换账号后
// 上一账号的邮件头与正文还留在盘上。
//
// 走真实的 openMailStore / save / clear 与临时目录，不注入替身。

import (
	"os"
	"path/filepath"
	"testing"
)

func TestMailClearRemovesAccountAndCaches(t *testing.T) {
	m := newTestMailStore(t)
	if err := m.save(MailAccount{Host: "imap.example.com", Port: 993, Security: "tls",
		Username: "me@example.com", Password: "x"}); err != nil {
		t.Fatalf("保存失败：%v", err)
	}

	// 造一份缓存目录，模拟第一阶段之后的 state.json 与正文缓存。
	acct := acctID(m.snapshot())
	cacheDir := filepath.Join(m.dir, acct)
	if err := os.MkdirAll(filepath.Join(cacheDir, "msg"), 0o700); err != nil {
		t.Fatalf("建缓存目录失败：%v", err)
	}
	if err := os.WriteFile(filepath.Join(cacheDir, "state.json"), []byte(`{"mailbox":"INBOX"}`), 0o600); err != nil {
		t.Fatalf("写缓存失败：%v", err)
	}

	if err := m.clear(); err != nil {
		t.Fatalf("清除失败：%v", err)
	}

	if view := m.view(); view.Configured || view.HasSecret || view.Host != "" {
		t.Errorf("清除后视图还有账号信息：%+v", view)
	}
	if _, err := os.Stat(filepath.Join(m.dir, mailAccountFile)); !os.IsNotExist(err) {
		t.Errorf("account.json 还在盘上（err=%v）", err)
	}
	if _, err := os.Stat(cacheDir); !os.IsNotExist(err) {
		t.Errorf("缓存目录还在盘上（err=%v）", err)
	}
	// 清除后再读一次：进程重启后也不能从盘上把账号读回来。
	again, err := openMailStore()
	if err != nil {
		t.Fatalf("重开存储失败：%v", err)
	}
	if again.snapshot().configured() {
		t.Errorf("重开后账号又出现了：%+v", again.snapshot())
	}
}

func TestMailClearWithoutAccountIsNoop(t *testing.T) {
	m := newTestMailStore(t)
	if err := m.clear(); err != nil {
		t.Fatalf("未配置时清除失败：%v", err)
	}
	if m.view().Configured {
		t.Errorf("空存储清除后变成已配置")
	}
}
