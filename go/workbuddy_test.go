package main

import (
	"context"
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

const wbTextStream = "data: {\"choices\":[{\"delta\":{\"content\":\"你\"}}]}\n\n" +
	"data: {\"choices\":[{\"delta\":{\"content\":\"好\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n"

func wbTestDir(t *testing.T) {
	t.Helper()
	old := logDir
	logDir = t.TempDir()
	t.Cleanup(func() { logDir = old })
}

func TestWorkBuddyStream(t *testing.T) {
	for _, tc := range []struct{ name, data, want string }{
		{"complete", wbTextStream, "你好"},
		{"truncated", strings.Split(wbTextStream, "\n\n")[0] + "\n\n", ""},
		{"mid event", strings.TrimSuffix(wbTextStream, "\n\n"), ""},
		{"stop and clean EOF", strings.TrimSuffix(wbTextStream, "data: [DONE]\n\n"), "你好"},
		{"oversize after stop", strings.TrimSuffix(wbTextStream, "data: [DONE]\n\n") + strings.Repeat(":\n", 1<<21), ""},
		{"upstream error", `data: {"error":{"message":"private-upstream-error"}}` + "\n\n", ""},
		{"no content", "data: [DONE]\n\n", ""},
	} {
		t.Run(tc.name, func(t *testing.T) {
			reply, err := wbReadStream(strings.NewReader(tc.data))
			if reply != tc.want || (err == nil) != (tc.want != "") || (err != nil && strings.Contains(err.Error(), "private-upstream-error")) {
				t.Fatalf("reply=%q err=%v", reply, err)
			}
		})
	}
}

func TestWorkBuddyLogin(t *testing.T) {
	wbTestDir(t)
	var polls atomic.Int32
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/v2/plugin/auth/state":
			if r.Method != "POST" || r.URL.Query().Get("platform") != "workbuddy" {
				t.Error("incorrect login start")
			}
			fmt.Fprint(w, `{"code":0,"data":{"authUrl":"https://copilot.tencent.com/login?state=state","state":"state+"}}`)
		case "/v2/plugin/auth/token":
			if r.URL.Query().Get("state") != "state+" {
				t.Error("state mismatch")
			}
			if polls.Add(1) == 1 {
				fmt.Fprint(w, `{"code":11217}`)
				return
			}
			fmt.Fprint(w, `{"code":0,"data":{"accessToken":"fake-access","refreshToken":"fake-refresh","expiresIn":3600}}`)
		case "/v2/plugin/account":
			if r.Header.Get("Authorization") != "Bearer fake-access" {
				t.Error("account request missing credential")
			}
			fmt.Fprint(w, `{"code":0,"data":{"uid":"user","nickname":"个人账号"}}`)
		default:
			t.Error("unexpected endpoint")
			w.WriteHeader(404)
		}
	}))
	defer srv.Close()
	p := &wbProvider{origin: srv.URL, client: srv.Client()}
	defer p.disconnect()
	got, err := p.start(context.Background())
	if err != nil || !wbLoginURL(got) {
		t.Fatalf("start: %v", err)
	}
	if _, err := p.start(context.Background()); err == nil {
		t.Fatal("second simultaneous login accepted")
	}
	deadline := time.Now().Add(5 * time.Second)
	for time.Now().Before(deadline) {
		p.mu.Lock()
		pending := p.attempt != nil
		p.mu.Unlock()
		if !pending {
			break
		}
		time.Sleep(20 * time.Millisecond)
	}
	p.mu.Lock()
	c, err := wbLoad()
	p.mu.Unlock()
	if err != nil || c.UID != "user" || c.Name != "个人账号" || c.Access != "fake-access" {
		t.Fatalf("login not persisted: %v", err)
	}
	path, _ := wbPath()
	info, err := os.Stat(path)
	if err != nil || info.Mode().Perm() != 0o600 {
		t.Fatal("missing private credentials file")
	}
	if err := p.disconnect(); err != nil {
		t.Fatal(err)
	}
	if c, err := wbLoad(); err != nil || c.Access != "" {
		t.Fatal("disconnect left credentials")
	}
}

func TestWorkBuddyCancelKeepsPriorAccount(t *testing.T) {
	wbTestDir(t)
	if err := wbSave(wbCredential{Access: "previous"}); err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	a := &wbAttempt{cancel}
	p := &wbProvider{attempt: a}
	p.mu.Lock()
	p.cancelLocked()
	p.mu.Unlock()
	p.finish(a, wbCredential{Access: "late"}, nil)
	c, err := wbLoad()
	if ctx.Err() == nil || err != nil || c.Access != "previous" {
		t.Fatal("cancel failed or changed prior account")
	}
}

