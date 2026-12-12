package main

/*
// local-model engine: our own C shim (localllm/enote_llm.cpp) over the pinned MNN 3.6.2
// LLM runtime. Go loads it with dlopen at first use so a missing engine degrades to
// "本机模型不可用" instead of failing libenote.so at startup, and so the app can hand the
// 0.5–1.1 GB of weights back to the system when the user is done.
#cgo LDFLAGS: -ldl
#include <dlfcn.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static void* enote_dlopen(const char* path, char* err, int cap) {
    void* h = dlopen(path, RTLD_NOW | RTLD_LOCAL);
    if (h == NULL) {
        const char* e = dlerror();
        if (err != NULL && cap > 0) snprintf(err, (size_t) cap, "%s", e != NULL ? e : "dlopen 失败");
    }
    return h;
}
static void enote_dlclose(void* h) { if (h != NULL) dlclose(h); }

typedef int32_t (*fn_open)(char*, int32_t);
typedef int32_t (*fn_load)(const char*, int32_t, int32_t, char*, int32_t);
typedef int32_t (*fn_generate)(const char*, const char*, int32_t, char*, int32_t, char*, int32_t);
typedef int32_t (*fn_stats)(char*, int32_t);
typedef int32_t (*fn_loaded)(void);
typedef void (*fn_cancel)(void);
typedef void (*fn_unload)(void);

typedef struct {
    void* handle;
    fn_open open;
    fn_load load;
    fn_generate generate;
    fn_stats stats;
    fn_loaded loaded;
    fn_cancel cancel;
    fn_unload unload;
} enote_api;

static enote_api* enote_api_open(const char* path, char* err, int cap) {
    enote_api* api = (enote_api*) calloc(1, sizeof(enote_api));
    if (api == NULL) { snprintf(err, (size_t) cap, "out of memory"); return NULL; }
    api->handle = enote_dlopen(path, err, cap);
    if (api->handle == NULL) { free(api); return NULL; }
    api->open = (fn_open) dlsym(api->handle, "enote_llm_open");
    api->load = (fn_load) dlsym(api->handle, "enote_llm_load");
    api->generate = (fn_generate) dlsym(api->handle, "enote_llm_generate");
    api->stats = (fn_stats) dlsym(api->handle, "enote_llm_stats");
    api->loaded = (fn_loaded) dlsym(api->handle, "enote_llm_loaded");
    api->cancel = (fn_cancel) dlsym(api->handle, "enote_llm_cancel");
    api->unload = (fn_unload) dlsym(api->handle, "enote_llm_unload");
    if (api->open == NULL || api->load == NULL || api->generate == NULL || api->stats == NULL ||
        api->loaded == NULL || api->unload == NULL) {
        snprintf(err, (size_t) cap, "libenote_llm.so 缺少导出符号（引擎版本不匹配）");
        enote_dlclose(api->handle);
        free(api);
        return NULL;
    }
    return api;
}

static void enote_api_close(enote_api* api) {
    if (api == NULL) return;
    enote_dlclose(api->handle);
    free(api);
}

static int32_t enote_api_open_engine(enote_api* api, char* err, int cap) { return api->open(err, cap); }
static int32_t enote_api_load(enote_api* api, const char* cfg, int32_t threads, int32_t maxTok, char* err, int cap) {
    return api->load(cfg, threads, maxTok, err, cap);
}
static int32_t enote_api_generate(enote_api* api, const char* sys, const char* user, int32_t maxTok,
                                  char* out, int32_t outCap, char* err, int cap) {
    return api->generate(sys, user, maxTok, out, outCap, err, cap);
}
static int32_t enote_api_stats(enote_api* api, char* out, int32_t cap) { return api->stats(out, cap); }
static int32_t enote_api_loaded(enote_api* api) { return api->loaded(); }
static void enote_api_unload(enote_api* api) { api->unload(); }
*/
import "C"

import (
	"bufio"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"runtime"
	"strconv"
	"strings"
	"sync"
	"time"
	"unsafe"
)

