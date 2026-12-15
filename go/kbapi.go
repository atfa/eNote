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
			Keys []string `json:"keys"`
			Deep bool     `json:"deep"`
		}
		if err := readBody(r, &body); err != nil {
			jsonOut(w, map[string]any{"ok": false, "error": err.Error()})
			return
		}
		jsonOut(w, kbJobStart(body.Keys, body.Deep))
	})
}
