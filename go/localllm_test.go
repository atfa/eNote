package main

import (
	"encoding/json"
	"os"
	"path/filepath"
	"strings"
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

// writeNewExportDir 造 Download/qwen-pocket 那份新导出的形状：没有 llm.mnn.json，
// 分词器只给二进制的 tokenizer.mtok，llm_config.json 一个视觉键都没有。
func writeNewExportDir(t *testing.T, dir string) {
	t.Helper()
	files := map[string]string{
		"config.json": `{"llm_model":"llm.mnn","llm_weight":"llm.mnn.weight",` +
			`"tokenizer_file":"tokenizer.mtok"}`,
		"llm.mnn":         "graph",
		"llm.mnn.weight":  "weights",
		"tokenizer.mtok":  "binary-tokens",
		"llm_config.json": `{"model_type":"qwen3","hidden_size":896,"layer_nums":28}`,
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

// 新导出（Download/qwen-pocket）三处和 0.8B 那份对不上：不带 llm.mnn.json、分词器只给
// tokenizer.mtok、llm_config.json 里一个视觉键都没有。它必须能导入——过去固定文件清单
// 和 is_visual 复核把它静默拒掉，被拒的一直是门禁而不是模型。
func TestLooksLikeNewExport(t *testing.T) {
	dir := t.TempDir()
	writeNewExportDir(t, dir)
	if err := looksLikeModel(dir); err != nil {
		t.Fatalf("新导出被拒: %v", err)
	}
	// 真正必需的那几个缺一个都要报错。
	for _, name := range modelRequired {
		path := filepath.Join(dir, name)
		body, err := os.ReadFile(path)
		if err != nil {
			t.Fatal(err)
		}
		if err := os.Remove(path); err != nil {
			t.Fatal(err)
		}
		err = looksLikeModel(dir)
		if err == nil {
			t.Fatalf("缺 %s 应该报错", name)
		}
		if !strings.Contains(err.Error(), name) {
			t.Fatalf("报错要说出缺哪个文件，得到 %q", err)
		}
		_ = os.WriteFile(path, body, 0o600)
	}
}

// 新导出的准备流程：只有 tokenizer.mtok 也要建运行副本，且无视觉键的配置改写后
// 必须仍然是纯文本（旧写法用 optBoolean("is_visual", true) 复核会把它退回多模态）。
func TestPrepareLocalModelNewExport(t *testing.T) {
	src := filepath.Join(t.TempDir(), "qwen-pocket")
	if err := os.MkdirAll(src, 0o700); err != nil {
		t.Fatal(err)
	}
	writeNewExportDir(t, src)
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
	if filepath.Base(work) != "qwen-pocket-txt" {
		t.Fatalf("运行副本目录名不对: %s", work)
	}
	if st, err := os.Lstat(filepath.Join(work, "llm.mnn.weight")); err != nil || st.Mode()&os.ModeSymlink == 0 {
		t.Fatalf("llm.mnn.weight 应该是符号链接（err=%v）", err)
	}
	if st, err := os.Lstat(filepath.Join(work, "tokenizer.mtok")); err != nil || st.Mode()&os.ModeSymlink == 0 {
		t.Fatalf("tokenizer.mtok 应该是符号链接（err=%v）", err)
	}
	// config.json 指名 tokenizer.mtok，运行副本里必须照旧找得到（它只复制配置、链接分词器）。
	if st, err := os.Stat(filepath.Join(work, "tokenizer.mtok")); err != nil || st.Size() == 0 {
		t.Fatalf("运行副本里分词器不可用: %v", err)
	}
	raw, err := os.ReadFile(filepath.Join(work, "llm_config.json"))
	if err != nil {
		t.Fatal(err)
	}
	var cfg map[string]any
	if err := json.Unmarshal(raw, &cfg); err != nil {
		t.Fatal(err)
	}
	if v, ok := cfg["is_visual"].(bool); ok && v {
		t.Fatalf("新导出必须是纯文本: %+v", cfg)
	}
	if cfg["model_type"] != "qwen3" || cfg["layer_nums"] != 28.0 {
		t.Fatalf("改写动了不相干的键: %+v", cfg)
	}
	original, err := os.ReadFile(filepath.Join(src, "llm_config.json"))
	if err != nil {
		t.Fatal(err)
	}
	if string(original) != string(before) {
		t.Fatal("下载目录里的原件被改了：导入必须只读")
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
// JSON 实测要 350–470 token，512 会截在半个对象上，所以默认与下限都是 640。
func TestLocalMaxTokensClamps(t *testing.T) {
	cases := []struct{ in, want int }{
		{0, 640}, {100, 640}, {512, 640}, {640, 640}, {1024, 1024}, {2048, 1024}, {99999, 1024},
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

// 三个真实导出都要过 Go 这一侧的门禁：0.8B（tokenizer.txt + llm.mnn.json）、
// 2B（tokenizer.mtok + llm.mnn.json）、qwen-pocket（tokenizer.mtok、无 llm.mnn.json）。
// 手机上一个目录都不动，只读；不在本机上就跳过。
func TestRealDownloadFoldersPassGate(t *testing.T) {
	for _, name := range []string{"lazytype-polish", "lazytype-polish-2b", "qwen-pocket"} {
		dir := filepath.Join("/sdcard/Download", name)
		if st, err := os.Stat(filepath.Join(dir, "llm_config.json")); err != nil || st.IsDir() {
			t.Logf("skip %s（本机没有这份导出）", name)
			continue
		}
		if err := looksLikeModel(dir); err != nil {
			t.Errorf("%s 被拒: %v", name, err)
		}
	}
}

// 导入目录的取舍：Java 公布的路径是绝对路径就直接用（模型已在 Download 里，
// 再复制一份 167 MB 没意义）；没有公布或公布的是别的东西（旧调试版存过临时服务地址）
// 就退回复制出来的 saf-import。
func TestImportedModelDir(t *testing.T) {
	oldAppDir := appDir
	appDir = t.TempDir()
	defer func() { appDir = oldAppDir }()
	fallback := filepath.Join(appDir, "enote", "llm", "saf-import")

	cases := []struct{ in, want string }{
		{"/storage/emulated/0/Download/qwen-pocket", "/storage/emulated/0/Download/qwen-pocket"},
		{"", fallback},
		{"http://127.0.0.1:8765", fallback},
		{"relative/dir", fallback},
	}
	for _, c := range cases {
		if got := importedModelDir(c.in); got != c.want {
			t.Fatalf("importedModelDir(%q) = %q, want %q", c.in, got, c.want)
		}
	}
}

// 直读模式下模型名就是那个目录的 basename（qwen-pocket）；复制模式仍显示「已导入」。
func TestLocalModelNameOfInPlaceDir(t *testing.T) {
	if got := localModelName("/storage/emulated/0/Download/qwen-pocket"); got != "qwen-pocket" {
		t.Fatalf("直读模式的模型名应为目录名，得到 %q", got)
	}
	if got := localModelName(filepath.Join(appDir, "enote", "llm", "saf-import")); got != "已导入" {
		t.Fatalf("复制模式的模型名应为「已导入」，得到 %q", got)
	}
}