// localIdleUnload is how long a loaded model survives without a request. The 2B export peaks
// around 1.3–1.7 GB RSS; a phone that keeps that pinned forever gets its browser killed
// instead, so an idle engine gives the memory back.
const localIdleUnload = 5 * time.Minute

var (
	localMu        sync.Mutex // one engine, one generation at a time
	localAPI       *C.enote_api
	localAPIErr    string
	localLookedUp  bool
	localLoadedCfg string // config path the engine currently holds
	localLastLoad  string // "engine loaded at ..." for the UI
	localIdle      *time.Timer
	localAttempts  []string // 链接失败的原因，仅写入内部日志。
)

// localPreload 是 Java 侧 System.loadLibrary("enote_llm") 的结果（Bridge.nativeLocalEngineState）。
// 有它就优先用系统加载器：nativeLibraryDir 一定在 classloader namespace 的搜索路径里，
// 而 Go 从 /proc/self/maps 猜目录只是退路（踩过：maps 里第一个 /lib/arm64 是 WebView 的）。
var localPreload struct {
	OK    bool   `json:"ok"`
	Error string `json:"error"`
}

func setLocalEnginePreload(raw string) {
	var v struct {
		OK    bool   `json:"ok"`
		Error string `json:"error"`
	}
	if err := json.Unmarshal([]byte(raw), &v); err != nil {
		logf("localllm: nativeLocalEngineState 不是合法 JSON：%s", clip(raw, 200))
		return
	}
	localPreload.OK = v.OK
	localPreload.Error = v.Error
	if v.OK {
		logf("localllm: Java 已用 System.loadLibrary 装好 libenote_llm")
		return
	}
	logf("localllm: System.loadLibrary(enote_llm) 失败：%s", v.Error)
	localAttempts = append(localAttempts, "System.loadLibrary: "+v.Error)
}

// ---------------------------------------------------------------------------
// engine loading
// ---------------------------------------------------------------------------

// localLibCandidates lists directories worth trying for libenote_llm.so, best first.
//
// Java only hands Go filesDir and the native lib dir is not derivable from it, so we read
// /proc/self/maps. The trap: the app process also maps WebView's libraries
// (/data/app/~~x/com.google.android.webview-*/lib/arm64/libmonochrome.so), so "the first
// /lib/arm64/ line" can belong to a *different package* — that yields a dlopen of a path
// that does not exist. Order therefore is: the dir of our own libenote.so, then any dir whose
// path carries this package name, then every other native dir as a last resort.
func localLibCandidates() []string {
	self := localSelfDir()
	var ours, pkg, other []string
	seen := map[string]bool{}
	add := func(list *[]string, dir string) {
		if dir == "" || seen[dir] {
			return
		}
		seen[dir] = true
		*list = append(*list, dir)
	}
	scan := func(path string) {
		if !strings.Contains(path, "/lib/arm64") {
			return
		}
		dir := filepath.Dir(path)
		switch {
		case strings.HasSuffix(path, "/libenote.so"):
			add(&ours, dir)
		case strings.Contains(path, "dev.xduo.enote"):
			add(&pkg, dir)
		default:
			add(&other, dir)
		}
	}
	if f, err := os.Open("/proc/self/maps"); err == nil {
		sc := bufio.NewScanner(f)
		sc.Buffer(make([]byte, 64<<10), 1<<20)
		for sc.Scan() {
			if at := strings.Index(sc.Text(), " /"); at >= 0 {
				scan(sc.Text()[at+1:])
			}
		}
		f.Close()
	}
	add(&ours, self)
	return append(append(ours, pkg...), other...)
}

// localSelfDir is just the dirname of the running libenote.so ("" when not found).
func localSelfDir() string {
	f, err := os.Open("/proc/self/maps")
	if err != nil {
		return ""
	}
	defer f.Close()
	sc := bufio.NewScanner(f)
	sc.Buffer(make([]byte, 64<<10), 1<<20)
	for sc.Scan() {
		line := sc.Text()
		if at := strings.Index(line, " /"); at >= 0 {
			path := line[at+1:]
			if strings.HasSuffix(path, "/libenote.so") {
				return filepath.Dir(path)
			}
		}
	}
	return ""
}

