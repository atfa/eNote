# eNote 工程约束

本项目的构建、安装、运行态验证各只有一条路径。改代码前读本文件；需要细节时再进对应技能的参考文档（路径相对仓库根）。

## 1. 构建与签名

```sh
./build.sh                      # aapt2 → javac → d8 → zip → apksigner，唯一打包路径
bash -n build.sh                # 脚本自查
```

- `app.env` 固定 `ANDROID_KEYSTORE` / `ANDROID_KS_ALIAS` / `ANDROID_KS_PASS` 与 `ANDROID_KS_CERT_SHA256`。
  `build.sh` 签完当场比对证书摘要，不一致直接失败。
- 换 key 等于要求用户卸载重装：签名不一致的包会停在 `INSTALL_FAILED_UPDATE_INCOMPATIBLE`。
  摘要不符按「key 用错了」处理，不改摘要去迁就构建。
- 细节：全局技能 `android-apk-on-device` 的 `references/build.md`「This project pins the keystore」。

## 2. 版本号与更新日志

- `AndroidManifest.xml` 的 `versionCode` 递增、`versionName` 改值。
- `CHANGELOG.md` 顶部加同名小节，只写用户可见的变化。
- 两个文件同批改，再重新 `./build.sh`（`go/ui/build.json` 由构建写入，已 gitignore）。

## 3. 界面调整与热加载

- HTML / CSS / JS / 静态资源改动默认先用 `tools/hotui.sh` 热加载并确认生效，再判断是否需要打包。
- Go 与 Java 侧改动、或需要验证安装包本身时，执行完整构建与安装流程。
- 安装新包后执行 `tools/hotui.sh --clear` 清除开发覆盖层，再验证安装包内嵌资源。

## 4. 安装

```sh
cp enote.apk /storage/emulated/0/Download/
rish -c 'cp /storage/emulated/0/Download/enote.apk /data/local/tmp/e.apk'
rish -c 'pm install -r -g /data/local/tmp/e.apk'      # 系统弹框出现时需点「继续安装」
```

- 安装前记录台账并只发通知，不等回复：`pending-install.sh add` → `termuxtation notify` 写明包名、版本、sha256 与「现在开始安装」，随后直接装。仅当用户在本轮对话里明确要求「安装前先问我」时才等明确同意。
- 执行 `pm install` 后立即 `termuxtation ui dump`，找「继续安装 / 安装 / 更新」中 `click: true` 的节点，用 `termuxtation ui tap --node <id>` 点击；每次点击前重新 dump。
- 安装前后都不要 `am force-stop`：本 app 同时是输入法宿主，强杀会让系统把 `default_input_method` 改写成别的输入法（本机实测 vivo ROM 会改写）。
- 装完核对三样：`dumpsys package dev.xduo.enote` 的 `versionCode`/`lastUpdateTime`、已装 APK 的 sha256 与候选一致、`apksigner verify --print-certs` 的证书摘要与 `app.env` 一致。
- 细节：全局技能 `android-apk-on-device` 的 `references/install.md`。

## 5. 运行态验证

```sh
rish -c 'run-as dev.xduo.enote grep -o "127.0.0.1:[0-9]*" files/enote/enote.log | tail -1'   # 端口
curl -s http://127.0.0.1:<port>/build.json        # 版本 + 构建 sha
curl -s http://127.0.0.1:<port>/api/state         # 服务端状态
```

- UI 行为用 `jseval` 载荷：`run-as` 建 `files/enote/.devmode`，`am start --es hook jseval --es arg '<json>'`，结果从 `files/testlog.txt` 读；每个载荷用唯一 TAG，载荷里禁用反引号。
- `test.sh` 需要真 root（本机只有 Shizuku shell 时不要跑，`test.sh --skip-build` 会卡在 `waitfor 'http server on'`）。
- 看屏幕：`termuxtation ui state` 确认 `service=enabled`，再 `termuxtation ui screenshot`（MCP 的 `screen_screenshot`）拿 PNG 路径，或 `termuxtation ui dump` 读节点树定位控件；点按用 `ui tap --node`。屏幕操作优先在虚拟屏进行（`termuxtation-virtual-display` 技能的 `~/termuxtation/scripts/vd.sh`）。技能：`termuxtation-screen-control`。
- 细节：全局技能 `android-apk-on-device` 的 `references/testing.md`。

## 6. 声明完成前的闸门

```sh
node tools/ui_test.js                                          # 静态闸门
node --experimental-vm-modules --test tools/*_test.js           # 动态用例
npx oxlint <改动的 js>                                          # 静态检查
```

四项（含第 1 节的 `bash -n build.sh`）全部实际跑过并贴出结果，才允许声称完成；失败就继续定位修复后重跑。
