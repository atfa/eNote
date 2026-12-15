package main

import (
	"net/http"
	"strconv"
	"strings"
)

func kbRoutes(m *http.ServeMux) {
	m.HandleFunc("GET /api/kb/overview", func(w http.ResponseWriter, r *http.Request) {
		jsonOut(w, kbOverview())
	})
	m.HandleFunc("GET /api/kb/sources", func(w http.ResponseWriter, r *http.Request) {
		q := strings.TrimSpace(r.URL.Query().Get("q"))
		items := kbCandidates(q)
		jsonOut(w, map[string]any{"ok": true, "items": items, "total": len(items)})
	})
	m.HandleFunc("GET /api/kb/search", func(w http.ResponseWriter, r *http.Request) {
		q := strings.TrimSpace(r.URL.Query().Get("q"))
		if q == "" {
			jsonOut(w, map[string]any{"ok": true, "items": []any{}, "total": 0})
			return
		}
		limit, _ := strconv.Atoi(r.URL.Query().Get("limit"))
		if limit <= 0 || limit > 50 {
			limit = 20
		}
		items, err := kbSearch(q, limit)
		if err != nil {
			jsonOut(w, map[string]any{"ok": false, "error": err.Error()})
			return
		}
		jsonOut(w, map[string]any{"ok": true, "items": items, "total": len(items)})
	})
	m.HandleFunc("GET /api/kb/doc", func(w http.ResponseWriter, r *http.Request) {
		key := strings.TrimSpace(r.URL.Query().Get("key"))
		if key == "" {
			jsonOut(w, map[string]any{"ok": false, "error": "缺少资料来源"})
			return
		}
		doc, err := kbDoc(key)
		if err != nil {
			jsonOut(w, map[string]any{"ok": false, "error": err.Error()})
			return
		}
		jsonOut(w, doc)
	})
	m.HandleFunc("GET /api/kb/status", func(w http.ResponseWriter, r *http.Request) {
		kbMu.Lock()
		job := kbData.Job
		openErr := kbData.OpenError
		kbMu.Unlock()
		jsonOut(w, map[string]any{"ok": true, "job": job, "openError": openErr})
	})
	m.HandleFunc("POST /api/kb/organize", func(w http.ResponseWriter, r *http.Request) {
		var body struct {
			Keys     []string `json:"keys"`
			Deep     bool     `json:"deep"`
			Provider string   `json:"provider"`
			Force    bool     `json:"force"`
		}
		if err := readBody(r, &body); err != nil {
			jsonOut(w, map[string]any{"ok": false, "error": err.Error()})
			return
		}
		jsonOut(w, kbJobStart(body.Keys, body.Deep, body.Provider, body.Force))
	})
	m.HandleFunc("POST /api/kb/cancel", func(w http.ResponseWriter, r *http.Request) {
		jsonOut(w, kbJobStop())
	})
	m.HandleFunc("POST /api/kb/auto", func(w http.ResponseWriter, r *http.Request) {
		var body struct {
			On bool `json:"on"`
		}
		if err := readBody(r, &body); err != nil {
			jsonOut(w, map[string]any{"ok": false, "error": err.Error()})
			return
		}
		kbAutoSet(body.On)
		jsonOut(w, map[string]any{"ok": true, "auto": body.On})
	})
	m.HandleFunc("GET /api/kb/articles", func(w http.ResponseWriter, r *http.Request) {
		articles := kbWikiArticles()
		items := make([]map[string]any, 0, len(articles))
		for _, a := range articles {
			items = append(items, kbArticleItem(a, false))
		}
		jsonOut(w, map[string]any{"ok": true, "items": items, "total": len(items)})
	})
	m.HandleFunc("GET /api/kb/article", func(w http.ResponseWriter, r *http.Request) {
		doc, err := kbArticleRead(r.URL.Query().Get("path"))
		if err != nil {
			jsonOut(w, map[string]any{"ok": false, "error": err.Error()})
			return
		}
		doc["ok"] = true
		jsonOut(w, doc)
	})
	m.HandleFunc("POST /api/kb/ack-edits", func(w http.ResponseWriter, r *http.Request) {
		jsonOut(w, kbAckEdits())
	})
	m.HandleFunc("GET /api/kb/history", func(w http.ResponseWriter, r *http.Request) {
		jsonOut(w, map[string]any{"ok": true, "items": kbArticleHistory(r.URL.Query().Get("path"))})
	})
	m.HandleFunc("GET /api/kb/graph", func(w http.ResponseWriter, r *http.Request) {
		jsonOut(w, kbArticleGraph())
	})
	m.HandleFunc("POST /api/kb/ask", func(w http.ResponseWriter, r *http.Request) {
		var body struct {
			Q           string `json:"q"`
			Provider    string `json:"provider"`
			AllowOnline bool   `json:"allowOnline"`
		}
		if err := readBody(r, &body); err != nil {
			jsonOut(w, map[string]any{"ok": false, "error": err.Error()})
			return
		}
		jsonOut(w, kbAsk(body.Q, body.Provider, body.AllowOnline, 6))
	})
}
