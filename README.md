# eNote（懒得记）— 分享即笔记

一个装在 Android 手机上的笔记 + 待办：把任何文字、图片、或刚复制的剪贴板内容丢给「懒得记」，
它先在本机做 OCR / 语音识别，再交给大模型（云端 BYOK，或实验性的本机模型）整理成
「标题 / 正文 / 标签 / 带截止时间的待办 / 关键信息」。
全部构建、签名、安装、测试都在这台手机的 Termux 里完成，没有 PC、没有 Gradle、没有 Android Studio。

包名 `dev.xduo.enote`，显示名 `懒得记`，minSdk 26，targetSdk 33（编译符号表用 API 36，见 app.env 的
`COMPILE_API`），只打包 arm64-v8a，APK ≈ 88 MB（内含本机 OCR / 语音识别 / 本机模型三套推理运行时）。

**输入法子模块**：原独立 app「懒得敲」（`io.github.atfa.lazytype`）整块并入为本 app 的子模块，
包名原样保留，系统输入法列表里的显示名改为「懒得记」（`ime_app_name`）。同一个 APK 里：拼音键盘
（`LazyIme`，设置里选为默认输入法即可用）、内嵌的离线语音面板、键盘收起回切的无障碍服务、
保活服务。语音引擎 / MNN 润色与笔记侧共用同一份原生库，APK 里只存一份。

键盘侧的设置有两个入口：一级 **输入法** 一步直达原生设置页（开关与默认键盘的三态引导都在
那里：未开启→一键开启并自动设为默认；已开启·非默认→「设为默认键盘」显式一步），一级
**键盘设置** 是同一批功能按笔记侧设计语言重建的 WebView 版，10 个子页见下文「设置」一节。
两套并存期间功能一一对应；外观与分栏那一页因为要按真实键位绘制预览，两处都指向同一个原生页。

**键盘语音的润色发生在上屏之前**：识别完成时文字不进输入框，先在预览面板里按选定的强度润色，
润色结束后一次性 `commitText` 写入；等不及的用户点「取消润色，直接上屏」，写的是识别原文。
这样输入框里不会出现「先写原文、几秒后又被改写」的中间态，也就不依赖各家输入框对
「改已上屏文字」的配合程度。

---

## 界面

<p>
<img src="docs/shots/ui-b-notes.jpg" width="210" alt="笔记">
<img src="docs/shots/ui-b-todos.jpg" width="210" alt="待办">
<img src="docs/shots/ui-c-clipsheet.jpg" width="210" alt="剪贴板暂存">
<img src="docs/shots/ui-d-mine.jpg" width="210" alt="我的">
<img src="docs/shots/ui-d-dark.jpg" width="210" alt="深色模式">
</p>
<p>
<img src="docs/shots/p11-shots.jpg" width="210" alt="截图暂存">
<img src="docs/shots/p11-folders.jpg" width="210" alt="选择监控文件夹">
<img src="docs/shots/p11-progress.jpg" width="210" alt="导入进度">
</p>

界面是 `go/ui/` 目录（`index.html` + `css/` + `js/` + `vendor/`，Vue 3 全局构建），由 Go 的 HTTP
服务在 `127.0.0.1` 上提供，WebView 加载。图标是一整套 24dp 线性 SVG（内嵌 sprite，随
`currentColor` 变色）；启动器图标与 app 内 logo 都由根目录 `gen_icon.py` 一组常量生成，
`tools/ui_test.js` 会锁住这套图标，防止被随手换掉。

---

## 1. 快速开始

```bash
cd ~/eNote
GO_TEST=1 ./build.sh      # 编译 Go（含单元测试）+ javac + d8 + aapt2 + 签名 → enote.apk
./install.sh              # 有真 root 才静默装；只有 Shizuku/没 root 时拉起系统安装器（点一下）
./test.sh                 # 端到端验收测试（需要 root，或 Shizuku 的 shell 能力）
./test.sh --vd            # 同上，但跑在隐形后台屏上，手机面板归你（需要真 root）
```

脚本都是 bash/sh，**必须写成 `./build.sh`**，不要 `sh build.sh`。
Go 的构建与测试要在 root 下跑（普通 Termux 会话里 go 工具链不可用，见
`.agents/go-toolchain-notes.md`），并加 `-buildvcs=false`；go.mod 在 `go/` 子目录里。
工具链（android-33 jar、签名密钥）由全局技能 `android-apk-on-device` 与 `~/android-sdk` 提供；
`vendor/vd/` 只放本项目后台屏要用的 `vd.jar` 与源码。