// ensureLocalEngine maps the shim into the process (once). Cheap: no weights are touched.
// Every attempt is recorded in localAttempts for the internal log.
func ensureLocalEngine() error {
	if localLookedUp && localAPI != nil {
		return nil
	}
	if localLookedUp {
		return fmt.Errorf("%s", localAPIErr)
	}
	localLookedUp = true
	var errBuf [512]C.char
	note := func(what string) {
		localAttempts = append(localAttempts, what+": "+C.GoString(&errBuf[0]))
	}

	// Java 已经装进来了：直接按 soname 打开（dlopen 按 soname 去重，拿到的是同一个 handle）。
	if localPreload.OK {
		name := C.CString("libenote_llm.so")
		api := C.enote_api_open(name, &errBuf[0], C.int(len(errBuf)))
		C.free(unsafe.Pointer(name))
		if api != nil {
			localAPI = api
			return nil
		}
		note("libenote_llm.so (preloaded)")
	}

	tried := map[string]bool{}
	for _, dir := range localLibCandidates() {
		path := filepath.Join(dir, "libenote_llm.so")
		if tried[path] {
			continue
		}
		tried[path] = true
		cPath := C.CString(path)
		api := C.enote_api_open(cPath, &errBuf[0], C.int(len(errBuf)))
		C.free(unsafe.Pointer(cPath))
		if api != nil {
			localAPI = api
			return nil
		}
		note(path)
	}
	// Last resort: let the linker search its own namespace by soname.
	name := C.CString("libenote_llm.so")
	if api := C.enote_api_open(name, &errBuf[0], C.int(len(errBuf))); api != nil {
		C.free(unsafe.Pointer(name))
		localAPI = api
		return nil
	}
	C.free(unsafe.Pointer(name))
	note("libenote_llm.so")

	localAPIErr = "无法加载本地引擎：" + strings.Join(localAttempts, " | ")
	logf("localllm: %s", localAPIErr)
	return fmt.Errorf("%s", localAPIErr)
}

func localEngineLoaded() bool {
	if localAPI == nil {
		return false
	}
	return C.enote_api_loaded(localAPI) != 0
}

func localUnload() {
	localMu.Lock()
	defer localMu.Unlock()
	if localAPI == nil {
		return
	}
	C.enote_api_unload(localAPI)
	localLoadedCfg = ""
	localLastLoad = ""
}

func localTouchIdle() {
	if localIdle != nil {
		localIdle.Stop()
	}
	localIdle = time.AfterFunc(localIdleUnload, func() {
		localMu.Lock()
		idle := localLoadedCfg != ""
		localMu.Unlock()
		if idle {
			logf("localllm: 空闲 %v，卸载权重释放内存", localIdleUnload)
			localUnload()
		}
	})
}

func localStats() map[string]any {
	out := map[string]any{}
	if localAPI == nil {
		return out
	}
	buf := (*C.char)(C.malloc(1024))
	if buf == nil {
		return out
	}
	defer C.free(unsafe.Pointer(buf))
	if C.enote_api_stats(localAPI, buf, C.int(1024)) <= 0 {
		return out
	}
	_ = json.Unmarshal([]byte(C.GoString(buf)), &out)
	return out
}

// ---------------------------------------------------------------------------
// model directory preparation
// ---------------------------------------------------------------------------

func workDirFor(src string) string {
	return filepath.Join(appDir, "enote", "llm", filepath.Base(filepath.Clean(src))+"-txt")
}

func modelDirFromSettings() string {
	dir := strings.TrimSpace(config.get().LocalModelDir)
	if !filepath.IsAbs(dir) { // 旧调试版可能保存了临时服务地址；不访问它。
		return ""
	}
	return dir
}

func localModelName(dir string) string {
	if raw, err := os.ReadFile(filepath.Join(dir, ".model-name")); err == nil {
		if name := strings.TrimSpace(string(raw)); name != "" {
			return name
		}
	}
	if filepath.Base(dir) == "saf-import" { // 早期已经用文件夹导入的模型仍然可用。
		return "已导入"
	}
	return filepath.Base(dir)
}

