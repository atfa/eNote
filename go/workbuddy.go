package main

import (
	"bufio"
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"mime"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"
)

// First pass: China, personal accounts and a single text model. Use plain
// HTTPS, and do not retry an upstream policy refusal with another identity.
const workBuddyOrigin = "https://copilot.tencent.com"
const workBuddyModel = "hy3"

var errWBNetwork = errors.New("无法连接 WorkBuddy 或请求超时")

var workBuddy = &wbProvider{
	origin: workBuddyOrigin,
	client: &http.Client{CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }},
}

type wbProvider struct {
	origin  string
	client  *http.Client
	mu      sync.Mutex
	attempt *wbAttempt
	message string
	epoch   uint64 // changes on login replacement or disconnect, not on refresh
}

type wbAttempt struct{ cancel context.CancelFunc }

type wbCredential struct {
	Access    string `json:"access"`
	Refresh   string `json:"refresh"`
	ExpiresAt int64  `json:"expiresAt"` // Unix milliseconds
	Domain    string `json:"domain"`
	UID       string `json:"uid"`
	Name      string `json:"name"`
	epoch     uint64
}

type wbToken struct {
	Access    string `json:"accessToken"`
	Refresh   string `json:"refreshToken"`
	ExpiresAt int64  `json:"expiresAt"`
	ExpiresIn int64  `json:"expiresIn"`
	Domain    string `json:"domain"`
}

func (t wbToken) apply(c wbCredential) (wbCredential, error) {
	if t.Access == "" {
		return c, errors.New("WorkBuddy 未返回访问凭据")
	}
	c.Access = t.Access
	if t.Refresh != "" {
		c.Refresh = t.Refresh
	}
	if t.Domain != "" {
		c.Domain = t.Domain
	}
	if c.Domain == "" {
		c.Domain = "copilot.tencent.com"
	}
	if c.Domain != "copilot.tencent.com" && c.Domain != "workbuddy.cn" && c.Domain != "www.workbuddy.cn" {
		return c, errors.New("此版本只支持 WorkBuddy 国内个人账号")
	}
	c.ExpiresAt = t.ExpiresAt
	if c.ExpiresAt > 0 && c.ExpiresAt < 1e12 {
		c.ExpiresAt *= 1000
	}
	if c.ExpiresAt <= 0 && t.ExpiresIn > 0 {
		c.ExpiresAt = time.Now().UnixMilli() + t.ExpiresIn*1000
	}
	return c, nil
}

func wbPath() (string, error) {
	if logDir == "" {
		return "", errors.New("应用存储尚未准备好")
	}
	return filepath.Join(logDir, "workbuddy_credentials.json"), nil
}

func wbLoad() (c wbCredential, err error) {
	path, err := wbPath()
	if err != nil {
		return c, err
	}
	b, err := os.ReadFile(path)
	if errors.Is(err, os.ErrNotExist) {
		return c, nil
	}
	if err != nil || json.Unmarshal(b, &c) != nil {
		return wbCredential{}, errors.New("无法读取本地 WorkBuddy 授权")
	}
	return c, nil
}

func wbSave(c wbCredential) error {
	path, err := wbPath()
	if err != nil {
		return err
	}
	f, err := os.CreateTemp(filepath.Dir(path), ".workbuddy-credentials-*")
	if err == nil {
		defer os.Remove(f.Name())
		err = json.NewEncoder(f).Encode(c)
		if closeErr := f.Close(); err == nil {
			err = closeErr
		}
		if err == nil {
			err = os.Rename(f.Name(), path)
		}
	}
	if err != nil {
		return errors.New("无法保存 WorkBuddy 授权")
	}
	return nil
}

func (p *wbProvider) request(ctx context.Context, method, path string, body []byte, accept string, headers http.Header) (*http.Response, error) {
	req, err := http.NewRequestWithContext(ctx, method, p.origin+path, bytes.NewReader(body))
	if err != nil {
		return nil, errors.New("无法构造 WorkBuddy 请求")
	}
	req.Header.Set("User-Agent", "eNote")
	req.Header.Set("Accept", accept)
	if body != nil {
		req.Header.Set("Content-Type", "application/json")
	}
	for name, values := range headers {
		req.Header[name] = values
	}
	resp, err := p.client.Do(req)
	if err != nil {
		return nil, errWBNetwork
	}
	return resp, nil
}

type wbError struct{ status, code int }

func (e wbError) Error() string {
	if e.status == http.StatusForbidden {
		return "WorkBuddy 拒绝此请求（HTTP 403）；请确认账号及服务通道权限"
	}
	return fmt.Sprintf("WorkBuddy 请求失败（HTTP %d，业务码 %d）", e.status, e.code)
}

