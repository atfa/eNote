# localllm —— 本机模型

把「AI 解析」从云端换成**这台手机的 CPU**：模型就用手机 `Download/` 里已经下好的那套
MNN 导出（`lazytype-polish-2b` / `lazytype-polish` / `qwen-pocket`），引擎用 lazytype 项目里那套
MNN 3.6.2 LLM（`libllm.so` + `libMNN.so`）。不联网，不需要 API Key。首次使用时在设置页点「选择模型文件夹」，进入 Download 中的模型子目录并确认。

```text
设置 → AI 模型 → 本机模型
   ├─ 引擎   ：libenote_llm.so（我们自己的 C shim，约 70 KB）+ MNN 3.6.2 预编译库
   ├─ 模型   ：系统选择器选中 Download 里的模型子目录
   │            ├─ 能直读（已有全文件访问权限）：就用那个目录本身，不复制
   │            └─ 否则：复制进 files/enote/llm/saf-import
   ├─ 运行副本：files/enote/llm/<目录名>-txt（配置改写 + 权重/tokenizer 用符号链接）
   └─ 解析   ：go/localllm.go → dlopen → llm.mnn → JSON（标题/正文/标签/待办）
```

## 1. 结构（谁负责什么）

| 文件 | 作用 |
| --- | --- |
| `enote_llm.cpp` | 唯一的原生代码：`Llm::createLLM / load / response` 的 C 包装，串行化 + 卸载 + 计时 |
| `mnn-deps.py` | 取 MNN 3.6.2 的头文件与 arm64 预编译库（先找本机缓存，再按 SHA-256 下载） |
| `build-shim.sh` | 用 NDK clang++ 把 `enote_llm.cpp` 编成 `libenote_llm.so`（`./build.sh` 会调它） |
| `../go/localllm.go` | dlopen、模型目录准备/校验、`callLocal`、状态接口数据 |
| `../go/localllm_test.go` | 配置改写、目录校验、符号链接准备、导入目录取舍、token 上限、provider 存读 |
| `../src/dev/xduo/enote/LocalModelImport.java` | 系统选择器 → 本地目录：直读或复制、进度字段 |
| `prep_model.py` `sync-prompts.py` `llm-run.cpp` `bench.sh` | Termux 侧的度量工具（不进 APK） |

APK 里多出来的东西：`libenote_llm.so`（70 KB）+ `libllm/libMNN/libMNN_Express` +
`libllm.so` 声明的后端桩（Vulkan/CL/OpenCV/audio）+ `libc++_shared` ≈ 9.6 MB。
推理只走 CPU，那些后端库是 `libllm.so` 的 `DT_NEEDED`，不会被启用。

**为什么是 dlopen 而不是让 Go 直接链 MNN**：cgo 链 C++ 会把 libllm 变成 `libenote.so`
的硬依赖，引擎缺失/ABI 不符就整个 app 起不来；dlopen 让失败退化成「本机模型不可用」，
权重由引擎在空闲 5 分钟后自动释放。

## 2. 三个必须适配的地方

### 2.1 从本地目录导入：能直读就不复制

用户要的是「选一个本地目录就能用」。模型已经下在 `Download/` 里时，再复制一份同样的
权重没意义：167 MB 的 `qwen-pocket` 会变成两份（一份在 Download、一份在应用私有目录）。

所以 `LocalModelImport.readableFolder()` 先把选择器给的 tree URI 还原成本地路径
（外部存储的 documentId 形如 `primary:Download/qwen-pocket`，主卷根就是
`Environment.getExternalStorageDirectory()`），能过同一套门禁且每个文件 `canRead()` 就**直接用那个
目录**；否则（没全文件访问权限、不在主卷上、目录不可读）退回原来的 SAF 复制。
两边用同一个 `missing()` 与同一个 100 MB 权重下限，所以「能直读」和「复制后能用」不会分岁。