// modelRequired 与 modelOptional 是「引擎真正要读的文件」：config.json 指名模型与权重，
// llm_config.json 是结构，llm.mnn.weight 是数字。其余导出附属文件一律可选——0.8B 导出
// 带 llm.mnn.json 和 tokenizer.txt，新导出（Download/qwen-pocket）不带 llm.mnn.json、
// 分词器只给二进制的 tokenizer.mtok。固定清单会静默拒掉一批完全可用的下载，所以
// 分词器二选一、其余缺了也照跑。Java 侧 LocalModelImport 的清单与此保持一致。
var modelRequired = []string{"config.json", "llm.mnn", "llm.mnn.weight", "llm_config.json"}
var modelTokenizers = []string{"tokenizer.txt", "tokenizer.mtok"}
var modelOptional = []string{"llm.mnn.json", "export_args.json"}

func looksLikeModel(dir string) error {
	for _, name := range modelRequired {
		st, err := os.Stat(filepath.Join(dir, name))
		if err != nil {
			return fmt.Errorf("模型目录缺少 %s", name)
		}
		if st.IsDir() {
			return fmt.Errorf("%s 不是文件", name)
		}
	}
	for _, name := range modelTokenizers {
		if st, err := os.Stat(filepath.Join(dir, name)); err == nil && !st.IsDir() {
			return nil
		}
	}
	return fmt.Errorf("模型目录缺少 tokenizer.txt / tokenizer.mtok")
}

// prepareLocalModel builds the runnable copy the engine needs: the vision keys the text-only
// exports left behind must go (see patchLocalConfig), and the big files are symlinked so the
// Download backup is neither copied twice nor modified.
func prepareLocalModel(src string) (string, error) {
	src = strings.TrimSpace(src)
	if !filepath.IsAbs(src) {
		return "", fmt.Errorf("请先选择模型文件夹")
	}
	return linkModelDir(src)
}

// linkModelDir 把本地目录准备成运行副本：配置复制并改写，权重/tokenizer 用符号链接。
func linkModelDir(src string) (string, error) {
	if err := looksLikeModel(src); err != nil {
		return "", err
	}
	work := workDirFor(src)
	if err := os.MkdirAll(work, 0o700); err != nil {
		return "", err
	}
	var copied int
	for _, name := range append(append(append([]string{}, modelRequired...), modelTokenizers...), modelOptional...) {
		srcPath := filepath.Join(src, name)
		st, err := os.Stat(srcPath)
		if err != nil || st.IsDir() {
			continue
		}
		dst := filepath.Join(work, name)
		// config/llm_config are patched and copied; weights and tokenizer are symlinked.
		if name == "llm_config.json" || name == "config.json" {
			if err := copyFile(srcPath, dst); err != nil {
				return "", fmt.Errorf("复制 %s 失败: %w", name, err)
			}
			copied++
			continue
		}
		_ = os.Remove(dst)
		if err := os.Symlink(srcPath, dst); err != nil {
			if err := copyFile(srcPath, dst); err != nil {
				return "", fmt.Errorf("准备 %s 失败: %w", name, err)
			}
		}
		copied++
	}
	if copied == 0 {
		return "", fmt.Errorf("模型目录里没有可用的文件")
	}
	if err := patchLocalConfig(filepath.Join(work, "llm_config.json")); err != nil {
		return "", err
	}
	marker, _ := json.Marshal(map[string]any{"src": src, "preparedAt": nowStamp()})
	_ = os.WriteFile(filepath.Join(work, "prepared.json"), marker, 0o600)
	return work, nil
}