func (p *wbProvider) api(ctx context.Context, method, path string, headers http.Header, out any) error {
	ctx, cancel := context.WithTimeout(ctx, 15*time.Second)
	defer cancel()
	var body []byte
	if method == http.MethodPost {
		body = []byte(`{}`)
	}
	resp, err := p.request(ctx, method, path, body, "application/json", headers)
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	var envelope struct {
		Code int             `json:"code"`
		Data json.RawMessage `json:"data"`
	}
	err = json.NewDecoder(io.LimitReader(resp.Body, 1<<20)).Decode(&envelope)
	if resp.StatusCode != http.StatusOK || envelope.Code != 0 {
		return wbError{resp.StatusCode, envelope.Code}
	}
	if err != nil {
		return errors.New("WorkBuddy 返回了无效响应")
	}
	if len(envelope.Data) == 0 {
		return nil
	}
	if json.Unmarshal(envelope.Data, out) != nil {
		return errors.New("无法读取 WorkBuddy 响应")
	}
	return nil
}

func wbLoginURL(raw string) bool {
	u, err := url.Parse(raw)
	return err == nil && u.Scheme == "https" && u.User == nil && u.Hostname() == "copilot.tencent.com" &&
		(u.Port() == "" || u.Port() == "443") && u.EscapedPath() == "/login"
}

func (p *wbProvider) start(ctx context.Context) (string, error) {
	p.mu.Lock()
	if p.attempt != nil {
		p.mu.Unlock()
		return "", errors.New("WorkBuddy 登录正在进行")
	}
	login, cancel := context.WithTimeout(context.Background(), 5*time.Minute)
	a := &wbAttempt{cancel}
	p.attempt, p.message = a, ""
	p.mu.Unlock()
	request, stop := context.WithCancel(login)
	defer stop()
	disarm := context.AfterFunc(ctx, stop)
	defer disarm()
	var state struct {
		State string `json:"state"`
		URL   string `json:"authUrl"`
	}
	headers := make(http.Header)
	for _, key := range []string{"X-No-Authorization", "X-No-User-Id", "X-No-Enterprise-Id", "X-No-Department-Info"} {
		headers.Set(key, "true")
	}
	err := p.api(request, "POST", "/v2/plugin/auth/state?platform=workbuddy", headers, &state)
	if err == nil && (state.State == "" || !wbLoginURL(state.URL)) {
		err = errors.New("WorkBuddy 未返回可信的登录页面")
	}
	if err != nil {
		p.finish(a, wbCredential{}, err)
		return "", err
	}
	if request.Err() != nil {
		err := errors.New("WorkBuddy 登录已取消")
		p.finish(a, wbCredential{}, err)
		return "", err
	}
	go func() {
		cred, err := p.complete(login, url.QueryEscape(state.State))
		p.finish(a, cred, err)
	}()
	return state.URL, nil
}

func (p *wbProvider) complete(ctx context.Context, state string) (wbCredential, error) {
	var token wbToken
	if err := wbPoll(ctx, 11217, func() (bool, error) {
		token = wbToken{}
		err := p.api(ctx, "GET", "/v2/plugin/auth/token?state="+state, nil, &token)
		return token.Access != "", err
	}); err != nil {
		return wbCredential{}, err
	}
	c, err := token.apply(wbCredential{})
	if err != nil {
		return c, err
	}
	var account struct {
		UID        string `json:"uid"`
		Nickname   string `json:"nickname"`
		Enterprise string `json:"enterpriseId"`
	}
	headers := c.headers()
	headers.Del("X-User-Id")
	headers.Set("X-No-User-Id", "true")
	headers.Set("X-No-Enterprise-Id", "true")
	if err := wbPoll(ctx, 12151, func() (bool, error) {
		err := p.api(ctx, "GET", "/v2/plugin/account", headers, &account)
		return account.UID != "", err
	}); err != nil {
		return c, err
	}
	if account.Enterprise != "" {
		return c, errors.New("此版本只支持 WorkBuddy 国内个人账号")
	}
	c.UID, c.Name = account.UID, account.Nickname
	return c, nil
}

func wbPoll(ctx context.Context, pending int, check func() (bool, error)) error {
	for ctx.Err() == nil {
		ready, err := check()
		if ready && err == nil && ctx.Err() == nil {
			return nil
		}
		if err != nil && ctx.Err() == nil && !wbRetryPoll(err, pending) {
			return err
		}
		select {
		case <-ctx.Done():
		case <-time.After(2 * time.Second):
		}
	}
	return errors.New("WorkBuddy 登录已超时或取消，请重试")
}

