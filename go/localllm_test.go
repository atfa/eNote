package main

import (
	"encoding/json"
	"os"
	"path/filepath"
	"testing"
)

// writeModelDir 造一个「像下载下来的 MNN 导出」的目录：必需的文件都在，llm_config.json
// 带着视觉塔的键（真实的导出就是这样，文字版也照样留着 is_visual:true）。
func writeModelDir(t *testing.T, dir string) {
	t.Helper()
	files := map[string]string{
		"config.json":     `{"llm_model":"llm.mnn","llm_weight":"llm.mnn.weight"}`,
		"llm.mnn":         "graph",
		"llm.mnn.json":    "{}",
		"llm.mnn.weight":  "weights",
		"tokenizer.txt":   "tokens",
		"llm_config.json": `{"is_visual":true,"has_deepstack":true,"vision_start":7,"image_mean":[1],"keep":"me"}`,
	}
	for name, body := range files {
		if err := os.WriteFile(filepath.Join(dir, name), []byte(body), 0o600); err != nil {
			t.Fatalf("write %s: %v", name, err)
		}
	}
}

// 文本版导出留着视觉塔的 llm_config，引擎会按多模态构建、然后找不到 visual.mnn 而加载失败。
// 这条测试钉住「准备模型」干的那一件事：is_visual=false + 视觉键删掉 + 别的键不动。
func TestPatchLocalConfigStripsVision(t *testing.T) {
	dir := t.TempDir()
	path := filepath.Join(dir, "llm_config.json")
	body := `{"is_visual":true,"has_deepstack":true,"vision_start":7,"image_size":420,` +
		`"visual_image_size":1,"chat_template":"x","keep":42}`
	if err := os.WriteFile(path, []byte(body), 0o600); err != nil {
		t.Fatal(err)
	}
	if err := patchLocalConfig(path); err != nil {
		t.Fatalf("patchLocalConfig: %v", err)
	}
	raw, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	var cfg map[string]any
	if err := json.Unmarshal(raw, &cfg); err != nil {
		t.Fatalf("输出不是合法 JSON: %v", err)
	}
	if v, ok := cfg["is_visual"].(bool); !ok || v {
		t.Fatalf("is_visual 必须改成 false，得到 %v", cfg["is_visual"])
	}
	for _, gone := range []string{"has_deepstack", "vision_start", "image_size", "visual_image_size"} {
		if _, ok := cfg[gone]; ok {
			t.Fatalf("%s 应该被删掉", gone)
		}
	}
	if cfg["chat_template"] != "x" || cfg["keep"] != 42.0 {
		t.Fatalf("不相干的键被动了: %+v", cfg)
	}
}

func TestLocalModelRejectsTemporaryURL(t *testing.T) {
	if _, err := prepareLocalModel("http://127.0.0.1:8765"); err == nil {
		t.Fatal("模型来源必须是文件夹，不能再填写临时服务地址")
	}
}

// 目录校验：缺任何一个引擎会去打开的文件都要报出来，别等到 load() 失败才说「加载失败」。
func TestLooksLikeModel(t *testing.T) {
	dir := t.TempDir()
	writeModelDir(t, dir)
	if err := looksLikeModel(dir); err != nil {
		t.Fatalf("完整目录被拒: %v", err)
	}
	if err := os.Remove(filepath.Join(dir, "llm.mnn.weight")); err != nil {
		t.Fatal(err)
	}
	if err := looksLikeModel(dir); err == nil {
		t.Fatal("缺 llm.mnn.weight 应该报错")
	}
	if err := os.Remove(filepath.Join(dir, "tokenizer.txt")); err != nil {
		t.Fatal(err)
	}
	if err := looksLikeModel(dir); err == nil {
		t.Fatal("缺 tokenizer 应该报错")
	}
}