公布的路径经 `stateJson()` 的 `dir` 字段交给设置页，再随 `{action:"import",dir:…}` 回到
`handleLLMLocal`；Go 侧 `importedModelDir()` 只信绝对路径，否则退回 `saf-import`。真机读数：
直读 `qwen-pocket` 时设置页显示模型名 `qwen-pocket`，加载 989 ms，问答正常。

### 2.2 那个必须改的配置

前两份导出是**多模态仓库的纯文本裁剪**：`llm_config.json` 里 `is_visual: true` 原样留着，
但目录里没有 `visual.mnn`。直接拿它加载会按多模态建图、然后失败，`load()` 只回一个
`ok=0`，一句错误都不打印。修法和 lazytype 的 `PolishModel.patchModelConfig` 一致：

```text
is_visual = false
删掉 has_deepstack 以及所有 vision_* / image_* / visual_image_size
```

App 里由 `prepareLocalModel()` 在**运行副本**上改（`files/enote/llm/saf-import-txt/`），
Download 里那份原件一个字节都不动；权重和 tokenizer 用符号链接，不复制第二份 1 GB。

### 2.3 导入门禁只认引擎真正读的文件

`qwen-pocket`（Qwen3 系 0.6B 级、4-bit、权重 171 MB）是另一种导出形状，三处和 0.8B 那份对不上：

| | `lazytype-polish*`（0.8B / 2B） | `qwen-pocket` |
| --- | --- | --- |
| `llm.mnn.json` | 有 | **没有** |
| 分词器 | `tokenizer.txt` | 只有二进制的 `tokenizer.mtok` |
| `llm_config.json` | 留着 `is_visual: true` + `vision_*` | 一个视觉键都没有 |

旧门禁按固定文件清单校验，这三条各自都能让导入静默失败（或把已导入的模型卡在
`looksLikeModel`）。现在两边一致：必需的四件套（`config.json`、`llm_config.json`、`llm.mnn`、
`llm.mnn.weight`）加分词器二选一，`llm.mnn.json` / `export_args.json` 有就一起复制。
Java 侧 `LocalModelImport.missing()` 与 Go 侧 `modelRequired` 是同一张表，
`TestLooksLikeNewExport` / `TestPrepareLocalModelNewExport` 钉住两种导出。

配置改写那一步对两种导出都成立，只是机制不同：前两份导出带着 `is_visual: true`，靠删键
降为纯文本；新导出本来就没有视觉键，改写只补上 `is_visual: false`（引擎
`LlmConfig::is_visual()` 的默认值就是 false，所以它不是生死关）。两边都得有：lazytype 把
复核写成 `optBoolean("is_visual", true)`，键缺失就退回多模态，新导出反而在那一步被拒。

另加一道截断门槛：`llm.mnn.weight` 少于 100 MB 就当没下完——0.8B 4-bit 是 470 MB，
而新导出只有 171 MB，这个下限只抓「没下完」，不绑某一份导出的大小。

## 3. 实测（vivo 这台机器，Termux 里跑同一套引擎与模型）

`sh localllm/bench.sh 2b` / `sh localllm/bench.sh 0.8b` / `sh localllm/bench.sh pocket` 可复现。
模型目录不在就跳过（一台手机不会同时存着三份导出）。提示词就是
`go/llm.go` 的 `systemPromptTemplate`（`sync-prompts.py` 抽出来的），输入三条：
群消息通知、发票 OCR、体检语音转写。

| 模型 | 权重 | 加载 | prompt | prefill | decode | 一条笔记 wall | 峰值 RSS |
| --- | --- | --- | --- | --- | --- | --- | --- |
| Qwen3.5-2B 文本 4-bit | 1.06 GB | 1.9–2.3 s | 569–585 tok | 2.8–2.9 s | 30–33 tok/s | **5.7–7.5 s** | 1.27–1.68 GB |
| Qwen3.5-0.8B 文本 4-bit | 470 MB | 1.2 s | 569–585 tok | 1.5–1.9 s | 45–56 tok/s | 4.5–7.7 s | 910 MB |
| qwen-pocket（Qwen3 0.6B 级 4-bit） | 171 MB | **0.35–0.52 s** | 594–674 tok | 0.8–0.95 s | 76–98 tok/s | 2.9–7.0 s | **305 MB** |