`app.env` 是唯一的配置入口：包名、Activity、API 级别、APK 名、Go 模块目录与 `.so` 名字。

## 2. 用法

**分享（主路径）**：任何 App 里点分享 → 选 `eNote`。

| 分享内容 | 发生什么 |
| --- | --- |
| 纯文本 / 链接 | 立刻落库为「排队中」，后台交给大模型解析 |
| 单张 / 多张图片 | 先**在本机** OCR（PaddleOCR，内置 PP-OCRv6 small 可从 Download 导入替换），只有识别出的文字会发给大模型，图片本身从不上传 |
| 语音 / 音频 | 先**在本机**离线识别（SenseVoice-Small int8，sherpa-onnx），文字进库，音频原样留作附件 |

图片走 `SEND` / `SEND_MULTIPLE` / `VIEW` 三种 intent，所以相册、微信、浏览器都能分享进来。

**App 内**：底部四个入口 笔记 / 待办 / 附件 / 我的，右下角悬浮圆钮（点按开「记一笔」面板，
长按直接录音），顶栏是搜索 + 排序筛选。

* ➕「记一笔」：面板打开即是完整形态——文本框（实时字数）+ `🖼 选图片` / `📎 选文件` /
  `保存并解析`，下面直接是**语音暂存区**（不用先点「录音」再展开）。
* 语音区：底部大圆钮**按住说话**（松手结束本段），**点一下 = 免手持**（再点一下才结束，
  中间的思考停顿不会被切成两段），每段 ≤2 分钟。每段的识别文字进上方暂存区，可逐条编辑 /
  删除 / 回放。**「发送」与「保存并解析」是同一个按钮**：有语音段时主按钮上写出段数
  （`保存并解析 · 3 段语音`），点一下把打字内容 + 全部语音段合成一条笔记（每段音频各挂一个
  附件）；正在录音时点它，会先把刚说完那段收完再提交，不会丢段。卡片上还有 `重新识别语音`，
  拿原音频重跑一遍。
* 笔记卡片：勾选待办、展开详情、`重新解析`、`重新识别图片`、`+ 待办`、`删除`；
  AI 提取出的「关键信息」（何时 / 何人 / 何事 / 何地 / 为什么 / 备注）直接列在卡片里。
* 待办页按 已逾期 / 今天 / 明天 / 本周 / 以后 / 无日期 / 已完成 分组，红色左边框 = 高优先级，
  倒计时标签实时刷新，勾选完成有划线 + 淡出动画。到期提醒走本地通知，开机 / 改时间 / 改时区后
  自动重排；错过提醒下次打开 app 时补看（「错过 N 条提醒」）。
* 剪贴板暂存：复制过的文本自动攒着（前台采集，去重），横幅上显示条数，打开后勾选 →
  `一键解析` / `原样存为笔记` / `删除所选`。
* **截图捕获**：首次开启时选要盯的文件夹（默认勾上截图目录，可多选）。之后新截图自动进暂存区，
  首页横幅显示「发现 N 张新截图」，点开是缩略图网格，多选后：
  * `合并成一条笔记`：N 张图 = 1 条笔记、N 个附件，OCR 文本拼接后**只调一次** AI；
  * `各存一条`：N 张图 = N 条笔记（超过 5 张会先确认，因为那是 N 次 AI 调用）；
  * `原样存`：不调 AI，直接存原文；
  * `忽略所选`：永久不再提醒。

  处理期间会弹出不可关掉的进度层，并**真的保持屏幕常亮**。只在打开 app 时扫描，不回捞历史
  截图，要看旧的用「我的 → 截图捕获 → 回捞最近 7 天」。
* 附件页：图片 / PDF / 音频 / 压缩包按类型图标展示，可预览（图片支持捏合缩放与单指平移）、
  可转成笔记；支持多选与从系统文件管理器分享进来。
* 我的页：只讲「我的」——本地数据统计（笔记 / 待办 / 附件 / 占用 / AI 调用 / 常见标签）、
  近 7 天活动柱状图、笔记状态、常见标签；设置入口是页首右上角那颗齿轮。