// 准备模型：权重用符号链接（1.1 GB 不复制第二份），配置复制并改写成纯文本，
// Download 里那份原件一个字节都不动。
func TestPrepareLocalModelPatchesAndLinks(t *testing.T) {
	src := filepath.Join(t.TempDir(), "lazytype-polish-2b")
	if err := os.MkdirAll(src, 0o700); err != nil {
		t.Fatal(err)
	}
	writeModelDir(t, src)
	before, err := os.ReadFile(filepath.Join(src, "llm_config.json"))
	if err != nil {
		t.Fatal(err)
	}

	oldAppDir := appDir
	appDir = t.TempDir()
	defer func() { appDir = oldAppDir }()

	work, err := prepareLocalModel(src)
	if err != nil {
		t.Fatalf("prepareLocalModel: %v", err)
	}
	if filepath.Base(work) != "lazytype-polish-2b-txt" {
		t.Fatalf("运行副本目录名不对: %s", work)
	}
	// 权重是链接；配置是真文件
	if st, err := os.Lstat(filepath.Join(work, "llm.mnn.weight")); err != nil || st.Mode()&os.ModeSymlink == 0 {
		t.Fatalf("llm.mnn.weight 应该是符号链接（err=%v）", err)
	}
	if st, err := os.Lstat(filepath.Join(work, "config.json")); err != nil || st.Mode()&os.ModeSymlink != 0 {
		t.Fatalf("config.json 应该是复制的真文件（err=%v）", err)
	}
	// 副本里的配置改过了，原件没动
	patched, err := os.ReadFile(filepath.Join(work, "llm_config.json"))
	if err != nil {
		t.Fatal(err)
	}
	var cfg map[string]any
	if err := json.Unmarshal(patched, &cfg); err != nil {
		t.Fatal(err)
	}
	if cfg["is_visual"] != false {
		t.Fatalf("副本里的 is_visual 应该是 false")
	}
	after, err := os.ReadFile(filepath.Join(src, "llm_config.json"))
	if err != nil {
		t.Fatal(err)
	}
	if string(before) != string(after) {
		t.Fatal("下载目录里的原件被改了：导入必须只读")
	}
	// 标记文件：状态页靠它判断「已准备」
	if _, err := os.Stat(filepath.Join(work, "prepared.json")); err != nil {
		t.Fatalf("缺 prepared.json: %v", err)
	}
	// 准备两次必须幂等（第二次会 remove 再重新链接）
	if work2, err := prepareLocalModel(src); err != nil || work2 != work {
		t.Fatalf("第二次准备失败或换了目录: %s %v", work2, err)
	}
}

// 本地模型的生成上限：配置里的 maxTokens 是给云端留的（默认 2048），本地一条笔记
// JSON 只要几百 token，超出部分纯属浪费（2B 约 30ms/token）。
func TestLocalMaxTokensClamps(t *testing.T) {
	cases := []struct{ in, want int }{
		{0, 512}, {100, 100}, {512, 512}, {1024, 1024}, {2048, 512}, {99999, 512},
	}
	for _, c := range cases {
		if got := localMaxTokens(Settings{MaxTok: c.in}); got != c.want {
			t.Fatalf("localMaxTokens(%d) = %d, want %d", c.in, got, c.want)
		}
	}
}

// provider='local' 必须能存能读：normalize 会把不认识的值退回 api，这里钉住它别把 local 吃掉。
func TestProviderLocalSurvivesNormalize(t *testing.T) {
	c, err := openConfig(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	old := config
	config = c
	defer func() { config = old }()

	s := config.get()
	s.Provider = "local"
	s.LocalModelDir = "/sdcard/Download/lazytype-polish-2b"
	s.LocalThreads = 6
	if err := config.set(s); err != nil {
		t.Fatal(err)
	}
	got := config.get()
	if got.Provider != "local" || got.LocalThreads != 6 ||
		got.LocalModelDir != "/sdcard/Download/lazytype-polish-2b" {
		t.Fatalf("本地模型设置没存下来: %+v", got)
	}
	// 线程数兜底
	bad := got
	bad.LocalThreads = 99
	if err := config.set(bad); err != nil {
		t.Fatal(err)
	}
	if n := config.get().LocalThreads; n != 4 {
		t.Fatalf("越界线程数应退回 4，得到 %d", n)
	}
}
