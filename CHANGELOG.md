# 更新日志

版本按 `AndroidManifest.xml` 的 versionCode 递进，当前 **0.1（versionCode 9）**。
这里只记用户可见的里程碑；逐阶段的工程过程细节已随仓库整理移除，完整历史用 `git log` 查。

## 0.1（当前）

按时间倒序：

* **修「重新解析」按钮第二次点击无效**：`reparse` 的防连点闩 `busy[id]` 置 1 后从不复位，
  闩落下永远开不了——第一下有效、第二下静默返回（api 抛错时同样废掉）。`finally` 复位，
  连飞中带闩、抛错复位、连点两次都发了请求三条各有一个 vm 门禁用例（tools/noteflow_test.js）。
  顺带修两处静态闸门的盲区：导出表里挂在注释后面的 key 会被整段匹配静默丢掉（openAILogin
  早就中招，只是它的模板走 H. 前缀没暴露）；闸门①d/⑮ 对 ocrflow 两个新 handler 的要求同批补上。

* **整理提示词补了两条硬规则 + 一条示例**：症状是「通知类内容（12月28日前交表）解析出来
  `todos` 恒为空，创建不了日程」。真机 3 变体 × 3 重复的对照（`tools/prompt_matrix.sh`，
  判定口径与 app 的 `extractJSON` 一致）：原提示词 0/3 出待办；加「截止句必须出待办 +
  提醒条目也算待办」两条规则后 3/3，再加一条填表示例后连「照片处贴证件照」这种隐性动作
  也能出，且相对日期换算更准（明天 → 12-12T14:30 基本全对）。规则与示例已进
  `go/llm.go` 的 systemPromptTemplate。
* **本机模型选型重做**：症状是「润色很快但整理成 JSON 常解析不了」——那是 0.3B 档的通病
  （`facts` 给成字符串数组、`todos` 不是对象、自补 `timestamp` 键）。在真机上把 5 个候选
  各跑 3 条样例（群消息 / 发票 OCR / 体检语音），同时量 decode 速度与 `json.loads` 通过率：
  `Qwen3.5-2B-MNN`（taobao-mnn 官方导出）20–25 tok/s、峰值 1.68 GB、**3/3 干净**，抽取还比
  `Qwen3-4B-MNN`（8.7–10.4 tok/s、3.1 GB、冷启动 10 s）更实——**大一号不等于更准**。
  默认换成它；要快要省内存仍可切回 `qwen-pocket`。新增 `tools/model_matrix.sh`（带 JSON 判定）
  与 `tools/hf_pull_model.sh`（只拉 llm 那几件，跳过用不到的 visual/audio 附件）。

* **本地 OCR 多了第二个引擎（实验性）**：设置页「本地 OCR」可在 vivo 离线引擎与
  **PaddleOCR**（PP-OCRv6 ONNX，百度 PaddleOCR Android SDK）之间切换；选 PaddleOCR 时
  可从 `Download/` 里导入模型目录（`det/inference.onnx` + `rec/inference.onnx` + `rec/inference.yml`，
  平铺三个文件也认），已在 `Download/` 里且形态正确时直接用那个目录、不再多复制一份。
  内置 **PP-OCRv6_small** 一套（用户拿真实截图比下来 small 比 tiny 准，tiny 那 5.45 MB
  就不留在包里了；换别的 PP-OCRv6 导出走导入，不用改代码——SDK 只吃那两个 onnx 加一个 yml，
  通道数/字典/输入尺寸都在模型文件里）。APK 体积 **+17 MB**（opencv 6.30 MB + small 模型
  24.9 MB 压缩后 ≈ 31 MB，同时摘掉 vivo 那套 10.6 MB），且**复用 APK 里已有的 onnxruntime**
  （patch 掉 `libonnxruntime4j_jni.so` 的版本符号绑定，省掉第二份 6 MB 核心库）。
  32 张截图实测：vivo 中位 0.38 s / 8609 字，tiny 0.56 s / 10473 字，small 1.44 s / 10211 字。
* **修回本机模型引擎（MNN）**：它在接 PaddleOCR 的那次改动里坏了，而且坏得隐蔽——
  `dlopen` 报 `cannot locate symbol _ZTTV…basic_ostringstream`，设置页只显示"引擎不可用"。
  根因是**一份 libc++ 喂不了两家人**：MNN 3.6.2 预编译库要 sstream / filebuf /
  `__libcpp_verbose_abort` 一族实现，quickbird opencv 4.5.3 要 `__sfp_handle_exceptions`，
  而手机平台上 10 份 libc++（`libc++_shared_n1..n10`）没有一份两边都齐。为 opencv 换成新版
  libc++ 之后 MNN 就断供了。现在两份都带：MNN 全家指向 `libcxx_shared.so`（MNN 时代那份），
  opencv 用 `libc++_shared.so`（新版），`tools/elf_libcxx_alias.py` 做等长 soname 替换（幂等、
  不动布局、文件大小不变）。shim 另外去掉了 `<sstream>` 依赖（改手写 JSON + 自定义 streambuf），
  自身从 34,840 → 31,848 字节。实测：`available: true`，生成正常
  （"你好！我是一个专注于本地化、轻量级的AI助手…"）。APK +0.7 MB。
