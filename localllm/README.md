# localllm —— 本机模型

把「AI 解析」从云端换成**这台手机的 CPU**：模型就用手机 `Download/` 里已经下好的那套
MNN 导出（`lazytype-polish-2b` / `lazytype-polish`），引擎用 lazytype 项目里那套
MNN 3.6.2 LLM（`libllm.so` + `libMNN.so`）。不联网，不需要 API Key。首次使用时在设置页点「选择模型文件夹」，进入 Download 中的模型子目录并确认。

```text
设置 → AI 模型 → 本机模型
   ├─ 引擎   ：libenote_llm.so（我们自己的 C shim，约 70 KB）+ MNN 3.6.2 预编译库
   ├─ 模型   ：通过系统选择器从 Download 子文件夹复制到 files/enote/llm/saf-import
   ├─ 运行副本：files/enote/llm/saf-import-txt（配置改写 + 指向私有副本的符号链接）
   └─ 解析   ：go/localllm.go → dlopen → llm.mnn → JSON（标题/正文/标签/待办）
```

## 1. 结构（谁负责什么）

| 文件 | 作用 |
| --- | --- |
| `enote_llm.cpp` | 唯一的原生代码：`Llm::createLLM / load / response` 的 C 包装，串行化 + 卸载 + 计时 |
| `mnn-deps.py` | 取 MNN 3.6.2 的头文件与 arm64 预编译库（先找本机缓存，再按 SHA-256 下载） |
| `build-shim.sh` | 用 NDK clang++ 把 `enote_llm.cpp` 编成 `libenote_llm.so`（`./build.sh` 会调它） |
| `../go/localllm.go` | dlopen、模型目录准备/校验、`callLocal`、状态接口数据 |
| `../go/localllm_test.go` | 配置改写、目录校验、符号链接准备、token 上限、provider 存读 |
| `prep_model.py` `sync-prompts.py` `llm-run.cpp` `bench.sh` | Termux 侧的度量工具（不进 APK） |

APK 里多出来的东西：`libenote_llm.so`（70 KB）+ `libllm/libMNN/libMNN_Express` +
`libllm.so` 声明的后端桩（Vulkan/CL/OpenCV/audio）+ `libc++_shared` ≈ 9.6 MB。
推理只走 CPU，那些后端库是 `libllm.so` 的 `DT_NEEDED`，不会被启用。

**为什么是 dlopen 而不是让 Go 直接链 MNN**：cgo 链 C++ 会把 libllm 变成 `libenote.so`
的硬依赖，引擎缺失/ABI 不符就整个 app 起不来；dlopen 让失败退化成「本机模型不可用」，
权重由引擎在空闲 5 分钟后自动释放。

## 2. 那个必须改的配置（踩到的第一个坑）

两份导出都是**多模态仓库的纯文本裁剪**：`llm_config.json` 里 `is_visual: true` 原样留着，
但目录里没有 `visual.mnn`。直接拿它加载会按多模态建图、然后失败，`load()` 只回一个
`ok=0`，一句错误都不打印。修法和 lazytype 的 `PolishModel.patchModelConfig` 一致：

```text
is_visual = false
删掉 has_deepstack 以及所有 vision_* / image_* / visual_image_size
```

App 里由 `prepareLocalModel()` 在**运行副本**上改（`files/enote/llm/saf-import-txt/`），
Download 里那份原件一个字节都不动；权重和 tokenizer 用符号链接，不复制第二份 1 GB。

## 3. 实测（vivo 这台机器，Termux 里跑同一套引擎与模型）

`sh localllm/bench.sh 2b` / `sh localllm/bench.sh 0.8b` 可复现。提示词就是
`go/llm.go` 的 `systemPromptTemplate`（`sync-prompts.py` 抽出来的），输入三条：
群消息通知、发票 OCR、体检语音转写。

| 模型 | 权重 | 加载 | prompt | prefill | decode | 一条笔记 wall | 峰值 RSS |
| --- | --- | --- | --- | --- | --- | --- | --- |
| Qwen3.5-2B 文本 4-bit | 1.06 GB | 1.9–2.3 s | 569–585 tok | 2.8–2.9 s | 30–33 tok/s | **5.7–7.5 s** | 1.27–1.68 GB |
| Qwen3.5-0.8B 文本 4-bit | 470 MB | 1.2 s | 569–585 tok | 1.5–1.9 s | 45–56 tok/s | 4.5–7.7 s | 910 MB |

一次异常：2B 在系统内存紧张时（当时 `MemAvailable` 约 1.4 GB，swap 已用 9.6 GB）跑出
**578 s** 的 prefill —— 同一个提示词、同一份权重，重跑就是 3 s。
可用内存 < 900 MB 时 `localGenerate` 会提示用户释放内存再试。

## 4. 质量：能解析，但 2B 是「草稿」，0.8B 只能补标点

三条输入的结构都合法（`{"title","content","facts","tags","todos"}`，2B 不加代码围栏），
`parseNoteJSON` 不需要改。但按规则逐条对，两者都有明显缺口：

| 现象 | 0.8B | 2B |
| --- | --- | --- |
| `何时` 取成提示词里的「现在」而不是正文时间 | 有（`2026-12-06 19:30`） | 无（写「明天下午两点半」） |
| 相对时间没换算成绝对 `due` | 有 | 有（漏「周五前」「三个月后」） |
| 编造原文没有的数字 | 有（「结节增大 1%」，原文只说「大了一点点」） | 无 |
| 隐式待办（「让我三个月后复查」）进 `todos` | 没进 | 没进 |
| `content` 改写质量 | 会把原话揉拧（「方案于明天两点半至会议室」） | 通顺，可用作草稿 |

结论：**链路完全可行，产品化要补提示词**。可用的路子是 2B + 更硬的约束（few-shot 一条
带绝对时间的样例、`todos` 只允许短句、`facts` 六问给示例），把「相对时间换算」和
「隐式待办」用规则兜一层（和 lazytype 处理润色越档一样：不合规就退回原文）。0.8B
不适合结构化抽取，但很适合它原本的活——补标点、去口头语。

## 5. 验收清单

1. `sh localllm/bench.sh 2b`（Termux，装 APK 之前先确认模型能用）——上面那张表能复现。
2. `GO_TEST=1 ./build.sh`：`==> local LLM shim` 一行要出现 `libenote_llm.so (… bytes)`；
   `unzip -l enote.apk | grep libenote_llm` 有 9 个 `.so`（含 `libc++_shared`）。
3. 真机：设置 → AI 模型 → 本机模型 →「选择模型文件夹」。确认模型子目录后，等待显示文件夹名称，再点「测试本机回答」并确认有回答。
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