* 设置（齿轮打开，五项一级入口）：
  * **引擎与模型**：大语言模型（ChatGPT / WorkBuddy / API Key / 本机模型）、本机模型导入
    （指路式，只存路径不复制）、语音模型（下载 / 导入）、文字识别（PaddleOCR ＋ 导入模型目录）。
  * **记事本**：笔记侧的全部设置，一页到底——外观（主题：亮色 / 暗色 / 跟随系统，整个 app
    共用）、提醒、后台（常驻后台开关）、采集与截图、备份与数据、用法。
  * **键盘设置**：键盘侧全部设置的 WebView 版，10 个子页（见下）。键盘上的「设置」键与
    系统输入法设置里的齿轮都落到这里；原生页只剩「自动恢复无障碍」的 Shizuku 授权对话框。
  * **权限**：一页三组，把散落各处的授权收拢到一处，每行是「标题 + 现状 + 去授权」。
  * **关于**：版本信息与运行诊断（运行详情 / 日志 / AI 调用记录；诊断留「来源」维度，
    键盘诊断接入后多一行来源，结构不变）。

  **键盘设置**的 10 个子页与笔记侧共用同一套设计语言（卡片外分组标题、行内图标块、行间发线）：

  | 子页 | 内容 |
  |---|---|
  | 键盘与系统 | 启用状态、设为默认、借用键盘清单、回切服务开关 |
  | 悬浮面板 | 开关、12 格面板槽位、麦克风轻点手势 |
  | 键盘外观与分栏 | 分栏方式（自动/单栏/双栏）、左右留白、分栏间隙、高度、键间距、三个字号、边框、6 色底色；底部实时预览 |
  | 自定义键盘控制键 | 第零排 10 个槽位，可换动作、可恢复默认 |
  | 按键反馈 | 震动、声音 |
  | 自定义字母键符号 | 26 个字母的符号集合，可增可删 |
  | 拼音纠错 | 五项开关（相邻换位 / 多打删字 / 漏打补字 / 邻键替换 / 两处邻键） |
  | 个人词典 | 词条增删、搜索、清除学习记录 |
  | 离线润色 | 四档强度、三档提示词编辑 |
  | 回切与自动恢复 | 无障碍状态机、重新拉起、自动恢复管理 |

  「键盘外观与分栏」留在原生页：那一页底部的预览由 `KeyboardPreview` 按真实键盘的
  `KeyboardLayout` 绘制，搬进 WebView 只能画近似示意。其余九项都是 WebView 子页。

  **权限**页的三组：

  | 组 | 项目 |
  |---|---|
  | 输入法 | 启用懒得记键盘、设为默认键盘、回切服务（无障碍） |
  | 语音与提醒 | 麦克风、通知、精确提醒 |
  | 存储与后台 | 照片与视频、所有文件访问、电池优化豁免 |

  授权入口从原处（记事本·提醒 / 后台、键盘设置·离线语音）移到权限页，原处只保留功能本身。
  「所有文件访问」此前没有统一入口，只在备份流程里临时引导，现在有了常驻入口。

  API Key 明文存在 `files/enote/settings.json`，接口返回时打码成「前 4 + … + 后 4」，
  回传打码值不会覆盖真 Key。

  弹层交互：所有设置弹层都是底部抽屉，把手可拖动——上滑展开到全屏（占满可视区，
  只让出状态栏安全区），下滑过面板高度 22% 或短促下甩即关闭。把手的触摸区是横贯面板的
  48px 高拖动带，不是那条 38×4 的细线。

**模型文件都在 Download 里，导入是指路式的**：模型目录存路径直读，不复制第二份权重；
约定两个子目录——`Download/使用/`（在用的模型）与 `Download/清理/`（测过不用的）。

**「引擎与模型 → 大语言模型」四种连接方式**：

- **ChatGPT 套餐**：打开系统浏览器登录并授权使用套餐用量，回到 eNote 后从账号可用模型中选一个。
  模型请求发送给 OpenAI，计入套餐用量。可在同一页面断开。
- **WorkBuddy（实验性）**：仅国内个人账号，浏览器登录后验证账号能否调用 `hy3`。
  走的是 WorkBuddy 桌面端协议，并非官方第三方 Open API，可用性不保证。