// patchLocalConfig is the whole difference between "loads" and "loads nothing": the text-only
// exports keep the vision tower's llm_config.json verbatim while shipping no visual.mnn, so the
// engine would build the multimodal pipeline and fail. Same fix lazytype's PolishModel does.
func patchLocalConfig(path string) error {
	raw, err := os.ReadFile(path)
	if err != nil {
		return fmt.Errorf("读不到 llm_config.json: %w", err)
	}
	var cfg map[string]any
	if err := json.Unmarshal(raw, &cfg); err != nil {
		return fmt.Errorf("llm_config.json 不是合法 JSON: %w", err)
	}
	cfg["is_visual"] = false
	delete(cfg, "has_deepstack")
	for key := range cfg {
		if strings.HasPrefix(key, "vision_") || strings.HasPrefix(key, "image_") || key == "visual_image_size" {
			delete(cfg, key)
		}
	}
	out, err := json.MarshalIndent(cfg, "", "    ")
	if err != nil {
		return err
	}
	return os.WriteFile(path, out, 0o600)
}

func copyFile(src, dst string) error {
	in, err := os.Open(src)
	if err != nil {
		return err
	}
	defer in.Close()
	tmp := dst + ".tmp"
	out, err := os.OpenFile(tmp, os.O_CREATE|os.O_TRUNC|os.O_WRONLY, 0o600)
	if err != nil {
		return err
	}
	if _, err := out.ReadFrom(in); err != nil {
		out.Close()
		os.Remove(tmp)
		return err
	}
	if err := out.Close(); err != nil {
		os.Remove(tmp)
		return err
	}
	return os.Rename(tmp, dst)
}

// memAvailableMB reads /proc/meminfo MemAvailable.
func memAvailableMB() int {
	f, err := os.Open("/proc/meminfo")
	if err != nil {
		return -1
	}
	defer f.Close()
	sc := bufio.NewScanner(f)
	for sc.Scan() {
		line := sc.Text()
		if strings.HasPrefix(line, "MemAvailable:") {
			fields := strings.Fields(line)
			if len(fields) >= 2 {
				if kb, err := strconv.Atoi(fields[1]); err == nil {
					return kb / 1024
				}
			}
		}
	}
	return -1
}

// ---------------------------------------------------------------------------
// status for the settings page
// ---------------------------------------------------------------------------

type localStatus struct {
	Available bool   `json:"available"`
	Prepared  bool   `json:"prepared"`
	ModelName string `json:"modelName,omitempty"`
	Error     string `json:"error,omitempty"`
}

func localStatusOf() localStatus {
	st := localStatus{Available: ensureLocalEngine() == nil}
	if !st.Available {
		st.Error = "本机模型引擎不可用，请尝试更新应用。"
	}
	dir := modelDirFromSettings()
	if dir == "" || looksLikeModel(dir) != nil {
		return st
	}
	raw, err := os.ReadFile(filepath.Join(workDirFor(dir), "prepared.json"))
	var marker struct{ Src string }
	if err == nil && json.Unmarshal(raw, &marker) == nil && marker.Src == dir {
		st.Prepared = true
		st.ModelName = localModelName(dir)
	}
	return st
}

// localMaxTokens 是笔记解析的输出上限。实测（localllm/sweep）里 512 会把缩进 JSON 截在半个对象上：
// 126 次推理有 9 次撞顶，通知、合同、语音会议这些 350–470 token 的输入最易中；放到 640 后
// 56 次推理零截断，单次只多花 2–3 s（2B 约 25 tok/s）。配置里的 maxTokens 是给云端留的
// （默认 2048），本机一律收在 1024 以内——一份笔记 JSON 用不到那么多。
func localMaxTokens(s Settings) int {
	n := s.MaxTok
	if n <= 0 || n < localMinTokens {
		n = 640
	}
	if n > 1024 {
		n = 1024
	}
	return n
}

const localMinTokens = 640

// ---------------------------------------------------------------------------
// generation
// ---------------------------------------------------------------------------

