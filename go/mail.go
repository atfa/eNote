package main

// 邮件（第一阶段：单账号 IMAP 的列表 / 正文 / 附件下载）。
//
// 凭据存在独立文件 enote/mail/account.json（0600），不进 settings.json：
// settings.json 会被 /api/export 的备份带出去，而邮箱授权码属于账号凭据，
// 与模型 API Key 同级但生命周期不同（换账号要连缓存一起清）。
//
// 稳定标识：acct = sha256(host|port|username) 的前 12 位。后续阶段的增量同步、
// 新邮件去重、待办提取都按 (acct, mailbox, uidValidity, uid) 定位一封邮件。

import (
	"crypto/sha256"
	"crypto/tls"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"mime"
	"net"
	"net/mail"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/emersion/go-imap/v2"
	"github.com/emersion/go-imap/v2/imapclient"
	"github.com/emersion/go-message/charset"
)

const (
	mailDirName       = "mail"
	mailAccountFile   = "account.json"
	mailDefaultPort   = 993
	mailDialTimeout   = 20 * time.Second
	mailCommandTimout = 30 * time.Second
	// mailProbeMailbox 是「测试连接」时 SELECT 的邮箱。空串表示只登录、不 SELECT：
	// 有些服务商在未启用 IMAP 时登录成功但 SELECT 报错，那时错误信息更有用。
	mailProbeMailbox = "INBOX"
)

// MailAccount 是 IMAP 单账号配置。Password 对 UI 只返回是否已设置，不回传原文。
type MailAccount struct {
	Host     string `json:"host"`
	Port     int    `json:"port"`
	Security string `json:"security"` // tls | starttls | none
	Username string `json:"username"`
	Password string `json:"password,omitempty"`
	FromName string `json:"fromName,omitempty"`
	// CheckedAt 是最近一次连接测试成功的时间，UI 用它显示「上次验证」。
	CheckedAt string `json:"checkedAt,omitempty"`
}

// mailConfigView 是回给前端的账号摘要：没有 Password 字段。
type mailConfigView struct {
	OK         bool   `json:"ok"`
	Configured bool   `json:"configured"`
	Host       string `json:"host"`
	Port       int    `json:"port"`
	Security   string `json:"security"`
	Username   string `json:"username"`
	FromName   string `json:"fromName"`
	HasSecret  bool   `json:"hasSecret"`
	CheckedAt  string `json:"checkedAt"`
	Error      string `json:"error,omitempty"`
}

type mailStore struct {
	mu      sync.Mutex
	dir     string
	account MailAccount
}

var mailbox *mailStore

func mailRoot() string { return filepath.Join(filepath.Dir(inboxDir), mailDirName) }

func openMailStore() (*mailStore, error) {
	dir := mailRoot()
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return nil, err
	}
	m := &mailStore{dir: dir}
	b, err := os.ReadFile(filepath.Join(dir, mailAccountFile))
	if err == nil && len(b) > 0 {
		if err := json.Unmarshal(b, &m.account); err != nil {
			logf("mail: %s 不是合法 JSON，按未配置处理：%v", mailAccountFile, err)
			m.account = MailAccount{}
		}
	} else if err != nil && !errors.Is(err, os.ErrNotExist) {
		return nil, err
	}
	m.account.normalize()
	return m, nil
}

func (a *MailAccount) normalize() {
	a.Host = strings.TrimSpace(a.Host)
	a.Username = strings.TrimSpace(a.Username)
	a.FromName = strings.TrimSpace(a.FromName)
	switch a.Security {
	case "tls", "starttls", "none":
	default:
		a.Security = "tls"
	}
	if a.Port <= 0 || a.Port > 65535 {
		a.Port = mailDefaultPort
		if a.Security == "starttls" {
			a.Port = 143
		}
	}
}

// configured 表示「有主机、用户名和授权码」——三项缺一就不能连接。
func (a MailAccount) configured() bool {
	return a.Host != "" && a.Username != "" && a.Password != ""
}

func (m *mailStore) snapshot() MailAccount {
	m.mu.Lock()
	defer m.mu.Unlock()
	return m.account
}

func (m *mailStore) view() mailConfigView {
	a := m.snapshot()
	return mailConfigView{OK: true, Configured: a.configured(), Host: a.Host, Port: a.Port,
		Security: a.Security, Username: a.Username, FromName: a.FromName,
		HasSecret: a.Password != "", CheckedAt: a.CheckedAt}
}