- **API Key**：OpenAI 兼容服务的 Base URL、Key、模型名。模型不可用时笔记按原文保存，可重新解析。
- **本机模型（实验性）**：不联网、不需要 API Key。用 MNN 3.6.2 在手机 CPU 上跑导入的
  MNN 导出模型（当前在 `Download/使用/Qwen3.5-2B-MNN`，笔记解析与键盘离线润色共用同一份）。
  设置页「选择模型文件夹」导入（只存路径），权重 0.17–1.4 GB；空闲 5 分钟自动卸载，
  可用内存不足时拒载。质量细节见 `localllm/README.md`。

## 3. 架构

```
Java 壳 (src/dev/xduo/enote/)                Go 业务层 (go/, 编成 libenote.so)
  EnoteApp     启动 Go、预热 OCR        ┌──  main.go      JNI 入口 + 生命周期
  OcrRouter    OCR 入口（PaddleOCR）    │   app.go        全局状态
  OcrHelper    图片解码 / 收件箱工具    ├──  pipeline.go  队列 + worker + 解析
  PaddleOcr    PaddleOCR（PP-OCRv6）    │   voice.go      语音文本后处理
  SttHelper    离线语音识别             │   store.go      notes.json 读写
  ShareActivity 接收分享 intent         │
  MainActivity WebView 容器             ├──  llm.go        OpenAI 兼容客户端 + 调用记录
  Bridge       JNI + WebView 桥         │
  Reminders    本地提醒                 │   openai_auth.go / localllm.go  登录态 / 本机模型
                ↑ window.Android        │   config.go     settings.json + 日志
                └───────────────────────┴──  web.go       127.0.0.1 HTTP + go/ui/ 静态服务
```

* 界面由 Go 的 HTTP 服务在 `127.0.0.1:<随机端口>` 上提供，WebView 加载。静态文件全部
  `no-store`（升级后不许新页面配旧脚本），Content-Type 写死在 `go/web.go` 的 `contentType()` 里——
  Android 上没有 `/etc/mime.types`，靠系统探测会回落 `text/plain`，WebView 直接不执行脚本。
  UI ↔ Go 只走 HTTP，JNI 面积极小。
* **本地 OCR 只有一个引擎**：`OcrRouter` 是所有调用点的唯一入口，模型目录读
  `settings.json` 的 `ocrModelDir`；引擎用百度 PaddleOCR Android SDK
  （PP-OCRv6 ONNX + OpenCV，复用 APK 里的 onnxruntime，不额外带一份核心库）。内置 small 一套，
  也可从 `Download/` 导入模型目录（`det/` + `rec/` 形态，或平铺三个文件）——换模型不需要改代码，
  通道数 / 字典 / 输入尺寸都在模型自己的文件里。vivo 内置引擎（`libocr_general.so` / `libvcap_*.so`
  与 `com.vivo.aiocr`）于 2026-12-12 删除。
* **原生库的 16 KB 页兼容在构建时保证**：`tools/elf_pad_16k.py` 检查每个预编译 `.so` 的 PT_LOAD
  （`p_align ≥ 16384` 且 `vaddr-offset` 对 16384 取零），不合规的重排段偏移，`build.sh` 自动跑。
* **OCR / 语音都在 Java 侧、入库前完成**：`ShareActivity` / 图片选择器 / `重新识别*` 都先在本机
  跑识别，把文本连同媒体路径交给 Go 的 `enqueue`。Go 的 worker 从不回调 Java，所以不会有跨语言死锁。
* **语音**：`SttHelper` 边录边写 16 kHz WAV，PCM 喂 sherpa-onnx（SenseVoice-Small int8），
  文字连同 WAV 路径交给 Go；分享进来的音频先过 `AudioDecode`（MediaExtractor + MediaCodec →
  单声道 → 重采样 16 kHz WAV）再识别，所以只留 16 kHz WAV 一份。模型**不打包进 APK**：
  首次使用下载到 `Download/使用/SenseVoice-Small/`（约 239 MB，设置页有进度条与重试），
  也可在任意目录预置后从设置页导入（指路式）；历史私有副本 `files/stt-sensevoice/` 首次启动自动迁入。
* **本机模型**：`go/localllm.go` 用 `dlopen`（不是 cgo 硬链）加载 `libenote_llm.so`——
  引擎缺失时退化成「本机模型不可用」，而不是整个 libenote.so 起不来。原生 shim 与 MNN 依赖的
  构建见 `localllm/README.md`（`./build.sh` 会顺带编 shim）。