func wbRetryPoll(err error, pending int) bool {
	if errors.Is(err, errWBNetwork) {
		return true
	}
	var e wbError
	if !errors.As(err, &e) {
		return false
	}
	switch e.status {
	case 401, 403:
		return false
	case 408, 429, 500, 502, 503, 504:
		return true
	}
	return e.code == pending
}

func (p *wbProvider) finish(a *wbAttempt, c wbCredential, err error) {
	defer a.cancel()
	p.mu.Lock()
	defer p.mu.Unlock()
	if p.attempt != a {
		return
	}
	p.attempt = nil
	if err == nil {
		err = wbSave(c)
	}
	if err != nil {
		p.message = err.Error()
	} else {
		p.epoch++
	}
}

func (p *wbProvider) cancelLocked() {
	if p.attempt != nil {
		p.attempt.cancel()
		p.attempt = nil
	}
	p.message = ""
}

// Disconnect only affects eNote. Do not revoke an account-wide session.
func (p *wbProvider) disconnect() error {
	p.mu.Lock()
	defer p.mu.Unlock()
	p.cancelLocked()
	path, err := wbPath()
	if err != nil {
		return err
	}
	if err := os.Remove(path); err != nil && !errors.Is(err, os.ErrNotExist) {
		return errors.New("无法删除本地 WorkBuddy 授权")
	}
	p.epoch++
	return nil
}

func (c wbCredential) headers() http.Header {
	h := make(http.Header)
	h.Set("Authorization", "Bearer "+c.Access)
	h.Set("X-User-Id", c.UID)
	h.Set("X-Domain", c.Domain)
	return h
}

// Serialize refreshes so two requests cannot spend the same rotating token.
func (p *wbProvider) credential(ctx context.Context, rejected *wbCredential) (wbCredential, error) {
	p.mu.Lock()
	defer p.mu.Unlock()
	if err := ctx.Err(); err != nil {
		return wbCredential{}, errors.New("WorkBuddy 请求超时或已取消")
	}
	if rejected != nil && rejected.epoch != p.epoch {
		return wbCredential{}, errors.New("WorkBuddy 账号已变更，请重新发起请求")
	}
	c, err := wbLoad()
	if err != nil {
		return c, err
	}
	if c.Access == "" {
		return c, errors.New("请先在设置中连接 WorkBuddy")
	}
	c.epoch = p.epoch
	now := time.Now().UnixMilli()
	forced := rejected != nil && rejected.Access == c.Access
	if !forced && (c.ExpiresAt == 0 || c.ExpiresAt > now+60_000) {
		return c, nil
	}
	if c.Refresh == "" {
		return c, errors.New("WorkBuddy 授权已失效，请重新登录")
	}
	headers := make(http.Header)
	headers.Set("X-Refresh-Token", c.Refresh)
	headers.Set("X-Auth-Refresh-Source", "plugin")
	headers.Set("X-Domain", c.Domain)
	var token wbToken
	if err := p.api(ctx, "POST", "/v2/plugin/auth/token/refresh", headers, &token); err != nil {
		if !forced && c.ExpiresAt > time.Now().UnixMilli() {
			return c, nil
		}
		return c, fmt.Errorf("WorkBuddy 刷新失败，可重新登录：%w", err)
	}
	next, err := token.apply(c)
	if err != nil {
		return c, err
	}
	if err := wbSave(next); err != nil {
		return c, err
	}
	return next, nil
}

func handleWBLogin(w http.ResponseWriter, r *http.Request) {
	link, err := workBuddy.start(r.Context())
	if err != nil {
		jsonOut(w, map[string]any{"ok": false, "error": err.Error()})
		return
	}
	jsonOut(w, map[string]any{"ok": true, "url": link})
}

func handleWBStatus(w http.ResponseWriter, r *http.Request) {
	workBuddy.mu.Lock()
	defer workBuddy.mu.Unlock()
	c, err := wbLoad()
	msg := workBuddy.message
	if err != nil {
		msg = err.Error()
	}
	jsonOut(w, map[string]any{"connected": c.Access != "", "pending": workBuddy.attempt != nil,
		"account": c.Name, "model": workBuddyModel, "error": msg})
}

func handleWBCancel(w http.ResponseWriter, r *http.Request) {
	workBuddy.mu.Lock()
	workBuddy.cancelLocked()
	workBuddy.mu.Unlock()
	jsonOut(w, map[string]any{"ok": true})
}

