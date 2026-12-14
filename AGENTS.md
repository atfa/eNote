<用户规则>
编码规范：
- 架构与控制流：遵循高内聚、低耦合原则；优先采用线性控制流，避免深层嵌套。
- 接口与参数：显式暴露内部状态与参数，仅在面向用户的外部接口设置默认值。
- 代码与静态约束：保持代码自解释，不编写文档与解释性注释，仅保留少量阐明设计动因（Why）的注释；以静态检查（Lint）替代人为约定。
- 测试策略：单元测试禁用 Mock，统一采用集成测试模式（允许启动辅助服务）；执行完整的文档驱动端到端（E2E）测试。

沟通与写作规范：
- 语言与术语：全程使用中文回复与发送消息；采用学界与业界通用的技术术语，禁用生造概念、生僻词及英文生硬直译。
- 语体与修辞：采用平实客观的技术文档语体，直接陈述事实与结论；禁用口语词、拟人、比喻、夸张修辞、标题化包装及空洞概括。
- 指代与句式：指代对象须直接言明，避免读者推断；表头与分类名统一使用中性名词（如“问题”“现象”“影响”“结果”）；禁用“是 X，不是 Y”对比句式。
- 边界与不确定性：禁止防御性表达，不得以限定、转折或免责声明替代直接回答；禁止预设并否定用户未提出的推论，禁止习惯性追加“不能证明”“不能认定”“不代表”“不等于”“不足以判断”“不能保证”等否定式限定。必要的未知项、前提条件与风险须直接阐明且仅说明一次，不省略、不在各判断、来源或建议后重复附加限定声明。

</用户规则>

<工程约束>
本项目的构建、安装、运行态验证各只有一条路径。改代码前读这一节；需要细节时再进对应文件（路径都相对仓库根）。

## 1. 构建与签名

```sh
./build.sh                      # aapt2 → javac → d8 → zip → apksigner，唯一打包路径
bash -n build.sh                # 脚本自查
```

- `app.env` 固定 `ANDROID_KEYSTORE` / `ANDROID_KS_ALIAS` / `ANDROID_KS_PASS` 与 `ANDROID_KS_CERT_SHA256`。
  `build.sh` 签完当场比对证书摘要，不一致直接失败。
- 换 key 等于要求用户卸载重装：签名不一致的包会停在 `INSTALL_FAILED_UPDATE_INCOMPATIBLE`。
  摘要不符按「key 用错了」处理，不改摘要去迁就构建。
- 细节：`.agents/skills/dev-apk-on-android/references/build.md` 的「This project pins the keystore」。

## 2. 版本号与更新日志

- `AndroidManifest.xml` 的 `versionCode` 递增、`versionName` 改值。
- `CHANGELOG.md` 顶部加同名小节，只写用户可见的变化。
- 两个文件同批改，再重新 `./build.sh`（`go/ui/build.json` 由构建写入，已 gitignore）。

## 3. 安装

```sh
cp enote.apk /storage/emulated/0/Download/
rish -c 'cp /storage/emulated/0/Download/enote.apk /data/local/tmp/e.apk'
rish -c 'pm install -r -g /data/local/tmp/e.apk'      # 系统弹框出现时需点「继续安装」
```

- 安装前记录台账并**只发通知**，不等回复：`pending-install.sh add` → `termuxtation notify` 写明包名、版本、sha256 与「现在开始安装」，随后直接装。仅当用户在本轮对话里明确要求「安装前先问我」时才等明确同意。
- 安装前后都**不要** `am force-stop`：本 app 同时是输入法宿主，强杀会让系统把 `default_input_method`
  改写成别的输入法（本机实测 vivo ROM 会改写）。
- 需要代点系统弹框时用屏幕控制：`termuxtation ui dump` 找 `继续安装` 的 `click: true` 节点，
  `termuxtation ui tap --node <id>`（技能 `termuxtation-screen-control`）。
- 装完核对三样：`dumpsys package dev.xduo.enote` 的 `versionCode`/`lastUpdateTime`、已装 APK 的
  sha256 与候选一致、`apksigner verify --print-certs` 的证书摘要与 `app.env` 一致。
- 细节：`.agents/skills/dev-apk-on-android/references/install.md`。

## 4. 运行态验证

```sh
rish -c 'run-as dev.xduo.enote grep -o "127.0.0.1:[0-9]*" files/enote/enote.log | tail -1'   # 端口
curl -s http://127.0.0.1:<port>/build.json        # 版本 + 构建 sha
curl -s http://127.0.0.1:<port>/api/state         # 服务端状态
```

- UI 行为用 `jseval` 载荷：`run-as` 建 `files/enote/.devmode`，`am start --es hook jseval --es arg '<json>'`，
  结果从 `files/testlog.txt` 读；每个载荷用唯一 TAG，载荷里禁用反引号。
- `test.sh` 需要真 root（本机只有 Shizuku shell 时不要跑，`test.sh --skip-build` 会卡在 `waitfor 'http server on'`）。
- 看屏幕：`termuxtation ui state` 确认 `service=enabled`，再 `termuxtation ui screenshot`（MCP 的
  `screen_screenshot`）拿 PNG 路径，或 `termuxtation ui dump` 读节点树定位控件；点按用 `ui tap --node`。
  屏幕操作是真实触摸，会作用于前台应用，只在任务需要时才接管（技能 `termuxtation-screen-control`）。
- 细节：`.agents/skills/dev-apk-on-android/references/testing.md`。

## 5. 声明完成前的闸门

```sh
node tools/ui_test.js                                          # 静态闸门
node --experimental-vm-modules --test tools/*_test.js           # 动态用例
npx oxlint <改动的 js>                                          # 静态检查
```

四项（含第 1 节的 `bash -n build.sh`）全部实际跑过并贴出结果，才允许声称完成；失败就继续定位修复后重跑。
</工程约束>