func TestWorkBuddyChat(t *testing.T) {
	for _, scenario := range []string{"refresh", "replacement", "denied"} {
		t.Run(scenario, func(t *testing.T) {
			wbTestDir(t)
			if err := wbSave(wbCredential{Access: "old", Refresh: "refresh", UID: "uid", Domain: "copilot.tencent.com"}); err != nil {
				t.Fatal(err)
			}
			var chats, refreshes atomic.Int32
			p := &wbProvider{}
			srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
				switch r.URL.Path {
				case "/v2/chat/completions":
					var body chatReq
					if json.NewDecoder(r.Body).Decode(&body) != nil || !body.Stream || body.Model != workBuddyModel {
						t.Error("invalid chat request")
					}
					if chats.Add(1) == 1 {
						if scenario == "denied" {
							w.WriteHeader(403)
							return
						}
						if scenario == "replacement" {
							p.mu.Lock()
							err := wbSave(wbCredential{Access: "new-account", Refresh: "different", UID: "other"})
							p.epoch++
							p.mu.Unlock()
							if err != nil {
								t.Error(err)
							}
						}
						w.WriteHeader(401)
						return
					}
					if r.Header.Get("Authorization") != "Bearer latest" {
						t.Error("wrong credential on retry")
					}
					w.Header().Set("Content-Type", "text/event-stream")
					fmt.Fprint(w, wbTextStream)
				case "/v2/plugin/auth/token/refresh":
					refreshes.Add(1)
					if r.Header.Get("X-Refresh-Token") != "refresh" {
						t.Error("wrong refresh credential")
					}
					fmt.Fprint(w, `{"code":0,"data":{"accessToken":"latest","refreshToken":"rotated","expiresIn":3600}}`)
				default:
					t.Error("unexpected endpoint")
					w.WriteHeader(404)
				}
			}))
			defer srv.Close()
			p.origin, p.client = srv.URL, srv.Client()
			ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
			defer cancel()
			text, status, err := p.chat(ctx, defaultSettings, "system", "sample")
			if scenario == "refresh" {
				if err != nil || status != 200 || text != "你好" || chats.Load() != 2 || refreshes.Load() != 1 {
					t.Fatalf("chat status=%d reply=%q err=%v", status, text, err)
				}
				c, err := wbLoad()
				if err != nil || c.Refresh != "rotated" {
					t.Fatal("refresh token was not persisted")
				}
			} else if err == nil || chats.Load() != 1 || refreshes.Load() != 0 {
				t.Fatalf("unexpected continuation: status=%d err=%v", status, err)
			}
		})
	}
}

func TestWorkBuddyRoutesRequireSession(t *testing.T) {
	mux := apiMux()
	for _, tc := range []struct{ method, route string }{
		{"GET", "status"}, {"POST", "login"}, {"POST", "cancel"}, {"POST", "logout"},
	} {
		rr := httptest.NewRecorder()
		mux.ServeHTTP(rr, httptest.NewRequest(tc.method, "/api/workbuddy/"+tc.route, nil))
		if rr.Code != http.StatusForbidden || rr.Header().Get("Cache-Control") != "no-store" {
			t.Fatalf("unprotected route: %s", tc.route)
		}
	}
}

func TestInboxFilesRejectPathsOutsideInbox(t *testing.T) {
	dir := t.TempDir()
	inbox := filepath.Join(dir, "inbox")
	if err := os.Mkdir(inbox, 0o700); err != nil {
		t.Fatal(err)
	}
	outside := filepath.Join(dir, "private.json")
	local := filepath.Join(inbox, "voice.wav")
	for _, name := range []string{outside, local} {
		if err := os.WriteFile(name, []byte("synthetic"), 0o600); err != nil {
			t.Fatal(err)
		}
	}
	link := filepath.Join(inbox, "external.wav")
	if err := os.Symlink(outside, link); err != nil {
		t.Fatal(err)
	}
	s := &Store{path: filepath.Join(dir, "notes.json")}
	for _, name := range []string{outside, link} {
		if f, err := s.openInboxFile(name); err == nil {
			f.Close()
			t.Fatal("opened a file outside the inbox")
		}
		s.removeInboxFile(name)
	}
	if _, err := os.Stat(outside); err != nil {
		t.Fatal("deleted a file outside the inbox")
	}
	f, err := s.openInboxFile(local)
	if err != nil {
		t.Fatal(err)
	}
	f.Close()
	s.removeInboxFile(local)
	if _, err := os.Stat(local); !os.IsNotExist(err) {
		t.Fatal("failed to remove inbox file")
	}
}

func TestVoiceUploadRejectsPathsOutsideInbox(t *testing.T) {
	testStore(t)
	old := config
	config = &Config{Settings: defaultSettings}
	t.Cleanup(func() { config = old })
	outside := filepath.Join(filepath.Dir(store.path), "private.json")
	if err := os.WriteFile(outside, []byte("synthetic"), 0o600); err != nil {
		t.Fatal(err)
	}
	body, err := json.Marshal(map[string]string{"text": "test", "path": outside})
	if err != nil {
		t.Fatal(err)
	}
	rr := httptest.NewRecorder()
	apiMux().ServeHTTP(rr, httptest.NewRequest("POST", "/api/voice", strings.NewReader(string(body))))
	var reply struct {
		OK    bool
		Error string
	}
	if json.Unmarshal(rr.Body.Bytes(), &reply) != nil || reply.OK || reply.Error != "语音文件保存位置无效" || len(store.snapshot()) != 0 {
		t.Fatal("non-inbox file should be rejected in API Key mode before creating a note")
	}
}