（`qwen-pocket` 那行是 4 线程、`MAXTOK=512`、三次完整跑的区间；发票那条本身要
400–490 token，所以 wall 到 7 s，其余两条都在 3.5 s 内。它同时是**最便宜的一档**：
峰值 RSS 只有 2B 的六分之一，低内存手机上不再意味着拒载。）

一次异常：2B 在系统内存紧张时（当时 `MemAvailable` 约 1.4 GB，swap 已用 9.6 GB）跑出
**578 s** 的 prefill —— 同一个提示词、同一份权重，重跑就是 3 s。
可用内存 < 900 MB 时 `localGenerate` 会提示用户释放内存再试。

## 3b. 换模型的横向评测（同一台机器、同一提示词、`tools/model_matrix.sh`）

「解析不了 JSON」这个症状是在 0.3B 那档上出现的：它话说的像，但 `facts` 会给成字符串数组、
`todos` 给成字符串数组、还自己补 `timestamp` 键——`parseNoteJSON` 解不出来。所以下面每一行
都同时量**速度**和**输出能不能 `json.loads`**（三条样例：群消息、发票 OCR、体检语音）。

| 模型（Download 目录名） | 权重 | 加载 | decode | 峰值 RSS | JSON 3 条 | 备注 |
| --- | --- | --- | --- | --- | --- | --- |
| `qwen-pocket`（MNN-Pocket 0.3B） | 163 MB | 0.7–1.0 s | 65–69 tok/s | 309 MB | 3/3 但**形状漂** | 最快最省；`q` 写成整句、`todos` 不是 `{text,due,priority}` |
| `lazytype-polish`（Qwen3.5-0.8B 导出） | 448 MB | 1.8–2.2 s | 36–39 tok/s | 909 MB | **1/3** | 会套 ` ```json ` 围栏 → `Extra data` |
| `lazytype-polish-2b`（Qwen3.5-2B 旧导出） | 1.01 GB | 2.4–4.0 s | 20–21 tok/s | 1680 MB | 3/3 | 干净，但比官方导出慢 |
| **`Qwen3.5-2B-MNN`（taobao-mnn 官方导出）** | 1.01 GB | 2.2–3.9 s | **20–25 tok/s** | 1677 MB | **3/3** | 抽取最实：发票那条给出购买方 / 金额 / 税额 |
| `Qwen3-4B-MNN` | 2.34 GB | 9.1–10.5 s | 8.7–10.4 tok/s | 2.6–3.1 GB | 3/3 | 质量**没有**更好：发票只给「何时 / 何事」，反而比 2B 少；冷启动 10 s |

两点值得记住：

1. **大一号不等于更准**。4B 在结构化抽取上输给 2B（提示词要求「`q` 用两到四字的问法」，
   2B 照做，4B 偷懒写「何事」），而代价是 2 倍解码时间 + 10 s 冷启动 + 3 GB 常驻。
2. **围栏是 0.8B 的病**。它把 JSON 包在 ` ```json ` 里，`parseNoteJSON` 前面要剥围栏才不炸。

现在的默认取 `Qwen3.5-2B-MNN`（设置 → AI 模型 → 本机模型 → 选这个目录）：和旧 2B 导出
同样吃 1.7 GB，但更快且三条样例全部干净。要省内存/要快就换回 `qwen-pocket`。

拉模型用 `tools/hf_pull_model.sh taobao-mnn/Qwen3.5-2B-MNN`（只拉 llm 那几件，
`visual.mnn` / `audio.mnn` 这些多模态附件 eNote 用不到）。

## 4. 质量：能解析，但谁都不能当成品

