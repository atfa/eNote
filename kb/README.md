# eNote 知识库引擎适配（第一阶段）

本目录是独立的 Go 模块，用 `github.com/xoai/sage-wiki/pkg/engine` 验证 eNote 的知识库接入。生产 APK 的 `go/` 模块没有引入本模块，也没有引入 sage-wiki 依赖。

## 固定版本

| 项 | 值 |
| --- | --- |
| 上游 | `github.com/xoai/sage-wiki` |
| 提交 | `63c9d7bd99da407d6f94f061ec138feae051c558` |
| 模块伪版本 | `v0.2.14-0.20261101035151-63c9d7bd99da` |
| 许可 | MIT（Copyright (c) 2026 xoai） |
| 上游 `go.mod` | `go 1.26.10` |
| 本机验证工具链 | `go1.27.5 android/arm64` |

`go.mod` 直接依赖上游固定伪版本，不使用本地 `replace`，不引用任何临时下载目录。

## 适配内容

`engine.go` 封装 Init/Open、中文文本 Capture、真实 Compile、BM25 搜索（`Channels: ["bm25"]`）与 Stats。命中的 `DocID` 形如 `src:raw/captures/...`，适配层把它还原为 `SourcePath`；Tier 3 编译后的文章保留上游 `ArticlePath`。

`provider.go` 把 sage-wiki 的 `provider.Provider` 适配到 eNote 现有的模型调用形态：一个 system prompt、一个 user prompt、返回原始文本。第一阶段不伪造 embedding，`Embed` 明确返回 `ErrEmbeddingUnavailable`；BM25 与 Tier 0/1 不需要它。

## 验证命令

基础验证（无模型、无网络、临时工作区）：

```sh
cd kb
go test -run TestPhase1 -v .
```

真实本机 MNN 模型（仓库根的 `localllm/bench/llm-run-ndk`，与 app 使用同一 MNN 引擎；模型目录先用 `localllm/prep_model.py` 准备）：

```sh
cd kb
LD_LIBRARY_PATH="$HOME/lazytype/build/mnn-libs/jni/arm64-v8a" \
ENOTE_KB_LLM_RUN="$PWD/../localllm/bench/llm-run-ndk" \
ENOTE_KB_MODEL="$HOME/enote-phase1-verify/model" \
go test -run TestEnoteProviderLocalMNNCompletion -v .
```

真实 Tier 3 编译（会调用本地模型多次，耗时以分钟计）：

```sh
cd kb
ENOTE_KB_TRY_TIER3=1 \
LD_LIBRARY_PATH="$HOME/lazytype/build/mnn-libs/jni/arm64-v8a" \
ENOTE_KB_LLM_RUN="$PWD/../localllm/bench/llm-run-ndk" \
ENOTE_KB_MODEL="$HOME/enote-phase1-verify/model" \
go test -run TestEnoteProviderLocalMNNCompileTier3 -v -timeout 10m .
```

验证只使用合成资料，不读取笔记、邮箱、账号或应用私有资料；测试工作区由 `t.TempDir()` 创建并在结束时删除。未配置模型环境变量时，真实模型用例会 `t.Skip`，不伪造通过结果。

## 本机实测（2026-12-15，Termux arm64）

合成资料、临时工作区，未读取任何真实笔记：

| 阶段 | 结果 |
| --- | --- |
| Init + 首次 Capture | Init 约 112 ms，Capture <1 ms |
| Tier 1 真实 Compile | 72 ms，Added=1，TierIndexed=1 |
| 增量 Compile | 60 ms，只新增第二篇，Skipped=1 |
| BM25 中文命中 | `项目例会`、`星云编码` 均命中；来源分别为 `raw/captures/capture-text-2026-12-15.md` 与 `...-1.md` |
| Close 后 Open | 6 ms，索引保留，EntryCount 不变 |
| 工作区体积 | 约 346 KB / 44 files |
| 进程峰值 RSS | 约 34.5 MB |
| 真实本机 MNN 单次完成 | `llm-run-ndk` + Qwen3.5-0.8B，约 2.5 s，回复命中 `知识库连通` |
| 真实 Tier 3 Compile | 90.9 s，Summarized=1，ConceptsExtracted=5，ArticlesWritten=5，RSS 约 33.9 MB |

本机 app 的 `callLLM` 当前配置为 `chatgpt`，验证期间没有调用它，避免使用云端账号；模型适配验证使用本机 MNN 引擎的 headless runner（与 app 的本地引擎路径一致）。这是本阶段的明确缺口：如果后续要求跑 app 内 `callLLM` 的 local 分支，需要在 app 进程中按 eNote 的本地模型配置执行，不能从独立模块直接调用 package main 的函数。

## 范围

第一阶段只提供引擎适配与验证。没有知识库导航、没有自动导入、没有后台索引任务，也没有修改生产 APK 的 Go 依赖。

## Android c-shared

sage-wiki 的引擎依赖纯 Go SQLite、文件监听与 keyring 等包；在 Termux 上用 `GOOS=android GOARCH=arm64 CGO_ENABLED=1 go build -buildmode=c-shared` 对 engine 包做独立构建验证，确认可产出 arm64 Android 共享库。是否把引擎放进 APK 属于后续阶段，本阶段不链接进 `libenote.so`。