* **16 KB 页兼容收口**：系统每次启动弹「此应用不符合 16 KB 对齐要求」是因为 APK 里 17 个
  `.so` 中只有 quickbird 的 `libopencv_java4.so`（NDK r22 时代）PT_LOAD 还是 0x1000 对齐。
  `tools/elf_pad_16k.py` 把该段的文件偏移重排到 16 KB 同余位置（vaddr 全不动，代价是几 KB 填充），
  `build.sh` 每次构建对所有预编译 `.so` 跑一遍，幂等。现在 17/17 合规。
* **本机模型（实验性）**：AI 解析可换成手机 CPU 上跑的 MNN 模型（`localllm/`，MNN 3.6.2 +
  自研 C shim，dlopen 加载、空闲自动卸载、低内存拒载）；设置页导入 `Download/` 里的模型文件夹，
  断网可用，质量为草稿级。**从本地目录导入不再多在一份权重**：模型已经在 `Download/` 里时
  直接用那个目录（167 MB 不再变成两份），拿不到可读路径才退回复制到应用私有目录，两边
  同一套校验。**导入不再只认一种导出形状**：`Download/qwen-pocket`（Qwen3 0.6B
  级、4-bit、权重 171 MB）不带 `llm.mnn.json`、分词器只给二进制的 `tokenizer.mtok`，
  旧门禁会静默拒掉它；现在两边都只认引擎真正读的四件套加分词器二选一，并新增一道
  「权重 < 100 MB 当没下完」的截断门槛。实测：加载 0.35–0.52 s、解码 76–98 tok/s、
  峰值 305 MB（同机 2B 是 1.9–2.3 s / 30–33 tok/s / 1.27–1.68 GB）——低内存手机上
  第一次有一档真能用的本机模型。
* **WorkBuddy 登录（实验性）**：国内个人账号浏览器授权后直接调用 `hy3` 套餐模型。
* **语音识别换成 SenseVoice-Small（int8 ONNX）**：移除 vivo 私有 ASR 引擎与 84 MB 打包模型，
  改为首启按需下载（约 239 MB），设置页有下载进度条 / 停止 / 重试；APK 从 ~98 MB 降到 ~25 MB。
* **安装**：Shizuku shell 不再尝试静默安装，直接拉起系统安装器；无 root 时自动开启
  `allow-external-apps`，避免误报包解析失败。
* **图片预览**：支持捏合缩放与单指平移；缩略图与勾选框职责分开。
* **「我的」页改版**：统计直接上屏（六格 / 近 7 天 / 笔记状态 / 常见标签），设置收进右上角齿轮。
* **界面组件库 + Vue 迁移**：单文件 `go/ui.html` 拆成 `go/ui/` 目录并按视图转 Vue 3，
  配 `tools/ui_test.js` 静态闸门（导出表契约 + 结构签名）；2 s 轮询改 SSE 事件推送。
* **记一笔改版**：状态圆钮（底栏上方浮动、长按录音 / 上滑取消）、「保存并解析」一个按钮交出
  文字 + 全部语音段；语音两遍重识别与静音门限。
* **OpenAI / ChatGPT 套餐登录**：Responses API 接入，浏览器授权 + 账号模型列表。
* **待办提醒**：提前 15 分钟 + 到点各一次；开机 / 改时间 / 改时区后自动重排；
  错过提醒下次打开补看；设置页加测试通知 / 系统通知设置。
* **截图捕获**：监控文件夹 → 暂存区 → 合并 / 分条 / 原样 / 忽略四种导入方式；进度层 + 屏幕常亮。
* **剪贴板暂存**：前台采集去重，横幅计数，批量解析或原样存为笔记。
* **附件**：矩阵预览、末尾添加、多选、多文件分享到草稿；备份走 SAF、导出 JSON。
* **主题**：亮 / 暗 / 跟随系统，状态栏与 `theme-color` 同步，默认亮色。
* **AI 关键信息抽取**：解析 JSON 增加「何时 / 何人 / 何地 / 何事 / 为何 / 下一步」六问，
  卡片直接渲染，搜索纳入。
* **启动**：状态栏恢复显示；首页紧凑笔记行与全屏详情；左划两步删除。