三条输入的结构都合法（`{"title","content","facts","tags","todos"}`，2B 与 qwen-pocket 不加
代码围栏，0.8B 会加），`parseNoteJSON` 不需要改。但按规则逐条对，三者都有明显缺口：

| 现象 | 0.8B | 2B | qwen-pocket |
| --- | --- | --- | --- |
| `何时` 取成提示词里的「现在」而不是正文时间 | 有（`2026-12-06 19:30`） | 无（写「明天下午两点半」） | 无（六问形式时照六问写） |
| 相对时间没换算成绝对 `due` | 有 | 有（漏「周五前」「三个月后」） | 有 |
| 编造原文没有的数字 | 有（「结节增大 1%」，原文只说「大了一点点」） | 无 | 有（发票那条给「为何」补了原文没有的解释） |
| 隐式待办（「让我三个月后复查」）进 `todos` | 没进 | 没进 | 没进 |
| `facts` 的形状 | `{q,a}` | `{q,a}` | **不稳**：同一条输入两次跑分别为字符串数组与 `{q,a}`，还会多带 `timestamp` / `location` 等提示词里没有的键 |
| `content` 改写质量 | 会把原话揉拧（「方案于明天两点半至会议室」） | 通顺，可用作草稿 | 通顺，偏口语，接近原文 |

`facts` 那条对 `cleanFacts` 是硬伤：它只认 `Fact{Q,A}`，字符串数组解不出来就整块丢成
`facts: null`（六问在卡上就不渲染）。不崩，但六问白提了。两道收法：提示词里把六问示例
写死成 `{"q":…,"a":…}`（便宜），或在 `cleanFacts` 里多接一种纯字符串形式（稳）。

结论：**链路完全可行，产品化要补提示词**。可用的路子是 2B + 更硬的约束（few-shot 一条
带绝对时间的样例、`todos` 只允许短句、`facts` 六问给示例），把「相对时间换算」和
「隐式待办」用规则兜一层（和 lazytype 处理润色越档一样：不合规就退回原文）。0.8B
不适合结构化抽取，但很适合它原本的活——补标点、去口头语。qwen-pocket 居中：抽取质量
接近 0.8B，而快 3 倍、省 3 倍内存，是「低内存手机上能不能用本机模型」那一档的答案。

## 5. 验收清单

1. `GO_TEST=1 ./build.sh`：`==> local LLM shim` 一行要出现 `libenote_llm.so (… bytes)`；
   `unzip -l enote.apk | grep libenote_llm` 有 9 个 `.so`（含 `libc++_shared`）。
2. 先 `sh localllm/bench.sh pocket`（或 `2b` / `0.8b`）确认这台手机上有那份模型且能跑。
3. 真机：设置 → AI 模型 → 本机模型 →「选择模型文件夹」。确认模型子目录后，等待显示文件夹名称，再点「测试本机回答」并确认有回答。
   新导出（`qwen-pocket`）过去在这一步被静默拒掉（没 `llm.mnn.json`、只有 `tokenizer.mtok`），
   现在必须能导入。
4. 关掉 Wi-Fi 与移动数据，分享一条文字笔记：应能出标题/正文/待办（`AI 调用记录` 里
   `url` 是 `local://mnn`）。
5. 静置 5 分钟后引擎自动释放权重；再分享一条应能自动重新加载。
6. 回退：把 provider 切回 ChatGPT/WorkBuddy/API Key，`本机模型` 的配置项留着不动。

## 6. 已知限制

- 只支持 arm64-v8a（和 sherpa-onnx 那边一致）。
- 单实例、串行：一条解析没跑完，第二条排队等（`localMu`）。
- 不支持流式：`response()` 的流只是写进 C 侧缓冲，Go 拿的是整段文本。
- 取消：shim 暴露了 `enote_llm_cancel()`（置 `USER_CANCEL`），UI 还没有接按钮。
- 许可证：MNN 3.6.2 是 Apache-2.0；`Qwen3.5-*` 权重按上游各自许可（`lazytype-polish-2b`
  标 Apache-2.0），商用前自行确认。