// localGenerate runs one chat turn. The engine is loaded on demand and kept warm for
// localIdleUnload; all calls are serialized by localMu because MNN's Llm holds one KV cache.
func localGenerate(system, user string) (string, map[string]any, error) {
	if err := ensureLocalEngine(); err != nil {
		return "", nil, fmt.Errorf("本机模型引擎不可用，请尝试更新应用")
	}
	s := config.get()
	src := modelDirFromSettings()
	if src == "" {
		return "", nil, fmt.Errorf("还没有选择本机模型目录：设置 → AI 模型 → 本机模型")
	}
	work, err := prepareLocalModel(src)
	if err != nil {
		return "", nil, err
	}
	cfgPath := filepath.Join(work, "config.json")
	threads := s.LocalThreads
	if threads < 1 {
		threads = 4
	}
	maxTok := localMaxTokens(s)
	if free := memAvailableMB(); free > 0 && free < 900 {
		return "", nil, fmt.Errorf("可用内存只剩 %d MB，加载本机模型至少要 900 MB：先关掉一些应用再试", free)
	}

	localMu.Lock()
	defer localMu.Unlock()
	if localLoadedCfg != cfgPath {
		var errBuf [1024]C.char
		cCfg := C.CString(cfgPath)
		defer C.free(unsafe.Pointer(cCfg))
		t0 := time.Now()
		logf("localllm: 加载模型 %s（%d 线程，上限 %d token）", cfgPath, threads, maxTok)
		if rc := C.enote_api_load(localAPI, cCfg, C.int(threads), C.int(maxTok),
			&errBuf[0], C.int(len(errBuf))); rc != 0 {
			localLoadedCfg = ""
			msg := C.GoString(&errBuf[0])
			logf("localllm: 加载失败：%s", msg)
			return "", nil, fmt.Errorf("加载本机模型失败：%s", msg)
		}
		localLoadedCfg = cfgPath
		localLastLoad = fmt.Sprintf("%d ms", time.Since(t0).Milliseconds())
		logf("localllm: 加载完成 %s", localLastLoad)
	}

	cSys := C.CString(system)
	defer C.free(unsafe.Pointer(cSys))
	cUser := C.CString(user)
	defer C.free(unsafe.Pointer(cUser))
	const cap1 = 256 << 10
	out := (*C.char)(C.malloc(cap1))
	if out == nil {
		return "", nil, fmt.Errorf("内存不足")
	}
	defer C.free(unsafe.Pointer(out))
	var errBuf [1024]C.char
	t0 := time.Now()
	rc := C.enote_api_generate(localAPI, cSys, cUser, C.int(maxTok), out, C.int(cap1),
		&errBuf[0], C.int(len(errBuf)))
	ms := time.Since(t0).Milliseconds()
	if rc < 0 {
		msg := C.GoString(&errBuf[0])
		logf("localllm: 生成失败 %dms：%s", ms, msg)
		return "", nil, fmt.Errorf("本机模型生成失败：%s", msg)
	}
	text := C.GoStringN(out, rc)
	stats := localStats()
	stats["wallMs"] = ms
	stats["threads"] = threads
	stats["loadMs"] = localLastLoad
	localTouchIdle()
	runtime.GC() // the C side just handed back a few MB of transient buffers
	logf("localllm: 生成完成 %dms，%d 字，%d token", ms, len([]rune(text)), stats["genTokens"])
	return text, stats, nil
}

// ---------------------------------------------------------------------------
// wiring into the note pipeline
// ---------------------------------------------------------------------------

// callLocal is the provider=local branch of callLLM: same signature, same LLMCall record
// (so 「AI 调用记录」 shows prompt/reply/perf), no network.
func callLocal(c *LLMCall, s Settings) (*LLMCall, error) {
	t0 := time.Now()
	c.URL = "local://mnn"
	if dir := modelDirFromSettings(); dir != "" {
		c.Model = "本机·" + localModelName(dir)
	} else {
		c.Model = "本机·未选模型"
	}
	text, stats, err := localGenerate(c.System, c.User)
	c.MS = time.Since(t0).Milliseconds()
	if err != nil {
		c.Err = err.Error()
		remember(c)
		return c, err
	}
	c.Raw = text
	c.HTTPCode = 0 // 不经过 HTTP，UI 对本地模型不显示状态码
	c.Usage = stats
	remember(c)
	return c, nil
}