* 解析失败不丢数据：LLM 挂了就把原文存成 `raw` / `error` 状态，卡片上给「重新解析」按钮。
* 图片原件永远保留在 `files/enote/inbox/`。

数据文件（`/data/data/dev.xduo.enote/files/enote/`）：

| 文件 | 内容 |
| --- | --- |
| `notes.json` | 全部笔记与待办（单文件，原子写） |
| `settings.json` | 模型与偏好配置（Key 明文） |
| `inbox/` | 收到的图片原件、语音 WAV |
| `llm/` | 本机模型的导入副本与运行副本 |
| `enote.log` | 业务日志（`./log.sh enote`） |

推理运行时（都在 `jniLibs/arm64-v8a/`，随 APK 分发）：

* **OCR**：vivo 离线识别 SDK（`libocr_general.so` / `libvcap_core.so` / `libvcap_opencl.so`
  ≈ 6.9 MB + `assets/mdl_ocr/` 9 MB 模型），CPU 推理，一张证书约 150–320 ms。
* **语音**：sherpa-onnx 2.0.3（`libsherpa-onnx-jni.so` 5.4 MB + `libonnxruntime.so` 22.2 MB，
  jar 在 `libs/`），SenseVoice-Small int8 模型首启用时下载。
* **本机模型**：MNN 3.6.2 LLM 运行时（`libllm.so` / `libMNN*.so` ≈ 8.5 MB）+ 我们自己的
  C shim `libenote_llm.so`（由 `localllm/build-shim.sh` 用 NDK clang++ 编译）。

## 4. 本地 HTTP API

服务只监听 `127.0.0.1`，端口在日志里（Termux 里可直接 curl，无需 root）：

```bash
P=$(su --mount-master -c "grep -o '127.0.0.1:[0-9]*' \
     /data/data/dev.xduo.enote/files/enote/enote.log" | tail -1 | cut -d: -f2)
curl -s "http://127.0.0.1:$P/api/state" | python3 -m json.tool
```