func handleWBLogout(w http.ResponseWriter, r *http.Request) {
	if err := workBuddy.disconnect(); err != nil {
		jsonOut(w, map[string]any{"ok": false, "error": err.Error()})
		return
	}
	jsonOut(w, map[string]any{"ok": true})
}

func callWorkBuddy(c *LLMCall, s Settings) (*LLMCall, error) {
	start := time.Now()
	ctx, cancel := context.WithTimeout(context.Background(), time.Duration(s.TimeoutS)*time.Second)
	defer cancel()
	c.Model, c.URL = workBuddyModel, workBuddyOrigin+"/v2/chat/completions"
	reply, status, err := workBuddy.chat(ctx, s, c.System, c.User)
	c.MS, c.HTTPCode = time.Since(start).Milliseconds(), status
	if err != nil {
		return c.failErr(err)
	}
	c.Raw = reply
	remember(c)
	return c, nil
}

func (p *wbProvider) chat(ctx context.Context, s Settings, system, user string) (string, int, error) {
	body, err := json.Marshal(chatReq{Model: workBuddyModel, Stream: true, MaxTokens: s.MaxTok, Temperature: s.Temp,
		Messages: []chatMsg{{Role: "system", Content: system}, {Role: "user", Content: user}}})
	if err != nil {
		return "", 0, errors.New("无法编码 WorkBuddy 请求")
	}
	c, err := p.credential(ctx, nil)
	if err != nil {
		return "", 0, err
	}
	for i := 0; i < 2; i++ {
		resp, err := p.request(ctx, "POST", "/v2/chat/completions", body, "text/event-stream", c.headers())
		if err != nil {
			return "", 0, err
		}
		status := resp.StatusCode
		if status == http.StatusUnauthorized && i == 0 && c.Refresh != "" {
			resp.Body.Close()
			c, err = p.credential(ctx, &c)
			if err != nil {
				return "", status, err
			}
			continue
		}
		defer resp.Body.Close()
		if status == http.StatusUnauthorized {
			return "", status, errors.New("WorkBuddy 授权已失效，请重新登录")
		}
		if status != http.StatusOK {
			return "", status, wbError{status: status}
		}
		media, _, _ := mime.ParseMediaType(resp.Header.Get("Content-Type"))
		if media != "text/event-stream" {
			return "", status, errors.New("WorkBuddy 未返回模型流；请检查模型和服务通道权限")
		}
		text, err := wbReadStream(resp.Body)
		return text, status, err
	}
	return "", 0, errors.New("WorkBuddy 请求未完成")
}

func wbReadStream(r io.Reader) (string, error) {
	const max = 4 << 20
	limit := &io.LimitedReader{R: r, N: max + 1}
	scan := bufio.NewScanner(limit)
	scan.Buffer(make([]byte, 4096), max)
	var text, data strings.Builder
	done := false
	for scan.Scan() {
		line := scan.Text()
		if strings.HasPrefix(line, "data:") {
			if data.Len() > 0 {
				data.WriteByte('\n')
			}
			data.WriteString(strings.TrimPrefix(line[5:], " "))
			continue
		}
		if line != "" || data.Len() == 0 {
			continue
		}
		value := data.String()
		data.Reset()
		if value == "[DONE]" {
			done = true
			break
		}
		chunk, stop, err := wbStreamChunk(value)
		if err != nil {
			return "", err
		}
		text.WriteString(chunk)
		done = done || stop
	}
	if scan.Err() != nil || !done || data.Len() != 0 || limit.N == 0 {
		return "", errors.New("WorkBuddy 模型回复中断")
	}
	if strings.TrimSpace(text.String()) == "" {
		return "", errors.New("WorkBuddy 模型未返回正文")
	}
	return text.String(), nil
}

func wbStreamChunk(value string) (string, bool, error) {
	var packet struct {
		Error   json.RawMessage `json:"error"`
		Choices []struct {
			Delta  chatMsg `json:"delta"`
			Finish string  `json:"finish_reason"`
		} `json:"choices"`
	}
	if json.Unmarshal([]byte(value), &packet) != nil {
		return "", false, errors.New("WorkBuddy 模型事件格式无效")
	}
	if len(packet.Error) > 0 && string(packet.Error) != "null" {
		return "", false, errors.New("WorkBuddy 模型返回错误；请检查账号额度或通道权限")
	}
	if len(packet.Choices) == 0 {
		return "", false, nil
	}
	choice := packet.Choices[0]
	if choice.Finish != "" && choice.Finish != "stop" {
		return "", false, errors.New("WorkBuddy 模型没有正常完成回复")
	}
	return choice.Delta.Content, choice.Finish == "stop", nil
}