// save 保留旧密码：前端不回传授权码，patch 里没有 password 时沿用已存的。
func (m *mailStore) save(next MailAccount) error {
	next.normalize()
	if next.Password == "" {
		next.Password = m.snapshot().Password
	}
	m.mu.Lock()
	prev := m.account
	m.account = next
	err := writeJSONAtomic(filepath.Join(m.dir, mailAccountFile), next)
	if err != nil {
		m.account = prev
	}
	m.mu.Unlock()
	if err != nil {
		return err
	}
	logf("mail: account saved host=%s port=%d user=%s", next.Host, next.Port, next.Username)
	hub.broadcast("mail")
	return nil
}

func (m *mailStore) markChecked(at time.Time) {
	m.mu.Lock()
	m.account.CheckedAt = at.Format("2006-01-02 15:04:05")
	m.mu.Unlock()
	if err := writeJSONAtomic(filepath.Join(m.dir, mailAccountFile), m.snapshot()); err != nil {
		logf("mail: 保存验证时间失败：%v", err)
	}
}

// clear 清除账号与它名下的缓存目录。换邮箱或授权码泄露时走这里：
// 只删 account.json 不够，缓存里还留着上一账号的邮件头与正文。
func (m *mailStore) clear() error {
	m.mu.Lock()
	prev := m.account
	m.account = MailAccount{}
	m.mu.Unlock()
	if err := os.Remove(filepath.Join(m.dir, mailAccountFile)); err != nil && !errors.Is(err, os.ErrNotExist) {
		m.mu.Lock()
		m.account = prev
		m.mu.Unlock()
		return err
	}
	entries, err := os.ReadDir(m.dir)
	if err != nil {
		return err
	}
	for _, e := range entries {
		if !e.IsDir() {
			continue
		}
		if err := os.RemoveAll(filepath.Join(m.dir, e.Name())); err != nil {
			return err
		}
	}
	logf("mail: account cleared, caches removed")
	hub.broadcast("mail")
	return nil
}

// acctID 是账号的稳定标识。改主机、端口或用户名就是另一个账号，缓存必须跟着换。
func acctID(a MailAccount) string {
	sum := sha256.Sum256([]byte(a.Host + "|" + strconv.Itoa(a.Port) + "|" + a.Username))
	return hex.EncodeToString(sum[:])[:12]
}

// dialIMAP 建立连接。三条路径对应三种服务商配置：
// 993 + TLS（主流）、143 + STARTTLS（老服务商）、无加密（自建内网，只在本机调试时用）。
func dialIMAP(a MailAccount) (*imapclient.Client, error) {
	addr := net.JoinHostPort(a.Host, strconv.Itoa(a.Port))
	opts := &imapclient.Options{
		TLSConfig: &tls.Config{ServerName: a.Host, MinVersion: tls.VersionTLS12},
		Dialer:    &net.Dialer{Timeout: mailDialTimeout},
		// 主题与发件人名是 RFC 2047 编码字（=?UTF-8?B?...?= / =?GBK?B?...?=）。
		// 不给 WordDecoder 配 CharsetReader 时 GBK 那类会原样显示成乱码。
		WordDecoder: &mime.WordDecoder{CharsetReader: charset.Reader},
	}
	switch a.Security {
	case "starttls":
		return imapclient.DialStartTLS(addr, opts)
	case "none":
		return imapclient.DialInsecure(addr, opts)
	default:
		return imapclient.DialTLS(addr, opts)
	}
}

// mailProbe 是「测试连接」的完整路径：连接 → 登录 → SELECT 收件箱。
// 只读 SELECT：探测不改变服务器上任何邮件的已读状态。
func mailProbe(a MailAccount) error {
	c, err := dialIMAP(a)
	if err != nil {
		return fmt.Errorf("连接 %s:%d 失败：%w", a.Host, a.Port, err)
	}
	defer c.Close()
	if err := c.Login(a.Username, a.Password).Wait(); err != nil {
		return fmt.Errorf("登录失败：%w", err)
	}
	sel, err := c.Select(mailProbeMailbox, &imap.SelectOptions{ReadOnly: true}).Wait()
	if err != nil {
		return fmt.Errorf("打开收件箱失败：%w", err)
	}
	logf("mail: probe ok host=%s messages=%d uidValidity=%d", a.Host, sel.NumMessages, sel.UIDValidity)
	return nil
}

// validMailAddress 只用于发件人显示名的兜底解析，不参与协议。
func validMailAddress(s string) (*mail.Address, error) {
	return mail.ParseAddress(s)
}