部分写接口（add / draft / voice / reparse / clip/parse / llm/test …）带 `requireInferenceSession`：
provider 为登录制（chatgpt / workbuddy）时要求请求来自 app 内的页面会话，外部 curl 会吃 403。

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/state` | `{info, notes, settings, ok}`，UI 轮询 / SSE 刷新它 |
| GET / POST | `/api/note` / `/api/note/description` | 单条笔记全文 / 改描述 |
| POST | `/api/add` / `/api/draft` / `/api/voice` | 排队：文本 / 附件草稿 / 语音段 |
| POST | `/api/reparse` / `/api/delete` / `/api/todo` | 重新解析 / 删除 / 待办增删改 |
| GET/POST | `/api/settings` / `/api/theme` / `/api/prefs` | 设置（Key 打码）/ 主题 / 每页排序筛选 |
| GET | `/api/search?q=` | 笔记 + 待办全文搜索 |
| GET/POST | `/api/clip/*` | 剪贴板暂存列表 / 解析 / 删除 / 清空 |
| GET/POST | `/api/shots/*` | 截图暂存区列表 / 入库 / 删除 / 忽略 |
| GET/POST | `/api/attachments` / `/api/attach/delete` | 附件列表 / 删除 |
| GET | `/api/stats` / `/api/missed` | 我的页统计 / 补看错过的提醒 |
| GET | `/api/events` | SSE 事件推送（30 s 心跳 + 即时事件） |
| POST | `/api/import` / `/api/clear` | 按笔记 ID 合并导入 / 清空数据 |
| POST | `/api/llm/test` / `/api/llm/local` | 连通性测试 / 本机模型准备与状态 |
| GET/POST | `/api/openai/*` | ChatGPT 套餐登录 / 模型列表 / 断开 |
| GET/POST | `/api/workbuddy/*` | WorkBuddy 登录 / 取消 / 断开 |
| GET | `/api/llmlog` / `/api/log` | AI 调用记录 / 业务日志 |
| GET | `/api/export` | 全部笔记的 JSON 数组（备份用） |
| GET | `/img` / `/file` / `/shotimg` / `/sttaudio` / `/icon.png` | 图片 / 附件原件 / 暂存截图 / 语音回放 / 图标 |

## 5. 无头测试（手机照常能用）

手机是你在用的，所以测试尽量跑在**隐形后台屏**上（需要真 root；只有 Shizuku 时
`vd.sh` 起不来，只能用物理屏 `am start` / `input` / `screencap`）：

```bash
./vd.sh create            # 建一块 1080x2400 的虚拟屏（一次即可）
./vd.sh launch            # 把 eNote 开在那块屏上
./vd.sh shot out.png      # 截图（1080x2400）
./vd.sh tap 540 1200      # 点击；swipe X1 Y1 X2 Y2 MS 同理
./vd.sh destroy           # 用完销毁
```

三层闸门，验收一律全跑：

```bash
GO_TEST=1 ./build.sh      # ① go test（go/ 目录）+ 整包构建
./test.sh --vd            # ② 端到端：分享文本/图片/语音 → 待办 → 解析 → 设置回环 …
node tools/ui_test.js     # ③ UI 静态闸门：导出表契约 + 结构签名（无浏览器，纯静态断言）
./tools/ime_test.sh       # ④ 输入法子模块的 27 个桌面 JVM 测试（跑在整包 out/classes 上）
```

WebView 里的断言用 `jseval` hook（私有目录里要有 `.devmode` 才启用，防止任意 app 借它读笔记）：

```bash
# 输出在 /data/data/dev.xduo.enote/files/testlog.txt
```

Vue 支持 dev 构建调试：私有目录放 `enote/.vuedev` 自动带 `?vue=dev`（与 `.devmode` 分开）。

## 6. 已知限制

* 到期提醒：前台到点能弹通知；本机（vivo/OriginOS）应用一进后台就冻结进程，闹钟会被
  `alarm_cancelled`。UI 文案是「尽量不被后台清理」（纯标准 AOSP 契约，不做品牌分支）。
  **补救**：下次打开 app 时补上「错过 N 条提醒」清单，点一条跳到对应笔记。
* 剪贴板采集只在前台：Android 10+ 禁止非获焦应用读剪贴板，后台复制的内容采不到。
* API Key 明文存在 `files/`（App 私有目录，未加密）；导入 JSON 按笔记 ID 合并，没有多设备同步。
* 分享多张图会拆成多条笔记（截图捕获里的「合并成一条笔记」才支持一图一附件挂同一条）。
* 截图捕获必须授「照片和视频」权限，且只在**打开 app 时**扫，不常驻后台扫。
* 分享 URL 按纯文本处理，不抓网页正文。
* 只打包 arm64-v8a。
* SenseVoice 模型许可证是 FunASR Model License v1.1（研究/学习用途），商用分发前必须问清。
* 本机模型：权重 0.17–1.1 GB，可用内存 < 900 MB 拒载，空闲 5 分钟自动卸载；
  小模型（0.6B/0.8B 级）会编数字，2B 级也只能当草稿用。

## 7. 文件结构

```
app.env                 配置（包名 / Activity / Go 模块 / so 名 / 编译期 API）
AndroidManifest.xml     分享 intent-filter、singleTop、明文流量 + 输入法子模块组件
build.sh                Go → .so → javac → d8 → aapt2 → zipalign → apksigner（会顺带编 localllm shim）
install.sh              root 静默装；无 root / Shizuku 时拉起系统安装器
test.sh                 端到端验收测试
vd.sh / screen.sh / probe.sh / log.sh   后台屏、截图、存活检查、日志
lib/                    构建脚本共用的工具函数（与全局技能 android-apk-on-device 同源）
libs/                   编进 APK 的 jar（sherpa-onnx + kotlin-stdlib + Shizuku 客户端）
gen_icon.py             图标几何单一来源（矢量 XML + PNG 一起出）
src/dev/xduo/enote/     Java 壳（17 个类）
src/io/github/atfa/lazytype/  输入法子模块（原 lazytype 独立 app，包名原样保留）
src/com/vivo/aiocr/general/   （已删）vivo OCR SDK 封装，2026-12-12 随引擎一并移除
jni/                    输入法两个 JNI 壳（sime 拼音 / polish 润色）；tools/ime-native.sh 编进 jniLibs
go/                     Go 业务层 + ui/（内嵌 UI）+ icon.png（go:embed）
localllm/               本机模型：C shim、MNN 依赖获取与构建脚本（见 localllm/README.md）
res/                    资源（启动器图标由 gen_icon.py 生成；lazytype_* 是输入法子模块的）
assets/mdl_ocr/         OCR 模型（9 MB）
assets/sime/ assets/pinyin/   输入法词典（SHA 固定）与音节表
jniLibs/arm64-v8a/      推理运行时 .so（OCR / sherpa / MNN / sime / polish）
ime-tests/              输入法的 27 个桌面 JVM 测试；tools/ime_test.sh 在整包 classes 上跑
tools/                  ui_test.js 静态闸门、截图脚本等
docs/shots/             README 截图
vendor/vd/              后台屏守护进程的预编译 jar 与源码（本项目自持）
.agents/go-toolchain-notes.md   本机 Go 工具链注意事项（root、-buildvcs=false 等）
```

`assets/mdl_ocr/`、`jniLibs/arm64-v8a/` 里的 OCR 与 MNN 文件是从官方发布包 / 本机缓存拷来的
预编译产物，不是本项目编译产物，clone 下来直接能构建。

## 8. 踩过的坑

* `build.sh` 打 assets 必须在项目根目录 `zip -r out.apk assets`，进目录里 zip 会得到没有
  `assets/` 前缀的路径，运行时 `FileNotFoundException`。
* `jniLibs/<abi>/*.so` 不会自动进 APK，要显式复制成 `lib/<abi>/*.so`，否则
  `dlopen failed: library "..." not found`。
* 测试 hook 里同步调用大模型（10 s）会卡住主线程 → ANR 被系统杀掉，hook 一律起线程。
* 推理引擎静态链了 LLVM OpenMP，多个同时初始化会直接 abort（logcat 只有一行 SIGABRT）。
  `go/omp.go` 在 `libenote.so` 加载时 `os.Setenv("KMP_DUPLICATE_LIB_OK", "TRUE")`，
  必须赶在任何引擎 dlopen 之前。
* POSIX `sh` 里 `echo "$json"` 会展开 `\n`，把 JSON 打碎，用 `printf '%s'`。
* `am start` 送到已在前台的实例时不会重建 Activity，所以要实现 `onNewIntent` + `launchMode="singleTop"`。
* `aapt2 link` 里用 `<aapt:attr>` 渐变填充矢量图时，`<vector>` 上必须声明
  `xmlns:aapt="http://schemas.android.com/aapt"`。
* 后台屏截图前必须让 app 真的 RESUMED：先 `input keyevent 224` + `wm dismiss-keyguard`，
  再 `vd.sh destroy/create`，最后 `am start --display $D`；否则截图拿到的是冻结帧。
  另外 vivo 的 `SafeActivityOptions` 会拒「在虚拟屏上起新任务」，app 不在那块屏上时
  `am start --display` 直接 SecurityException。
* WebView 里的 `<svg><use href="#id">` 必须和 `<symbol>` 在同一个 document，且 sprite 要在
  `<body>` 最前面。
* WebView 的「网页感」要从两头抓：CSS 给 `html,body` 设 `user-select:none` 并只给
  `input/textarea/[contenteditable]` 放行，JS 再拦 `contextmenu / selectstart / dragstart`。
* C shim 里 `extern "C"` 不等于导出符号：NDK 默认 `-fvisibility=hidden`，要用
  `__attribute__((visibility("default")))`（见 `localllm/enote_llm.cpp` 的 `ENOTE_API` 宏），
  否则 Go 侧 `dlsym` 全 NULL。
* 图标几何只写一份：`gen_icon.py` 里一组 Python 常量同时生成矢量 XML 和 `go/icon.png`，
  启动器图标和 app 内 logo 永远一致。
* IME 窗口在 targetSdk < 35 上不会自动 edge-to-edge：窗口框架垫 58px 导航条 padding，
  键盘自己又内衬 26dp，折叠态底部就多出一条死白带；vivo 还会在 IME 窗口下给导航条画
  白底。`LazyIme.allowDisplayCutout()` 里 `setDecorFitsSystemWindows(false)` +
  `setNavigationBarColor(0)` 一并解决（见 27f1aaf）。
* app.js 宿主对象里用了 `imesetflow.js` 的函数却没 import：模块解析期 ReferenceError，
  静态闸门全绿而真机整页白屏（f4d070e 教训）——闸门③查「导入的是否真被导出」，
  查不了「用了的是否真被导入」。