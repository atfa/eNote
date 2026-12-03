package main

import (
	"encoding/json"
	"runtime"
	"time"
)

var (
	goVersionString  = runtime.Version()
	ocrReady         bool // set by Java once the vivo OCR engine has initialised
	ocrInfo          = ""
	sttReady         bool // P16：离线语音识别引擎状态（Java 上报）
	sttInfo          = ""
	sttProgress      = `{"state":"idle"}` // SttEngine.Dl 的 JSON，设置页据此画进度条
	sttProgressState = "idle"             // 上一份进度里的 state，日志只在它变化时写
	tzOffset         = 0
	tzID             = ""
)

// applyTZ pins time.Local to the device's wall clock. The Android Go runtime has no
// tzdata, so time.Now() reports UTC: "逾期" counted 1 item while the page counted 16.
func applyTZ(offSec int, id string) {
	if id == "" {
		id = "device"
	}
	tzOffset, tzID = offSec, id
	time.Local = time.FixedZone(id, offSec)
}

// tzInfo is for the 我的 page: "Asia/Shanghai (UTC+08:00)".
func tzInfo() string {
	if tzID == "" {
		return "UTC"
	}
	h := tzOffset / 3600
	m := (tzOffset - h*3600) / 60
	return sprintf("%s (UTC%+02d:%02d)", tzID, h, absInt(m))
}

func absInt(v int) int {
	if v < 0 {
		return -v
	}
	return v
}

// setOCR lets Java report the OCR engine state so the UI can show it and the debug tab
// can tell "no text in image" apart from "engine never started".
func setOCR(ready bool, info string) {
	ocrReady, ocrInfo = ready, info
	logf("ocr state: ready=%v %s", ready, info)
}

// setSTT 让 Java 上报离线语音识别引擎状态（P16），与 setOCR 同款。
func setSTT(ready bool, info string) {
	sttReady, sttInfo = ready, info
	logf("stt state: ready=%v %s", ready, info)
}

// setSTTProgress 收下 Java 转来的下载状态（SttEngine.Dl 的 JSON）。下载期间每 500ms 一份，
// 所以日志只在 state 真变了的时候写一行，否则一次首启下载就把 enote.log 刷满。
func setSTTProgress(j string) {
	if j == "" {
		return
	}
	sttProgress = j
	var p struct {
		State string `json:"state"`
		Pct   int    `json:"pct"`
	}
	if json.Unmarshal([]byte(j), &p) != nil || p.State == sttProgressState {
		return
	}
	sttProgressState = p.State
	logf("stt progress: %s %d%%", p.State, p.Pct)
}
